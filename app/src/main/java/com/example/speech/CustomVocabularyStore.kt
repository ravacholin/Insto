package com.example.speech

import android.content.Context
import com.example.phone.DurableFiles
import com.example.phone.PhoneCommandParser
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray

/**
 * «Recordar cómo se escribe» (1.44.0): words the person taught the recognizer by touching them in the phrase heard.
 * One small file written atomically; they go into [VocabularyHints] before the apps. Never sent anywhere else: not to
 * Instinct, the log nor the mailbox (only as part of the recognizer's prompt, like the places and the routines).
 */
class CustomVocabularyStore internal constructor(private val file: File) {
  fun read(): List<String> = DurableFiles.readSetting(file, emptyList()) { decode(it) }

  /** Adds [word] (cleaned up) at the front; returns false when it was empty or already there. */
  fun add(word: String): Boolean = synchronized(DurableFiles.lockFor(file)) {
    val clean = clean(word) ?: return false
    val current = read()
    if (current.any { same(it, clean) }) return false
    save(listOf(clean) + current)
    true
  }

  fun remove(word: String) = synchronized(DurableFiles.lockFor(file)) { save(read().filterNot { same(it, word) }) }

  /** Replaces [old] by [new] in place; false when [new] is empty or another entry already says it. */
  fun rename(old: String, new: String): Boolean = synchronized(DurableFiles.lockFor(file)) {
    val clean = clean(new) ?: return false
    val current = read()
    if (current.any { same(it, clean) && !same(it, old) }) return false
    save(current.map { if (same(it, old)) clean else it })
    true
  }

  fun replace(words: List<String>) = synchronized(DurableFiles.lockFor(file)) { save(merge(emptyList(), words)) }

  private fun save(words: List<String>) {
    DurableFiles.writeSetting(file, if (words.isEmpty()) null else encode(words))
    changes.value = words
  }

  companion object {
    const val FILE = "custom-vocabulary.json"
    /** The longest entry kept: a word or a short name, not a sentence. */
    const val MAX_WORD = 40
    const val MAX_WORDS = 60
    private val unsafe = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+")

    internal val changes = MutableStateFlow<List<String>?>(null)
    val updates: StateFlow<List<String>?> get() = changes

    fun of(context: Context) = CustomVocabularyStore(File(context.applicationContext.noBackupFilesDir, FILE))

    /** One clean entry, or null: spaces collapsed, quotes and stray punctuation at the edges dropped. */
    fun clean(raw: String): String? = unsafe.replace(raw, " ").trim().trim('«', '»', '"', '\'', ',', '.', ';', ':', '¿', '?', '¡', '!')
      .trim().takeIf { it.isNotEmpty() && it.length <= MAX_WORD && PhoneCommandParser.normalize(it).isNotBlank() }

    fun same(a: String, b: String) = PhoneCommandParser.normalize(a) == PhoneCommandParser.normalize(b)

    /** [current] plus whatever in [incoming] is new, never more than [MAX_WORDS]: restoring only adds. */
    fun merge(current: List<String>, incoming: List<String>): List<String> {
      val out = current.toMutableList()
      for (raw in incoming) {
        val word = clean(raw) ?: continue
        if (out.none { same(it, word) }) out += word
      }
      return out.take(MAX_WORDS)
    }

    fun encode(words: List<String>): String = JSONArray(words).toString()

    fun decode(text: String): List<String> {
      val array = JSONArray(text)
      return merge(emptyList(), (0 until array.length()).map { array.getString(it) })
    }
  }
}
