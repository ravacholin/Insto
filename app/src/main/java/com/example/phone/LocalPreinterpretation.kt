package com.example.phone

/**
 * Speculative pre-interpretation of Gemini Live's text (1.72.0, docs/TRANSCRIPCION-GEMINI-LIVE.md): while the person
 * is still in the trailing silence, the local parser reads the final text Live already gave, so the order can end the
 * recording sooner ([com.example.audio.TextEndpointHint.recognized]) and the routing does not parse the same text
 * again.
 *
 * Local only: [parse] is the panel's own parser (no network, no model, no extra request). Never an execution: a
 * prepared route is only handed back by [take], for the exact final text, under the same [validity] (shortcuts,
 * routines and the minute the parser reads), to the routing, which applies every safety rule and confirmation as
 * with any other text. Provisional text is never prepared; any change of text discards what was prepared.
 */
class LocalPreinterpretation(
  private val parse: (String) -> PhoneRoute,
  private val validity: () -> Any,
  private val count: (LocalCounters.Key) -> Unit = { LocalCounters.add(it) },
) {
  private data class Prepared(val text: String, val validity: Any, val route: PhoneRoute)
  private val lock = Any()
  private var prepared: Prepared? = null

  /**
   * Live's final [text], with nothing provisional pending: reads it now and keeps the route for [take]. Returns the
   * route; the same text under the same validity is not read twice.
   */
  fun prepare(text: String): PhoneRoute {
    val key = validity()
    synchronized(lock) { prepared?.takeIf { it.text == text && it.validity == key }?.let { return it.route } }
    val route = parse(text)
    synchronized(lock) {
      prepared?.takeIf { it.text != text }?.let { count(LocalCounters.Key.LIVE_PREINTERPRETATION_DISCARDED) }
      prepared = Prepared(text, key, route)
    }
    return route
  }

  /** The text changed (provisional text again, a new utterance, a cancellation): what was prepared no longer holds. */
  fun invalidate() {
    synchronized(lock) {
      if (prepared != null) count(LocalCounters.Key.LIVE_PREINTERPRETATION_DISCARDED)
      prepared = null
    }
  }

  /**
   * The route prepared for exactly [text] under the current validity, once; null otherwise (the caller parses as
   * usual). Whatever was prepared is gone after this call.
   */
  fun take(text: String): PhoneRoute? {
    val key = validity()
    val hit = synchronized(lock) {
      val current = prepared
      prepared = null
      when {
        current == null -> null
        current.text == text && current.validity == key -> current.route
        else -> { count(LocalCounters.Key.LIVE_PREINTERPRETATION_DISCARDED); null }
      }
    }
    if (hit != null) count(LocalCounters.Key.LIVE_PREINTERPRETATION_USED)
    return hit
  }
}
