package com.example.backup

import com.example.speech.CustomVocabularyStore
import org.json.JSONArray
import org.json.JSONObject

/** «Vocabulario propio» (1.44.0). Restoring only adds the words that are not on this phone yet, in both modes. */
class CustomVocabularySection(private val store: CustomVocabularyStore) : BackupSection {
  override val category = BackupCategory.VOCABULARY

  override suspend fun export(): JSONObject? = store.read().takeIf { it.isNotEmpty() }
    ?.let { JSONObject().put("words", JSONArray(it)) }

  override suspend fun describeCurrent(): String? = describe(store.read())

  override fun validate(json: JSONObject) = CategorySummary(describe(decode(json)) ?: "Sin palabras propias")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = decode(json)
    return object : PreparedChange {
      override val changes = listOf("Se suman ${describe(incoming) ?: "las palabras"} al vocabulario propio.")
      override val warnings = emptyList<String>()
      override val attention = mutableListOf<String>()
      override suspend fun snapshot(): Restorable {
        val before = store.read()
        return Restorable { store.replace(before) }
      }
      override suspend fun commit() = store.replace(CustomVocabularyStore.merge(store.read(), incoming))
    }
  }

  companion object {
    fun decode(json: JSONObject): List<String> = runCatching {
      val words = json.getJSONArray("words")
      CustomVocabularyStore.merge(emptyList(), (0 until words.length()).map { words.getString(it) })
    }.getOrElse { throw IllegalArgumentException("Vocabulario inválido en el respaldo.") }

    private fun describe(words: List<String>): String? =
      words.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "palabra" else "palabras"}" }
  }
}
