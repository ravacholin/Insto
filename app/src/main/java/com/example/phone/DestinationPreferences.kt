package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * Destination preferences the person authorized (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): «revisá Insto» → the Dot.
 * Separate from learned phrases ([com.example.data.LearnedPhraseStore]): a phrase teaches an executable phone command;
 * this only remembers where a request that is not a phone action goes. Local, editable, revocable and in the
 * assistant's routing preferences (Android backup). It never overrides a safety refusal, a phone action, a pending
 * confirmation or an explicit address: the coordinator consults it after all of those.
 *
 * Learning is never silent: corrections are counted ([noteCorrection]) and, after [OFFER_AFTER] of the same request to
 * the same destination, the panel offers to remember it; only the person's «Recordar» saves it ([remember]).
 */
class DestinationPreferences(private val storage: Storage) {
  interface Storage {
    fun read(): String?
    fun write(value: String)
  }

  data class Entry(val phrase: String, val destination: Destination, val savedAt: Long)

  @Synchronized fun entries(): List<Entry> = load().entries

  @Synchronized fun lookup(text: String): Destination? {
    val key = key(text) ?: return null
    return load().entries.firstOrNull { it.phrase == key }?.destination
  }

  /**
   * The destination to offer as «Siempre a …» for [text]: one the person chose by hand [OFFER_AFTER] times, not yet
   * remembered. Null otherwise.
   */
  @Synchronized fun offer(text: String): Destination? {
    val key = key(text) ?: return null
    val state = load()
    val (destination, count) = state.corrections[key] ?: return null
    return destination.takeIf { count >= OFFER_AFTER && state.entries.none { it.phrase == key && it.destination == destination } }
  }

  @Synchronized fun remember(text: String, destination: Destination, now: Long): Boolean {
    val key = key(text) ?: return false
    val state = load()
    val entries = state.entries.filterNot { it.phrase == key } + Entry(key, destination, now)
    save(State(entries.takeLast(MAX_ENTRIES), state.corrections - key))
    return true
  }

  @Synchronized fun forget(phrase: String) {
    val state = load()
    save(State(state.entries.filterNot { it.phrase == phrase }, state.corrections - phrase))
  }

  @Synchronized fun clear() = save(State(emptyList(), emptyMap()))

  /**
   * The person moved [text] from the suggested destination to [chosen]. Returns true when the same correction has
   * happened [OFFER_AFTER] times and nothing is remembered yet: the panel then offers to remember it.
   */
  @Synchronized fun noteCorrection(text: String, chosen: Destination): Boolean {
    val key = key(text) ?: return false
    val state = load()
    if (state.entries.any { it.phrase == key && it.destination == chosen }) return false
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
        runCatching { Entry(o.getString("phrase"), Destination.valueOf(o.getString("destination")), o.optLong("savedAt")) }.getOrNull()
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

    /** The request's folded wording: the same key typed or spoken. Null for too short or too long requests. */
    fun key(text: String): String? = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text))
      .takeIf { it.length in 3..200 && it.split(' ').size >= 2 }
  }
}
