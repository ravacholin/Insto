package com.example.backup

import com.example.speech.CustomVocabularyStore
import org.json.JSONArray
import org.json.JSONObject

/**
 * «Diccionario personal» (1.44.0 «Vocabulario propio»). Restoring only adds the words that are not on this phone yet,
 * in both modes. `words` keeps the 1.44.0 shape (older Insto read it); `paused` and `suggested` say which of them are
 * paused or suggestions. A backup without them (1.44.0 to #178) brings the suggestion words paused: #177 exported its
 * automatic suggestions as plain words.
 */
class CustomVocabularySection(private val store: CustomVocabularyStore) : BackupSection {
  override val category = BackupCategory.VOCABULARY

  override suspend fun export(): JSONObject? = store.load().terms.takeIf { it.isNotEmpty() }?.let { terms ->
    JSONObject().put("words", JSONArray(terms.map { it.text }))
      .put("paused", JSONArray(terms.filter { !it.enabled }.map { it.text }))
      .put("suggested", JSONArray(terms.filter { it.suggested }.map { it.text }))
  }

  override suspend fun describeCurrent(): String? = describe(store.read())

  override fun validate(json: JSONObject) = CategorySummary(describe(decode(json)) ?: "Sin palabras propias")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = decode(json)
    val states = states(json)
    return object : PreparedChange {
      override val changes = listOf("Se suman ${describe(incoming) ?: "las palabras"} al diccionario personal.")
      override val warnings = emptyList<String>()
      override val attention = mutableListOf<String>()
      override suspend fun snapshot(): Restorable {
        val before = store.load()
        return Restorable { store.put(before) }
      }
      override suspend fun commit() =
        store.replace(CustomVocabularyStore.merge(store.read(), incoming), states.orEmpty(), statesKnown = states != null)
    }
  }

  companion object {
    fun decode(json: JSONObject): List<String> = runCatching {
      val words = json.getJSONArray("words")
      CustomVocabularyStore.merge(emptyList(), (0 until words.length()).map { words.getString(it) })
    }.getOrElse { throw IllegalArgumentException("Vocabulario inválido en el respaldo.") }

    /** Paused and suggested words of a backup that says so; null for an older backup. */
    internal fun states(json: JSONObject): Map<String, CustomVocabularyStore.Term>? {
      if (!json.has("paused") && !json.has("suggested")) return null
      fun set(name: String) = json.optJSONArray(name)?.let { array -> (0 until array.length()).map { array.optString(it) } }.orEmpty()
      val paused = set("paused")
      val suggested = set("suggested")
      return decode(json).associateWith { word ->
        CustomVocabularyStore.Term(word, enabled = paused.none { CustomVocabularyStore.same(it, word) },
          suggested = suggested.any { CustomVocabularyStore.same(it, word) })
      }
    }

    private fun describe(words: List<String>): String? =
      words.size.takeIf { it > 0 }?.let { "$it ${if (it == 1) "palabra" else "palabras"}" }
  }
}
