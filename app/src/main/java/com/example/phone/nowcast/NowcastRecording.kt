package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * One recorded check (1.118.0): what each source said and what was decided, enough to decide it again with any rule. It
 * has no coordinates: [east] and [north] are kilometres from where its sequence began. [shadow]: the rules that would
 * have given a notice then. [cut]: there was no time left to try them.
 */
data class NowcastFrame(
  val at: Long,
  val home: Boolean = false,
  val approximate: Boolean = false,
  val east: Double = 0.0,
  val north: Double = 0.0,
  val slots: List<NowcastSlot> = emptyList(),
  val snapshot: Long? = null,
  val around: Around? = null,
  val radar: RadarNote? = null,
  val cells: RadarCells.Outlook? = null,
  val percent: Int? = null,
  val warning: Boolean? = null,
  val hourly: Map<Long, Int> = emptyMap(),
  val error: NowcastError? = null,
  val decided: Decided? = null,
  val shadow: Map<NowcastRule, Long> = emptyMap(),
  val cut: Boolean = false,
  /** What the nearest SMN station said then, when the log had asked it; null up to 1.118.0 (1.119.0). */
  val station: StationRain? = null,
) {
  data class Around(val count: Int?, val answers: Int, val agree: List<Boolean>)
  /** [notice]: when the rain it announces begins. */
  data class Decided(val notice: Long? = null, val reason: NowcastLog.Reason? = null, val retracted: Boolean = false, val missed: Boolean = false, val radarOnly: Boolean = false,
    val confidence: NowcastConfidence? = null)

  /** The radar was not asked, on purpose: what it would have seen is not known (1.119.0). */
  val radarIdle: Boolean get() = radar?.let { it.sparse && it.gap == RadarGap.OLD } == true
  /** Rainbow said something of the rain: it answered, and not with old data (1.123.0). */
  val useful: Boolean get() = error == null && slots.isNotEmpty() && !NowcastRules.stale(snapshot, at)
  /** [NowcastRules.SAME_PLACE_KM]: farther, they are about two places. */
  fun near(other: NowcastFrame) = kotlin.math.hypot(east - other.east, north - other.north) <= NowcastRules.SAME_PLACE_KM

  /** The same input the check had, around a made-up place that every sequence shares. */
  fun input(): NowcastInput {
    val reading = slots.takeIf { it.isNotEmpty() && error == null }?.let { NowcastRules.read(it, at) }
    return NowcastInput(at, NowcastPlace.of(place(), home).copy(approximate = approximate), reading, NowcastReply.Failed(error ?: NowcastError.MALFORMED).takeIf { reading == null }, snapshot,
      around?.let { said -> said.count?.let { NowcastRules.Around.Points(it, said.answers).also { points -> points.agree = said.agree } } ?: NowcastRules.Around.Failed(said.answers) },
      radar, percent, warning, hourly, slots = slots)
  }

  private fun place() = WeatherPoint(ORIGIN.latitude + north / KM_PER_DEGREE, ORIGIN.longitude + east / (KM_PER_DEGREE * cos(Math.toRadians(ORIGIN.latitude))))

  fun json(): JSONObject = JSONObject().put("at", at).put("home", home).put("approximate", approximate).put("east", east).put("north", north)
    .put("slots", JSONArray(runs())).put("snapshot", snapshot)
    .put("around", around?.let { JSONObject().put("count", it.count).put("answers", it.answers).put("agree", JSONArray(it.agree)) })
    .put("radar", radar?.json())
    .put("cells", when (cells) { null -> null; is RadarCells.Outlook.Arrival -> JSONObject().put("start", cells.startAt).put("trend", cells.trend.name)
      RadarCells.Outlook.Dry -> JSONObject().put("dry", true); RadarCells.Outlook.Unknown -> JSONObject() })
    .put("percent", percent).put("warning", warning).put("hourly", JSONObject(hourly.mapKeys { it.key.toString() })).put("error", error?.name)
    .put("decided", decided?.let { JSONObject().put("notice", it.notice).put("reason", it.reason?.name).put("retracted", it.retracted).put("missed", it.missed)
      .put("radarOnly", it.radarOnly).put("confidence", it.confidence?.name) })
    .put("shadow", JSONObject(shadow.mapKeys { it.key.name })).put("cut", cut)
    .put("station", station?.let { JSONObject().put("at", it.at).put("wet", it.wet).put("km", it.km) })

  /** The stretches in a row of the same length share where they begin: [begin, length, rate, rate, …]. */
  private fun runs(): List<JSONArray> {
    val out = ArrayList<JSONArray>()
    var next = 0L
    var length = 0L
    for (slot in slots.sortedBy { it.beginMillis }) {
      val lasts = slot.endMillis - slot.beginMillis
      if (out.isEmpty() || slot.beginMillis != next || lasts != length) out += JSONArray().put(slot.beginMillis - at).put(lasts)
      out.last().put(slot.rate ?: JSONObject.NULL)
      next = slot.endMillis
      length = lasts
    }
    return out
  }

  companion object {
    private val ORIGIN = WeatherPoint(-35.0, -60.0)
    private const val KM_PER_DEGREE = 111.2

    /** Kilometres to the east and to the north. */
    fun offset(from: WeatherPoint, to: WeatherPoint): Pair<Double, Double> = tenth((to.longitude - from.longitude) * KM_PER_DEGREE * cos(Math.toRadians(from.latitude))) to
      tenth((to.latitude - from.latitude) * KM_PER_DEGREE)
    private fun tenth(value: Double) = (value * 10).roundToInt() / 10.0

    fun of(o: JSONObject): NowcastFrame {
      fun time(from: JSONObject, key: String) = if (from.has(key)) from.getLong(key) else null
      val at = o.getLong("at")
      return NowcastFrame(at, o.optBoolean("home"), o.optBoolean("approximate"), o.optDouble("east", 0.0), o.optDouble("north", 0.0),
        o.getJSONArray("slots").let { runs -> (0 until runs.length()).map { runs.getJSONArray(it) }.flatMap { run ->
          val begin = at + run.getLong(0)
          val lasts = run.getLong(1)
          (2 until run.length()).map { NowcastSlot(begin + (it - 2) * lasts, begin + (it - 1) * lasts, if (run.isNull(it)) null else run.getDouble(it), null) }
        } }, time(o, "snapshot"),
        o.optJSONObject("around")?.let { Around(if (it.has("count")) it.getInt("count") else null, it.getInt("answers"), it.getJSONArray("agree").let { all -> List(all.length(), all::getBoolean) }) },
        o.optJSONObject("radar")?.let(RadarNote::of),
        o.optJSONObject("cells")?.let { cells -> if (cells.has("start")) RadarCells.Outlook.Arrival(cells.getLong("start"), RadarCells.Trend.valueOf(cells.getString("trend")))
          else if (cells.optBoolean("dry")) RadarCells.Outlook.Dry else RadarCells.Outlook.Unknown },
        if (o.has("percent")) o.getInt("percent") else null, if (o.has("warning")) o.getBoolean("warning") else null,
        o.optJSONObject("hourly")?.let { hours -> hours.keys().asSequence().associate { it.toLong() to hours.getInt(it) } }.orEmpty(),
        NowcastError.entries.firstOrNull { it.name == o.optString("error") },
        o.optJSONObject("decided")?.let { said -> Decided(time(said, "notice"), NowcastLog.Reason.entries.firstOrNull { it.name == said.optString("reason") }, said.optBoolean("retracted"),
          said.optBoolean("missed"), said.optBoolean("radarOnly"), NowcastConfidence.entries.firstOrNull { it.name == said.optString("confidence") }) },
        o.optJSONObject("shadow")?.let { shadow -> NowcastRule.entries.filter { shadow.has(it.name) }.associateWith { shadow.getLong(it.name) } }.orEmpty(), o.optBoolean("cut"),
        o.optJSONObject("station")?.let { StationRain(it.getLong("at"), it.getBoolean("wet"), if (it.has("km")) it.getInt("km") else null) })
    }
  }
}

/** What the person said of a rain that should have begun at [at]. */
data class NowcastSaid(val at: Long, val rained: Boolean)

/**
 * The checks around something worth keeping: from two hours before to an hour and a half after. [since]: when the episode
 * before ended; what happened until then is of that one (1.119.0).
 */
data class NowcastEpisode(val id: Long, val until: Long, val frames: List<NowcastFrame>, val said: List<NowcastSaid> = emptyList(), val since: Long = 0L) {
  /** In some check the radar was not asked, on purpose: it is no measure of the rules that only look at it (1.119.0). */
  val radarIdle: Boolean get() = frames.any { it.radarIdle }

  fun encode(): String = JSONObject().put("id", id).put("until", until).put("since", since).put("frames", JSONArray(frames.map { it.json() }))
    .put("said", JSONArray(said.map { JSONObject().put("at", it.at).put("rained", it.rained) })).toString()

  companion object {
    fun decode(text: String): NowcastEpisode = JSONObject(text).let { o ->
      NowcastEpisode(o.getLong("id"), o.getLong("until"), o.getJSONArray("frames").let { all -> (0 until all.length()).map { NowcastFrame.of(all.getJSONObject(it)) } },
        o.getJSONArray("said").let { all -> (0 until all.length()).map { all.getJSONObject(it) }.map { NowcastSaid(it.getLong("at"), it.getBoolean("rained")) } }, o.optLong("since"))
    }
  }
}

/**
 * The checks of the last [MEMORY] and the episode under way (1.118.0). [dryMillis]: how long was watched without rain,
 * apart from the episodes: without it, a rule that never warns and one that always does would look alike. [shadows]: the
 * state of each rule in the shadow, around the made-up place of [NowcastFrame.input]. [unsettled]: the episodes whose
 * outcome may still change, by when they end; [versus]: how each rule did, against the current one, in the rest.
 */
data class NowcastRecording(
  val frames: List<NowcastFrame> = emptyList(),
  val open: Open? = null,
  val dryMillis: Long = 0L,
  val shadows: Map<NowcastRule, NowcastState> = emptyMap(),
  val unsettled: Map<Long, Long> = emptyMap(),
  val versus: Map<NowcastRule, Versus> = emptyMap(),
  /** When the last episode ended (1.119.0). */
  val endedAt: Long = 0L,
) {
  data class Open(val id: Long, val from: Long, val until: Long, val said: List<NowcastSaid> = emptyList(), val since: Long = 0L)
  /** The current rule and another one, measured on the same episodes. [sooner]: as in [NowcastReplay.sooner], the last ones. */
  data class Versus(val current: NowcastTally = NowcastTally(), val own: NowcastTally = NowcastTally(), val sooner: List<Int> = emptyList())

  /** Where the next check is: [step] from the last one, or a new beginning. A new sequence has a place of its own, and no rule in the shadow remembers another. */
  fun begin(at: Long, step: Pair<Double, Double>?): Pair<NowcastRecording, Pair<Double, Double>> {
    val last = frames.lastOrNull()?.takeIf { step != null && at - it.at in 0 until MEMORY }
    return if (last == null) copy(frames = if (open == null) emptyList() else frames, shadows = emptyMap()) to (0.0 to 0.0) else this to (last.east + step!!.first to last.north + step.second)
  }

  /**
   * Another check. When it is worth keeping ([marked]) an episode begins, or goes on for longer. Returns the episode that
   * ended before it, too. An episode is about one place (1.119.0): a check more than [NowcastRules.SAME_PLACE_KM] from
   * where it began ends it, and the checks of elsewhere are not the hours before another.
   */
  fun plus(frame: NowcastFrame, marked: Boolean): Pair<NowcastRecording, NowcastEpisode?> {
    val (timely, over) = close(frame.at)
    val moved = timely.open?.let { open -> timely.frames.firstOrNull { it.at >= open.id } }?.near(frame) == false
    val (still, left) = if (moved) timely.end(timely.open!!.copy(until = timely.frames.last().at)) else timely to null
    val closed = over ?: left
    val before = if (still.open != null) still else still.copy(frames = still.frames.filter(frame::near))
    val last = before.frames.lastOrNull()
    val open = if (!marked) before.open else before.open?.copy(until = minOf(frame.at + AFTER, before.open.from + LONGEST))
      ?: Open(frame.at, maxOf(frame.at - BEFORE, before.frames.firstOrNull()?.at ?: frame.at), frame.at + AFTER, since = before.endedAt)
    val all = before.frames + frame
    val from = minOf(frame.at - MEMORY, open?.from ?: Long.MAX_VALUE)
    fun dry(check: NowcastFrame) = check.useful && check.input().reading?.raining == false
    val watched = last?.takeIf { open == null && frame.at - it.at in 0..NowcastLog.WATCH_GAP && dry(it) && dry(frame) }?.let { frame.at - it.at } ?: 0L
    return before.copy(frames = all.filter { it.at in from..frame.at }, open = open, dryMillis = before.dryMillis + watched) to closed
  }

  /** The episode under way, when its time is over by [now]. */
  fun close(now: Long): Pair<NowcastRecording, NowcastEpisode?> {
    return end(open?.takeIf { now > it.until || now < it.id } ?: return this to null)
  }
  private fun end(ended: Open): Pair<NowcastRecording, NowcastEpisode> {
    val kept = NowcastEpisode(ended.id, ended.until, frames.filter { it.at in ended.from..ended.until }, ended.said, ended.since)
    return copy(open = null, unsettled = unsettled + (kept.id to kept.until), endedAt = kept.until) to kept
  }

  /** How it went for each rule, once nobody will say anything else about it. Both are decided again from the same checks (1.123.0). */
  fun settled(episode: NowcastEpisode): NowcastRecording {
    val rains = NowcastReplay.rains(episode)
    val given = NowcastReplay.run(episode, NowcastRule.CURRENT)
    val current = NowcastReplay.score(episode, given, rains)
    return copy(unsettled = unsettled - episode.id, versus = NowcastRule.SHADOW.associateWith { rule ->
      val old = versus[rule] ?: Versus()
      // A check without time for the shadow: it would compare the two on different data. And the radar's rules, where it was asked.
      if (episode.frames.any { it.cut } || !NowcastReplay.judges(episode, rule)) old
        else NowcastReplay.run(episode, rule).let { own -> Versus(old.current + current, old.own + NowcastReplay.score(episode, own, rains),
          (old.sooner + NowcastReplay.sooner(episode, given, own, rains)).takeLast(SOONER)) }
    })
  }

  fun encode(): String = JSONObject().put("version", NowcastRule.VERSION).put("frames", JSONArray(frames.map { it.json() }))
    .put("endedAt", endedAt).put("open", open?.let { JSONObject().put("since", it.since).put("id", it.id).put("from", it.from).put("until", it.until)
      .put("said", JSONArray(it.said.map { said -> JSONObject().put("at", said.at).put("rained", said.rained) })) })
    .put("dry", dryMillis).put("shadows", JSONObject(shadows.entries.associate { it.key.name to it.value.encode() }))
    .put("unsettled", JSONObject(unsettled.mapKeys { it.key.toString() }))
    .put("versus", JSONObject(versus.entries.associate { it.key.name to JSONObject().put("current", it.value.current.json()).put("own", it.value.own.json())
      .put("sooner", JSONArray(it.value.sooner)) })).toString()

  companion object {
    const val MEMORY = 3 * 60 * MINUTE
    const val BEFORE = 2 * 60 * MINUTE
    const val AFTER = 90 * MINUTE
    /** However many things happen in a row, an episode is no longer than this: the next one is another. */
    const val LONGEST = 8 * 60 * MINUTE
    /** After this nobody will say whether it rained: «¿Llovió?» waits less. */
    const val SETTLED = NowcastLog.ASK_LIMIT
    const val EPISODES = 60
    private const val SOONER = 300
    const val BYTES = 3 * 1024 * 1024L

    fun decode(text: String): NowcastRecording {
      val o = JSONObject(text)
      // Another version of the rules in the shadow is measured from the beginning.
      val same = o.optInt("version") == NowcastRule.VERSION
      return NowcastRecording(o.getJSONArray("frames").let { all -> (0 until all.length()).map { NowcastFrame.of(all.getJSONObject(it)) } },
        o.optJSONObject("open")?.let { open -> Open(open.getLong("id"), open.getLong("from"), open.getLong("until"),
          open.getJSONArray("said").let { all -> (0 until all.length()).map { all.getJSONObject(it) }.map { NowcastSaid(it.getLong("at"), it.getBoolean("rained")) } }, open.optLong("since")) },
        o.optLong("dry"), if (!same) emptyMap() else o.getJSONObject("shadows").let { all -> NowcastRule.entries.filter { all.has(it.name) }.associateWith { NowcastState.decode(all.getString(it.name)) } },
        o.getJSONObject("unsettled").let { all -> all.keys().asSequence().associate { it.toLong() to all.getLong(it) } },
        if (!same) emptyMap() else o.getJSONObject("versus").let { all -> NowcastRule.entries.filter { all.has(it.name) }.associateWith { rule ->
          all.getJSONObject(rule.name).let { Versus(NowcastTally.of(it.getJSONObject("current")), NowcastTally.of(it.getJSONObject("own")),
            it.optJSONArray("sooner")?.let { all -> List(all.length(), all::getInt) }.orEmpty()) } } }, o.optLong("endedAt"))
    }

    /** Which files of episodes, by id and size, are too many or too large: the oldest first. */
    fun excess(sizes: Map<Long, Long>, room: Long = BYTES): List<Long> {
      var bytes = 0L
      return sizes.entries.sortedByDescending { it.key }.filterIndexed { index, (_, size) -> bytes += size; index >= EPISODES || bytes > room }.map { it.key }.sorted()
    }

    /** What a rain that began at [rain] and one said to begin at [at] have in common. */
    internal fun same(rain: Long, at: Long) = abs(rain - at) <= NowcastRules.MOVED
  }
}
