package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import kotlin.math.hypot
import kotlin.math.roundToInt
import org.json.JSONArray
import org.json.JSONObject

/**
 * The recordings of «Lluvia inminente», to look at outside the phone (1.119.0): what each source said in each check, what
 * each rule would have done and who tells how it turned out. It is written field by field, so that nothing new gets in by
 * itself: no key, no coordinates, no name of a place, a letter instead of each radar, and seconds from the beginning of
 * each episode instead of dates.
 */
object NowcastExport {
  /** 5 (1.126.0): whether each answer was current, undated or of no use, and until when the radar could see. 4 (1.125.0): each run with its times, its sources and how the phone was; `androidDelays` is now `delays`, because the phone is not always who delays. 3 (1.124.0): how each radar has been publishing and answering, and how late the checks ran. 2 (1.123.0): who says when a rain began goes apart from who says that it rained, and the minutes between two notices. */
  const val FORMAT = 5

  fun json(recording: NowcastRecording, episodes: List<NowcastEpisode>, app: String, state: NowcastState = NowcastState(), now: Long = 0L,
    runs: List<NowcastRun> = emptyList(), status: JSONObject? = null, damaged: Int = 0, unread: List<String> = emptyList()): JSONObject {
    val letters = LinkedHashMap<String, String>()
    fun letter(radar: String) = letters.getOrPut(radar) { ('A' + letters.size % 26).toString() }
    return JSONObject().put("format", FORMAT).put("app", app).put("rule", NowcastRules.VERSION).put("shadowRule", NowcastRule.VERSION)
      .put("dryHours", recording.dryMillis / (60 * MINUTE))
      .put("radars", JSONArray(state.radars.map { health(it, now, ::letter) }))
      // What could not be read, which is not the same as there being nothing.
      .put("unread", JSONArray(unread)).put("damagedRecordings", damaged).put("status", status)
      .put("runs", JSONArray(runs.map { run(it, now) }))
      // In seconds, the oldest first: from when each run was due to when it began, whatever the reason.
      .put("delays", JSONArray(state.runs.filter { it.plannedAt > 0 }.map { (it.startedAt - it.plannedAt).coerceAtLeast(0) / 1_000 }))
      .put("measured", JSONObject().also { all -> recording.versus.forEach { (rule, versus) ->
        all.put(rule.name, JSONObject().put("current", versus.current.json()).put("own", versus.own.json()).put("sooner", JSONArray(versus.sooner))) } })
      .put("episodes", JSONArray(NowcastReplay.apart(episodes).filter { it.frames.isNotEmpty() }.map { episode(it, ::letter) }))
  }

  /** One run: how long ago it was in seconds, and the rest in milliseconds from its beginning. Never a date. */
  private fun run(run: NowcastRun, now: Long): JSONObject = JSONObject().put("ago", (now - run.startedAt) / 1_000).put("trigger", run.trigger.name).put("armedBy", run.armed?.name).put("exact", run.exact)
    .put("late", run.late).put("rearmed", run.rearmed).put("firing", run.firing).put("waited", run.waited).put("bootAge", run.bootAge).put("processAge", run.processAge)
    .put("place", run.place?.name).put("placeTook", run.placeTook).put("windowed", run.windowed)
    .put("sources", JSONArray(run.sources.map { source -> JSONObject().put("source", source.kind.name).put("from", source.from).put("took", source.took).put("outcome", source.outcome?.name)
      .put("fault", source.fault?.json()).put("why", source.why).put("dataAge", source.dataAt?.let { (run.startedAt + source.from - it) / 1_000 }).put("repeated", source.repeated).put("insideWindow", run.inside(source)) }))
    .put("saved", run.saved).put("savedInside", run.savedInside).put("ended", run.ended).put("end", run.end?.name ?: "INTERRUPTED".takeIf { now - run.startedAt > RainNowcastReceiver.WORK_MILLIS })
    .put("fault", run.fault?.json()).put("device", run.device?.let(NowcastMeasure::device))

  /** With ages in seconds and the days counted from the last one, never dates. */
  private fun health(radar: RadarHealth, now: Long, letter: (String) -> String): JSONObject {
    fun age(at: Long) = ((now - at) / 1_000).takeIf { at > 0 }
    return JSONObject().put("radar", letter(radar.radar)).put("imageAge", age(radar.publishedAt)).put("imageLag", ((radar.appearedAt - radar.publishedAt) / 1_000).takeIf { radar.appearedAt > 0 })
      .put("takenAge", age(radar.takenAt)).put("lags", JSONArray(radar.lags)).put("availability", radar.availability()).put("barren", radar.barren)
      .put("error", radar.lastError?.name).put("code", radar.lastCode).put("errorAge", age(radar.lastErrorAt))
      .put("days", JSONArray(radar.days.reversed().map { day -> with(RadarHealth) { day.json() } }))
  }

  private fun episode(episode: NowcastEpisode, letter: (String) -> String): JSONObject {
    val start = episode.frames.first().at
    fun rel(at: Long) = (at - start) / 1_000
    fun given(all: List<NowcastReplay.Given>) = JSONArray(all.map { JSONObject().put("at", rel(it.at)).put("start", rel(it.startAt)).put("retracted", it.retracted) })
    return JSONObject().put("until", rel(episode.until)).put("countsFrom", rel(maxOf(episode.since, start))).put("radarIdle", episode.radarIdle)
      .put("said", JSONArray(episode.said.map { JSONObject().put("at", rel(it.at)).put("rained", it.rained) }))
      .put("rains", JSONArray(NowcastReplay.rains(episode).map { JSONObject().put("from", rel(it.from)).put("until", rel(it.until)).put("by", it.by.name).put("startBy", it.start.name).put("km", it.km) }))
      .put("given", given(NowcastReplay.given(episode)))
      .put("rules", JSONObject().also { all -> NowcastRule.entries.forEach { all.put(it.name, given(NowcastReplay.run(episode, it))) } })
      .put("checks", JSONArray(episode.frames.map { frame(it, episode.frames.first(), ::rel, letter) }))
  }

  private fun frame(frame: NowcastFrame, first: NowcastFrame, rel: (Long) -> Long, letter: (String) -> String) = JSONObject()
    .put("at", rel(frame.at)).put("home", frame.home).put("approximate", frame.approximate)
    // How far from the beginning, and not towards where.
    .put("movedKm", hypot(frame.east - first.east, frame.north - first.north).roundToInt())
    .put("rain", JSONArray(stretches(frame.slots).map { (from, until, rate) -> JSONArray().put(rel(from)).put(rel(until)).put(rate ?: JSONObject.NULL) }))
    .put("snapshot", frame.snapshot?.let { rel(it * 1_000) })
    .put("around", frame.around?.let { JSONObject().put("count", it.count).put("answers", it.answers).put("agree", JSONArray(it.agree)) })
    .put("radar", frame.radar?.let { note -> JSONObject().put("radar", note.radar?.let(letter)).put("view", note.view.name).put("start", rel(note.startAt).takeIf { note.startAt > 0 })
      .put("image", rel(note.frameAt).takeIf { note.frameAt > 0 }).put("gap", note.gap?.name).put("error", note.error?.name).put("quality", note.quality.name)
      .put("learned", note.learned).put("east", note.east).put("south", note.south).put("sparse", note.sparse)
      .put("until", rel(note.validUntil).takeIf { note.view != RadarNote.View.NONE })
      .put("neighbors", note.neighbors?.let { wide -> JSONObject().put("view", wide.view.name).put("start", rel(wide.startAt).takeIf { wide.startAt > 0 }).put("quality", wide.quality.name).put("known", wide.known) }) })
    .put("cells", when (val cells = frame.cells) { null -> null; is RadarCells.Outlook.Arrival -> JSONObject().put("start", rel(cells.startAt)).put("trend", cells.trend.name)
      RadarCells.Outlook.Dry -> JSONObject().put("dry", true); RadarCells.Outlook.Unknown -> JSONObject() })
    .put("station", frame.station?.let { JSONObject().put("at", rel(it.at)).put("wet", it.wet).put("km", it.km) })
    .put("percent", frame.percent).put("warning", frame.warning)
    .put("hourly", JSONArray(frame.hourly.entries.sortedBy { it.key }.map { JSONArray().put(rel(it.key)).put(it.value) }))
    .put("error", frame.error?.name)
    .put("decided", frame.decided?.let { said -> JSONObject().put("notice", said.notice?.let(rel)).put("reason", said.reason?.name).put("retracted", said.retracted).put("missed", said.missed)
      .put("radarOnly", said.radarOnly).put("confidence", said.confidence?.name) })
    .put("cut", frame.cut)

  /** The minutes in a row that say the same, as one. */
  private fun stretches(slots: List<NowcastSlot>): List<Triple<Long, Long, Double?>> = slots.sortedBy { it.beginMillis }.fold(ArrayList()) { all, slot ->
    val last = all.lastOrNull()
    if (last != null && last.second == slot.beginMillis && last.third == slot.rate) all[all.lastIndex] = last.copy(second = slot.endMillis)
      else all += Triple(slot.beginMillis, slot.endMillis, slot.rate)
    all
  }
}
