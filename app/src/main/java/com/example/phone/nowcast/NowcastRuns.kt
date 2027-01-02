package com.example.phone.nowcast

import com.example.phone.DurableFiles
import com.example.phone.ProviderHttp
import com.example.phone.Punctuality
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * One run of «Lluvia inminente», measured (1.125.0): when it was due, when Android delivered it, what each source took and
 * said, and how the phone was. Nothing decides with it. It has no key, no place and no name of a radar; the times are kept
 * as dates only in the phone ([NowcastExport]). Everything after [startedAt] is in milliseconds from it.
 */
data class NowcastRun(
  val startedAt: Long,
  val trigger: Trigger,
  /** What the alarm's intent said when it was armed: when it was set for, and when the work had really been due. Null: it was not an alarm, or it was armed by an older version. */
  val plannedAt: Long? = null,
  val dueAt: Long? = null,
  val armed: Arm? = null,
  val exact: Boolean? = null,
  /** When the BroadcastReceiver got it. */
  val receivedAt: Long? = null,
  /** From there to the beginning of the work. */
  val waited: Long? = null,
  /** From the start of the phone and of the process to the beginning of the work. */
  val bootAge: Long? = null,
  val processAge: Long? = null,
  val place: Place? = null,
  val placeTook: Long? = null,
  val sources: List<Source> = emptyList(),
  /** What the check decided was already on disk. */
  val saved: Long? = null,
  /** Null: the process ended on the way. */
  val ended: Long? = null,
  val end: End? = null,
  val fault: NowcastFault? = null,
  val device: Device? = null,
  /** The sources had only what Android gives an alarm while the phone sleeps ([NowcastWindow]). */
  val windowed: Boolean = false,
) {
  /** [JOB]: the JobScheduler, after a failure. [LEGACY]: what 1.124.0 and before kept, whose [dueAt] was worked out when it ran. */
  enum class Trigger(val monitor: Boolean = true) { ALARM, JOB, OTHER, MANUAL(false), LEGACY }
  /** Who set the alarm: the run before, the start of the process, a boot or a clock change, the network that came back, or a screen. */
  enum class Arm { RUN, START, SYSTEM, NETWORK, SCREEN }
  enum class Place { PHONE, HOME, NONE }
  /** [CUT]: its time was over. [BUSY]: another one was already running, and nothing was done. */
  enum class End { ASKED, RADAR, NOT_DUE, FAILED, CUT, BUSY }
  enum class Kind { RAINBOW, SNAPSHOT, RADAR, AROUND, SIGNALS, STATION }
  /**
   * [CURRENT]: it answered with data known to be current, and no other counts as such (1.126.0). [OLD]: with data too old. [UNDATED]: nobody knows from when.
   * [UNUSABLE]: something came, and it says nothing of the weather. [EMPTY]: it said nothing and did not say why. [CANCELLED]: Insto stopped asking, which is
   * no failure of the source. [SKIPPED]: nobody asked it, on purpose.
   */
  enum class Outcome(val answered: Boolean = false, val tried: Boolean = true) { CURRENT(true), OLD(true), UNDATED(true), UNUSABLE, EMPTY, FAILED, CANCELLED(tried = false), SKIPPED(tried = false) }

  /** [took] and [outcome]: null while it is still being asked. [dataAt]: the time of its data. [why]: the name of the gap, of the limit or of the error. */
  data class Source(val kind: Kind, val from: Long, val took: Long? = null, val outcome: Outcome? = null, val fault: NowcastFault? = null, val dataAt: Long? = null, val why: String? = null,
    /** The same data as the check before: apart from [outcome], because it may still be current. */
    val repeated: Boolean = false) {
    val until: Long? get() = took?.let { from + it }
  }

  /** How the phone was when it began. Null for what Android did not say. */
  data class Device(val idle: Boolean? = null, val lightIdle: Boolean? = null, val screen: Boolean? = null, val saver: Boolean? = null, val network: Network? = null, val validated: Boolean? = null,
    val exempt: Boolean? = null, val restricted: Boolean? = null, val bucket: Int? = null, val exactAllowed: Boolean? = null) {
    /** Android holds the work and the network, except for what an alarm allowed while idle gives. */
    val asleep: Boolean get() = (idle == true || lightIdle == true) && exempt != true
  }
  enum class Network { NONE, WIFI, MOBILE, OTHER }

  /** From when the work was due to when Android delivered it: the alarm set again too late ([rearmed]) and the alarm itself ([firing]). */
  val late: Long? get() = dueAt?.let { ((receivedAt ?: startedAt) - it).coerceAtLeast(0) }
  val rearmed: Long? get() = if (dueAt != null && plannedAt != null) (plannedAt - dueAt).coerceAtLeast(0) else null
  val firing: Long? get() = if (plannedAt != null && receivedAt != null) (receivedAt - plannedAt).coerceAtLeast(0) else null
  fun source(kind: Kind): Source? = sources.lastOrNull { it.kind == kind }
  /** Whether [source] ended while the alarm still had Android's permission; null when it did not end or it was no alarm. */
  fun inside(source: Source): Boolean? = if (receivedAt == null) null else source.until?.let { it + (waited ?: 0L) <= NowcastWindow.MILLIS }
  val savedInside: Boolean? get() = if (receivedAt == null) null else saved?.let { it + (waited ?: 0L) <= NowcastWindow.MILLIS }

  fun json(): JSONObject = JSONObject().put("at", startedAt).put("trigger", trigger.name).put("planned", plannedAt).put("due", dueAt).put("armed", armed?.name).put("exact", exact)
    .put("received", receivedAt).put("waited", waited).put("boot", bootAge).put("process", processAge).put("place", place?.name).put("placeTook", placeTook)
    .put("sources", JSONArray(sources.map { JSONObject().put("kind", it.kind.name).put("from", it.from).put("took", it.took).put("outcome", it.outcome?.name).put("fault", it.fault?.json()).put("data", it.dataAt).put("why", it.why).put("repeated", it.repeated.takeIf { said -> said }) }))
    .put("saved", saved).put("ended", ended).put("end", end?.name).put("fault", fault?.json()).put("windowed", windowed)
    .put("device", device?.let { JSONObject().put("idle", it.idle).put("light", it.lightIdle).put("screen", it.screen).put("saver", it.saver).put("network", it.network?.name).put("validated", it.validated)
      .put("exempt", it.exempt).put("restricted", it.restricted).put("bucket", it.bucket).put("exact", it.exactAllowed) })

  companion object {
    fun of(o: JSONObject): NowcastRun? {
      fun JSONObject.time(key: String) = if (has(key)) getLong(key) else null
      fun JSONObject.flag(key: String) = if (has(key)) getBoolean(key) else null
      fun JSONObject.fault() = optJSONObject("fault")?.let(NowcastFault::of)
      return NowcastRun(o.getLong("at"), o.one<Trigger>("trigger") ?: return null, o.time("planned"), o.time("due"), o.one<Arm>("armed"), o.flag("exact"), o.time("received"), o.time("waited"),
        o.time("boot"), o.time("process"), o.one<Place>("place"), o.time("placeTook"),
        o.optJSONArray("sources")?.let { all -> List(all.length()) { all.getJSONObject(it) } }.orEmpty().mapNotNull { one ->
          one.one<Kind>("kind")?.let { Source(it, one.getLong("from"), one.time("took"), one.one<Outcome>("outcome"), one.fault(), one.time("data"), if (one.has("why")) one.getString("why") else null, one.optBoolean("repeated")) } },
        o.time("saved"), o.time("ended"), o.one<End>("end"), o.fault(),
        o.optJSONObject("device")?.let { Device(it.flag("idle"), it.flag("light"), it.flag("screen"), it.flag("saver"), it.one<Network>("network"), it.flag("validated"), it.flag("exempt"), it.flag("restricted"),
          if (it.has("bucket")) it.getInt("bucket") else null, it.flag("exact")) }, o.optBoolean("windowed"))
    }
    private inline fun <reified T : Enum<T>> JSONObject.one(key: String): T? = optString(key).let { name -> enumValues<T>().firstOrNull { it.name == name } }

    /** What up to 1.124.0 was all there was. */
    fun legacy(run: NowcastState.Run) = NowcastRun(run.startedAt, Trigger.LEGACY, dueAt = run.plannedAt.takeIf { it > 0 }, ended = run.endedAt?.let { (it - run.startedAt).coerceAtLeast(0) },
      end = when (run.result) {
        NowcastState.Run.Result.ASKED -> End.ASKED
        NowcastState.Run.Result.RADAR -> End.RADAR
        NowcastState.Run.Result.NOT_DUE -> End.NOT_DUE
        NowcastState.Run.Result.ERROR -> End.FAILED
        NowcastState.Run.Result.TIMEOUT -> End.CUT
        null -> null
      })
  }
}

/**
 * What one run has to work with, from when its alarm was delivered ([openedAt], on the clock of [elapsed], which never goes back): what it
 * waited in the queue is already spent (1.126.0). While the phone sleeps it is about ten seconds, with the network and the processor; after
 * that Android may take both away. Awake, [millis] is what the whole run is given.
 */
internal class NowcastWindow(private val openedAt: Long, private val millis: Long = MILLIS, private val elapsed: () -> Long) {
  /** What is left for the sources, apart from what saving takes. */
  fun left(): Long = (millis - SAVES - (elapsed() - openedAt)).coerceAtLeast(0)
  /** What [wanted] becomes here: never more than what is left. 0 when that is less than [least], with which it is not worth trying. */
  fun room(wanted: Long, least: Long): Long = minOf(left(), wanted).takeIf { it >= minOf(least, wanted) } ?: 0L

  companion object {
    const val MILLIS = 10_000L
    const val SAVES = 1_000L
    /** Why a source was not asked, or was left before it answered: the run had no more time. It is not its failure. */
    const val NO_TIME = "NO_TIME"
  }
}

/** Writes down one run while it happens. Its sources run at the same time: every call may come from another thread. */
internal class NowcastTrace(first: NowcastRun, private val elapsed: () -> Long) {
  private val began = elapsed()
  private var run = first
  private val exchanges = HashMap<NowcastRun.Kind, ProviderHttp.Exchange>()
  private fun since() = (elapsed() - began).coerceAtLeast(0)
  @get:Synchronized val now: NowcastRun get() = run
  /** Nothing else is written once it ended: what arrives later is of nobody. */
  private fun write(change: (NowcastRun) -> NowcastRun) { if (run.ended == null) run = change(run) }

  @Synchronized fun at(now: Long, device: NowcastRun.Device, windowed: Boolean) = write { it.copy(startedAt = now, device = device, windowed = windowed) }
  @Synchronized fun asks(kind: NowcastRun.Kind, exchange: ProviderHttp.Exchange? = null) = write { run ->
    exchange?.let { exchanges[kind] = it }
    run.copy(sources = run.sources + NowcastRun.Source(kind, since()))
  }
  @Synchronized fun heard(kind: NowcastRun.Kind, outcome: NowcastRun.Outcome, fault: NowcastFault? = null, dataAt: Long? = null, why: String? = null) = write { run ->
    val at = run.sources.indexOfLast { it.kind == kind && it.took == null }
    if (at < 0) run else run.copy(sources = run.sources.mapIndexed { i, source -> if (i != at) source else source.copy(took = since() - source.from, outcome = outcome, fault = fault, dataAt = dataAt, why = why) })
  }
  @Synchronized fun skipped(kind: NowcastRun.Kind, why: String) = write { it.copy(sources = it.sources.filterNot { one -> one.kind == kind && one.took == null } + NowcastRun.Source(kind, since(), 0L, NowcastRun.Outcome.SKIPPED, NowcastFault(NowcastCause.SKIPPED), why = why)) }
  /** What an answer that came turned out to be worth (1.126.0): that it arrived says nothing of its data. */
  @Synchronized fun judged(kind: NowcastRun.Kind, outcome: NowcastRun.Outcome, dataAt: Long?, repeated: Boolean = false) = write { run ->
    run.copy(sources = run.sources.map { if (it.kind != kind || it.outcome?.answered != true) it else it.copy(dataAt = dataAt, outcome = outcome, repeated = repeated, fault = when (outcome) {
      NowcastRun.Outcome.OLD -> NowcastFault(NowcastCause.EXPIRED)
      NowcastRun.Outcome.UNUSABLE -> NowcastFault(NowcastCause.INVALID)
      else -> it.fault
    }) })
  }
  @Synchronized fun placed(place: NowcastRun.Place) = write { it.copy(place = place, placeTook = since()) }
  @Synchronized fun saved() = write { if (it.saved == null) it.copy(saved = since()) else it }
  @Synchronized fun failed(fault: NowcastFault) = write { if (it.fault == null) it.copy(fault = fault) else it }
  /** What [kind] was waiting on when its time was over. */
  @Synchronized fun cut(kind: NowcastRun.Kind): NowcastFault = exchanges[kind]?.let(NowcastFault::cut) ?: NowcastFault(NowcastCause.REQUEST_TIMEOUT)

  /** [cut]: why the run was stopped; what was still being asked was stopped with it. */
  @Synchronized fun finish(end: NowcastRun.End, cut: NowcastCause? = null): NowcastRun {
    write { run -> run.copy(ended = since(), end = end, fault = run.fault ?: cut?.let { NowcastFault(it) }, sources = run.sources.map { source ->
      if (source.took != null) source
      else source.copy(took = since() - source.from, outcome = NowcastRun.Outcome.CANCELLED, fault = NowcastFault(cut ?: NowcastCause.CANCELLED, phase = exchanges[source.kind]?.let(NowcastFault::phase))) }) }
    return run
  }
}

/**
 * The runs of the last seven days (1.125.0), one file per day so that each run rewrites little, written whole or not at
 * all, in `noBackupFilesDir`. It is only a measurement: whoever writes it goes on when it fails.
 */
class NowcastRunStore(folder: File) {
  private val dir = File(folder, DIR)
  private fun file(day: Long) = File(dir, "$day$SUFFIX")
  private fun days(): List<Long> = dir.list().orEmpty().filter { it.endsWith(SUFFIX) }.mapNotNull { it.removeSuffix(SUFFIX).toLongOrNull() }.sorted()
  private fun decode(text: String): List<NowcastRun> = JSONArray(text).let { all -> List(all.length()) { all.getJSONObject(it) } }.mapNotNull(NowcastRun::of)
  private fun write(day: Long, runs: List<NowcastRun>) {
    dir.mkdirs()
    DurableFiles.commit(file(day), JSONArray(runs.map { it.json() }).toString().toByteArray())
  }

  /** Writes [run], in place of what was kept of it. The first time, what [before] had is brought here; there it stays as it was. */
  fun put(run: NowcastRun, now: Long, before: () -> List<NowcastState.Run> = { emptyList() }) = synchronized(DurableFiles.lockFor(dir)) {
    if (!dir.exists()) before().map(NowcastRun::legacy).filter { it.startedAt != run.startedAt }.groupBy { it.startedAt / DAY }.forEach { (day, runs) -> write(day, runs) }
    val today = run.startedAt / DAY
    write(today, (DurableFiles.readForUpdate(file(today), emptyList(), ::decode).filterNot { it.startedAt == run.startedAt && it.trigger == run.trigger && it.end != NowcastRun.End.BUSY && run.end != NowcastRun.End.BUSY } + run).takeLast(DAY_MAX))
    prune(now)
  }

  /** The oldest first. */
  fun runs(now: Long): List<NowcastRun> = synchronized(DurableFiles.lockFor(dir)) { days().flatMap { DurableFiles.readOrSetAside(file(it), emptyList(), ::decode) } }.filter { now - it.startedAt in 0..KEEP }.sortedBy { it.startedAt }

  private fun prune(now: Long) {
    // Also the copies of a file that could not be read.
    dir.listFiles().orEmpty().filter { file -> file.name.substringBefore('.').toLongOrNull()?.let { it < (now - KEEP) / DAY } == true }.forEach { it.delete() }
    var bytes = dir.listFiles().orEmpty().sumOf { it.length() }
    for (day in days().dropLast(1)) {
      if (bytes <= BYTES) break
      bytes -= file(day).length()
      file(day).delete()
    }
  }

  companion object {
    const val DIR = "rain-nowcast-runs"
    private const val SUFFIX = ".json"
    private const val DAY = 24 * 60 * NowcastRules.MINUTE
    const val KEEP = 7 * DAY
    /** Of a day, and of them all: a day of checks every ten minutes is under a third of each. */
    internal const val DAY_MAX = 400
    internal const val BYTES = 1_500_000L
  }
}

/** What the runs say of each source (1.125.0). What was skipped or stopped on purpose is no attempt, and what was asked by hand goes apart. */
internal object NowcastMeasure {
  /** [answered]: it said something of the weather; [current]: with data known to be current. */
  data class Share(val asked: Int, val answered: Int, val current: Int)
  data class Health(val attempt: NowcastRun.Source?, val attemptAt: Long, val answeredAt: Long, val dataAt: Long?, val failure: NowcastFault?, val failedAt: Long, val inRow: Int, val day: Share, val week: Share)

  private fun tries(runs: List<NowcastRun>, kind: NowcastRun.Kind, monitor: Boolean) = runs.filter { it.trigger.monitor == monitor }
    .flatMap { run -> run.sources.filter { it.kind == kind && it.outcome?.tried == true }.map { run.startedAt + it.from to it } }

  fun of(runs: List<NowcastRun>, kind: NowcastRun.Kind, now: Long, monitor: Boolean = true): Health? {
    val tries = tries(runs, kind, monitor).ifEmpty { return null }
    fun share(since: Long) = tries.filter { now - it.first <= since }.map { it.second }.let { all -> Share(all.size, all.count { it.outcome!!.answered }, all.count { it.outcome == NowcastRun.Outcome.CURRENT }) }
    val answered = tries.lastOrNull { it.second.outcome!!.answered }
    val failed = tries.lastOrNull { !it.second.outcome!!.answered }
    return Health(tries.last().second, tries.last().first, answered?.let { it.first + it.second.took!! } ?: 0L, tries.mapNotNull { it.second.dataAt }.maxOrNull(), failed?.second?.fault, failed?.first ?: 0L,
      tries.takeLastWhile { !it.second.outcome!!.answered }.size, share(24 * 60 * NowcastRules.MINUTE), share(NowcastRunStore.KEEP))
  }

  /** What the alarms took to be delivered, to begin and to work, in milliseconds. */
  class Times(val firing: Punctuality.Stats?, val rearmed: Punctuality.Stats?, val waited: Punctuality.Stats?, val worked: Punctuality.Stats?)
  fun times(runs: List<NowcastRun>): Times = runs.filter { it.trigger == NowcastRun.Trigger.ALARM }.let { all ->
    Times(Punctuality.stats(all.mapNotNull { it.firing }), Punctuality.stats(all.mapNotNull { it.rearmed }), Punctuality.stats(all.mapNotNull { it.waited }), Punctuality.stats(all.mapNotNull { it.ended })) }

  /** One that began and has had its time is not running any more. */
  fun interrupted(runs: List<NowcastRun>, now: Long) = runs.count { it.ended == null && it.trigger.monitor && now - it.startedAt > RainNowcastReceiver.WORK_MILLIS }

  /** For the technical report of the Centro de salud: ages in seconds, and no place, key or radar. */
  fun summary(runs: List<NowcastRun>, state: NowcastState, on: Boolean, code: String, now: Long): JSONObject {
    fun age(at: Long?) = at?.takeIf { it > 0 }?.let { (now - it) / 1_000 }
    fun Share.json() = JSONObject().put("asked", asked).put("answered", answered).put("current", current)
    fun health(health: Health?) = health?.let { JSONObject().put("lastTryAge", age(it.attemptAt)).put("lastTry", it.attempt?.outcome?.name).put("answeredAge", age(it.answeredAt)).put("dataAge", age(it.dataAt))
      .put("lastFailure", it.failure?.json()).put("failedAge", age(it.failedAt)).put("failuresInRow", it.inRow).put("last24h", it.day.json()).put("last7d", it.week.json()) }
    fun stats(stats: Punctuality.Stats?) = stats?.let { JSONObject().put("count", it.count).put("p50", it.p50).put("p95", it.p95).put("max", it.max) }
    val times = times(runs)
    return JSONObject().put("on", on).put("code", code).put("error", state.error?.name).put("blockedBy", state.blockedBy(now)?.name)
      .put("nextRainbowIn", state.nextCheckAt.takeIf { it > 0 }?.let { (maxOf(it, state.pausedUntil) - now) / 1_000 }).put("nextRadarIn", state.radarCheckAt.takeIf { it > 0 }?.let { (it - now) / 1_000 })
      .put("rainbow", health(of(runs, NowcastRun.Kind.RAINBOW, now))).put("radar", health(of(runs, NowcastRun.Kind.RADAR, now))).put("byHand", health(of(runs, NowcastRun.Kind.RAINBOW, now, monitor = false)))
      .put("runs", JSONObject().put("kept", runs.count { it.trigger.monitor }).put("interrupted", interrupted(runs, now)).also { all ->
        runs.filter { it.trigger.monitor }.groupingBy { it.end }.eachCount().forEach { (end, n) -> if (end != null) all.put(end.name, n) } })
      .put("millis", JSONObject().put("rearmed", stats(times.rearmed)).put("firing", stats(times.firing)).put("waited", stats(times.waited)).put("worked", stats(times.worked)))
      .put("device", runs.lastOrNull { it.device != null }?.device?.let(::device))
  }

  fun device(device: NowcastRun.Device): JSONObject = JSONObject().put("idle", device.idle).put("lightIdle", device.lightIdle).put("screenOn", device.screen).put("batterySaver", device.saver)
    .put("network", device.network?.name).put("validated", device.validated).put("batteryExempt", device.exempt).put("backgroundRestricted", device.restricted).put("standbyBucket", device.bucket).put("exactAllowed", device.exactAllowed)
}
