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
 * Suggestions ([SEEDS]) are optional: they are listed only when the person asks for them («Ver sugerencias») and stay
 * paused, so nothing reaches Groq until the person switches it on. #177 (1.46.x) sent all of them to Groq on its own;
 * that pushed the routines, places, phrases and apps out of the prompt and is undone here without deleting anything.
 *
 * File formats, all read:
 * - 1.44.0: a bare array of the taught words. All of them are the person's and active; no suggestion is added.
 * - #177/#178 (object without `version`): `enabled`, `terms` with `text` and optional `off`. The suggestions were
 *   appended at the end on their own, so the trailing run of terms that are all [SEEDS] cannot be told apart from
 *   words the person taught: they are kept, marked as suggestions and paused, never deleted (see [decode]). A seed
 *   word anywhere else was put there by the person (a word added goes first) and stays as it was.
 * - [VERSION] 2: the same object, with `version` and `suggested` on the suggestions.
 */
class CustomVocabularyStore internal constructor(
  private val file: File,
  /** The suggestions «Ver sugerencias» offers. Empty in tests that do not need them. */
  private val seeds: List<String> = emptyList(),
) {
  /** [suggested]: offered by Insto, not taught by the person; it is sent only while [enabled]. */
  data class Term(val text: String, val enabled: Boolean = true, val suggested: Boolean = false)
  data class Dictionary(val enabled: Boolean = true, val terms: List<Term> = emptyList()) {
    /**
     * What goes into the prompt, in order: nothing while the dictionary is off, and never more than [MAX_PROMPT_WORDS]
     * terms, the bound of 1.46.0, so a bigger dictionary does not push more of the other vocabulary out than before.
     */
    val promptTerms: List<String>
      get() = if (enabled) terms.filter { it.enabled }.map { it.text }.take(MAX_PROMPT_WORDS) else emptyList()
    /** Suggestions that #177 had sent and this version paused: shown with a notice so the person can check them. */
    val pausedSuggestions: Int get() = terms.count { it.suggested && !it.enabled }
  }

  fun load(): Dictionary = DurableFiles.readSetting(file, Dictionary()) { decode(it, seeds) }

  /** Every term, active or paused, suggested or not, in order. */
  fun read(): List<String> = load().terms.map { it.text }

  /**
   * Adds [word] (cleaned up) at the front, as the person's own and active; returns false when it was empty, the list is
   * full, or it was already there as an active word of the person. Teaching a paused or suggested word makes it the
   * person's and switches it on, in place.
   */
  fun add(word: String): Boolean = update { current ->
    val clean = clean(word) ?: return@update null
    val existing = current.terms.firstOrNull { same(it.text, clean) }
    when {
      existing == null -> if (current.terms.size >= MAX_WORDS) null else current.copy(terms = listOf(Term(clean)) + current.terms)
      existing.enabled && !existing.suggested -> null
      else -> current.copy(terms = current.terms.map { if (it === existing) it.copy(enabled = true, suggested = false) else it })
    }
  }

  fun remove(word: String) { update { it.copy(terms = it.terms.filterNot { term -> same(term.text, word) }) } }

  /**
   * Replaces [old] by [new] in place, keeping whether it is paused; false when [new] is empty or another entry says it.
   * An edited suggestion becomes the person's word.
   */
  fun rename(old: String, new: String): Boolean = update { current ->
    val clean = clean(new) ?: return@update null
    if (current.terms.any { same(it.text, clean) && !same(it.text, old) }) null
    else current.copy(terms = current.terms.map {
      if (same(it.text, old)) it.copy(text = clean, suggested = it.suggested && clean == it.text) else it
    })
  }

  /** Pauses or resumes one term: it stays in the list but leaves the prompt. A suggestion switched on is the person's choice. */
  fun setTermEnabled(word: String, enabled: Boolean) {
    update { it.copy(terms = it.terms.map { term -> if (same(term.text, word)) term.copy(enabled = enabled) else term }) }
  }

  /** Switches the whole dictionary on or off, terms untouched. */
  fun setEnabled(enabled: Boolean) { update { it.copy(enabled = enabled) } }

  /** «Ver sugerencias»: the suggestions not in the list yet are added at the end, paused. Nothing else changes. */
  fun addSuggestions(): Boolean = update { current ->
    val missing = seeds.mapNotNull(::clean).filter { seed -> current.terms.none { same(it.text, seed) } }
      .map { Term(it, enabled = false, suggested = true) }
    if (missing.isEmpty()) null else current.copy(terms = (current.terms + missing).take(MAX_WORDS))
  }

  /**
   * «Restaurar valores de transcripción»: the dictionary on, every suggestion paused (the default: suggestions are
   * not sent). The person's own words stay as they were, active or paused: restoring never deletes.
   */
  fun restoreDefaults() {
    update { current -> Dictionary(true, current.terms.map { if (it.suggested) it.copy(enabled = false) else it }) }
  }

  /**
   * Every term of [words] (a restore from a backup): terms already here keep their state; new ones come with the
   * state [states] gives them, else as the person's active words, except words of [SEEDS] from a backup that does
   * not say (made by #177/#178, which exported its automatic suggestions as plain words): those come paused, as
   * suggestions, like the file of that version.
   */
  fun replace(words: List<String>, states: Map<String, Term> = emptyMap(), statesKnown: Boolean = false) {
    update { current ->
      current.copy(terms = merge(emptyList(), words).map { word ->
        current.terms.firstOrNull { same(it.text, word) }?.copy(text = word)
          ?: states.entries.firstOrNull { same(it.key, word) }?.value?.copy(text = word)
          ?: if (!statesKnown && seeds.any { same(it, word) }) Term(word, enabled = false, suggested = true) else Term(word)
      })
    }
  }

  /** Puts back a whole [dictionary] exactly as it was (undoing a restore). */
  fun put(dictionary: Dictionary) { update { dictionary } }

  /** Applies [change] under the file's lock; null means «nothing to do» and returns false. */
  private inline fun update(change: (Dictionary) -> Dictionary?): Boolean = synchronized(DurableFiles.lockFor(file)) {
    val next = change(load()) ?: return false
    DurableFiles.writeSetting(file, encode(next))
    changes.value = next
    true
  }

  companion object {
    const val FILE = "custom-vocabulary.json"
    const val VERSION = 2
    /** The longest entry kept: a word or a short name, not a sentence. */
    const val MAX_WORD = 40
    const val MAX_WORDS = 100
    /** The most terms of the dictionary sent to Groq: the store's own bound up to 1.46.0. */
    const val MAX_PROMPT_WORDS = 60
    private val unsafe = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+")

    /**
     * Suggestions, offered only on request and paused: names Whisper tends to misspell, then the voseo imperatives
     * of short orders. Words only, never orders. They are the list #177 sent on its own; [decode] needs it as it was.
     */
    val SEEDS = listOf(
      "Insto", "Instinct", "Omniremote", "Groq", "Gemini", "Shizuku", "Niagara Launcher", "Fidelo", "Expanish",
      "DiarioELE", "Nodo ELE", "Flowbox", "Bravia", "Cosme", "Tita",
      "poné", "sacá", "prendé", "apagá", "subí", "bajá", "abrí", "cerrá", "mandame", "recordame", "avisame",
    )

    /** The last dictionary written in this process: any change (a word, a pause, the switch) emits. */
    internal val changes = MutableStateFlow<Dictionary?>(null)
    val updates: StateFlow<Dictionary?> get() = changes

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
      .put("version", VERSION)
      .put("enabled", dictionary.enabled)
      .put("terms", JSONArray(dictionary.terms.map { term ->
        JSONObject().put("text", term.text)
          .apply { if (!term.enabled) put("off", true) }
          .apply { if (term.suggested) put("suggested", true) }
      })).toString()

    fun decode(text: String, seeds: List<String> = emptyList()): Dictionary {
      val trimmed = text.trim()
      if (trimmed.startsWith("[")) {
        // 1.44.0: a bare array of the taught words, all active. No suggestion is added (as up to 1.46.0).
        val array = JSONArray(trimmed)
        return Dictionary(true, merge(emptyList(), (0 until array.length()).map { array.getString(it) }).map(::Term))
      }
      val json = JSONObject(trimmed)
      val array = json.getJSONArray("terms")
      val terms = mutableListOf<Term>()
      for (index in 0 until array.length()) {
        val item = array.getJSONObject(index)
        val word = clean(item.getString("text")) ?: continue
        if (terms.none { same(it.text, word) }) {
          terms += Term(word, !item.optBoolean("off", false), item.optBoolean("suggested", false))
        }
      }
      val versioned = json.optInt("version", 1) >= VERSION
      return Dictionary(json.optBoolean("enabled", true),
        (if (versioned) terms else recoverSuggestions(terms, seeds)).take(MAX_WORDS))
    }

    /**
     * A #177/#178 file: the trailing run of terms that are all [seeds] is what that version appended on its own (new
     * dictionaries started with them, old files got them after their words, «Restaurar» added them at the end, and
     * every word the person adds goes first). They become paused suggestions: kept and visible, not sent. The rest,
     * seed words included, stays as it was.
     */
    internal fun recoverSuggestions(terms: List<Term>, seeds: List<String>): List<Term> {
      var start = terms.size
      while (start > 0 && seeds.any { same(it, terms[start - 1].text) }) start--
      return terms.mapIndexed { index, term -> if (index >= start) term.copy(enabled = false, suggested = true) else term }
    }
  }
}
