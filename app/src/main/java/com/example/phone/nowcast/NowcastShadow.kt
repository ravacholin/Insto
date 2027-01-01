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
  RADAR("Solo radar", "avisa con un radar de calidad alta, aunque Rainbow no responda"),
  NEIGHBORS("Radar con vecinos", "cuando los edificios tapan el lugar, mira los píxeles más cercanos");

  companion object {
    /** Goes up when one of the shadow changes: what was measured before is of another rule. */
    const val VERSION = 4
    val SHADOW = listOf(FUSION, LOCAL, CELLS, RADAR, NEIGHBORS)
    /** These only know what the radar saw: an episode where it was hardly asked says nothing of them ([NowcastEpisode.radarIdle]). */
    val OF_RADAR = setOf(CELLS, RADAR, NEIGHBORS)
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
      NowcastRule.CELLS, NowcastRule.RADAR, NowcastRule.NEIGHBORS -> {
        val radar = if (rule == NowcastRule.NEIGHBORS) input.radar?.widened() else input.radar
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

/** Who says whether it rained, the one that counts most first (1.119.0). */
enum class Evidence(val text: String) {
  PERSON("contestado por vos"),
  STATION("según la estación del SMN"),
  /** Only an estimate: it is the source of the current rule too. */
  RAINBOW("estimado con Rainbow"),
  NONE("sin evidencia suficiente")
}

/**
 * How a rule did. [rains]: the ones whose start was seen, and [foretold] of them announced; [hits] and [misses]: the notices
 * with a known outcome. [leads]: minutes from the notice to the first sign of rain. [checks]: how many times it asked.
 * [unknown]: the notices nobody can say anything of. [repeated]: the ones of a rain that already had another.
 */
data class NowcastScore(val rains: Int = 0, val foretold: Int = 0, val hits: Int = 0, val misses: Int = 0, val retracted: Int = 0, val leads: List<Int> = emptyList(), val checks: Int = 0,
  val unknown: Int = 0, val repeated: Int = 0) {
  val precision: Double? get() = (hits + misses).takeIf { it > 0 }?.let { hits * 100.0 / it }
  val coverage: Double? get() = rains.takeIf { it > 0 }?.let { foretold * 100.0 / it }
  val lead: Int? get() = leads.takeIf { it.isNotEmpty() }?.sorted()?.let { it[it.size / 2] }

  operator fun plus(other: NowcastScore) = NowcastScore(rains + other.rains, foretold + other.foretold, hits + other.hits, misses + other.misses, retracted + other.retracted,
    (leads + other.leads).takeLast(LEADS), checks + other.checks, unknown + other.unknown, repeated + other.repeated)

  fun json(): JSONObject = JSONObject().put("rains", rains).put("foretold", foretold).put("hits", hits).put("misses", misses).put("retracted", retracted)
    .put("leads", JSONArray(leads)).put("checks", checks).put("unknown", unknown).put("repeated", repeated)

  companion object {
    private const val LEADS = 300
    fun of(o: JSONObject) = NowcastScore(o.getInt("rains"), o.getInt("foretold"), o.getInt("hits"), o.getInt("misses"), o.getInt("retracted"),
      o.getJSONArray("leads").let { all -> List(all.length(), all::getInt) }, o.getInt("checks"), o.optInt("unknown"), o.optInt("repeated"))
  }
}

/** How a rule did, apart for each [Evidence] (1.119.0). What belongs to no outcome, like the checks, is in [Evidence.NONE]. */
data class NowcastTally(val by: Map<Evidence, NowcastScore> = emptyMap()) {
  operator fun get(evidence: Evidence): NowcastScore = by[evidence] ?: NowcastScore()
  /** What counts to propose a rule: a person or a station said it. */
  val solid: NowcastScore get() = this[Evidence.PERSON] + this[Evidence.STATION]
  operator fun plus(other: NowcastTally) = NowcastTally(Evidence.entries.filter { it in by || it in other.by }.associateWith { this[it] + other[it] })

  fun json(): JSONObject = JSONObject().also { o -> by.forEach { (evidence, score) -> o.put(evidence.name, score.json()) } }

  companion object {
    fun of(o: JSONObject) = NowcastTally(Evidence.entries.filter { o.has(it.name) }.associateWith { NowcastScore.of(o.getJSONObject(it.name)) })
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

  /**
   * A rain whose beginning was watched, and [by] whom it is known. It began between [from] and [until]: the same minute,
   * but for a station, which reports by the hour. [timed]: [from] is a minute somebody saw, Rainbow's first wet check; what
   * the person answers about, and the hour of a station, are not. [km]: how far the station is.
   */
  data class Rain(val from: Long, val until: Long, val by: Evidence, val timed: Boolean, val km: Int? = null) {
    /** How far the start announced is from it; null when it is another rain, or it had begun before the notice. */
    internal fun off(notice: Given): Long? = distance(notice).takeIf { it <= NowcastRules.MOVED && until >= notice.at }
    internal fun distance(notice: Given) = maxOf(from - notice.startAt, notice.startAt - until, 0L)
  }

  private const val HOUR = 60 * MINUTE
  private fun NowcastEpisode.observed() = frames.mapNotNull { it.station }.distinctBy { it.at }.sortedBy { it.at }
  /** The hours a station is asked about for a rain of [at]: the same as the log's ([NowcastLog.Record.settled]). */
  private fun hours(at: Long) = at - NowcastLog.WATCH_BEFORE..at + NowcastLog.ASK_AFTER
  /** Null while an hour is missing. */
  private fun dry(observed: List<StationRain>, at: Long): Boolean {
    val asked = hours(at)
    val due = generateSequence(Math.floorDiv(asked.first + HOUR - 1, HOUR) * HOUR) { it + HOUR }.takeWhile { it <= asked.last }.toList()
    return due.all { hour -> observed.any { it.at == hour && !it.wet } }
  }

  /**
   * The rains of an episode (1.119.0). What the person says goes first, then the nearest SMN station, and Rainbow's first
   * wet check is only an estimate: whoever goes first takes out what the next one says.
   */
  fun rains(episode: NowcastEpisode): List<Rain> {
    val found = ArrayList<Long>()
    var dryAt: Long? = null
    var wetAt: Long? = null
    val wet = ArrayList<Long>()
    for (frame in episode.frames) {
      val raining = frame.input().reading?.raining ?: continue
      if (raining) {
        if (dryAt != null && frame.at - dryAt <= NowcastRules.MISSED_AGE && (wetAt == null || frame.at - wetAt >= NowcastRules.SAME_RAIN)) found += frame.at
        wetAt = frame.at
        wet += frame.at
      } else dryAt = frame.at
    }
    val observed = episode.observed()
    val told = episode.said.filter { it.rained }.map { it.at }
    val denied = episode.said.filter { !it.rained }.map { it.at }
    val marked = found.mapNotNull { at ->
      val station = observed.filter { it.at in hours(at) && it.wet }.minByOrNull { it.at - at }
      when {
        told.any { NowcastRecording.same(at, it) } -> Rain(at, at, Evidence.PERSON, timed = false)
        denied.any { NowcastRecording.same(at, it) } -> null
        station != null -> Rain(station.at - HOUR, station.at, Evidence.STATION, timed = false, km = station.km)
        dry(observed, at) -> null
        else -> Rain(at, at, Evidence.RAINBOW, timed = true)
      }
    }
    val answered = told.filter { said -> found.none { NowcastRecording.same(it, said) } }.map { Rain(it, it, Evidence.PERSON, timed = false) }
    // The hours in a row with rain that nothing above explains: only the station saw it.
    val runs = observed.filter { it.wet }.fold(emptyList<List<StationRain>>()) { all, hour ->
      if (all.isNotEmpty() && hour.at - all.last().last().at <= HOUR) all.dropLast(1) + listOf(all.last() + hour) else all + listOf(listOf(hour)) }
    val alone = runs.filter { run ->
      run.none { hour -> (found + told).any { hour.at in hours(it) } || wet.any { it in hour.at - HOUR..hour.at } } && run.first().at - HOUR >= episode.frames.first().at &&
        denied.none { it in run.first().at - HOUR - NowcastRules.MOVED..run.first().at + NowcastRules.MOVED }
    }.map { run -> run.first().let { Rain(it.at - HOUR, it.at, Evidence.STATION, timed = false, km = it.km) } }
    return (marked.distinct() + answered + alone).filter { it.until > episode.since }.sortedBy { it.from }
  }

  /**
   * How [given] did against [rains]: each notice goes with one rain and each rain with one notice, the nearest first
   * (1.119.0). Who says how a notice turned out is who tells of its rain, or that there was none.
   */
  fun score(episode: NowcastEpisode, given: List<Given>, rains: List<Rain>, checks: Int = episode.frames.count { it.at > episode.since }): NowcastTally {
    val counted = given.filter { it.at > episode.since }
    val standing = counted.filter { !it.retracted }
    val pairs = HashMap<Given, Rain>()
    standing.flatMap { notice -> rains.mapNotNull { rain -> rain.off(notice)?.let { Triple(it, notice, rain) } } }
      .sortedWith(compareBy({ it.first }, { it.second.at })).forEach { (_, notice, rain) -> if (notice !in pairs && rain !in pairs.values) pairs[notice] = rain }
    val observed = episode.observed()
    // Nobody looked long enough after it, or there was no answer then: it is unknown.
    fun watched(notice: Given) = episode.frames.any { it.at >= notice.startAt + NowcastRules.MOVED && it.error == null && !NowcastRules.stale(it.snapshot, it.at) && it.slots.isNotEmpty() } &&
      episode.frames.any { it.at in notice.at + 1..notice.startAt + NowcastRules.MOVED && it.error == null && !NowcastRules.stale(it.snapshot, it.at) && it.slots.isNotEmpty() }
    fun failed(notice: Given): Evidence = when {
      episode.said.any { !it.rained && NowcastRecording.same(it.at, notice.startAt) } -> Evidence.PERSON
      // It had begun before the notice.
      rains.any { it.distance(notice) <= NowcastRules.MOVED } -> rains.minBy { it.distance(notice) }.by
      dry(observed, notice.startAt) -> Evidence.STATION
      watched(notice) -> Evidence.RAINBOW
      else -> Evidence.NONE
    }
    val out = HashMap<Evidence, NowcastScore>()
    fun add(evidence: Evidence, score: NowcastScore) { out[evidence] = (out[evidence] ?: NowcastScore()) + score }
    add(Evidence.NONE, NowcastScore(retracted = counted.size - standing.size, checks = checks))
    rains.forEach { add(it.by, NowcastScore(rains = 1)) }
    for (notice in standing) {
      val rain = pairs[notice]
      val other = if (rain == null) rains.firstOrNull { it.off(notice) != null } else null
      if (rain != null) add(rain.by, NowcastScore(foretold = 1, hits = 1, leads = listOfNotNull(((rain.from - notice.at) / MINUTE).toInt().takeIf { rain.timed })))
      else if (other != null) add(other.by, NowcastScore(repeated = 1))
      else failed(notice).let { add(it, if (it == Evidence.NONE) NowcastScore(unknown = 1) else NowcastScore(misses = 1)) }
    }
    return NowcastTally(Evidence.entries.filter { it in out }.associateWith { out.getValue(it) })
  }

  /** Whether [episode] says something of [rule]. */
  fun judges(episode: NowcastEpisode, rule: NowcastRule) = rule !in NowcastRule.OF_RADAR || !episode.radarIdle

  fun compare(episodes: List<NowcastEpisode>, rule: NowcastRule, rules: RuleSet = RuleSet(), every: Long? = null): NowcastTally =
    apart(episodes).filter { judges(it, rule) }.fold(NowcastTally()) { all, episode ->
      all + score(episode, run(episode, rule, rules, every), rains(episode), frames(episode, every).count { it.at > episode.since }) }

  /** An episode brings the two hours before it, which may be of the one before: up to 1.118.0 it did not say so, and what is in both would count twice. */
  fun apart(episodes: List<NowcastEpisode>): List<NowcastEpisode> {
    var until = 0L
    return episodes.sortedBy { it.id }.map { episode -> episode.copy(since = maxOf(episode.since, until)).also { until = maxOf(until, episode.until) } }
  }
}

/**
 * When a rule of the shadow is worth proposing (1.118.0). The numbers are the owner's criterion, not a measurement, and
 * reaching them changes nothing by itself: it is said on screen and a person decides. Only what a person or a station said
 * counts (1.119.0): Rainbow is no judge of itself.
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
    /** No rain with a known minute: what they gain or lose in minutes cannot be said (1.119.0). */
    data object Untimed : Verdict
  }

  fun of(versus: NowcastRecording.Versus?): Verdict {
    val current = versus?.current?.solid ?: NowcastScore()
    val own = versus?.own?.solid ?: NowcastScore()
    val missing = RAINS - current.rains
    if (missing > 0) return Verdict.Missing(missing)
    val precision = (own.precision ?: return Verdict.NotBetter) - (current.precision ?: 0.0)
    val coverage = (own.coverage ?: 0.0) - (current.coverage ?: 0.0)
    val better = coverage >= BETTER && precision >= -WORSE || precision >= BETTER && coverage >= -WORSE
    if (!better) return Verdict.NotBetter
    val lead = (own.lead ?: return Verdict.Untimed) - (current.lead ?: return Verdict.Untimed)
    return if (lead >= -LEAD) Verdict.Reached else Verdict.NotBetter
  }
}
