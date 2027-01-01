package com.example.phone.nowcast

/**
 * The thresholds of [NowcastRules.decide] (1.118.0). By default, the constants the notices are decided with; another set
 * only serves to replay what was recorded and to run a rule in the shadow.
 */
data class RuleSet(
  val leadMin: Long = NowcastRules.LEAD_MIN,
  val leadMax: Long = NowcastRules.LEAD_MAX,
  val strong: Double = NowcastRules.STRONG_MM_H,
  val middle: Double = NowcastRules.MIDDLE_MM_H,
  val confirmAge: Long = NowcastRules.CONFIRM_AGE,
  val confirmDrift: Long = NowcastRules.CONFIRM_DRIFT,
  val longSpanWet: Int = NowcastRules.LONG_SPAN_WET,
  val aroundAgree: Int = NowcastRules.AROUND_AGREE,
  val radarDrift: Long = NowcastRules.RADAR_DRIFT,
  val sameRain: Long = NowcastRules.SAME_RAIN,
  val moved: Long = NowcastRules.MOVED,
  val doubtAge: Long = NowcastRules.DOUBT_AGE,
  val retractedQuiet: Long = NowcastRules.RETRACTED_QUIET,
  /** «Avisar también solo con el radar (experimental)», off by default. */
  val radarAlerts: Boolean = false,
)

/**
 * What the sources said in one check. [reading]: null when Rainbow gave no answer to use, and then [failure] says why.
 * [radar], [percent] and [warning] are null for what was not waited for or failed.
 */
data class NowcastInput(
  val at: Long,
  val place: NowcastPlace?,
  val reading: NowcastRules.Reading?,
  val failure: NowcastReply.Failed? = null,
  val snapshot: Long? = null,
  val around: NowcastRules.Around? = null,
  val radar: RadarNote? = null,
  val percent: Int? = null,
  val warning: Boolean? = null,
  /** Open-Meteo's probability of rain of each hour, by its beginning. */
  val hourly: Map<Long, Int> = emptyMap(),
  /** False when Rainbow was not asked because it is blocked (1.119.0): then [failure] says by what, and it is no failure of this check. */
  val asked: Boolean = true,
  /** What [reading] was read from, to compare it with the check before ([NowcastData]). */
  val slots: List<NowcastSlot> = emptyList(),
) {
  /**
   * [reading], unless its data is too old (1.123.0): what every rule, the recordings and the measures look at. An expired one
   * is not an observation: of it there is only what the source answered and when.
   */
  val usable: NowcastRules.Reading? get() = reading.takeUnless { NowcastRules.stale(snapshot, at) }
  val expired: Boolean get() = reading != null && usable == null
}

/**
 * One check: what was kept and what the sources said give what is kept and what is decided. Nothing here asks, saves,
 * notifies or looks at the clock, so the real checks, the replay and the shadow are the same code.
 */
object NowcastStep {
  class Result(val state: NowcastState, val decision: NowcastRules.Decision)

  /** [answered]: the records whose outcome is already known. [judge]: see [NowcastRules.decide]. */
  fun decide(before: NowcastState, input: NowcastInput, radarConfirms: Boolean, answered: Set<Long> = emptySet(), rules: RuleSet = RuleSet(),
    judge: ((NowcastRules.Onset) -> Boolean)? = null): NowcastRules.Decision =
    NowcastRules.decide(before, input.reading!!, input.place!!, input.at, input.radar, radarConfirms, input.snapshot, input.around, answered, rules, judge, same(before, input))

  /** Whether it says the same as the check before, made about here; null when it cannot be told. */
  fun same(before: NowcastState, input: NowcastInput): Boolean? = before.print?.takeIf { it.at == before.last?.at && input.place != null &&
    before.last.point.distanceTo(input.place.point) <= NowcastRules.CONFIRM_KM }?.same(input.slots)

  fun attentive(input: NowcastInput, last: NowcastState.Check?): Boolean = input.usable.let { reading -> NowcastRules.attentive(reading, last.takeIf { reading == null },
    input.percent, input.warning, input.at, input.radar, reading != null && NowcastRules.shifted(last, reading.onset, input.place!!, input.at, input.snapshot)) }

  fun run(before: NowcastState, input: NowcastInput, radarConfirms: Boolean, answered: Set<Long> = emptySet(), rules: RuleSet = RuleSet(),
    judge: ((NowcastRules.Onset) -> Boolean)? = null): Result {
    if (input.reading == null || input.place == null) return failed(before, input, rules)
    val decision = decide(before, input, radarConfirms, answered, rules, judge)
    val state = decision.state.answered(input.at).heard(input.radar).dated(input.snapshot, before.latest, input.at)
      .let { if (input.expired) it else it.printed(before, input.slots) }
    return Result(NowcastRules.paced(state, attentive(input, before.last), input.at), decision)
  }

  /** Rainbow did not answer, or was not asked: what the radar predicts is kept all the same. */
  private fun failed(before: NowcastState, input: NowcastInput, rules: RuleSet): Result {
    val failure = input.failure ?: NowcastReply.Failed(NowcastError.MALFORMED)
    val place = input.place
    val decision = if (place == null) NowcastRules.Decision(before) else NowcastRules.unanswered(before, input.radar, place, input.at, rules)
    val state = (if (input.asked) decision.state.failed(failure, input.at, place?.point) else decision.state).heard(input.radar)
      .consulted(NowcastState.Consult(input.at, place?.home, failure.error, episode = place?.let { decision.state.episode(it.home)?.id }))
    val attentive = attentive(input, before.last)
    return Result(if (input.asked) NowcastRules.pacedAfter(failure.error, state, attentive, input.at) else NowcastRules.radarPaced(state, attentive, input.at), decision)
  }
}
