package com.example.speech

import android.content.Context
import com.example.phone.DurableFiles
import com.example.phone.PhoneCommandParser
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * The personal transcription dictionary: words and names the recognizer should spell right. «Recordar cómo se escribe»
 * (1.44.0) adds to it by touching a word in the phrase heard; Ajustes adds, edits, deletes and pauses terms, or the whole
 * dictionary. One small file written atomically; its active terms go first into [VocabularyHints]. Never sent anywhere
 * else: not to Instinct, the log nor the mailbox. Nothing is added on its own (no contacts, messages or history).
 *
 * The file is a JSON object (`enabled`, `terms` with `text` and optional `off`). The 1.44.0 file, a bare array of
 * words, is read as an active dictionary with those words first and the [seeds] after them.
 */
class CustomVocabularyStore internal constructor(
  private val file: File,
  /** What a new dictionary starts with, and what «Restaurar» brings back. Empty in tests that do not need them. */
  private val seeds: List<String> = emptyList(),
) {
  data class Term(val text: String, val enabled: Boolean = true)
  data class Dictionary(val enabled: Boolean = true, val terms: List<Term> = emptyList()) {
    /** What goes into the prompt, in order: nothing while the dictionary is off. */
    val promptTerms: List<String> get() = if (enabled) terms.filter { it.enabled }.map { it.text } else emptyList()
  }

  fun load(): Dictionary = DurableFiles.readSetting(file, Dictionary(true, seeds.mapNotNull(::clean).map(::Term))) {
    decode(it, seeds)
  }

  /** Every term, active or paused, in order. */
  fun read(): List<String> = load().terms.map { it.text }

  /** Adds [word] (cleaned up) at the front; returns false when it was empty or already there. */
  fun add(word: String): Boolean = update { current ->
    val clean = clean(word) ?: return@update null
    if (current.terms.any { same(it.text, clean) } || current.terms.size >= MAX_WORDS) null
    else current.copy(terms = listOf(Term(clean)) + current.terms)
  }

  fun remove(word: String) { update { it.copy(terms = it.terms.filterNot { term -> same(term.text, word) }) } }

  /** Replaces [old] by [new] in place, keeping whether it is paused; false when [new] is empty or another entry says it. */
  fun rename(old: String, new: String): Boolean = update { current ->
    val clean = clean(new) ?: return@update null
    if (current.terms.any { same(it.text, clean) && !same(it.text, old) }) null
    else current.copy(terms = current.terms.map { if (same(it.text, old)) it.copy(text = clean) else it })
  }

  /** Pauses or resumes one term: it stays in the list but leaves the prompt. */
  fun setTermEnabled(word: String, enabled: Boolean) {
    update { it.copy(terms = it.terms.map { term -> if (same(term.text, word)) term.copy(enabled = enabled) else term }) }
  }

  /** Switches the whole dictionary on or off, terms untouched. */
  fun setEnabled(enabled: Boolean) { update { it.copy(enabled = enabled) } }

  /**
   * The dictionary back to its default: on, every suggested term present and active. The person's own terms stay,
   * active or paused as they were: restoring never deletes.
   */
  fun restoreDefaults() {
    update { current ->
      val seedTerms = seeds.mapNotNull(::clean)
      val kept = current.terms.map { term -> if (seedTerms.any { same(it, term.text) }) term.copy(enabled = true) else term }
      val missing = seedTerms.filter { seed -> kept.none { same(it.text, seed) } }.map(::Term)
      Dictionary(true, (kept + missing).take(MAX_WORDS))
    }
  }

  /** Every term of [words] (a restore, or the backup): paused terms that stay keep being paused. */
  fun replace(words: List<String>) {
    update { current ->
      current.copy(terms = merge(emptyList(), words).map { word ->
        current.terms.firstOrNull { same(it.text, word) }?.copy(text = word) ?: Term(word)
      })
    }
  }

  /** Applies [change] under the file's lock; null means «nothing to do» and returns false. */
  private inline fun update(change: (Dictionary) -> Dictionary?): Boolean = synchronized(DurableFiles.lockFor(file)) {
    val next = change(load()) ?: return false
    // Always written, even empty: a missing file means «never touched» and would bring the seeds back.
    DurableFiles.writeSetting(file, encode(next))
    changes.value = next.terms.map { it.text }
    true
  }

  companion object {
    const val FILE = "custom-vocabulary.json"
    /** The longest entry kept: a word or a short name, not a sentence. */
    const val MAX_WORD = 40
    const val MAX_WORDS = 100
    private val unsafe = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+")

    /**
     * The suggested start: names Whisper tends to misspell, then the voseo imperatives of short orders, which a
     * Spanish model without context sometimes writes as «pone», «saca» or «prende». Words only, never orders.
     */
    val SEEDS = listOf(
      "Insto", "Instinct", "Omniremote", "Groq", "Gemini", "Shizuku", "Niagara Launcher", "Fidelo", "Expanish",
      "DiarioELE", "Nodo ELE", "Flowbox", "Bravia", "Cosme", "Tita",
      "poné", "sacá", "prendé", "apagá", "subí", "bajá", "abrí", "cerrá", "mandame", "recordame", "avisame",
    )

    internal val changes = MutableStateFlow<List<String>?>(null)
    val updates: StateFlow<List<String>?> get() = changes

    fun of(context: Context) = CustomVocabularyStore(File(context.applicationContext.noBackupFilesDir, FILE), SEEDS)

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

    fun encode(dictionary: Dictionary): String = JSONObject()
      .put("enabled", dictionary.enabled)
      .put("terms", JSONArray(dictionary.terms.map { term ->
        JSONObject().put("text", term.text).apply { if (!term.enabled) put("off", true) }
      })).toString()

    fun decode(text: String, seeds: List<String> = emptyList()): Dictionary {
      val trimmed = text.trim()
      if (trimmed.startsWith("[")) {
        // 1.44.0: a bare array of the taught words. They keep their place; the suggested terms come after them.
        val array = JSONArray(trimmed)
        return Dictionary(true, merge(merge(emptyList(), (0 until array.length()).map { array.getString(it) }), seeds).map(::Term))
      }
      val json = JSONObject(trimmed)
      val array = json.getJSONArray("terms")
      val terms = mutableListOf<Term>()
      for (index in 0 until array.length()) {
        val item = array.getJSONObject(index)
        val word = clean(item.getString("text")) ?: continue
        if (terms.none { same(it.text, word) }) terms += Term(word, !item.optBoolean("off", false))
      }
      return Dictionary(json.optBoolean("enabled", true), terms.take(MAX_WORDS))
    }
  }
}
