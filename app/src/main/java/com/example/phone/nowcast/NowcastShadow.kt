package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import kotlin.math.hypot
import org.json.JSONArray
import org.json.JSONObject

/**
 * The rule that gives the notices and the ones that only run in the shadow (1.118.0): they record what they would have
 * done, ask nothing and notify nothing. None becomes the current one by itself.
 */
enum class NowcastRule(val text: String, val detail: String) {
  CURRENT("Regla actual", "la que da los avisos"),
  FUSION("Fusión", "avisa cuando la confianza es alta o media"),
  LOCAL("Localizada", "pide menos coincidencia de los alrededores, y más por donde llega la lluvia"),
  CELLS("Células", "sigue cada núcleo de tormenta en el radar"),
  RADAR("Solo radar", "avisa con un radar de calidad alta, aunque Rainbow no responda");

  companion object {
    /** Goes up when one of the shadow changes: what was measured before is of another rule. */
    const val VERSION = 1
    val SHADOW = listOf(FUSION, LOCAL, CELLS, RADAR)
  }
}

object NowcastShadow {
  class Result(val state: NowcastState, val decision: NowcastRules.Decision?)

  /** With no movement to look at, or for a point the rain comes over, one of the four is enough; of the others it takes two. */
  private const val LOCAL_AGREE = 1.0
  private const val LOCAL_OTHER = 0.5
  /** Towards the east and the south, in the order of [NowcastRules.surroundings]. */
  private val SIDES = listOf(0.0 to -1.0, 0.0 to 1.0, 1.0 to 0.0, -1.0 to 0.0)

  /** One check of [rule] over its own [state]. Null decision: it had nothing to look at. */
  fun step(rule: NowcastRule, state: NowcastState, input: NowcastInput, cells: RadarCells.Outlook?, rules: RuleSet = RuleSet()): Result {
    val place = input.place ?: return Result(state, null)
    val result = when (rule) {
      NowcastRule.CURRENT -> NowcastStep.run(state, input, radarConfirms = false, rules = rules)
      NowcastRule.FUSION -> NowcastStep.run(state, input, radarConfirms = false, rules = rules, judge = {
        NowcastConfidence.of(input, state.last).let { it == NowcastConfidence.HIGH || it == NowcastConfidence.MEDIUM } })
      NowcastRule.LOCAL -> NowcastStep.run(state, input.copy(around = around(input)), radarConfirms = false, rules = rules.copy(aroundAgree = NowcastRules.AROUND_AGREE))
      // They see no millimetres: a rain they see come is announced as one that needs no confirmation.
      NowcastRule.CELLS, NowcastRule.RADAR -> {
        val radar = input.radar
        val start = if (rule == NowcastRule.CELLS) (cells as? RadarCells.Outlook.Arrival)?.startAt
          else radar?.takeIf { it.view == RadarNote.View.ARRIVAL && it.quality == RadarQuality.HIGH }?.startAt
        val dry = if (rule == NowcastRule.CELLS) cells == RadarCells.Outlook.Dry else radar?.view == RadarNote.View.DRY && radar.trusted
        val onset = start?.let { NowcastRules.Onset(it, rules.strong, NowcastRules.LONG_SPAN_WET) }
        // That it is raining already is Rainbow's to say: the radar looks ahead.
        val reading = input.reading?.takeIf { it.raining } ?: if (onset != null || dry) NowcastRules.Reading(false, onset) else null
        if (reading == null) return Result(NowcastRules.arrived(state, place, input.at).state, null)
        NowcastStep.run(state, NowcastInput(input.at, place, reading, snapshot = if (reading.raining) input.snapshot else radar?.frameAt?.let { it / 1_000 }), radarConfirms = false, rules = rules)
      }
    }
    return Result(result.state.normalized(input.at), result.decision)
  }

  /** The points around, weighed by where the rain comes from, as a count [NowcastRules.decide] understands. */
  internal fun around(input: NowcastInput): NowcastRules.Around? {
    val points = input.around as? NowcastRules.Around.Points ?: return input.around
    val east = input.radar?.east
    val south = input.radar?.south
    val speed = if (east == null || south == null) 0.0 else hypot(east, south)
    val weight = points.agree.withIndex().filter { it.value }.sumOf { (side, _) ->
      // The rain comes from the opposite of where it goes.
      if (speed == 0.0 || -(SIDES[side].first * east!! + SIDES[side].second * south!!) / speed >= 0.5) LOCAL_AGREE else LOCAL_OTHER }
    return NowcastRules.Around.Points(if (weight >= LOCAL_AGREE) NowcastRules.AROUND_AGREE else 1, points.answers)
  }
}

/**
 * How a rule did. [rains]: the ones whose start was seen, and [foretold] of them announced; [hits] and [misses]: the notices
 * with a known outcome. [leads]: minutes from the notice to the first sign of rain. [checks]: how many times it asked.
 */
data class NowcastScore(val rains: Int = 0, val foretold: Int = 0, val hits: Int = 0, val misses: Int = 0, val retracted: Int = 0, val leads: List<Int> = emptyList(), val checks: Int = 0) {
  val precision: Double? get() = (hits + misses).takeIf { it > 0 }?.let { hits * 100.0 / it }
  val coverage: Double? get() = rains.takeIf { it > 0 }?.let { foretold * 100.0 / it }
  val lead: Int? get() = leads.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size / 2] }

  operator fun plus(other: NowcastScore) = NowcastScore(rains + other.rains, foretold + other.foretold, hits + other.hits, misses + other.misses, retracted + other.retracted,
    (leads + other.leads).takeLast(LEADS), checks + other.checks)

  fun json(): JSONObject = JSONObject().put("rains", rains).put("foretold", foretold).put("hits", hits).put("misses", misses).put("retracted", retracted)
    .put("leads", JSONArray(leads)).put("checks", checks)

  companion object {
    private const val LEADS = 300
    fun of(o: JSONObject) = NowcastScore(o.getInt("rains"), o.getInt("foretold"), o.getInt("hits"), o.getInt("misses"), o.getInt("retracted"),
      o.getJSONArray("leads").let { all -> List(all.length(), all::getInt) }, o.getInt("checks"))
  }
}

/** Recorded episodes, decided again. The same ones with the same rule always give the same. */
object NowcastReplay {
  /** A notice: when it was given and the start it announced. */
  data class Given(val at: Long, val startAt: Long, val retracted: Boolean = false)

  /**
   * [every]: the least time between two checks. Checks can only be taken out of what was recorded: nobody knows what the
   * ones that were not made would have said.
   */
  fun frames(episode: NowcastEpisode, every: Long? = null): List<NowcastFrame> {
    if (every == null) return episode.frames
    var last: Long? = null
    // An alarm is some seconds early or late.
    return episode.frames.filter { frame -> (last == null || frame.at - last!! >= every - 2 * MINUTE).also { if (it) last = frame.at } }
  }

  fun run(episode: NowcastEpisode, rule: NowcastRule, rules: RuleSet = RuleSet(), every: Long? = null): List<Given> {
    var state = NowcastState()
    val given = LinkedHashMap<Long, Given>()
    for (frame in frames(episode, every)) {
      val result = NowcastShadow.step(rule, state, frame.input(), frame.cells, rules)
      state = result.state
      result.decision?.notice?.let { given[it.id] = Given(frame.at, it.startAt) }
      result.decision?.retract?.let { id -> given[id]?.let { given[id] = it.copy(retracted = true) } }
    }
    return given.values.toList()
  }

  /** The notices that were really given, as they were recorded. */
  fun given(episode: NowcastEpisode): List<Given> {
    val out = ArrayList<Given>()
    for (frame in episode.frames) {
      if (frame.decided?.retracted == true && out.isNotEmpty()) out[out.lastIndex] = out.last().copy(retracted = true)
      frame.decided?.notice?.let { out += Given(frame.at, it) }
    }
    return out
  }

  /** The rains whose beginning was watched, by Rainbow's first wet minute, or that the person told of. What the person says goes first. */
  fun rains(episode: NowcastEpisode): List<Long> {
    val found = ArrayList<Long>()
    var dryAt: Long? = null
    var wetAt: Long? = null
    for (frame in episode.frames) {
      val raining = frame.input().reading?.raining ?: continue
      if (raining) {
        if (dryAt != null && frame.at - dryAt <= NowcastRules.MISSED_AGE && (wetAt == null || frame.at - wetAt >= NowcastRules.SAME_RAIN)) found += frame.at
        wetAt = frame.at
      } else dryAt = frame.at
    }
    val denied = episode.said.filter { !it.rained }
    val told = episode.said.filter { it.rained }.map { it.at }
    val left = found.filter { rain -> denied.none { NowcastRecording.same(rain, it.at) } }
    return (left + told.filter { said -> left.none { NowcastRecording.same(it, said) } }).sorted()
  }

  fun score(episode: NowcastEpisode, given: List<Given>, rains: List<Long>, checks: Int = episode.frames.size): NowcastScore {
    val standing = given.filter { !it.retracted }
    fun hit(notice: Given) = rains.firstOrNull { it >= notice.at && NowcastRecording.same(it, notice.startAt) }
    // Nobody looked long enough after it, or there was no answer then: it is unknown.
    fun watched(notice: Given) = episode.said.any { !it.rained && NowcastRecording.same(it.at, notice.startAt) } ||
      episode.frames.any { it.at >= notice.startAt + NowcastRules.MOVED && it.error == null && it.slots.isNotEmpty() } &&
      episode.frames.any { it.at in notice.at + 1..notice.startAt + NowcastRules.MOVED && it.error == null && it.slots.isNotEmpty() }
    val hits = standing.mapNotNull { notice -> hit(notice)?.let { notice to it } }.distinctBy { it.second }
    return NowcastScore(rains.size, hits.size, hits.size, standing.count { hit(it) == null && watched(it) }, given.size - standing.size,
      hits.map { (notice, rain) -> ((rain - notice.at) / MINUTE).toInt() }, checks)
  }

  fun compare(episodes: List<NowcastEpisode>, rule: NowcastRule, rules: RuleSet = RuleSet(), every: Long? = null): NowcastScore =
    episodes.fold(NowcastScore()) { all, episode -> all + score(episode, run(episode, rule, rules, every), rains(episode), frames(episode, every).size) }
}

/**
 * When a rule of the shadow is worth proposing (1.118.0). The numbers are the owner's criterion, not a measurement, and
 * reaching them changes nothing by itself: it is said on screen and a person decides.
 */
object NowcastProposal {
  const val RAINS = 30
  const val BETTER = 10.0
  const val WORSE = 3.0
  const val LEAD = 2

  sealed interface Verdict {
    data class Missing(val rains: Int) : Verdict
    data object Reached : Verdict
    data object NotBetter : Verdict
  }

  fun of(versus: NowcastRecording.Versus?): Verdict {
    val missing = RAINS - (versus?.current?.rains ?: 0)
    if (missing > 0) return Verdict.Missing(missing)
    val (current, own) = versus!!
    val precision = (own.precision ?: return Verdict.NotBetter) - (current.precision ?: 0.0)
    val coverage = (own.coverage ?: 0.0) - (current.coverage ?: 0.0)
    val lead = (own.lead ?: return Verdict.NotBetter) - (current.lead ?: 0)
    val better = coverage >= BETTER && precision >= -WORSE || precision >= BETTER && coverage >= -WORSE
    return if (better && lead >= -LEAD) Verdict.Reached else Verdict.NotBetter
  }
}
