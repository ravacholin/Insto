package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * Destination preferences the person authorized (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): «revisá Insto» → the Dot.
 * Separate from learned phrases ([com.example.data.LearnedPhraseStore]): a phrase teaches an executable phone command;
 * this only remembers where a request that is not a phone action goes. Local, editable, revocable and in the
 * assistant's routing preferences (in Insto's copy since 1.95.0). It never overrides a safety refusal, a phone action, a pending
 * confirmation or an explicit address: the coordinator consults it after all of those.
 *
 * Learning is never silent: corrections are counted ([noteCorrection]) and, after [OFFER_AFTER] of the same request to
 * the same destination, the panel offers to remember it; only the person's «Recordar» saves it ([remember]).
 *
 * Patterns (docs/ENRUTAMIENTO-SEMANTICO.md, «Patrones»): «Siempre mandá este tipo de pedidos al Dot» saves the request's
 * frame, not its words: «revisá los PR de Insto» → «revisa los pr de …». Only a frame the person authorized, never a
 * fuzzy match: a request matches when it starts with the whole frame and 1 to [MAX_SLOT_WORDS] words follow. The
 * words in the slot are never stored. An exact phrase wins over a pattern.
 */
class DestinationPreferences(private val storage: Storage) {
  interface Storage {
    fun read(): String?
    fun write(value: String)
  }

  /**
   * [pattern]: [phrase] is a frame followed by a slot («revisa los pr de …»), not the whole request.
   * [correction] (1.85.0, docs/APRENDIZAJE.md): an exact phrase the person corrected on purpose (the learning editor or
   * «la próxima vez mandalo a…»). It is consulted before the phone's own reading of the request ([correction]); the
   * rest keep the precedence after phone actions. A pattern is never a correction.
   */
  data class Entry(val phrase: String, val destination: Destination, val savedAt: Long, val pattern: Boolean = false,
    val correction: Boolean = false) {
    /** What Ajustes shows. */
    val label: String get() = if (pattern) "$phrase …" else phrase
  }

  @Synchronized fun entries(): List<Entry> = load().entries

  @Synchronized fun lookup(text: String): Destination? {
    val key = key(text) ?: return null
    val entries = load().entries
    entries.firstOrNull { !it.pattern && it.phrase == key }?.let { return it.destination }
    // The longest frame wins: «revisa los pr de …» over «revisa los …».
    return entries.filter { it.pattern && matchesFrame(key, it.phrase) }.maxByOrNull { it.phrase.length }?.destination
  }

  /**
   * The destination of an exact correction for [text] ([Entry.correction]), or null. Exact key only: never a pattern,
   * never a similar wording.
   */
  @Synchronized fun correction(text: String): Destination? {
    val key = exactKey(text) ?: return null
    return load().entries.firstOrNull { it.correction && !it.pattern && it.phrase == key }?.destination
  }

  /** The exact entry saved for [text], or null. */
  @Synchronized fun exact(text: String): Entry? {
    val key = exactKey(text) ?: return null
    return load().entries.firstOrNull { !it.pattern && it.phrase == key }
  }

  /** The pattern entries whose frame [text] fits, longest first. */
  @Synchronized fun patternsFor(text: String): List<Entry> {
    val key = key(text) ?: return emptyList()
    return load().entries.filter { it.pattern && matchesFrame(key, it.phrase) }.sortedByDescending { it.phrase.length }
  }

  /** The stored value as it is, to put it back when a learning change across stores fails halfway. */
  @Synchronized internal fun snapshot(): String? = storage.read()

  @Synchronized internal fun restore(value: String?) = storage.write(value ?: JSONObject().put("entries", JSONArray())
    .put("corrections", JSONObject()).toString())

  /** Saves the frame of [text] for [destination]. False when [text] has no frame to keep ([template]). */
  @Synchronized fun rememberPattern(text: String, destination: Destination, now: Long): Boolean {
    val frame = template(text) ?: return false
    val state = load()
    val entries = state.entries.filterNot { it.pattern && it.phrase == frame } + Entry(frame, destination, now, pattern = true)
    save(State(entries.takeLast(MAX_ENTRIES), state.corrections))
    return true
  }

  /**
   * The destination to offer as «Siempre a …» for [text]: one the person chose by hand [OFFER_AFTER] times, not yet
   * remembered. Null otherwise.
   */
  @Synchronized fun offer(text: String): Destination? {
    val key = key(text) ?: return null
    val state = load()
    val (destination, count) = state.corrections[key] ?: return null
    return destination.takeIf { count >= OFFER_AFTER && state.entries.none { !it.pattern && it.phrase == key && it.destination == destination } }
  }

  @Synchronized fun remember(text: String, destination: Destination, now: Long, correction: Boolean = false): Boolean {
    // A correction is set on purpose: any form of words ([exactKey]). What the card offers keeps [key]'s minimum.
    val key = (if (correction) exactKey(text) else key(text)) ?: return false
    val state = load()
    // A correction stays a correction when the same destination is remembered again from the card.
    val wasCorrection = state.entries.any { !it.pattern && it.phrase == key && it.destination == destination && it.correction }
    val entries = state.entries.filterNot { !it.pattern && it.phrase == key } +
      Entry(key, destination, now, correction = correction || wasCorrection)
    save(State(entries.takeLast(MAX_ENTRIES), state.corrections - key))
    return true
  }

  @Synchronized fun forget(phrase: String, pattern: Boolean = false) {
    val state = load()
    save(State(state.entries.filterNot { it.phrase == phrase && it.pattern == pattern }, state.corrections - phrase))
  }

  /** Every entry at once, already checked: a restored copy (1.95.0). What was counted here stays. */
  @Synchronized internal fun replaceEntries(entries: List<Entry>) = save(State(entries.takeLast(MAX_ENTRIES), load().corrections))

  @Synchronized fun clear() = save(State(emptyList(), emptyMap()))

  /**
   * The person moved [text] from the suggested destination to [chosen]. Returns true when the same correction has
   * happened [OFFER_AFTER] times and nothing is remembered yet: the panel then offers to remember it.
   */
  @Synchronized fun noteCorrection(text: String, chosen: Destination): Boolean {
    val key = key(text) ?: return false
    val state = load()
    if (state.entries.any { !it.pattern && it.phrase == key && it.destination == chosen }) return false
    val previous = state.corrections[key]
    val count = if (previous?.first == chosen) previous.second + 1 else 1
    val corrections = (state.corrections + (key to (chosen to count))).entries.toList().takeLast(MAX_CORRECTIONS)
      .associate { it.key to it.value }
    save(State(state.entries, corrections))
    return count >= OFFER_AFTER
  }

  private data class State(val entries: List<Entry>, val corrections: Map<String, Pair<Destination, Int>>)

  private fun load(): State = runCatching {
    val json = JSONObject(storage.read() ?: return State(emptyList(), emptyMap()))
    val entries = json.optJSONArray("entries") ?: JSONArray()
    val corrections = json.optJSONObject("corrections") ?: JSONObject()
    State(
      (0 until entries.length()).mapNotNull { index ->
        val o = entries.getJSONObject(index)
        runCatching { Entry(o.getString("phrase"), Destination.valueOf(o.getString("destination")), o.optLong("savedAt"),
          o.optBoolean("pattern"), o.optBoolean("correction") && !o.optBoolean("pattern")) }.getOrNull()
      },
      corrections.keys().asSequence().mapNotNull { key ->
        val o = corrections.getJSONObject(key)
        runCatching { key to (Destination.valueOf(o.getString("destination")) to o.getInt("count")) }.getOrNull()
      }.toMap(),
    )
  }.getOrDefault(State(emptyList(), emptyMap()))

  private fun save(state: State) {
    storage.write(JSONObject()
      .put("entries", JSONArray(state.entries.map {
        JSONObject().put("phrase", it.phrase).put("destination", it.destination.name).put("savedAt", it.savedAt)
          .apply { if (it.pattern) put("pattern", true); if (it.correction) put("correction", true) }
      }))
      .put("corrections", JSONObject().apply {
        state.corrections.forEach { (key, value) ->
          put(key, JSONObject().put("destination", value.first.name).put("count", value.second))
        }
      }).toString())
  }

  companion object {
    const val OFFER_AFTER = 2
    const val MAX_ENTRIES = 100
    const val MAX_CORRECTIONS = 50
    const val MAX_SLOT_WORDS = 6

    /**
     * Words that close a request's frame: what follows is its variable part («de» Insto, «funciona» Kotlin, «es» RAG,
     * «sobre» el voseo). The frame ends at the first one after the opening word.
     */
    private val frameEnds = setOf("de", "del", "sobre", "acerca", "funciona", "funcionan", "es", "son", "significa",
      "para", "con", "en")

    /**
     * The frame of [text] («revisa los pr de» for «Revisá los PR de Insto»), or null: no closing word in its first six
     * words, a frame of one word, or a slot of none or more than [MAX_SLOT_WORDS] words.
     */
    fun template(text: String): String? {
      val words = key(text)?.split(' ') ?: return null
      val end = (1 until minOf(words.size - 1, 6)).firstOrNull { words[it] in frameEnds } ?: return null
      if (words.size - end - 1 !in 1..MAX_SLOT_WORDS) return null
      return words.subList(0, end + 1).joinToString(" ")
    }

    internal fun matchesFrame(key: String, frame: String): Boolean {
      if (!key.startsWith("$frame ")) return false
      return key.removePrefix("$frame ").split(' ').count { it.isNotBlank() } in 1..MAX_SLOT_WORDS
    }

    /** Longest exact correction kept, in folded characters ([exactKey]). */
    const val EXACT_LIMIT = 300

    /**
     * The folded wording of an exact correction the person saved on purpose (docs/APRENDIZAJE.md, «Asociaciones
     * exactas»): one word, an acronym or a question are valid. Null only when nothing is left or it is too long.
     */
    fun exactKey(text: String): String? = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text))
      .takeIf { it.isNotBlank() && it.length <= EXACT_LIMIT }

    /**
     * The request's folded wording: the same key typed or spoken, for what is offered and remembered from the card and
     * for patterns. Null for too short or too long requests.
     */
    fun key(text: String): String? = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text))
      .takeIf { it.length in 3..200 && it.split(' ').size >= 2 }
  }
}
