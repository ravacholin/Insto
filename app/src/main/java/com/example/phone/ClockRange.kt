package com.example.phone

/** The two times of an event: «de 15 a 17», «a las 15 hasta las 17», «desde las 9 hasta las 11 de la mañana». Pure. */
internal object ClockRange {
  const val PROMPT = "¿De qué hora a qué hora? Por ejemplo, de 15 a 17."
  const val BACKWARDS_PROMPT = "El final tiene que ser después del comienzo. ¿De qué hora a qué hora? Por ejemplo, de 15 a 17."
  val MIDNIGHT = ClockTime.Exact(0, 0)

  /** The half that was not said is empty. */
  data class Said(val begin: String, val end: String, val range: IntRange)

  private const val CLOCK = "(${ClockTime.EMBEDDED})"
  private const val START = "(?<![a-z0-9])"
  private val complete = listOf(
    Regex("$START(?:de|desde) $CLOCK (?:a|hasta) $CLOCK"),
    Regex("$START(?:de|desde|a|entre) las? $CLOCK,? (?:a|hasta|y) (?:las? |el (?=mediodia))$CLOCK"),
    Regex("$START(?:de|desde|a) las? $CLOCK,? hasta $CLOCK"),
    Regex("$START(?:del|desde el|al) (?=mediodia)$CLOCK,? (?:a|hasta) las? $CLOCK"),
  )
  /** «Reunión de 5 a las 15»: that «de 5» may be part of the title, so nothing is taken for granted. */
  private val mixed = Regex("$START(?:de|desde) $CLOCK (?:a|hasta) las? $CLOCK")
  private val beginOnly = Regex("$START(?:a las?|desde(?: las?)?|de(?: las?)?) $CLOCK,? (?:hasta|a)(?: las?)?$|${START}desde las? $CLOCK")
  private val endOnly = Regex("${START}hasta (?:las? |el (?=mediodia))$CLOCK")

  fun find(text: String): Said? {
    complete.firstNotNullOfOrNull { it.find(text) }?.let { return Said(it.groupValues[1], it.groupValues[2], it.range) }
    mixed.find(text)?.let { return Said("", "", it.range) }
    beginOnly.find(text)?.let { return Said(it.groupValues[1].ifEmpty { it.groupValues[2] }, "", it.range) }
    return endOnly.find(text)?.let { Said("", it.groupValues[1], it.range) }
  }

  sealed interface Resolved {
    data class Times(val begin: ClockTime.Exact, val end: ClockTime.Exact) : Resolved
    data object Ambiguous : Resolved
    data object Incomplete : Resolved
    data object Backwards : Resolved
  }

  /**
   * Both times, or what has to be asked. The period of the end also says the beginning's («de 3 a 5 de la tarde»); a
   * single time without its period takes the only one that leaves the end after the beginning («de 9 a 17»).
   */
  fun resolve(begin: String, end: String): Resolved {
    val first = ClockTime.parse(begin)
    val last = ClockTime.parse(end)
    if (first == ClockTime.Invalid || last == ClockTime.Invalid) return Resolved.Incomplete
    if (first is ClockTime.Exact && last is ClockTime.Exact)
      return if (minutes(first) < endMinutes(last)) Resolved.Times(first, last) else Resolved.Backwards
    if (first == ClockTime.Ambiguous && last == ClockTime.Ambiguous) return Resolved.Ambiguous
    val period = ClockTime.periodOf(end)
    if (last is ClockTime.Exact && period != null && ClockTime.isPeriod(period)) {
      val shared = ClockTime.parse("$begin $period") as? ClockTime.Exact
      if (shared != null && minutes(shared) < endMinutes(last)) return Resolved.Times(shared, last)
    }
    val pairs = readings(begin, first).flatMap { b -> readings(end, last).map { e -> b to e } }
      .filter { (b, e) -> minutes(b) < endMinutes(e) }
      // «De 20 a 12» can only end at midnight; «de 8 de la mañana a 12» ends at noon.
      .let { all -> if (last == ClockTime.Ambiguous && all.size > 1) all.filterNot { it.second == MIDNIGHT } else all }
    return when (pairs.size) {
      0 -> Resolved.Backwards
      1 -> pairs.single().let { (b, e) -> Resolved.Times(b, e) }
      else -> Resolved.Ambiguous
    }
  }

  /** [begin] and [end] with the period of a reply. It is the beginning's; the end's too when it still comes after. */
  fun withPeriod(begin: String, end: String, period: String): Pair<String, String> {
    val first = if (ClockTime.parse(begin) == ClockTime.Ambiguous) "$begin $period" else begin
    val last = "$end $period"
    val shared = ClockTime.parse(end) == ClockTime.Ambiguous && ClockTime.parse(last) != MIDNIGHT &&
      resolve(first, last) is Resolved.Times
    return first to if (shared) last else end
  }

  private fun readings(text: String, clock: ClockTime): List<ClockTime.Exact> = if (clock is ClockTime.Exact) listOf(clock)
    else listOf("am", "pm").mapNotNull { ClockTime.parse("$text $it") as? ClockTime.Exact }

  private fun minutes(time: ClockTime.Exact) = time.hour * 60 + time.minute
  private fun endMinutes(time: ClockTime.Exact) = if (time == MIDNIGHT) 24 * 60 else minutes(time)
}
