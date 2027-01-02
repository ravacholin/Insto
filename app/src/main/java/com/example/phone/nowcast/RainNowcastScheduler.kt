package com.example.phone.nowcast

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.example.assist.AssistActivity
import com.example.phone.DurableFiles
import com.example.phone.JobIds
import com.example.phone.LocalCounters
import com.example.phone.LocalCountersStore
import com.example.phone.ProviderHttp
import com.example.phone.Punctuality
import com.example.phone.SceneRunner
import com.example.phone.SwallowedFailures
import com.example.phone.WorkerThreadAwait
import com.example.phone.internetValidated
import com.example.phone.weather.AlertCheck
import com.example.phone.weather.AndroidWeatherLocation
import com.example.phone.weather.DeviceWeatherQueries
import com.example.phone.weather.HourlyRain
import com.example.phone.weather.SmnAlert
import com.example.phone.weather.PlaceClock
import com.example.phone.weather.SmnAlertText
import com.example.phone.weather.SmnAlerts
import com.example.phone.weather.SmnWeatherService
import com.example.phone.weather.WeatherFix
import com.example.phone.weather.WeatherFixResolver
import com.example.phone.weather.WeatherLocationPolicy
import com.example.phone.weather.WeatherPoint
import com.example.runCatchingCancellable
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** «Lluvia inminente (prueba)» (1.107.0): its switches, in the preferences of the proactive suggestions, and its key. */
class RainNowcastSettings(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences("proactive", Context.MODE_PRIVATE)
  private val keys = GroqKeyStore(app, "rainbow")

  fun keyStatus(): StoredKey.Status = readStatus(keys)
  internal fun key(): String? = readKey(keys)?.takeIf { it.isNotBlank() }
  internal fun saveKey(value: String) = keys.save(value.trim())
  internal fun clearKey() = keys.clear()

  internal fun switched(): Boolean = prefs.getBoolean(ON, false)
  /** Only the switch (1.126.0): the key says whether Rainbow can be asked, and without it the radar works alone. */
  fun on(): Boolean = switched()
  /** Reads the key from disk: off the main thread. */
  internal fun keyed(): Boolean = key() != null
  internal fun setOn(on: Boolean) = prefs.edit { putBoolean(ON, on) }

  fun hours(): NowcastHours = NowcastHours().let { default ->
    NowcastHours(prefs.getInt(FROM, default.from).coerceIn(0, 24 * 60 - 1), prefs.getInt(UNTIL, default.until).coerceIn(0, 24 * 60 - 1))
  }
  internal fun setHours(hours: NowcastHours) = prefs.edit { putInt(FROM, hours.from).putInt(UNTIL, hours.until) }

  /** «No avisar durante una escena», on by default. */
  fun quietInScene(): Boolean = prefs.getBoolean(SCENE, true)
  fun setQuietInScene(on: Boolean) = prefs.edit { putBoolean(SCENE, on) }

  /** «Usar el radar para confirmar», off by default: until then the radar only records. */
  fun radarConfirms(): Boolean = prefs.getBoolean(RADAR, false)
  fun setRadarConfirms(on: Boolean) = prefs.edit { putBoolean(RADAR, on) }

  /** «Avisar también solo con el radar (experimental)» (1.118.0), off by default. */
  fun radarAlerts(): Boolean = prefs.getBoolean(RADAR_ALERTS, false)
  fun setRadarAlerts(on: Boolean) = prefs.edit { putBoolean(RADAR_ALERTS, on) }

  /** «Avisar cuando esté por parar» (1.120.0), off by default. */
  fun stopAlerts(): Boolean = prefs.getBoolean(STOP_ALERTS, false)
  internal fun setStopAlerts(on: Boolean) = prefs.edit { putBoolean(STOP_ALERTS, on) }

  companion object {
    /** Tests replace it: there is no Android Keystore there. */
    internal var readKey: (GroqKeyStore) -> String? = GroqKeyStore::readValue
    internal var readStatus: (GroqKeyStore) -> StoredKey.Status = { it.read().status }
    const val ON = "nowcast"
    const val FROM = "nowcast.from"
    const val UNTIL = "nowcast.until"
    const val SCENE = "nowcast.quiet_in_scene"
    const val RADAR = "nowcast.radar_confirms"
    const val RADAR_ALERTS = "nowcast.radar_alerts"
    const val STOP_ALERTS = "nowcast.stop_alerts"
  }
}

/**
 * The Android side of «Lluvia inminente (prueba)» (1.107.0), apart from [com.example.phone.ProactiveScheduler]: one
 * alarm, one receiver and files of its own. Each alarm asks [RainNowcastSource] and [SinarameRadar] about where the phone
 * is, applies [NowcastRules] and arms the next one; nothing stays running in between. Each source has its own next moment
 * and the alarm goes to the nearest (1.119.0): what stops Rainbow, its key, its limits or its failures, stops only Rainbow. A notice is saved as still to be
 * posted, posted, and saved with how that went: when the process dies on the way, or Android does not take it, [recover]
 * posts it later if its rain has not come, and never twice (1.118.0).
 */
object RainNowcastScheduler {
  const val ACTION_TICK = "com.example.phone.RAIN_NOWCAST_TICK"
  const val ACTION_ANSWER = "com.example.phone.RAIN_NOWCAST_ANSWER"
  const val EXTRA_ID = "nowcast.id"
  const val EXTRA_ANSWER = "nowcast.answer"
  private const val EXPORT_DIR = "rain_export"
  const val STATE_FILE = "rain-nowcast-state.json"
  const val LOG_FILE = "rain-nowcast-log.json"
  const val ACTION_EXAMPLE = "com.example.phone.RAIN_NOWCAST_EXAMPLE"
  const val NOTICE_CHANNEL = RainNoticeChannel.ID
  const val QUESTION_CHANNEL = "insto_rain_nowcast_question"
  const val NOTICE_NOTIFICATION = 47_001
  const val QUESTION_NOTIFICATION = 47_002
  const val EXAMPLE_NOTIFICATION = 47_003
  const val STOP_NOTIFICATION = 47_004
  const val STOP_CHANNEL = RainStopChannel.ID
  const val STOP_CHANNEL_NAME = RainStopChannel.NAME
  /** The tap is on the notice of a rain about to stop. */
  const val EXTRA_STOP = "nowcast.stop"
  const val ACTION_DISMISSED = "com.example.phone.RAIN_NOWCAST_DISMISSED"
  private const val REQUEST_DISMISSED = 4_741
  private const val EXTRA_WORDS = "com.example.nowcast.words"
  /** What is kept of a run for saving after the shadow, and the least it is worth trying with. */
  private const val SHADOW_SAVES = 1_500L
  private const val SHADOW_LEAST = 300L
  private const val REQUEST_TICK = 4_701
  private const val REQUEST_OPEN = 4_711
  private const val REQUEST_OPEN_STOP = 4_712
  private const val REQUEST_ANSWER = 4_721
  private const val REQUEST_EXAMPLE = 4_731
  private const val EXAMPLE_LIFE = NowcastRules.MINUTE
  private const val EXAMPLE_STEP = 7_000L
  private const val EXAMPLE_AHEAD = 15 * NowcastRules.MINUTE
  /** The other two sources only set the pace: they never hold the check. */
  private const val SIGNALS_MILLIS = 6_000L
  /**
   * The parts of an alarm that wait for each other, within [RainNowcastReceiver.WORK_MILLIS]: the position (the limit of
   * [WeatherLocationPolicy]), Rainbow's answer and the points around.
   */
  internal const val ASK_MILLIS = 7_000L
  internal const val AROUND_MILLIS = 3_000L
  /** In what is left of a run ([NowcastWindow]): the least worth giving to a source, which without it is not asked. */
  private const val LEAST_MILLIS = 800L
  /** With less than this a source that did not answer was cut by Insto (1.126.0); with it, it is the one that took too long. */
  private const val FAIR_MILLIS = 3_500L
  /** What the radar and the secondary sources are waited for once Rainbow answered: what it said is saved first, and they are added when they arrive. */
  private const val SIGNALS_GRACE = 1_000L
  /** When the alarm that fired had really been due, and who set it. */
  private const val EXTRA_DUE = "com.example.nowcast.DUE"
  private const val EXTRA_ARMED = "com.example.nowcast.ARMED"
  /** A question waits this long for the source, and its answer serves the next one for this long. */
  private const val QUESTION_MILLIS = 6_000L
  private const val QUESTION_KEPT = 5 * NowcastRules.MINUTE
  /** A search of the radar just made serves whoever asks again; for longer, only what it said. */
  private const val SOUGHT_SHARED = 20_000L
  private const val SOUGHT_KEPT = 15 * NowcastRules.MINUTE
  /** The forecast of a notice serves whoever taps it for this long. */
  private const val NOTICE_KEPT = 10 * NowcastRules.MINUTE
  /** With fewer answers a percentage says nothing. */
  private const val SCORE_MIN = 10

  /** Tests replace these. */
  internal var clock: () -> Long = System::currentTimeMillis
  internal var sourceFor: (Context) -> RainNowcastSource = { app -> RainbowNowcast(RainNowcastSettings(app)::key) }

  internal var signalsFor: suspend (NowcastPlace) -> Signals = ::signals
  /** The radar around a place. The last argument runs what it writes, or not when the feature was turned off meanwhile. */
  internal var radarFor: suspend (Context, NowcastPlace, attentive: Boolean, save: (() -> Unit) -> Boolean) -> RadarNote? = { app, place, attentive, save ->
    sinarame(app, SinarameRadar.Patience.ALARM.let { usual -> window?.let { usual.within(it.left()) } ?: usual }, save).look(place.point, attentive, clock())
  }

  /** The same for a question (1.124.0), which has more time and asks for all there is. */
  internal var soughtFor: suspend (Context, WeatherPoint, save: (() -> Unit) -> Boolean) -> RadarNote? = { app, point, save ->
    sinarame(app, SinarameRadar.Patience.QUESTION, save).look(point, attentive = true, clock())
  }

  private fun sinarame(app: Context, patience: SinarameRadar.Patience, save: (() -> Unit) -> Boolean) = SinarameRadar(app.noBackupFilesDir, save,
    report = { report ->
      if (report.arrived.isNotEmpty()) count(app, LocalCounters.Key.NOWCAST_RADAR, report.arrived.size)
      runCatching { update(app) { it.reported(report, today(clock()), meteredFor(app)) } }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    },
    known = { radar -> state(app).health(radar) }, spent = { meteredFor(app) && state(app).metered(today(clock())) >= RadarHealth.METERED_DAY }, patience = patience)

  internal var meteredFor: (Context) -> Boolean = { app -> app.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered == true }

  /** The storm cores in the images already downloaded, for the shadow. */
  internal var cellsFor: suspend (Context, radar: String, WeatherPoint, now: Long) -> RadarCells.Outlook = { app, radar, point, now ->
    SinarameRadar(app.noBackupFilesDir, { false }).cells(radar, point, now) }
  internal var elapsed: () -> Long = SystemClock::elapsedRealtime
  /** How the phone is, for the record of each run and for [NowcastWindow]. */
  internal var deviceFor: (Context) -> NowcastRun.Device = ::device

  /** What the card shows of the radar around [point], with the images already here (1.120.0). Null: the feature was never set up. */
  suspend fun picture(context: Context, point: WeatherPoint): RadarPicture.Look? = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val settings = RainNowcastSettings(app)
    if (!settings.on()) return@withContext RadarPicture.Look.Nothing(RadarPicture.OFF).takeIf { settings.keyStatus() == StoredKey.Status.PRESENT }
    SinarameRadar(app.noBackupFilesDir, { false }).picture(point, latest(app, point), clock())
  }

  /** The last thing a radar said around [point], in a check or for a question. */
  private fun latest(app: Context, point: WeatherPoint): RadarNote? =
    listOfNotNull(NowcastText.about(state(app), point), sought(point)).maxByOrNull { it.at }

  // ---- The radar of a question (1.124.0) ---------------------------------------------------------------------------------

  /**
   * An answer already on screen, seen again with the radar (1.126.0). With [wait], once its search ends. It asks nothing of Rainbow nor of
   * Open-Meteo, whose chances are [hourly], and touches neither the monitoring, its notices nor its log. Null with the feature off.
   */
  internal suspend fun sighted(context: Context, point: WeatherPoint, minutes: RainOutlook.Minutes?, hourly: Map<Long, Int>, wait: Boolean): RainSighted? = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    if (!RainNowcastSettings(app).on()) return@withContext null
    if (wait) (ongoing(point) ?: seek(app, point))?.await()
    val place = NowcastPlace.of(point, home = false)
    val now = clock()
    val note = latest(app, place.point)
    val sight = RainSight.of(note, now, zone())
    RainSighted(now, minutes?.let { NowcastText.doubted(it, note, now).copy(radar = sight?.text, trust = NowcastQuestion.trust(it, state(app), place, now, note, hourly)) }, sight)
  }
  private fun ongoing(point: WeatherPoint) = synchronized(searches) { searches.lastOrNull { it.generation == generation.get() && it.point.distanceTo(point) <= NowcastRules.CONFIRM_KM && clock() - it.at in 0..SOUGHT_KEPT }?.note }

  /** One search of the radar for a question: whoever asks about the same place meanwhile, or soon after, shares it. */
  private class Search(val point: WeatherPoint, val at: Long, val generation: Long, val note: Deferred<RadarNote?>)
  private val searches = ArrayList<Search>()
  private val searching = CoroutineScope(SupervisorJob() + Dispatchers.IO)
  private fun sought(point: WeatherPoint): RadarNote? = synchronized(searches) { searches.filter { it.generation == generation.get() && it.point.distanceTo(point) <= NowcastRules.CONFIRM_KM && it.note.isCompleted } }
    .mapNotNull { @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class) runCatching { it.note.getCompleted() }.getOrNull() }.maxByOrNull { it.at }

  /**
   * Looks for the newest images of the radar around [point] because the person asked, whatever the hours of the notices: those only
   * say when it asks by itself. It waits for nothing and holds nobody; what it finds stays with the images of the checks, and
   * touches neither their pace nor the notices. Null with the feature off.
   */
  fun seek(context: Context, point: WeatherPoint): Deferred<RadarNote?>? {
    val app = context.applicationContext
    if (!RainNowcastSettings(app).on()) return null
    val now = clock()
    return synchronized(searches) {
      val asked = turn()
      searches.removeAll { now - it.at !in 0..SOUGHT_KEPT || it.generation != asked.general }
      searches.firstOrNull { it.point.distanceTo(point) <= NowcastRules.CONFIRM_KM && (!it.note.isCompleted || now - it.at <= SOUGHT_SHARED) }?.note
        ?: searching.async {
          runCatchingCancellable { soughtFor(app, point) { write -> synchronized(lock) { wanted(app, asked).also { if (it) write() } } } }
            .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull()
        }.also { searches += Search(point, now, asked.general, it) }
    }
  }

  /**
   * What the card shows of the radar while it is looked for: the recent image already here, or that it is being looked for, and then what
   * there is at the end. While the card stays on screen its age goes on, and it leaves when it is too old.
   */
  fun pictures(context: Context, point: WeatherPoint): Flow<RadarPicture.Look?> = flow {
    val app = context.applicationContext
    val search = withContext(Dispatchers.IO) { seek(app, point) } ?: return@flow emit(picture(app, point))
    if (!search.isCompleted) emit(picture(app, point) as? RadarPicture.Look.Seen ?: RadarPicture.Look.Nothing(RadarPicture.SEARCHING))
    search.await()
    var look = picture(app, point).also { emit(it) }
    while (look is RadarPicture.Look.Seen) {
      delay(NowcastRules.MINUTE)
      look = (look as RadarPicture.Look.Seen).picture.let { seen -> seen.at(clock())?.let { RadarPicture.Look.Seen(it) } ?: RadarPicture.Look.Nothing(RadarPicture.old(seen.radar)) }
      emit(look)
    }
  }

  /** Hands the notice to Android. */
  internal var publisher: (NotificationManager, Notification) -> Unit = { manager, notice -> manager.notify(NOTICE_NOTIFICATION, notice) }

  /** The last position Android knows, without asking for another. */
  internal var fixFor: (Context) -> WeatherFix? = { app -> AndroidWeatherLocation(app).last() }

  /** Whether it rained at the SMN's station nearest to a point. */
  internal var stationFor: suspend (Context, WeatherPoint) -> StationRain? = { app, point -> DeviceWeatherQueries.of(app).stationRain(point) }

  private val lock = Any()
  private val running = AtomicBoolean(false)
  /** Changes when the feature is turned on or off: whatever was asked before that is dropped. */
  private val generation = AtomicLong()
  /** Changes with Rainbow's key (1.126.0): only what Rainbow was asked before that is dropped. */
  private val keyTurn = AtomicLong()
  /** When something was asked, on both counts. */
  private class Turn(val general: Long, val key: Long)
  private fun turn() = Turn(generation.get(), keyTurn.get())
  /** What Android gives the run under way, when the phone sleeps. Null: there is no such limit. */
  /** What is left for the sources of this run, and for all of it: the same, unless the phone sleeps. */
  @Volatile private var window: NowcastWindow? = null
  @Volatile private var whole: NowcastWindow? = null
  /** Internet came back while a run was under way: whether it changes anything is only known at its end. */
  private val backMeanwhile = AtomicBoolean(false)

  // ---- State -------------------------------------------------------------------------------------------------------

  private fun stateFile(app: Context) = File(app.noBackupFilesDir, STATE_FILE)
  private fun logFile(app: Context) = File(app.noBackupFilesDir, LOG_FILE)

  fun state(context: Context): NowcastState = synchronized(lock) {
    DurableFiles.readOrSetAside(stateFile(context), NowcastState()) { NowcastState.decode(it) }
  }

  fun log(context: Context): NowcastLog = synchronized(lock) {
    DurableFiles.readOrSetAside(logFile(context), NowcastLog()) { NowcastLog.decode(it) }
  }

  /** Throws when it cannot be saved: whoever asks then neither spends a request nor notifies. */
  private fun update(app: Context, change: (NowcastState) -> NowcastState): NowcastState = synchronized(lock) {
    val before = DurableFiles.readForUpdate(stateFile(app), NowcastState()) { NowcastState.decode(it) }
    change(before).also { if (it != before) DurableFiles.writeAtomically(stateFile(app), it.encode()) }
  }

  private fun updateLog(app: Context, change: (NowcastLog) -> NowcastLog): NowcastLog = synchronized(lock) {
    val before = DurableFiles.readForUpdate(logFile(app), NowcastLog()) { NowcastLog.decode(it) }
    change(before).also { if (it != before) DurableFiles.writeAtomically(logFile(app), it.encode()) }
  }

  // ---- The record of the runs (1.125.0) ----------------------------------------------------------------------------------

  private fun store(app: Context) = NowcastRunStore(app.noBackupFilesDir)
  /** What the last days of runs say, the oldest first. */
  fun runs(context: Context): List<NowcastRun> = store(context.applicationContext).runs(clock())
  /** It is only a measurement: failing to keep it stops nothing. */
  private fun keep(app: Context, run: NowcastRun) {
    runCatching { store(app).put(run, clock()) { state(app).runs } }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
  }

  private fun device(app: Context): NowcastRun.Device {
    val restrictions = Punctuality.restrictions(app)
    val power = app.getSystemService(android.os.PowerManager::class.java)
    val (network, validated) = network(app)
    return NowcastRun.Device(idle = runCatching { power?.isDeviceIdleMode }.getOrNull(), lightIdle = runCatching { power?.isDeviceLightIdleMode }.getOrNull(), screen = runCatching { power?.isInteractive }.getOrNull(),
      saver = runCatching { power?.isPowerSaveMode }.getOrNull(), network = network, validated = validated, exempt = restrictions.ignoringBatteryOptimizations, restricted = restrictions.backgroundRestricted,
      bucket = restrictions.standbyBucket, exactAllowed = restrictions.canScheduleExactAlarms)
  }

  /** The network Insto can use now; while the phone sleeps, Android says there is none also when it only holds it. */
  private fun network(app: Context): Pair<NowcastRun.Network?, Boolean?> = runCatching {
    val manager = requireNotNull(app.getSystemService(ConnectivityManager::class.java))
    val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return@runCatching NowcastRun.Network.NONE to false
    when {
      capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_WIFI) -> NowcastRun.Network.WIFI
      capabilities.hasTransport(android.net.NetworkCapabilities.TRANSPORT_CELLULAR) -> NowcastRun.Network.MOBILE
      else -> NowcastRun.Network.OTHER
    } to capabilities.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED)
  }.getOrDefault(null to null)
  private fun NowcastFault.explained(app: Context): NowcastFault = deviceFor(app).let { on(it.network?.let { network -> network != NowcastRun.Network.NONE }, it.validated) }

  /** A request made by hand: kept apart from what the alarms do. */
  private fun byHand() = NowcastTrace(NowcastRun(clock(), NowcastRun.Trigger.MANUAL), elapsed)

  private fun zone(): ZoneId = ZoneId.systemDefault()
  private fun today(now: Long) = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate()

  private fun count(app: Context, key: LocalCounters.Key, amount: Int = 1) {
    LocalCounters.add(key, amount.toLong())
    runCatching { LocalCountersStore(app).flush() }
  }

  // ---- What the settings do (off the main thread) --------------------------------------------------------------------

  /** Turns it on or off, with a key of Rainbow or without one (1.126.0). Off cancels the alarm and what is on screen. */
  fun setOn(context: Context, on: Boolean): Boolean {
    val app = context.applicationContext
    val settings = RainNowcastSettings(app)
    synchronized(lock) {
      generation.incrementAndGet()
      settings.setOn(on)
      if (!on) stop(app)
    }
    if (on) rearm(app)
    return true
  }

  fun setHours(context: Context, hours: NowcastHours) {
    val app = context.applicationContext
    RainNowcastSettings(app).setHours(hours)
    rearm(app)
  }

  fun setStopAlerts(context: Context, on: Boolean) {
    val app = context.applicationContext
    synchronized(lock) {
      RainNowcastSettings(app).setStopAlerts(on)
      if (!on) cancelStop(app)
    }
  }

  /** Another key may work where the last one was rejected or had no requests left. The radar goes on as it was. */
  fun saveKey(context: Context, value: String) {
    val app = context.applicationContext
    synchronized(lock) {
      RainNowcastSettings(app).saveKey(value)
      keyTurn.incrementAndGet()
      forget()
      update(app) { it.rekeyed(present = true) }
    }
    rearm(app)
  }

  /** Only Rainbow stops (1.126.0): the switch, the images, the notices and the log stay, and the radar goes on. */
  fun clearKey(context: Context) {
    val app = context.applicationContext
    synchronized(lock) {
      RainNowcastSettings(app).clearKey()
      keyTurn.incrementAndGet()
      forget()
      update(app) { it.rekeyed(present = false) }
    }
    rearm(app)
  }

  /** A restored backup leaves the switch as the copy had it, also on a phone without the key (1.126.0). */
  fun restored(context: Context) = rearm(context)

  /** «Está lloviendo y no me avisó». Returns what to answer: why it was missed, or that the same rain was just noted. */
  fun omission(context: Context): String {
    val app = context.applicationContext
    val now = clock()
    val state = state(app)
    val cause = NowcastRules.cause(state, state.last, now, state.last?.home == true, noted = true, RainNowcastSettings(app).hours(), zone())
    val said = state.radar?.takeIf { now - it.at in 0..NowcastRules.RADAR_RECENT }?.said()
    // Where the person is now is only known by a recent check.
    val episode = state.last?.takeIf { now - it.at in 0..NowcastRules.MISSED_AGE }?.let { state.episode(it.home == true)?.id }
    var added = false
    var closed = emptyList<Long>()
    val log = updateLog(app) { log ->
      log.omission(now, said, cause, episode)?.also { noted ->
        added = true
        // The same rain, already asked about: the person has just answered.
        val open = noted.records.filter { it.answer == NowcastLog.Answer.PENDING }.map { it.id }.toSet()
        closed = log.records.filter { it.answer == NowcastLog.Answer.PENDING && it.id !in open }.map { it.id }
      } ?: log
    }
    cancelQuestions(app, closed)
    if (!added) return NowcastText.NOTED_BEFORE
    count(app, LocalCounters.Key.NOWCAST_OMISSION)
    told(app, now, now, rained = true)
    return log.noted(now, episode).let { NowcastText.noted(it?.cause, it?.delivery) }
  }

  /** The masks of the radars are not part of the log: they stay. */
  fun clearLog(context: Context) {
    val app = context.applicationContext
    val ids = log(app).records.map { it.id }
    synchronized(lock) { check(DurableFiles.delete(logFile(app))) }
    cancelQuestions(app, ids)
    rearm(app)
  }

  /** «Probar»: one request, counted like any other, that says whether the source answered. It never gives a notice. */
  suspend fun probe(context: Context): String {
    val app = context.applicationContext
    val now = clock()
    val before = state(app)
    if (before.pausedBy == NowcastError.QUOTA && before.pausedUntil > now)
      return "${NowcastError.QUOTA.text} Se puede volver a consultar ${NowcastText.moment(before.pausedUntil, now, zone())}."
    val asked = keyTurn.get()
    val place = place(app)
    place?.let { before.uncoveredUntil(it.point, now, byHand = true) }?.let {
      return "${NowcastError.NO_COVERAGE.text} Se puede volver a consultar ${NowcastText.moment(it, now, zone())}, o antes desde otro lugar." }
    val trace = byHand()
    val reply = ask(app, place, trace)?.reply ?: return "No se pudo guardar la cuenta de consultas. No se consultó."
    keep(app, trace.finish(if (reply is NowcastReply.Forecast) NowcastRun.End.ASKED else NowcastRun.End.FAILED))
    synchronized(lock) {
      if (keyTurn.get() == asked) update(app) { state ->
        when (reply) {
          is NowcastReply.Forecast -> state.answeredByHand(clock())
          is NowcastReply.Failed -> state.failedByHand(reply, clock(), place?.point)
        }
      }
    }
    rearm(app)
    return when (reply) {
      is NowcastReply.Forecast -> if (NowcastRules.read(reply.slots, clock()) == null) "Rainbow respondió, pero sin un pronóstico que se pueda usar." else "Rainbow respondió: ${reply.slots.size} tramos de pronóstico."
      is NowcastReply.Failed -> reply.error.text
    }
  }

  // ---- «¿Cuándo llueve?» ---------------------------------------------------------------------------------------------

  /** The last forecasts, of a question or of the alarm (1.112.0), by rounded point: only for the next question, never for the alarm. */
  private val forecasts = HashMap<WeatherPoint, RainOutlook.Minutes>()
  /** The one the notice on screen was given or last changed with, and where: what tapping it must show. */
  private var noticed: Pair<WeatherPoint, RainOutlook.Minutes>? = null

  /** The forecast to answer with, and whether it is the one of the notice that was tapped. */
  private fun kept(point: WeatherPoint, tapped: Boolean, now: Long): Pair<RainOutlook.Minutes, Boolean>? = synchronized(lock) {
    forecasts.values.removeAll { now - it.fetchedAt !in 0..QUESTION_KEPT }
    noticed?.takeIf { (at, forecast) -> tapped && now - forecast.fetchedAt in 0..NOTICE_KEPT && at.distanceTo(point) <= NowcastRules.CONFIRM_KM }?.let { it.second to true }
      ?: forecasts[point]?.let { it to false }
  }

  private fun forget() {
    forecasts.clear()
    noticed = null
  }

  /**
   * 1.111.0: Rainbow's next four hours at [point], for the question, with the notice on or off. Null when there is no
   * key, it was rejected, requests are paused or over the own limit, or nothing arrived in [QUESTION_MILLIS]. The
   * request counts like any other and, as in [probe], only what it says of the key stays; the last check, the notices, the
   * log and the pace are not touched. [own]: the person's place, where the score of the notice says something. [tapped]: from the
   * notice, which must be answered with its own forecast. [refresh]: «Actualizar» (1.124.0), which leaves the one it kept as soon as there
   * may be another ([NowcastQuestion.renewed]). Null too when the data is too old, just asked or kept ([NowcastQuestion]).
   */
  suspend fun minutes(context: Context, point: WeatherPoint, own: Boolean, tapped: Boolean = false, refresh: Boolean = false): RainOutlook.Minutes? {
    val app = context.applicationContext
    if (RainNowcastSettings(app).key() == null) return null
    val place = NowcastPlace.of(point, home = false)
    val kept = clock().let { now -> kept(place.point, tapped && !refresh, now)?.takeUnless { refresh && NowcastQuestion.renewed(it.first, state(app).renewal.lag, now) } }
    val forecast = kept?.first ?: run {
      val now = clock()
      val state = state(app)
      if (state.keyRejected || state.uncoveredUntil(place.point, now, byHand = true) != null || state.pausedUntil > now || state.usage.at(today(now)).blockedUntil(zone()) != null) return null
      val asked = keyTurn.get()
      var uncounted = false
      val trace = byHand()
      val answer = withTimeoutOrNull(QUESTION_MILLIS) { ask(app, place, trace, snapshot = true, budget = QUESTION_MILLIS).also { uncounted = it == null } }
        ?: if (uncounted) return null else Asked(NowcastReply.Failed(NowcastError.NETWORK).because(trace.cut(NowcastRun.Kind.RAINBOW).explained(app)))
      val reply = answer.reply
      val at = clock()
      val read = (reply as? NowcastReply.Forecast)?.let { RainOutlook.Minutes(it.slots, at, snapshot = answer.snapshot) }
      if (reply is NowcastReply.Failed) trace.heard(NowcastRun.Kind.RAINBOW, NowcastRun.Outcome.FAILED, reply.fault, why = reply.error.name)
      keep(app, trace.finish(if (read != null && NowcastRules.read(read.slots, at) != null) NowcastRun.End.ASKED else NowcastRun.End.FAILED))
      synchronized(lock) {
        if (keyTurn.get() != asked) return null
        runCatching {
          update(app) { if (reply is NowcastReply.Failed) it.failedByHand(reply, at, place.point) else it.answeredByHand(at) }
        }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
        read?.let { forecasts[place.point] = it }
      }
      if (read == null) rearm(app)
      read ?: return null
    }
    // As it is when it answers: a check may have ended while it was asked.
    val now = clock()
    val state = state(app)
    val seen = latest(app, place.point)
    if (!NowcastQuestion.answers(forecast, tapped = kept?.second == true, now)) return null
    val score = if (own) log(app).rainbow() else null
    return NowcastText.doubted(forecast, seen, now).copy(trust = NowcastQuestion.trust(forecast, state, place, now), radar = NowcastText.seen(seen, now, zone()), record = score?.takeIf { it.answered >= SCORE_MIN }?.hits())
  }

  // ---- The work of an alarm --------------------------------------------------------------------------------------------

  /** What made a run begin (1.125.0). [receivedAt] and [receivedElapsed]: when the receiver got the alarm, on both clocks. */
  internal class Start(val trigger: NowcastRun.Trigger = NowcastRun.Trigger.OTHER, val plannedAt: Long? = null, val dueAt: Long? = null, val armed: NowcastRun.Arm? = null, val exact: Boolean? = null,
    val receivedAt: Long? = null, val receivedElapsed: Long? = null) {
    fun run(now: Long, elapsed: Long) = NowcastRun(now, trigger, plannedAt, dueAt, armed, exact, receivedAt, receivedElapsed?.let { (elapsed - it).coerceAtLeast(0) }, bootAge = elapsed,
      processAge = runCatching { (elapsed - android.os.Process.getStartElapsedRealtime()).coerceAtLeast(0) }.getOrNull())

    /** What the whole run may take, without what it waited since it was received (1.126.0), and never less than what saving needs. */
    fun room(): Long = (RainNowcastReceiver.WORK_MILLIS - (receivedElapsed?.let { elapsed() - it } ?: 0L)).coerceIn(NowcastWindow.SAVES, RainNowcastReceiver.WORK_MILLIS)

    companion object {
      /** From the intent of the alarm, which an older version may have set without any of this. Call it as soon as it arrives. */
      fun of(intent: Intent): Start {
        fun time(key: String) = intent.getLongExtra(key, 0L).takeIf { it > 0 }
        val planned = time(Punctuality.EXTRA_PLANNED)
        return Start(NowcastRun.Trigger.ALARM, planned, time(EXTRA_DUE), NowcastRun.Arm.entries.firstOrNull { it.name == intent.getStringExtra(EXTRA_ARMED) },
          planned?.let { intent.getBooleanExtra(Punctuality.EXTRA_EXACT, false) }, clock(), elapsed())
      }
    }
  }

  /** One run: the questions that are due, the check if its time came, and the next alarm. One at a time. */
  suspend fun tick(context: Context) = tick(context, Start())
  internal suspend fun tick(context: Context, start: Start) {
    val app = context.applicationContext
    val trace = NowcastTrace(start.run(clock(), elapsed()), elapsed)
    if (!running.compareAndSet(false, true)) return keep(app, trace.finish(NowcastRun.End.BUSY))
    val beganAt = elapsed()
    window = null
    var began: Long? = null
    var cause: NowcastCause? = null
    var due = false
    var rainbow = false
    var cut = false
    try {
      if (!RainNowcastSettings(app).on()) { synchronized(lock) { disarm(app) }; return }
      val now = clock()
      val device = deviceFor(app)
      // Asleep and with the battery optimized, everything that matters has to fit in what the alarm is given.
      val all = NowcastWindow(start.receivedElapsed ?: beganAt, RainNowcastReceiver.WORK_MILLIS, elapsed).also { whole = it }
      val asleep = start.receivedElapsed?.takeIf { device.asleep }?.let { NowcastWindow(it, elapsed = elapsed) }
      window = asleep ?: all
      trace.at(now, device, windowed = asleep != null)
      val asked = turn()
      val keyed = RainNowcastSettings(app).keyed()
      val hours = RainNowcastSettings(app).hours()
      val questionAt = runCatching { nextQuestion(app) }.getOrNull()
      val question = runCatching { questionAt != null && log(app).due(now, zone()).isNotEmpty() }.getOrDefault(false)
      var place: NowcastPlace? = null
      // The next alarm is armed before asking anything: a process that dies in between does not end the chain.
      update(app) { stored ->
        val state = stored.normalized(now).keyed(keyed)
        rainbow = NowcastRules.due(state, hours, now, zone(), question)
        due = rainbow || NowcastRules.radarDue(state, hours, now, zone(), question)
        val ran = state.began(NowcastState.Run(start.dueAt ?: NowcastRules.planned(state, hours, questionAt, now, zone()), now)).copy(lastRunAt = now)
        if (rainbow) NowcastRules.paced(ran.copy(checkedAt = now), state.attentive, now) else if (due) NowcastRules.radarPaced(ran, state.attentive, now) else ran
      }
      began = now
      arm(app, NowcastRun.Arm.RUN)
      // Written before asking: a run without an end is one whose process died.
      keep(app, trace.now)
      runCatching { recover(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      if (due) runCatchingCancellable { place = consult(app, asked, rainbow, trace) }
        .onFailure { trace.failed(NowcastFault.inside(it)); SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      // The safety net of [sceneOver], after the check, which may have taken it back and knows where the phone is.
      runCatching { sceneOver(app, place) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      // After the check, whose answer may leave nothing to ask.
      runCatchingCancellable { questions(app, checked = due) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    } catch (error: CancellationException) {
      cut = true
      cause = if (generateSequence<Throwable>(error) { it.cause }.take(8).any { it is TimeoutCancellationException }) NowcastCause.RUN_TIMEOUT else NowcastCause.CANCELLED
      throw error
    } catch (error: Exception) {
      trace.failed(NowcastFault.inside(error))
      throw error
    } finally {
      // Also when its time was over (1.118.0): nothing here waits.
      began?.let { started ->
        runCatching {
          val after = update(app) { it.ended(started, clock(), due, cut, rainbow && !it.keyMissing) }
          if (after.error == NowcastError.TIMEOUT && cut && rainbow) awaitNetwork(app, after)
        }.onFailure { trace.failed(NowcastFault.inside(it)); SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
        arm(app, NowcastRun.Arm.RUN)
      }
      val run = trace.now
      // It could not even begin, because its state could not be saved (1.125.0): without an alarm nothing would try again.
      if (began == null && run.fault != null) arm(app, NowcastRun.Arm.RUN, least = clock() + NowcastRules.ALARM_GAP)
      if (began != null || run.fault != null) keep(app, trace.finish(when {
        cut -> NowcastRun.End.CUT
        began == null || run.fault != null -> NowcastRun.End.FAILED
        !due -> NowcastRun.End.NOT_DUE
        !rainbow -> NowcastRun.End.RADAR
        run.source(NowcastRun.Kind.RAINBOW)?.outcome?.answered == true -> NowcastRun.End.ASKED
        else -> NowcastRun.End.FAILED
      }, cause))
      window = null
      whole = null
      running.set(false)
      if (backMeanwhile.getAndSet(false)) runCatching { online(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    }
  }

  /**
   * After a failure for lack of network (1.118.0), one job that waits for it may bring the next check forward, never
   * within [NowcastRules.ALARM_GAP] of this run. With the network there and the source still failing, the usual pace is enough.
   */
  private fun awaitNetwork(app: Context, state: NowcastState) {
    if (state.failures > NowcastRules.RETRIES && app.getSystemService(ConnectivityManager::class.java)?.activeNetwork != null) return
    runCatching {
      app.getSystemService(JobScheduler::class.java)?.schedule(JobInfo.Builder(JobIds.RAIN_NOWCAST_NETWORK, ComponentName(app, RainNowcastNetworkJobService::class.java))
        .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setMinimumLatency(NowcastRules.ALARM_GAP).build())
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  private fun forgetNetwork(app: Context) { runCatching { app.getSystemService(JobScheduler::class.java)?.cancel(JobIds.RAIN_NOWCAST_NETWORK) } }

  /** The job heard of the network: the check that failed is made now, if the alarm has not made it, or as soon as it may be. */
  suspend fun networkBack(context: Context) {
    val app = context.applicationContext
    val settings = RainNowcastSettings(app)
    if (!settings.on()) return
    sooner(app)
    // Also when it had been moved and not made: the alarm was lost or is being held.
    val state = state(app)
    val now = clock()
    if (now - state.lastRunAt >= NowcastRules.ALARM_GAP && NowcastRules.networkDue(state, settings.hours(), now, zone())) tick(app, Start(NowcastRun.Trigger.JOB))
  }

  /**
   * The process heard that Internet is back (1.125.0): the alarm there is comes to the first moment allowed, five seconds from now or
   * [NowcastRules.ALARM_GAP] after the last run. It never asks from here: that alarm is the only one who does, so however many
   * times the network comes and goes there is one run, with Android's permission to work.
   */
  fun online(context: Context) {
    val app = context.applicationContext
    if (running.get()) { backMeanwhile.set(true); if (running.get()) return else if (!backMeanwhile.getAndSet(false)) return }
    sooner(app)
  }

  /** False when nothing was waiting for the network, or its turn had already come: the alarm stays as it was. */
  private fun sooner(app: Context): Boolean = synchronized(lock) {
    val settings = RainNowcastSettings(app)
    if (!settings.on()) return false
    var moved = false
    update(app) { state -> NowcastRules.networkBack(state, settings.hours(), clock(), zone())?.also { moved = true } ?: state }
    if (moved) arm(app, NowcastRun.Arm.NETWORK)
    moved
  }

  /** One answer of the source and what is needed to decide with it, as many times as other data arrives. */
  private class Reply(val place: NowcastPlace, val slots: List<NowcastSlot>, val reading: NowcastRules.Reading, val now: Long, val snapshot: Long?, val radarConfirms: Boolean, val rules: RuleSet,
    private val answered: () -> Set<Long>) {
    fun trust(before: NowcastState, radar: RadarNote?, around: NowcastRules.Around?, signals: Signals?) = NowcastConfidence.trust(input(radar, around, signals), before.last)
    val minutes = RainOutlook.Minutes(slots, now, snapshot = snapshot)
    fun input(radar: RadarNote?, around: NowcastRules.Around?, signals: Signals?) =
      NowcastInput(now, place, reading, null, snapshot, around, radar, signals?.percent, signals?.warning, signals?.hourly.orEmpty(), slots = slots)
    fun decide(before: NowcastState, radar: RadarNote?, around: NowcastRules.Around?) = NowcastStep.decide(before, input(radar, around, null), radarConfirms, answered(), rules)
    fun run(before: NowcastState, radar: RadarNote?, around: NowcastRules.Around?, signals: Signals?) = NowcastStep.run(before, input(radar, around, signals), radarConfirms, answered(), rules)
  }

  /** The state a decision was made from, for what arrives after it. [post]: what was notified. */
  private class Done(val before: NowcastState, val decision: NowcastRules.Decision, val post: Post?)

  /** What a notice says, whichever of the three it is or whatever stage its rain is in. [intensity]: null when it does not rain. [until]: when it leaves the screen. */
  private class Post(val id: Long, val title: String, val intensity: HourlyRain.Intensity?, val detail: String, val source: String, val until: Long, val more: More = More()) {
    /** The line of the closed notice: with the confidence, when it fits. */
    val brief get() = NowcastText.brief(detail, more.trust)
    fun with(more: More) = Post(id, title, intensity, detail, source, until, more)
    fun lasting(least: Long) = Post(id, title, intensity, detail, source, maxOf(until, least), more)
  }

  /** What only the open notice has room for (1.118.0). */
  private class More(val strip: RainStrip? = null, val strongest: String? = null, val trust: NowcastConfidence.Trust? = null) {
    val line get() = NowcastText.more(strongest, trust?.level)
    val sources get() = trust?.let { "Fuentes: ${NowcastText.sources(it)}" }
    val lines get() = listOfNotNull(strip?.spoken, line, sources)
  }
  private fun more(slots: List<NowcastSlot>?, now: Long, trust: NowcastConfidence.Trust?): More {
    val rain = slots?.let { RainOutlook.read(it, now) } as? RainOutlook.Ahead.Rain ?: return More(trust = trust)
    val clock = PlaceClock(zone().rules.getOffset(Instant.ofEpochMilli(now)).totalSeconds)
    return More(RainOutlook.strip(rain, now, clock), RainOutlook.strongest(rain, now, clock), trust)
  }

  /** Without a rate, it is the radar alone that sees it. */
  private fun usual(id: Long, startAt: Long, heaviest: Double, lasts: String?, home: String?) = NowcastRules.level(heaviest).let {
    if (heaviest <= 0.0) Post(id, NowcastText.title(startAt, zone()), it, NowcastText.byRadar(home), SinarameRadar.NAME, startAt + NowcastRules.NOTICE_LIFE)
    else Post(id, NowcastText.title(startAt, zone()), it, NowcastText.detail(it, lasts, home), NowcastText.source(home), startAt + NowcastRules.NOTICE_LIFE) }
  private fun followed(id: Long, says: RainFollow.Says, now: Long, home: String?) = Post(id, RainFollowText.title(says, zone()), says.level.takeIf { says.stage != RainFollow.Stage.STOPPED },
    RainFollowText.detail(says, now, home, zone()), NowcastText.source(home), says.until)
  /** How long the heavy rain lasts and how much falls, from when it begins. */
  private fun heavierLasts(slots: List<NowcastSlot>, startAt: Long) =
    (RainOutlook.read(slots, startAt) as? RainOutlook.Ahead.Rain)?.takeIf { rain -> rain.start == startAt }?.let { rain -> RainOutlook.lasts(rain) }
  private fun heavier(id: Long, startAt: Long, lasts: String?, home: String?, worse: Boolean) = HourlyRain.Intensity.HEAVY.let {
    Post(id, if (worse) NowcastText.worse(startAt, zone()) else NowcastText.heavier(startAt, zone()), it, NowcastText.detail(it, lasts, home), NowcastText.source(home), startAt + NowcastRules.NOTICE_LIFE) }

  /**
   * A notice that meets the rule goes out with Rainbow's answer: Open-Meteo, the SMN and the radar are not waited for,
   * unless the radar is what confirms it, and what they say is added after (1.112.0). Without [rainbow],
   * which is blocked, only the others are asked and no request is spent (1.119.0). Returns where the check was made.
   */
  private suspend fun consult(app: Context, asked: Turn, rainbow: Boolean, trace: NowcastTrace): NowcastPlace? = coroutineScope {
    val window = window!!
    val whole = whole!!
    val place = place(app, window.left())
    trace.placed(if (place == null) NowcastRun.Place.NONE else if (place.home) NowcastRun.Place.HOME else NowcastRun.Place.PHONE)
    // Too late for any of them: said now, because nothing else may get to run.
    val enough = window.left() >= LEAST_MILLIS
    val looks = SinarameRadar.Patience.ALARM.fits(window.left())
    if (!enough) trace.skipped(NowcastRun.Kind.SIGNALS, NowcastWindow.NO_TIME)
    if (!looks) trace.skipped(NowcastRun.Kind.RADAR, NowcastWindow.NO_TIME)
    // The secondary sources are asked at the same time, because later there may be no network, and nobody waits for them.
    val signals = async { place?.takeIf { enough }?.let { signals(it, trace) } ?: Signals() }
    val radar = async { place?.takeIf { looks }?.let { radar(app, it, asked, trace) } }
    val station = async { place?.takeIf { enough && runCatching { log(app).watching(clock()) }.getOrDefault(false) }?.let { at ->
      trace.asks(NowcastRun.Kind.STATION)
      station(app, at.point).also { trace.heard(NowcastRun.Kind.STATION, if (it == null) NowcastRun.Outcome.EMPTY else NowcastRun.Outcome.CURRENT) } } }
    /** A moment more for what is about to arrive. Then there is what [now] gives. */
    suspend fun soon() { withTimeoutOrNull(window.left().coerceAtMost(SIGNALS_GRACE)) { radar.join(); signals.join() } }
    suspend fun <T> Deferred<T>.now(): T? = if (isCompleted && !isCancelled) await() else null
    /** What it brought before the run's time was over. After that it is left, and it is nobody's failure (1.126.0). */
    suspend fun <T> Deferred<T>.last(kind: NowcastRun.Kind): T? {
      if (!isCompleted) withTimeoutOrNull(whole.left()) { join() }
      if (!isCompleted) { cancel(); trace.heard(kind, NowcastRun.Outcome.CANCELLED, NowcastFault(NowcastCause.CANCELLED), why = NowcastWindow.NO_TIME) }
      return now()
    }
    suspend fun seen() = radar.last(NowcastRun.Kind.RADAR)
    suspend fun signalled() = signals.last(NowcastRun.Kind.SIGNALS) ?: Signals()
    suspend fun rained() = station.last(NowcastRun.Kind.STATION)
    fun saved() { trace.saved(); keep(app, trace.now) }
    val answer = if (rainbow) ask(app, place, trace, snapshot = true, budget = window.room(ASK_MILLIS, LEAST_MILLIS))
      else Asked(NowcastReply.Failed(state(app).blockedBy(clock()) ?: NowcastError.QUOTA), sent = false).also { trace.skipped(NowcastRun.Kind.RAINBOW, (it.reply as NowcastReply.Failed).error.name) }
    if (answer == null) {
      coroutineContext.cancelChildren()
      return@coroutineScope place
    }
    val now = clock()
    val slots = (answer.reply as? NowcastReply.Forecast)?.slots
    // How much each source can be counted on, apart from what it says (1.118.0). What was not sent is nobody's failure.
    fun available(note: RadarNote?) = synchronized(lock) {
      if (place != null && wanted(app, asked)) updateLog(app) { it.asked(today(now), if (answer.sent) slots != null else null, note?.available()) }
      Unit
    }
    val reading = slots?.let { NowcastRules.read(it, now) }
    // Old data is an answer, and says nothing of the rain (1.123.0).
    if (reading == null || place == null || NowcastRules.stale(answer.snapshot, now)) {
      val failure = (answer.reply as? NowcastReply.Failed ?: NowcastReply.Failed(NowcastError.MALFORMED)).takeIf { reading == null || place == null }
      val last = state(app).last
      val note = seen()
      soon()
      val known = signals.now()
      val input = NowcastInput(now, place, reading.takeIf { failure == null }, failure, answer.snapshot.takeIf { failure == null }, null, note, known?.percent, known?.warning,
        known?.hourly.orEmpty(), asked = rainbow && failure?.error != NowcastError.NO_KEY && failure?.error != NowcastError.NO_TIME, slots = slots.takeIf { failure == null }.orEmpty())
      unanswered(app, asked, input)?.also { saved() }?.let { shadow(app, asked, input, slots.takeIf { failure == null }.orEmpty(), it, last, rained()) }
      available(seen())
      rained()?.let { rain -> observe(app, asked, rain, place?.home == true) }
      return@coroutineScope place
    }
    val reply = Reply(place, slots, reading, now, answer.snapshot, RainNowcastSettings(app).radarConfirms(), RuleSet(radarAlerts = RainNowcastSettings(app).radarAlerts())) { log(app).answered() }
    var heard: RadarNote? = null
    var around: NowcastRules.Around? = null
    var decision = reply.decide(state(app), null, null)
    if (!decision.given && (reply.radarConfirms || reply.rules.radarAlerts)) {
      heard = seen()
      decision = reply.decide(state(app), heard, null)
    }
    if (decision.askAround && reading.onset != null) {
      around = around(app, asked, place, reading.onset, now, trace, window.room(AROUND_MILLIS, LEAST_MILLIS))
      decision = reply.decide(state(app), heard, around)
    }
    val done = if (!decision.given) {
      // What Rainbow said is not held by a slow radar (1.126.0). Decided once: what comes later is only added.
      soon()
      val note = radar.now()
      val told = radar.isCompleted
      val known = signals.now()
      commit(app, asked, reply, note, around, known)?.also { done -> saved(); if (!told || known == null) settle(app, asked, reply, done, seen(), around, signalled(), late = !told) }
    } else commit(app, asked, reply, heard, around, null)?.also { saved(); settle(app, asked, reply, it, seen(), around, signalled()) }
    // The key changed on the way (1.126.0): what Rainbow said is dropped, and what the radar said is not.
    if (done == null) unanswered(app, asked, reply.input(seen(), null, signalled()))?.also { saved() }
    available(seen())
    rained()?.let { observe(app, asked, it, place.home) }
    if (done != null) shadow(app, asked, reply.input(seen(), around, signalled()), slots, done.decision, done.before.last, rained())
    place
  }

  private fun observe(app: Context, asked: Turn, rain: StationRain, home: Boolean) = synchronized(lock) {
    if (wanted(app, asked)) updateLog(app) { it.observed(rain, home, clock()) }
    Unit
  }

  /** Null, and then the person is asked, when the SMN does not answer or says nothing of the rain there. */
  private suspend fun station(app: Context, point: WeatherPoint): StationRain? =
    runCatchingCancellable { withTimeoutOrNull(SIGNALS_MILLIS) { stationFor(app, point) } }.getOrNull()

  /** Without an answer of Rainbow, or with one too old to look at: only what the radar says counts. Null when it is not wanted any more. */
  private fun unanswered(app: Context, asked: Turn, said: NowcastInput): NowcastRules.Decision? = synchronized(lock) {
    if (!wanted(app, asked)) return@synchronized null
    // Of a key that is not there any more nothing is kept, neither its answer nor its error.
    val input = if (current(asked)) said else said.copy(reading = null, failure = NowcastReply.Failed(NowcastError.NO_KEY), snapshot = null, slots = emptyList(), asked = false)
    if (input.asked && !input.expired) count(app, LocalCounters.Key.NOWCAST_FAILED)
    if (input.expired && input.snapshot == state(app).latest) count(app, LocalCounters.Key.NOWCAST_REPEATED)
    val now = input.at
    val place = input.place
    val before = state(app)
    val settings = RainNowcastSettings(app)
    val step = NowcastStep.run(before, input, radarConfirms = false, answered = if (input.expired) log(app).answered() else emptySet(), rules = RuleSet(radarAlerts = settings.radarAlerts()))
    val decision = step.decision
    val waits = decision.notice != null && settings.quietInScene() && SceneRunner(app).active() != null
    val words = NowcastState.Waiting(null, place?.name?.takeIf { place.home })
    val (follow, left) = place?.let { RainFollow.moved(before.follow, it) }.let { it?.follow to it?.left }
    val stop = if (place == null) RainStop.Step(before.stop) else RainStop.moved(before.stop, place)
    val after = update(app) {
      if (decision.notice == null) step.state.copy(follow = if (place == null) before.follow else follow, stop = stop.stop)
      else step.state.copy(follow = follow, stop = stop.stop).withWarned(place!!.home) { given -> if (waits) given.copy(waiting = words) else given.copy(unposted = words) }
    }
    abandon(app, decision.abandoned)
    left?.let { cancelNotice(app, it) }
    if (stop.left) cancelStop(app)
    if (place != null) {
      val said = input.radar?.said()
      val episode = after.episode(place.home)?.id
      updateLog(app) { stored ->
        var log = stored
        decision.retract?.let { log = log.retracted(it) }
        decision.moved?.let { log = log.moved(it.id, it.startAt) }
        decision.seconded?.let { id -> if (said != null) log = log.seconded(id, said) }
        decision.radarOnly?.let { log = log.plus(radarRecord(it, place, said, NowcastLog.Watch(now), episode, now)) }
        decision.notice?.let { log = log.radarAlert(alertRecord(it, place, said, NowcastLog.Watch(now), episode, if (waits) NowcastLog.Delivery.SILENCED else NowcastLog.Delivery.PENDING)) }
        log
      }
      if (decision.radarOnly != null) count(app, LocalCounters.Key.NOWCAST_RADAR_ONLY)
    }
    // Only a notice of the radar alone moves or is given here: the others wait for Rainbow.
    decision.retract?.let { cancelNotice(app, it); count(app, LocalCounters.Key.NOWCAST_RETRACTED) }
    decision.kept?.let { usual(it.id, it.startAt, it.heaviest, null, words.place) }?.let { post ->
      if (shown(app, post.id)?.let { it != words(post, null) } == true) publish(app, post, null, now, silent = true) }
    decision.notice?.takeIf { !waits }?.let { deliver(app, usual(it.id, it.startAt, it.heaviest, null, words.place), null, now, LocalCounters.Key.NOWCAST_SHOWN) }
    // With Rainbow blocked, the radar is the one that misses the network (1.124.0).
    if (input.failure?.error == NowcastError.NETWORK || !input.asked && input.radar?.error == RadarError.NETWORK) awaitNetwork(app, after)
    decision
  }

  /**
   * The rules of the shadow (1.118.0), once the notice, if any, is out: what they would have done is recorded with what
   * the sources said. They ask nobody and notify nothing. Without time left they are skipped, and that is recorded too.
   */
  private suspend fun shadow(app: Context, asked: Turn, input: NowcastInput, slots: List<NowcastSlot>, decision: NowcastRules.Decision, last: NowcastState.Check?, station: StationRain?) {
    runCatchingCancellable {
      val room = (whole?.left() ?: 0L) + NowcastWindow.SAVES - SHADOW_SAVES
      val radar = input.radar?.radar
      val place = input.place
      var cut = room < SHADOW_LEAST
      val cells = if (cut || radar == null || place == null) null else withTimeoutOrNull(room) { cellsFor(app, radar, place.point, input.at) }.also { cut = it == null }
      synchronized(lock) {
        if (!wanted(app, asked)) return@synchronized
        val before = state(app).recorded
        val step = if (before == null) null else if (place == null) 0.0 to 0.0 else NowcastFrame.offset(before.point, place.point)
        val recorder = recorder(app)
        val (recording, at) = recorder.recording().begin(input.at, step)
        val frame = NowcastFrame(input.at, place?.home == true, place?.approximate == true, at.first, at.second, slots, input.snapshot,
          input.around?.let { around -> (around as? NowcastRules.Around.Points).let { NowcastFrame.Around(it?.count, around.answers, it?.agree.orEmpty()) } }, input.radar, cells,
          input.percent, input.warning, input.hourly, input.failure?.error,
          NowcastFrame.Decided(decision.notice?.startAt, decision.notice?.reason, decision.retract != null, decision.missed, decision.radarOnly != null, NowcastConfidence.of(input, last)), cut = cut, station = station)
        val tried = if (cut) emptyMap() else frame.input().let { same -> NowcastRule.SHADOW.associateWith { NowcastShadow.step(it, recording.shadows[it] ?: NowcastState(), same, cells) } }
        val shadow = tried.mapNotNull { (rule, result) -> result.decision?.notice?.let { rule to it.startAt } }.toMap()
        val marked = decision.notice != null || decision.missed || decision.radarOnly != null || shadow.isNotEmpty()
        val (next, closed) = recording.copy(shadows = if (cut) recording.shadows else tried.mapValues { it.value.state }).plus(frame.copy(shadow = shadow), marked)
        recorder.save(next, closed, input.at)
        if (place != null) update(app) { it.copy(recorded = NowcastState.Episode(input.at, place.point)) }
      }
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
  }

  private fun recorder(app: Context) = NowcastRecorder(app.noBackupFilesDir)

  /** What the lab shows: what was recorded and how much it takes. */
  class Recorded(val recording: NowcastRecording, val episodes: List<NowcastEpisode>, val bytes: Long, val damaged: Int = 0)
  fun recorded(context: Context): Recorded = synchronized(lock) { recorder(context.applicationContext).let { Recorded(it.recording(), it.episodes(), it.bytes(), it.damaged()) } }

  /**
   * The file to share (1.125.0), which there always is: what cannot be read goes as empty and the file says so. It never depends on
   * there having been rain, a notice, an answer or a recording.
   */
  class Diagnosis(val text: String, val episodes: Int, val checks: Int, val runs: Int)
  fun diagnosis(context: Context, version: String): Diagnosis {
    val app = context.applicationContext
    val unread = ArrayList<String>()
    fun <T> part(name: String, empty: T, read: () -> T): T = runCatching(read).getOrElse { unread += name; SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it); empty }
    val recorded = part("recordings", Recorded(NowcastRecording(), emptyList(), 0L)) { recorded(app) }
    val state = part("state", NowcastState()) { state(app) }
    val runs = part("runs", emptyList()) { runs(app) }
    val status = part("status", null) { summary(app) }
    return Diagnosis(NowcastExport.json(recorded.recording, recorded.episodes, version, state, clock(), runs, status, recorded.damaged, unread).toString(),
      recorded.episodes.size, recorded.episodes.sumOf { it.frames.size }, runs.size)
  }

  fun recording(context: Context): NowcastRecording = synchronized(lock) { recorder(context.applicationContext).recording() }

  /** Where the file to share is left: one, which the next one replaces. */
  internal fun exportFile(context: Context) = File(File(context.cacheDir, EXPORT_DIR).apply { mkdirs() }, "insto-lluvia.json")

  /** Deletes every recording and what was measured with them. The log and the notices go on. */
  fun clearRecorded(context: Context): Boolean = synchronized(lock) {
    val app = context.applicationContext
    File(app.cacheDir, EXPORT_DIR).deleteRecursively()
    recorder(app).clear().also { update(app) { it.copy(recorded = null) } }
  }

  /** What the person said of a rain also settles the episode it belongs to. */
  private fun told(app: Context, id: Long, at: Long, rained: Boolean) {
    runCatching { synchronized(lock) { recorder(app).said(id, at, rained) } }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
  }

  /** The notices of a place that was left (1.118.0): off the screen, and nothing is counted nor asked of them. */
  private fun abandon(app: Context, ids: List<Long>) {
    if (ids.isEmpty()) return
    ids.forEach { cancelNotice(app, it) }
    updateLog(app) { log -> ids.fold(log) { all, id -> all.abandoned(id) } }
  }

  private fun cancelNotice(app: Context, id: Long) {
    if (shown(app, id) != null) runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_NOTIFICATION) }
  }

  /** Decides on what is on disk now and does it. Null when the feature was turned off, or its key changed, while the answers were on their way. */
  private fun commit(app: Context, asked: Turn, reply: Reply, radar: RadarNote?, around: NowcastRules.Around?, signals: Signals?): Done? = synchronized(lock) {
    if (!wanted(app, asked) || !current(asked)) return@synchronized null
    val now = reply.now
    val before = state(app)
    val step = reply.run(before, radar, around, signals)
    val decision = step.decision
    val trust = reply.trust(before, radar, around, signals)
    val place = reply.place
    val home = place.name?.takeIf { place.home }
    // Heavy rain is said during a scene too. If it keeps the phone silent, so does the notice.
    val scene = RainNowcastSettings(app).quietInScene() && SceneRunner(app).active() != null
    fun silenced(heaviest: Double?) = scene && heaviest != null && NowcastRules.level(heaviest) != HourlyRain.Intensity.HEAVY
    val rain = RainOutlook.read(reply.slots, now) as? RainOutlook.Ahead.Rain
    val lasts = rain?.let { RainOutlook.lasts(it) }
    val waited = decision.kept != null && before.warned(place.home)?.waiting != null
    val kept = decision.kept
    val loud = kept != null && (kept.loud || waited && NowcastRules.level(kept.heaviest) == HourlyRain.Intensity.HEAVY)
    val waits = silenced(decision.notice?.heaviest) || kept != null && waited && !loud
    // Nobody has seen it yet: it goes out now, with the words of now.
    val again = kept != null && !waits && before.warned(place.home)?.unposted != null
    val heavierAgain = decision.heavierKept != null && before.fall(place.home).heavy?.unposted != null
    val words = NowcastState.Waiting(lasts, home)
    val storm = (decision.heavier?.let { it.id to it.startAt } ?: decision.heavierKept?.let { it.id to it.startAt })?.let { (id, at) ->
      heavier(id, at, heavierLasts(reply.slots, at), home, worse = step.state.fall(place.home).heavy?.floor != null) }
    val more = more(reply.slots, now, trust)
    val seen = RainFollow.Seen(now, place, reply.reading, reply.slots,
      RainOutlook.Doubts(NowcastRules.stale(reply.snapshot, now), radar?.takeIf { it.trusted && it.view == RadarNote.View.ARRIVAL }?.startAt, signals?.hourly.orEmpty()),
      reply.snapshot, NowcastStep.same(before, reply.input(radar, around, signals)), before.end, step.state.episode(place.home)?.id)
    val follow = RainFollow.step(before, decision, seen)
    val stop = RainStop.step(before.stop, seen, RainNowcastSettings(app).stopAlerts(), taken = decision.given || loud)
    forecasts[place.point] = reply.minutes
    // First the state, which stops a second notice; then the record; the notification; and last how it went.
    val after = update(app) {
      var state = if (waits || loud) step.state.withWarned(place.home) { given ->
        if (waits) given.copy(waiting = words) else given.copy(waiting = null, sounded = null) } else step.state
      if (decision.notice != null && !waits || again || loud && waited) state = state.withWarned(place.home) { it.copy(unposted = words) }
      // What a scene had silenced sounds now for the first time.
      if (loud && waited) state = state.told(place.home, kept!!.heaviest)
      if (decision.heavier != null || heavierAgain) state = state.withHeavy(place.home) { it.copy(unposted = NowcastState.Waiting(heavierLasts(reply.slots, it.shownAt), home)) }
      state.trusted(trust).copy(follow = follow.follow, stop = stop.stop, end = seen.end.kept)
    }
    abandon(app, decision.abandoned)
    follow.left?.let { cancelNotice(app, it) }
    if (stop.left) cancelStop(app)
    record(app, decision, before, after, reply, radar, trust?.level, if (waits) NowcastLog.Delivery.SILENCED else NowcastLog.Delivery.PENDING)
    if (reply.snapshot != null && reply.snapshot == before.latest) count(app, LocalCounters.Key.NOWCAST_REPEATED)
    if (loud && waited) updateLog(app) { it.released(kept!!.id) }
    listOfNotNull(decision.retract, decision.heavierRetract).forEach { id ->
      // The heavy rain is not coming and the one that falls is still followed: the notice says that instead.
      if (follow.says == null || follow.follow?.id != id) cancelNotice(app, id)
      count(app, LocalCounters.Key.NOWCAST_RETRACTED)
    }
    val alert = signals?.alert(now)
    fun shown(post: Post): Post { noticed = place.point to reply.minutes; return post }
    // Without a sound only the one still on screen changes, and only its words: whoever dismissed it does not get it again.
    fun refresh(post: Post) = post.with(more).let { if (shown(app, it.id)?.let { on -> on != words(it, alert) } == true) publish(app, shown(it), alert, now, silent = true) }
    kept?.let { usual(it.id, it.startAt, it.heaviest, lasts, home) }?.let {
      if (again || loud && waited) deliver(app, shown(it.with(more)), alert, now, LocalCounters.Key.NOWCAST_SHOWN)
      // When it is already falling, the time of its start may be over before the next check.
      else if (loud) publish(app, shown(it.with(more).lasting(if (reply.reading.raining) now + NowcastRules.NOTICE_LIFE else 0L)), alert, now)
      else refresh(it)
    }
    if (decision.heavierKept != null) if (heavierAgain) deliver(app, shown(storm!!.with(more)), alert, now, LocalCounters.Key.NOWCAST_HEAVIER) else refresh(storm!!)
    val stopping = stop.says?.let { Post(stop.stop!!.given!!.id, RainStopText.title(it, now, zone()), it.level.takeIf { _ -> it.raining || it.unsure }, RainStopText.detail(it, now, home, zone()), NowcastText.source(home), it.until) }
    // Before the stages below: once it is out, the notice of the rain is not on screen any more.
    if (stop.fires) stops(app, stopping!!, stop.says, reply, after, scene) else if (stopping != null && onScreen(app, STOP_NOTIFICATION, stopping.id)) publishStop(app, stopping, now, silent = true)
    updateLog(app) { it.stopChecked(now, place.home, after.episode(place.home)?.id, when (seen.end.verdict) { RainEnd.Verdict.RAINING -> true; RainEnd.Verdict.OVER -> false; RainEnd.Verdict.UNSURE -> null }) }
    // Renewed even when it says the same: its time on screen counts from this answer.
    follow.says?.let { followed(follow.follow!!.id, it, now, home) }?.let { post ->
      if (shown(app, post.id) != null) publish(app, shown(if (follow.says.stage >= RainFollow.Stage.UNSURE) post else post.with(more)), alert, now, silent = true) }
    val late = decision.late?.takeIf { !silenced(it.heaviest) }
    val post = (decision.notice?.takeIf { !waits }?.let { usual(it.id, it.startAt, it.heaviest, lasts, home) }
      ?: late?.let { begins ->
        val intensity = NowcastRules.level(begins.heaviest)
        Post(begins.id, NowcastText.BEGINS, intensity, NowcastText.detail(intensity, rain?.let { RainOutlook.lasts(it, since = now) }, home), NowcastText.source(home),
          now + NowcastRules.NOTICE_LIFE)
      }
      ?: storm?.takeIf { decision.heavier != null })?.with(more)
    val posted = when {
      post == null -> false
      late != null && decision.notice == null -> publish(app, shown(post), alert, now).let { result ->
        updateLog(app) { it.lateDelivered(now, after.episode(place.home)?.id, result, clock()) }
        if (result == NowcastLog.Delivery.POSTED) count(app, LocalCounters.Key.NOWCAST_LATE)
        result == NowcastLog.Delivery.POSTED
      }
      else -> deliver(app, shown(post), alert, now, if (decision.notice != null) LocalCounters.Key.NOWCAST_SHOWN else LocalCounters.Key.NOWCAST_HEAVIER)
    }
    if (post == null && (decision.notice != null || decision.late != null)) count(app, LocalCounters.Key.NOWCAST_SILENCED)
    Done(before, decision, post?.takeIf { posted })
  }

  /** «Para cerca de las 16:10», once: a scene or a closed channel lose it, because late it is of no use. */
  private fun stops(app: Context, post: Post, says: RainStop.Says, reply: Reply, after: NowcastState, scene: Boolean) {
    val now = reply.now
    updateLog(app) { it.stopping(RainStopRecord(post.id, reply.place.home, after.episode(reply.place.home)?.id, (says.end as RainOutlook.End.At).at, (says.after as RainOutlook.After.Dry).until,
      if (scene) NowcastLog.Delivery.SILENCED else NowcastLog.Delivery.PENDING, dryAt = now.takeIf { !says.raining })) }
    if (scene) return count(app, LocalCounters.Key.NOWCAST_SILENCED)
    val result = publishStop(app, post, now)
    updateLog(app) { it.stopDelivered(post.id, result) }
    if (result != NowcastLog.Delivery.POSTED) return
    count(app, LocalCounters.Key.NOWCAST_STOP)
    noticed = reply.place.point to reply.minutes
    after.follow?.takeIf { !RainFollow.waits(after, now) }?.let { cancelNotice(app, it.id) }
  }

  private fun onScreen(app: Context, notification: Int, id: Long) = runCatching {
    app.getSystemService(NotificationManager::class.java)?.activeNotifications?.any { it.id == notification && it.notification.extras.getLong(EXTRA_ID) == id } }.getOrNull() == true
  private fun cancelStop(app: Context) { runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(STOP_NOTIFICATION) } }

  private fun publishStop(app: Context, post: Post, now: Long, silent: Boolean = false): NowcastLog.Delivery {
    if (gate(app, STOP_CHANNEL) != NoticeGate.OPEN) return NowcastLog.Delivery.BLOCKED
    return runCatching {
      val open = PendingIntent.getActivity(app, REQUEST_OPEN_STOP, Intent(app, AssistActivity::class.java).setAction(AssistActivity.ACTION_NOWCAST_RAIN)
        .putExtra(EXTRA_ID, post.id).putExtra(EXTRA_STOP, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
      val manager = requireNotNull(app.getSystemService(NotificationManager::class.java)).also(RainStopChannel::ensure)
      manager.notify(STOP_NOTIFICATION, rainNotice(app, post, channel = STOP_CHANNEL).setContentIntent(open).setOnlyAlertOnce(silent)
        .addExtras(android.os.Bundle().apply { putLong(EXTRA_ID, post.id) }).setTimeoutAfter(post.until - now).build())
    }.fold({ NowcastLog.Delivery.POSTED }) {
      SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it)
      NowcastLog.Delivery.FAILED
    }
  }

  /** Posts a notice saved as [NowcastState.Warned.unposted], and saves how it went. */
  private fun deliver(app: Context, post: Post, alert: SmnAlert?, now: Long, counter: LocalCounters.Key): Boolean {
    val result = publish(app, post, alert, now)
    delivered(app, post.id, result)
    if (result == NowcastLog.Delivery.POSTED) count(app, counter)
    return result == NowcastLog.Delivery.POSTED
  }

  private fun delivered(app: Context, id: Long, result: NowcastLog.Delivery) {
    if (result == NowcastLog.Delivery.POSTED) update(app) { it.posted(id) }
    updateLog(app) { it.delivered(id, result, clock()) }
  }

  /**
   * Where the phone is, for the notices still to be shown (1.119.0): the last position Android knows when it is as recent
   * as the weather asks for, and nothing else. It never waits for one: null leaves them to the next check.
   */
  private fun known(app: Context): NowcastPlace? = clock().let { now ->
    fixFor(app)?.takeIf { now - it.time in 0..WeatherLocationPolicy().maxFixAgeMillis }?.let { NowcastPlace.phone(it, null, null, now) } }

  /** The notices still to be shown whose place was left: as when a check finds them far, they are not counted nor asked about. */
  private fun leave(app: Context, given: List<NowcastState.Warned>, place: NowcastPlace?) {
    val ids = given.filter { NowcastRules.here(it, place) == false }.map { it.id }
    if (ids.isEmpty()) return
    update(app) { it.without(ids) }
    abandon(app, ids)
  }

  /**
   * The notice that did not get to the screen (1.118.0): the process died before posting it or before knowing, Android did
   * not take it, or it was blocked and is not any more. It goes out once, from what is saved, if its rain has not come and
   * the phone is known to be where it was given for ([place], 1.119.0).
   */
  private fun recover(app: Context, place: NowcastPlace? = known(app)): Unit = synchronized(lock) {
    val settings = RainNowcastSettings(app)
    if (!settings.on()) return
    val now = clock()
    updateLog(app) { it.overdue(now) }
    leave(app, state(app).pending(now).map { it.given }, place)
    val (given, heavier) = state(app).pending(now).firstOrNull { shown(app, it.given.id) != null || NowcastRules.here(it.given, place) == true } ?: return
    if (shown(app, given.id) != null) return delivered(app, given.id, NowcastLog.Delivery.POSTED)
    val heaviest = given.heaviest ?: 0.0
    if (!heavier && settings.quietInScene() && NowcastRules.level(heaviest) != HourlyRain.Intensity.HEAVY && SceneRunner(app).active() != null) return
    val words = given.unposted!!
    // The forecast itself is only in memory: after the process died, the words are enough.
    val more = if (given.byRadar) More() else more(given.point?.let { point -> kept(point, tapped = true, now) }?.first?.slots, now, state(app).last?.takeIf { it.home == given.home }?.trust)
    deliver(app, (if (heavier) heavier(given.id, given.shownAt, words.lasts, words.place, worse = given.floor != null)
      else usual(given.id, given.shownAt, heaviest, words.lasts, words.place)).with(more), null, now,
      if (heavier) LocalCounters.Key.NOWCAST_HEAVIER else LocalCounters.Key.NOWCAST_SHOWN)
  }

  /**
   * A scene may have ended (1.116.0): the notice it silenced is shown with its sound, from what is saved and without
   * asking anybody, if the rain has not come and the phone is still there. Call it off the main thread and never holding
   * the lock of [SceneRunner], which is taken here inside this one's.
   */
  fun sceneOver(context: Context) = sceneOver(context.applicationContext, null)

  /** [checked]: where the check of this run was made; null outside one. */
  private fun sceneOver(app: Context, checked: NowcastPlace?) {
    if (state(app).let { state -> state.pending(clock()).isEmpty() && state.silenced(clock()).isEmpty() }) return
    synchronized(lock) {
      val settings = RainNowcastSettings(app)
      if (!settings.on()) return
      val now = clock()
      val place = checked ?: known(app)
      if (!settings.quietInScene() || SceneRunner(app).active() == null) {
        leave(app, state(app).silenced(now), place)
        state(app).release(now) { NowcastRules.here(it, place) == true }?.let { (after, given) ->
          update(app) { after.withWarned(given.home) { it.copy(unposted = given.waiting) } }
          updateLog(app) { it.released(given.id) }
        }
      }
      recover(app, place)
    }
  }

  /** What arrived after the check was saved ([late]: the radar too, with no notice given): the pace, what the radar said of that rain and the SMN's warning, without a sound. */
  private fun settle(app: Context, asked: Turn, reply: Reply, done: Done, radar: RadarNote?, around: NowcastRules.Around?, signals: Signals, late: Boolean = false) = synchronized(lock) {
    if (!wanted(app, asked)) return@synchronized
    val now = reply.now
    val again = reply.decide(done.before, radar, around)
    val radarRain = again.state.radarRain
    // Nothing of the radar was written with the check, because it had not arrived: what it predicts alone is measured all the same.
    if (late) again.radarOnly?.let { rain ->
      updateLog(app) { it.plus(radarRecord(rain, reply.place, radar?.said(), NowcastLog.Watch(now), state(app).episode(reply.place.home)?.id, now)) }
      count(app, LocalCounters.Key.NOWCAST_RADAR_ONLY)
    }
    val trust = reply.trust(done.before, radar, around, signals)
    update(app) { NowcastRules.paced(it.copy(radarRain = radarRain).heard(radar).trusted(trust), NowcastStep.attentive(reply.input(radar, around, signals), done.before.last), now) }
    done.decision.notice?.let { notice -> radar?.said()?.let { said -> updateLog(app) { it.seconded(notice.id, said) } }
      trust?.let { updateLog(app) { log -> log.trusted(notice.id, it.level) } } }
    val alert = signals.alert(now)
    done.post?.with(more(reply.slots, now, trust))?.let { post ->
      if (shown(app, post.id)?.let { it != words(post, alert) } == true) publish(app, post, alert, now, silent = true) }
  }

  /** The four points around, at the same time and counted before they leave. Whatever goes wrong, the notice goes out as without them. */
  private suspend fun around(app: Context, asked: Turn, place: NowcastPlace, onset: NowcastRules.Onset, now: Long, trace: NowcastTrace, budget: Long): NowcastRules.Around {
    // The notice would go out of the time Android gives: it goes out as when they do not answer, and nothing is spent.
    if (budget < LEAST_MILLIS) return NowcastRules.Around.Failed().also { trace.skipped(NowcastRun.Kind.AROUND, NowcastWindow.NO_TIME) }
    val points = NowcastRules.surroundings(place.point)
    val counted = runCatching {
      synchronized(lock) {
        if (!wanted(app, asked) || !current(asked)) return@synchronized false
        var room = false
        update(app) { state ->
          val usage = state.usage.at(today(now))
          room = usage.roomAround()
          state.copy(usage = if (room) usage.plus(points.size) else usage)
        }
        room
      }
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }.getOrDefault(false)
    if (!counted) return NowcastRules.Around.Failed().also { trace.skipped(NowcastRun.Kind.AROUND, NowcastError.CAP.name) }
    count(app, LocalCounters.Key.NOWCAST_QUERY, points.size)
    val source = sourceFor(app)
    trace.asks(NowcastRun.Kind.AROUND)
    val replies = coroutineScope {
      points.map { point -> async { ProviderHttp.Exchange().let { exchange ->
        runCatchingCancellable { withTimeoutOrNull(budget) { withContext(exchange) { source.forecast(point, budget) } } ?: NowcastReply.Failed(NowcastError.NETWORK).because(NowcastFault.cut(exchange)) }.getOrNull() } } }.awaitAll()
    }
    val lost = replies.filterIsInstance<NowcastReply.Failed>()
    trace.heard(NowcastRun.Kind.AROUND, if (replies.any { it is NowcastReply.Forecast }) NowcastRun.Outcome.UNDATED else if (budget < AROUND_MILLIS && lost.any { it.fault?.cause == NowcastCause.REQUEST_TIMEOUT }) NowcastRun.Outcome.CANCELLED else NowcastRun.Outcome.FAILED, lost.firstOrNull()?.fault?.explained(app), why = "${replies.count { it is NowcastReply.Forecast }}/${points.size}")
    return NowcastRules.around(onset, replies.map { reply -> (reply as? NowcastReply.Forecast)?.let { NowcastRules.read(it.slots, now) } })
  }

  /** The prediction of the radar alone. */
  private fun radarRecord(rain: NowcastState.RadarRain, place: NowcastPlace, said: NowcastLog.RadarSaid?, watch: NowcastLog.Watch, episode: Long?, now: Long) =
    NowcastLog.Record(rain.id ?: now, rain.startAt, NowcastLog.Kind.RADAR, home = place.home, delivery = null, radar = said, watch = watch, episode = episode)

  private fun alertRecord(notice: NowcastRules.Notice, place: NowcastPlace, said: NowcastLog.RadarSaid?, watch: NowcastLog.Watch, episode: Long?, delivery: NowcastLog.Delivery) =
    NowcastLog.Record(notice.id, notice.startAt, NowcastLog.Kind.RADAR, home = place.home, delivery = delivery, reason = NowcastLog.Reason.ALONE, radar = said, watch = watch, episode = episode)

  private fun record(app: Context, decision: NowcastRules.Decision, before: NowcastState, after: NowcastState, reply: Reply, radar: RadarNote?,
    confidence: NowcastConfidence?, delivery: NowcastLog.Delivery) {
    val said = radar?.said()
    val place = reply.place
    val now = reply.now
    val episode = after.episode(place.home)?.id
    val previous = before.last?.takeIf { (it.home == null || it.home == place.home) && it.point.distanceTo(place.point) <= NowcastRules.CONFIRM_KM }
    // It was already dry in the check before, so nothing was missed before the notice.
    val watch = NowcastLog.Watch(previous?.takeIf { it.raining == false && now - it.at in 0..NowcastLog.WATCH_GAP }?.at ?: now, now)
    var detected = false
    updateLog(app) { stored ->
      var log = stored.checked(now, place.home, reply.reading.raining, near = previous != null, falling = reply.reading.falling)
      decision.retract?.let { log = log.retracted(it) }
      decision.moved?.let { log = log.moved(it.id, it.startAt) }
      decision.notice?.takeIf { it.reason == NowcastLog.Reason.ALONE }?.let { log = log.radarAlert(alertRecord(it, place, said, watch, episode, delivery)) }
      decision.notice?.takeIf { it.reason != NowcastLog.Reason.ALONE }?.let {
        log = log.predicted(NowcastLog.Record(it.id, it.startAt, peak = it.peak, reason = it.reason, home = place.home, delivery = delivery, radar = said,
          around = it.around, watch = watch, episode = episode, answers = it.answers, confidence = confidence))
      }
      decision.radarOnly?.let {
        log = log.plus(radarRecord(it, place, said, watch, episode, now))
      }
      decision.seconded?.let { id -> if (said != null) log = log.seconded(id, said) }
      decision.heavierRetract?.let { log = log.heavierRetracted(it) }
      decision.heavierKept?.let { log = log.heavierMoved(it.id, it.startAt) }
      decision.heavier?.let {
        log = log.heavier(it.id, it.startAt, it.heaviest, place.home, NowcastLog.Delivery.PENDING, episode, worse = after.fall(place.home).heavy?.floor != null)
      }
      if (decision.missed) {
        // What the radar says now is of rain already falling: what counts is what it said before.
        val earlier = before.radar?.takeIf { now - it.at in 0..NowcastRules.RADAR_RECENT }?.said()
        val cause = NowcastRules.cause(after, before.last, now, place.home, noted = false, RainNowcastSettings(app).hours(), zone())
        log = log.detected(now, place.home, earlier, cause, episode = episode).also { detected = it != log }
      }
      log
    }
    if (detected) count(app, LocalCounters.Key.NOWCAST_DETECTED)
    if (decision.radarOnly != null) count(app, LocalCounters.Key.NOWCAST_RADAR_ONLY)
  }

  private fun wanted(app: Context, asked: Turn) = generation.get() == asked.general && RainNowcastSettings(app).on()
  /** What Rainbow said still counts: its key is the one it was asked with. */
  private fun current(asked: Turn) = keyTurn.get() == asked.key

  /** Whatever goes wrong with the radar, the check goes on without it. */
  private suspend fun radar(app: Context, place: NowcastPlace, asked: Turn, trace: NowcastTrace): RadarNote? {
    val quiet = clock()
    trace.asks(NowcastRun.Kind.RADAR)
    return runCatchingCancellable {
      radarFor(app, place, state(app).attentive) { write ->
        synchronized(lock) { wanted(app, asked).also { if (it) write() } }
      }
    }.onFailure { trace.heard(NowcastRun.Kind.RADAR, NowcastRun.Outcome.FAILED, NowcastFault.inside(it)); SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull().also { note ->
      when {
        note == null -> trace.heard(NowcastRun.Kind.RADAR, NowcastRun.Outcome.EMPTY)
        note.radar == null -> trace.skipped(NowcastRun.Kind.RADAR, RadarGap.OUT_OF_REACH.name)
        note.gap == RadarGap.CUT -> trace.heard(NowcastRun.Kind.RADAR, NowcastRun.Outcome.CANCELLED, NowcastFault(NowcastCause.CANCELLED), note.frameAt.takeIf { it > 0 }, NowcastWindow.NO_TIME)
        // The site asked to wait, and it was not asked.
        note.error == null && note.available() == false && state(app).health(note.radar).quietUntil > quiet -> trace.skipped(NowcastRun.Kind.RADAR, RadarSkip.SERVER.name)
        else -> trace.heard(NowcastRun.Kind.RADAR, if (note.available() == true) NowcastRun.Outcome.CURRENT else if (note.error != null) NowcastRun.Outcome.FAILED else NowcastRun.Outcome.OLD,
          if (note.available() == true) null else if (note.error != null) note.fault?.explained(app) else NowcastFault(NowcastCause.EXPIRED).takeIf { note.gap == RadarGap.OLD || note.gap == RadarGap.UNPUBLISHED },
          note.frameAt.takeIf { it > 0 }, note.gap?.name ?: note.error?.name)
      }
    }
  }

  private suspend fun signals(place: NowcastPlace, trace: NowcastTrace): Signals {
    trace.asks(NowcastRun.Kind.SIGNALS)
    return signalsFor(place).also { trace.heard(NowcastRun.Kind.SIGNALS, if (it.percent == null && it.alerts == null) NowcastRun.Outcome.EMPTY else NowcastRun.Outcome.CURRENT) }
  }

  /** [sent]: a request left for it, and it had time to answer. */
  private class Asked(val reply: NowcastReply, val snapshot: Long? = null, val sent: Boolean = true)

  /**
   * One request within the own limit, counted before it leaves; null when it could not be counted. With [snapshot] it
   * also asks, at the same time, how new the source's data is: that is not counted, and its failure changes nothing.
   * [budget]: what its caller waits, from which the source takes its own limits.
   */
  private suspend fun ask(app: Context, place: NowcastPlace?, trace: NowcastTrace, snapshot: Boolean = false, budget: Long = ASK_MILLIS): Asked? {
    fun unsent(error: NowcastError, wait: Long? = null) = Asked(NowcastReply.Failed(error, wait), sent = false).also { trace.skipped(NowcastRun.Kind.RAINBOW, error.name) }
    if (!RainNowcastSettings(app).keyed()) return unsent(NowcastError.NO_KEY)
    if (place == null) return unsent(NowcastError.NO_PLACE)
    // Before it is counted: a request that cannot be answered in time is not spent.
    if (budget < LEAST_MILLIS) return unsent(NowcastError.NO_TIME)
    val now = clock()
    // The radar and the rest go on without it.
    if (state(app).uncoveredUntil(place.point, now) != null) return unsent(NowcastError.NO_COVERAGE)
    var blocked: Long? = null
    val counted = runCatching {
      update(app) { state ->
        val usage = state.usage.at(today(now))
        blocked = usage.blockedUntil(zone())
        state.copy(usage = if (blocked == null) usage.plus(1) else usage)
      }
    }
    if (counted.isFailure) {
      counted.exceptionOrNull()?.let { trace.failed(NowcastFault(NowcastCause.STORAGE)); SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
      return null
    }
    blocked?.let { return unsent(NowcastError.CAP, it - now) }
    count(app, LocalCounters.Key.NOWCAST_QUERY)
    val source = sourceFor(app)
    val exchange = ProviderHttp.Exchange()
    trace.asks(NowcastRun.Kind.RAINBOW, exchange)
    suspend fun forecast() = withContext(exchange) { source.forecast(place.point, budget) }
    // Until its date is known, an answer is only that (1.126.0).
    fun heard(reply: NowcastReply) = when (reply) {
      is NowcastReply.Forecast -> reply.also { trace.heard(NowcastRun.Kind.RAINBOW, NowcastRun.Outcome.UNDATED) }
      is NowcastReply.Failed -> reply.because(reply.fault?.explained(app)).also { trace.heard(NowcastRun.Kind.RAINBOW, NowcastRun.Outcome.FAILED, it.fault, why = it.error.name) }
    }
    fun judged(reply: NowcastReply, data: Long?) {
      if (reply !is NowcastReply.Forecast) return
      val at = clock()
      trace.judged(NowcastRun.Kind.RAINBOW, when {
        NowcastRules.read(reply.slots, at) == null -> NowcastRun.Outcome.UNUSABLE
        data == null -> NowcastRun.Outcome.UNDATED
        NowcastRules.stale(data, at) -> NowcastRun.Outcome.OLD
        else -> NowcastRun.Outcome.CURRENT
      }, data?.let { it * 1_000 }, repeated = data != null && data == state(app).latest)
    }
    if (!snapshot) return Asked(heard(forecast()).also { judged(it, null) })
    return coroutineScope {
      val renewed = async {
        trace.asks(NowcastRun.Kind.SNAPSHOT)
        val said = runCatchingCancellable { withTimeoutOrNull(minOf(RainbowNowcast.SNAPSHOT_MILLIS, budget)) { source.snapshot() } }.getOrNull()
        NowcastData.known(said, clock()).also { trace.heard(NowcastRun.Kind.SNAPSHOT, if (said == null) NowcastRun.Outcome.EMPTY else if (it == null) NowcastRun.Outcome.UNUSABLE else NowcastRun.Outcome.CURRENT,
          fault = if (said != null && it == null) NowcastFault(NowcastCause.INVALID) else null, dataAt = it?.let { at -> at * 1_000 }) }
      }
      val said = withTimeoutOrNull(budget) { forecast() } ?: NowcastReply.Failed(NowcastError.NETWORK).because(NowcastFault.cut(exchange))
      // It was Insto that could not wait (1.126.0): nothing is held against the source or the network.
      if (budget < FAIR_MILLIS && said is NowcastReply.Failed && said.fault?.cause == NowcastCause.REQUEST_TIMEOUT) {
        trace.heard(NowcastRun.Kind.RAINBOW, NowcastRun.Outcome.CANCELLED, NowcastFault(NowcastCause.CANCELLED), why = NowcastWindow.NO_TIME)
        return@coroutineScope Asked(NowcastReply.Failed(NowcastError.NO_TIME), renewed.await(), sent = false)
      }
      val reply = heard(said)
      val data = renewed.await()
      judged(reply, data)
      Asked(reply, data)
    }
  }

  /**
   * Where the phone is, whatever the weather mode: a position under 10 minutes old or one of up to 3 seconds, the
   * limits of [WeatherLocationPolicy], and then what [NowcastPlace.phone] still accepts. Never the anchored point of the
   * weather cards. Otherwise the habitual locality, also when the location permission was taken away.
   */
  private suspend fun place(app: Context, room: Long = Long.MAX_VALUE): NowcastPlace? {
    val android = AndroidWeatherLocation(app)
    val fix = WeatherFixResolver(WeatherLocationPolicy().let { it.copy(fixTimeoutMillis = minOf(it.fixTimeoutMillis, room)) }, clock, SystemClock::elapsedRealtime, android::permitted, { fixFor(app) }, android::current)
      .resolve()
    NowcastPlace.phone(fix.fix.takeIf { fix.verified }, fix.fix, state(app).last.takeIf { android.permitted() }, clock())?.let { return it }
    return DeviceWeatherQueries.of(app).homePlace()?.let { (name, point) -> NowcastPlace.of(point, home = true, name) }
  }

  /** [alerts]: the SMN's short-term warnings in force at the place, newest first; null when they could not be read. */
  internal class Signals(val percent: Int? = null, val alerts: List<SmnAlert>? = null, val hourly: Map<Long, Int> = emptyMap()) {
    val warning: Boolean? get() = alerts?.isNotEmpty()
    fun alert(now: Long): SmnAlert? = alerts?.firstOrNull { SmnAlerts.current(it, now) }
  }

  /** Open-Meteo's hours and the SMN's warnings, from the caches of the weather answers. Null for what failed. */
  private suspend fun signals(place: NowcastPlace): Signals = coroutineScope {
    val service = SmnWeatherService.shared
    val now = clock()
    val hourly = async {
      runCatchingCancellable {
        withTimeoutOrNull(SIGNALS_MILLIS) { service.hourly(place.point) }
          ?.let { HourlyRain.window(it.hours, now, now + NowcastRules.HOURLY_AHEAD).mapNotNull { hour -> hour.probability?.let { hour.atMillis to it } }.toMap() }
      }.getOrNull().orEmpty()
    }
    val alerts = async {
      runCatchingCancellable {
        (withTimeoutOrNull(SIGNALS_MILLIS) { service.alerts(place.point) } as? AlertCheck.Checked)?.active
      }.getOrNull()
    }
    Signals(hourly.await().values.maxOrNull(), alerts.await(), hourly.await())
  }

  // ---- «¿Llovió?» --------------------------------------------------------------------------------------------------------

  /** What Rainbow and the SMN settle together is not asked. [checked]: this run asked the source, and the station with it. */
  private suspend fun questions(app: Context, checked: Boolean) {
    val now = clock()
    val last = state(app).last?.takeIf { !checked && it.home != null && now - it.at in 0..NowcastLog.WATCH_GAP && log(app).due(now, zone()).isNotEmpty() }
    val rain = last?.let { station(app, it.point) }
    val due = updateLog(app) { stored -> (if (rain == null) stored else stored.observed(rain, last.home == true, now)).settled(now).expired(now) }.due(now, zone())
    if (gate(app, QUESTION_CHANNEL) != NoticeGate.OPEN) return
    // It counts as asked once Android took it (1.119.0). Until then it is tried again in the next run, up to [NowcastLog.ASK_LIMIT].
    due.forEach { record -> if (questioned(app, record.id) || notifyQuestion(app, record, now)) updateLog(app) { it.asked(record.id, now) } }
  }

  /** It is on screen: the process died before saving it. */
  private fun questioned(app: Context, id: Long) = runCatching { app.getSystemService(NotificationManager::class.java)?.activeNotifications
    ?.any { it.id == QUESTION_NOTIFICATION && it.tag == id.toString() } }.getOrNull() == true

  /** When the phone may be woken to ask; null while the question could not be shown, which then waits for a run that comes anyway. */
  private fun nextQuestion(app: Context): Long? = if (gate(app, QUESTION_CHANNEL) == NoticeGate.OPEN) log(app).nextQuestion(zone()) else null

  fun answer(context: Context, id: Long, answer: NowcastLog.Answer) {
    val app = context.applicationContext
    val log = updateLog(app) { it.expired(clock()).answered(id, answer) }
    if (answer == NowcastLog.Answer.YES || answer == NowcastLog.Answer.NO)
      log.records.firstOrNull { it.id == id && it.answer == answer }?.let { told(app, id, it.expectedAt, answer == NowcastLog.Answer.YES) }
    cancelQuestions(app, listOf(id))
  }

  /** Where a notice was given for, from disk: null when it is over, or was given up to 1.117.0. */
  fun notified(context: Context, id: Long): NowcastState.Notified? = state(context).normalized(clock()).notified(id)

  /** The notice was tapped. [id]: null when it was given up to 1.117.0. */
  fun opened(context: Context, id: Long?) {
    val app = context.applicationContext
    count(app, LocalCounters.Key.NOWCAST_OPENED)
    if (id == null || state(app).stop?.given?.id == id) return
    synchronized(lock) {
      update(app) { it.posted(id) }
      updateLog(app) { it.opened(id) }
    }
  }

  /** It was on screen and somebody, or its time, took it away: it does not come back. */
  internal fun dismissed(context: Context, id: Long) = synchronized(lock) {
    if (state(context).undelivered(clock())?.given?.id == id) delivered(context.applicationContext, id, NowcastLog.Delivery.POSTED)
  }

  // ---- Alarm ---------------------------------------------------------------------------------------------------------------

  /**
   * Arms the alarm again from what is saved, without asking anything: a boot, an update, a clock change, Insto opened, the
   * notifications allowed again. The notice that could not be posted may go out then.
   */
  fun rearm(context: Context) = rearm(context, NowcastRun.Arm.SCREEN)
  fun rearm(context: Context, by: NowcastRun.Arm) {
    val app = context.applicationContext
    synchronized(lock) {
      if (!RainNowcastSettings(app).on()) { disarm(app); return }
      val now = clock()
      update(app) { it.normalized(now).keyed(RainNowcastSettings(app).keyed()) }
      arm(app, by)
      runCatching { recover(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    }
  }

  private fun tickIntent(app: Context, flags: Int = PendingIntent.FLAG_UPDATE_CURRENT, tag: (Intent) -> Unit = {}): PendingIntent? = PendingIntent.getBroadcast(app, REQUEST_TICK,
    Intent(app, RainNowcastReceiver::class.java).setAction(ACTION_TICK).also(tag), flags or PendingIntent.FLAG_IMMUTABLE)

  /**
   * One pending alarm (the same PendingIntent replaces it), at least [NowcastRules.ALARM_GAP] after the last run: six an
   * hour at most, of the 72 exact ones Android lets an app have while idle. Without the exact alarms permission it uses
   * an ordinary alarm: the inexact ones allowed while idle are very few, and the timers and reminders need them.
   * It carries when it was set for ([Punctuality.tag]), when the work was really due, which is earlier when it is set again
   * too late, and who set it ([by]): nothing of that can be known when it fires (1.125.0). [least]: not before.
   */
  private fun arm(app: Context, by: NowcastRun.Arm, least: Long = 0L) = synchronized(lock) {
    val alarms = app.getSystemService(AlarmManager::class.java) ?: return@synchronized
    val settings = RainNowcastSettings(app)
    if (!settings.on()) return@synchronized disarm(app)
    val now = clock()
    val state = state(app)
    val question = nextQuestion(app)
    val at = maxOf(NowcastRules.alarmAt(state, settings.hours(), question, now, zone()), least)
    val due = NowcastRules.planned(state, settings.hours(), question, now, zone())
    val exact = alarms.canScheduleExactAlarms()
    val intent = tickIntent(app) { Punctuality.tag(it, at, exact).putExtra(EXTRA_DUE, minOf(due, at)).putExtra(EXTRA_ARMED, by.name) } ?: return@synchronized
    runCatching {
      if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
      else alarms.set(AlarmManager.RTC_WAKEUP, at, intent)
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    Unit
  }

  private fun disarm(app: Context) {
    forgetNetwork(app)
    val pending = tickIntent(app, PendingIntent.FLAG_NO_CREATE) ?: return
    app.getSystemService(AlarmManager::class.java)?.cancel(pending)
    pending.cancel()
  }

  private fun stop(app: Context) {
    disarm(app)
    val open = log(app).records.filter { it.answer == NowcastLog.Answer.PENDING }.map { it.id }
    runCatching { app.getSystemService(NotificationManager::class.java)?.run { cancel(NOTICE_NOTIFICATION); cancel(STOP_NOTIFICATION); cancel(EXAMPLE_NOTIFICATION) } }
    noticed = null
    cancelQuestions(app, open)
    update(app) { it.stopped() }
    SinarameRadar.forgetFrames(app.noBackupFilesDir)
    updateLog(app) { it.closed() }
  }

  // ---- Notifications ---------------------------------------------------------------------------------------------------------

  /** Whether Android would show a notification of [channel], and what stops it: the one answer for the notices, the example, Ajustes and the Centro de salud. */
  fun gate(context: Context, channel: String = NOTICE_CHANNEL): NoticeGate {
    val app = context.applicationContext
    val manager = app.getSystemService(NotificationManager::class.java) ?: return NoticeGate.APP
    // Before the first notice there is no channel, or only the one of 1.114.1, whose importance it will take.
    val importance = (manager.getNotificationChannel(channel) ?: manager.getNotificationChannel(RainNoticeChannel.OLD_ID).takeIf { channel == NOTICE_CHANNEL })?.importance
    return when {
      app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED -> NoticeGate.PERMISSION
      !manager.areNotificationsEnabled() -> NoticeGate.APP
      importance == NotificationManager.IMPORTANCE_NONE -> NoticeGate.CHANNEL
      else -> NoticeGate.OPEN
    }
  }

  /** Everything the Centro de salud and Ajustes say of this, from disk and Android: it asks no source. Off the main thread. */
  internal fun status(context: Context, now: Long = clock()): NowcastStatus {
    val app = context.applicationContext
    val settings = RainNowcastSettings(app)
    fun granted(name: String) = app.checkSelfPermission(name) == PackageManager.PERMISSION_GRANTED
    return NowcastStatus.of(NowcastStatus.Input(settings.keyStatus(), settings.switched(), state(app), settings.hours(), gate(app),
      location = granted(Manifest.permission.ACCESS_FINE_LOCATION) || granted(Manifest.permission.ACCESS_COARSE_LOCATION),
      always = granted(Manifest.permission.ACCESS_BACKGROUND_LOCATION), exact = app.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() == true,
      online = app.internetValidated(), recording = runCatching { recording(app) }.getOrDefault(NowcastRecording()), now = now, zone = zone(),
      radarAlerts = settings.radarAlerts(), undelivered = log(app).undelivered(now - NowcastStatus.TOLD),
      stopAlerts = settings.stopAlerts(), stopGate = gate(app, STOP_CHANNEL), runs = runCatching { runs(app) }.getOrDefault(emptyList())))
  }

  /** What the technical report of the Centro de salud says of this (1.125.0). Off the main thread. */
  internal fun summary(context: Context): org.json.JSONObject {
    val app = context.applicationContext
    return NowcastMeasure.summary(runs(app), state(app), RainNowcastSettings(app).on(), status(app).code.name, clock()).put("now", NowcastMeasure.device(deviceFor(app)))
  }

  private fun manager(app: Context): NotificationManager? = app.getSystemService(NotificationManager::class.java)?.apply {
    RainNoticeChannel.ensure(app, this)
    createNotificationChannel(NotificationChannel(QUESTION_CHANNEL, "Insto · ¿llovió? (prueba)", NotificationManager.IMPORTANCE_LOW).apply {
      description = "Después de cada lluvia prevista, para medir si acierta. Sin sonido."
      setSound(null, null)
      enableVibration(false)
    })
  }

  /** Everything the notice on screen says, when it is [id]: there is one at a time, and it may be of the other origin. Up to 1.117.0 only its two lines. */
  private fun shown(app: Context, id: Long): String? = runCatching {
    app.getSystemService(NotificationManager::class.java)?.activeNotifications
      ?.firstOrNull { it.id == NOTICE_NOTIFICATION && it.notification.extras.getLong(EXTRA_ID, id) == id }?.notification?.extras
      ?.let { it.getString(EXTRA_WORDS) ?: "${it.getCharSequence(NotificationCompat.EXTRA_TITLE)}\n${it.getCharSequence(NotificationCompat.EXTRA_TEXT)}" }
  }.getOrNull()

  private fun words(post: Post, alert: SmnAlert?) = "${post.title}\n${post.brief}\n${expanded(post, alert)}"
  /** The open notice in words: for the watches, the accessibility services and when its views cannot be made. */
  private fun expanded(post: Post, alert: SmnAlert?) = (listOf(post.detail) + post.more.lines + listOfNotNull(alert?.let(SmnAlertText::line))).joinToString("\n")

  /** [silent]: the notice on screen changes without a sound. Returns how it went: posted, blocked or failed. */
  private fun publish(app: Context, post: Post, alert: SmnAlert?, now: Long, silent: Boolean = false): NowcastLog.Delivery {
    if (gate(app) != NoticeGate.OPEN) return NowcastLog.Delivery.BLOCKED
    return runCatching {
      val open = PendingIntent.getActivity(app, REQUEST_OPEN, Intent(app, AssistActivity::class.java)
        .setAction(AssistActivity.ACTION_NOWCAST_RAIN).putExtra(EXTRA_ID, post.id).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
      val gone = PendingIntent.getBroadcast(app, REQUEST_DISMISSED, Intent(app, RainNowcastReceiver::class.java).setAction(ACTION_DISMISSED).putExtra(EXTRA_ID, post.id),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
      val notification = rainNotice(app, post, alert)
        .setContentIntent(open).setDeleteIntent(gone).setOnlyAlertOnce(silent)
        .addExtras(android.os.Bundle().apply { putLong(EXTRA_ID, post.id); putString(EXTRA_WORDS, words(post, alert)) })
        .setTimeoutAfter(post.until - now)
        .build()
      publisher(requireNotNull(manager(app)), notification)
    }.fold({ NowcastLog.Delivery.POSTED }) {
      SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it)
      NowcastLog.Delivery.FAILED
    }
  }

  /**
   * What a notice and its example share: the channel, the words and the drawing. The words also go in the extras, for the
   * watches and the accessibility services. Without the views, the notice goes out as up to 1.114.1.
   */
  private fun rainNotice(app: Context, post: Post, alert: SmnAlert? = null, channel: String = NOTICE_CHANNEL) = NotificationCompat.Builder(app, channel)
    .setSmallIcon(com.example.R.drawable.ic_insto_live)
    .setContentTitle(post.title).setContentText(post.brief).setSubText(post.source).setAutoCancel(true)
    .apply {
      val expanded = expanded(post, alert).takeIf { it != post.brief }
      runCatching {
        RainNoticeViews.collapsed(app, post.intensity, post.title, post.brief) to
          RainNoticeViews.open(app, post.intensity, post.title, post.detail, alert?.let(SmnAlertText::line), post.more.strip, post.more.line, post.more.sources)
      }
        .onSuccess { (collapsed, open) ->
          setStyle(NotificationCompat.DecoratedCustomViewStyle()).setCustomContentView(collapsed).setCustomBigContentView(open)
          expanded?.let { text -> addExtras(android.os.Bundle().apply { putCharSequence(NotificationCompat.EXTRA_BIG_TEXT, text) }) }
        }
        .onFailure {
          SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it)
          expanded?.let { text -> setStyle(NotificationCompat.BigTextStyle().bigText(text)) }
        }
    }

  /**
   * «Ver ejemplo» (1.115.0): the notice as it would arrive, for a minute, with a sound each time. It asks nothing and
   * leaves the state, the log, the counters and the alarm as they were. Returns why it cannot be seen, or null.
   * [now]: the moment it is about.
   */
  fun example(context: Context, example: NowcastExample, now: Long = clock()): String? {
    val app = context.applicationContext
    val manager = app.getSystemService(NotificationManager::class.java) ?: return NowcastText.EXAMPLE_FAILED
    val channel = if (example == NowcastExample.STOPS) STOP_CHANNEL else NOTICE_CHANNEL
    // The problem of a closed channel names the one of rain.
    gate(app, channel).problem?.let { return "No se puede mostrar: ${it.replace(RainNoticeChannel.NAME, if (channel == STOP_CHANNEL) STOP_CHANNEL_NAME else RainNoticeChannel.NAME)}" }
    return runCatching {
      RainNoticeChannel.ensure(app, manager)
      RainStopChannel.ensure(manager)
      // A notification with nothing to open is not closed by a tap.
      val close = PendingIntent.getBroadcast(app, REQUEST_EXAMPLE, Intent(app, RainNowcastReceiver::class.java).setAction(ACTION_EXAMPLE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
      val said = example.says(now, zone())
      val slots = example.slots(now, if (example == NowcastExample.BEGINS || said != null) now else now + EXAMPLE_AHEAD)
      val lasts = (RainOutlook.read(slots, now) as? RainOutlook.Ahead.Rain)?.let { RainOutlook.lasts(it) }
      val alone = example == NowcastExample.RADAR
      if (said != null) {
        // A stage changes the notice without a sound; the one of a rain about to stop has its own.
        val (title, detail) = said
        val dry = example == NowcastExample.DRY
        manager.notify(EXAMPLE_NOTIFICATION, rainNotice(app, Post(0L, "Ejemplo · $title", example.intensity.takeUnless { dry }, detail, NowcastText.source(null), 0L,
          if (dry || example == NowcastExample.UNSURE || channel == STOP_CHANNEL) More() else more(slots, now, example.trust)), channel = channel).setSilent(channel != STOP_CHANNEL).setContentIntent(close).setTimeoutAfter(EXAMPLE_LIFE).build())
      } else manager.notify(EXAMPLE_NOTIFICATION, rainNotice(app, Post(0L, "Ejemplo · ${example.title(now + EXAMPLE_AHEAD, zone())}", example.intensity,
        if (alone) NowcastText.byRadar(null) else NowcastText.detail(example.intensity, lasts, null), if (alone) SinarameRadar.NAME else NowcastText.source(null), 0L,
        if (alone) More() else more(slots, now, example.trust))).setContentIntent(close).setTimeoutAfter(EXAMPLE_LIFE).build())
    }.fold({ null }) {
      SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it)
      NowcastText.EXAMPLE_FAILED
    }
  }

  /**
   * The life of one notice, as a real one goes (1.122.0): [NowcastExample.LIFE], one stage every [EXAMPLE_STEP]. As with a real
   * one, when it is tapped or dismissed it does not come back. Returns why it cannot be seen, or null.
   */
  suspend fun exampleLife(context: Context): String? {
    val app = context.applicationContext
    val start = clock()
    NowcastExample.LIFE.forEachIndexed { index, (example, minutes) ->
      if (index > 0) {
        kotlinx.coroutines.delay(EXAMPLE_STEP)
        if (!exampleShown(app)) return null
      }
      example(app, example, start + minutes * NowcastRules.MINUTE)?.let { return it }
    }
    return null
  }

  private fun exampleShown(app: Context) = runCatching { app.getSystemService(NotificationManager::class.java)?.activeNotifications
    ?.any { it.id == EXAMPLE_NOTIFICATION } }.getOrNull() == true

  /** Whether Android took it. */
  private fun notifyQuestion(app: Context, record: NowcastLog.Record, now: Long): Boolean {
    fun action(answer: NowcastLog.Answer) = PendingIntent.getBroadcast(app, REQUEST_ANSWER,
      Intent(app, RainNowcastReceiver::class.java).setAction(ACTION_ANSWER)
        .setData(Uri.fromParts("insto-nowcast", "${record.id}/${answer.name}", null))
        .putExtra(EXTRA_ID, record.id).putExtra(EXTRA_ANSWER, answer.name),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(app, QUESTION_CHANNEL)
      .setSmallIcon(com.example.R.drawable.ic_insto_live)
      .setContentTitle("¿Llovió?")
      .setContentText(NowcastText.question(record, now, zone()))
      .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
      .setTimeoutAfter(NowcastLog.ANSWER_WAIT)
      .addAction(0, "Sí", action(NowcastLog.Answer.YES))
      .addAction(0, "No", action(NowcastLog.Answer.NO))
      .addAction(0, "No sé", action(NowcastLog.Answer.UNKNOWN))
      .build()
    return runCatching { requireNotNull(manager(app)).notify(record.id.toString(), QUESTION_NOTIFICATION, notification) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.isSuccess
  }

  private fun cancelQuestions(app: Context, ids: List<Long>) {
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    ids.forEach { id -> runCatching { manager.cancel(id.toString(), QUESTION_NOTIFICATION) } }
  }
}

/** Whether a notification can be shown, and what stops it. */
enum class NoticeGate(val problem: String?) {
  OPEN(null),
  PERMISSION("Insto no tiene permiso para enviar notificaciones."),
  APP("las notificaciones de Insto están apagadas en los ajustes de Android."),
  CHANNEL("en los ajustes de Android está bloqueada la categoría «${RainNoticeChannel.NAME}»."),
}

/**
 * The examples. [LIFE]: «Ver ejemplo», one rain from its notice to its end. [OTHERS]: «Ver otro aviso», one per tap, the newest
 * first. [rates]: minutes at each mm/h, null for no data. The words and the strip are the ones a forecast like that would have.
 */
enum class NowcastExample(val intensity: HourlyRain.Intensity, private val level: NowcastConfidence, private val rates: List<Pair<Int, Double?>>,
  val title: (Long, ZoneId) -> String = NowcastText::title) {
  LIGHT(HourlyRain.Intensity.LIGHT, NowcastConfidence.LOW, listOf(20 to 1.2)),
  MODERATE(HourlyRain.Intensity.MODERATE, NowcastConfidence.MEDIUM, listOf(10 to 1.5, 30 to 5.0)),
  HEAVY(HourlyRain.Intensity.HEAVY, NowcastConfidence.HIGH, listOf(10 to 4.0, 20 to 18.0, 10 to 2.0)),
  HEAVIER(HourlyRain.Intensity.HEAVY, NowcastConfidence.MEDIUM, listOf(25 to 16.0), NowcastText::heavier),
  WORSE(HourlyRain.Intensity.HEAVY, NowcastConfidence.HIGH, listOf(15 to 30.0, 15 to 6.0), NowcastText::worse),
  GAPS(HourlyRain.Intensity.MODERATE, NowcastConfidence.UNKNOWN, listOf(15 to 4.0, 10 to 0.0, 12 to 2.0, 10 to null, 15 to 1.0)),
  BEGINS(HourlyRain.Intensity.MODERATE, NowcastConfidence.MEDIUM, listOf(30 to 4.0), { _, _ -> NowcastText.BEGINS }),
  RADAR(HourlyRain.Intensity.LIGHT, NowcastConfidence.MEDIUM, listOf(20 to 1.0)),
  /** The rain followed (1.120.0): it falls, it eases and it stopped. And «Avisar cuando esté por parar». */
  RAINING(HourlyRain.Intensity.MODERATE, NowcastConfidence.MEDIUM, listOf(40 to 4.0, 70 to 0.0, 20 to 2.0)),
  EASING(HourlyRain.Intensity.LIGHT, NowcastConfidence.MEDIUM, listOf(30 to 1.0, 70 to 0.0, 20 to 2.0)),
  DRY(HourlyRain.Intensity.LIGHT, NowcastConfidence.MEDIUM, listOf(70 to 0.0, 20 to 2.0)),
  /** It no longer looks like rain and it is not known to be over (1.123.0). */
  UNSURE(HourlyRain.Intensity.LIGHT, NowcastConfidence.LOW, listOf(6 to 0.0, 1 to 0.5, 7 to 0.0, 1 to 0.5, 35 to 0.0, 20 to 2.0)),
  STOPS(HourlyRain.Intensity.LIGHT, NowcastConfidence.MEDIUM, listOf(15 to 1.5, 70 to 0.0, 20 to 2.0));

  val trust get() = NowcastConfidence.Trust(level, if (level == NowcastConfidence.HIGH) listOf(NowcastConfidence.Source.RADAR, NowcastConfidence.Source.SMN) else listOf(NowcastConfidence.Source.OPEN_METEO))
  /** The title and the detail of the last five, with the words of a real one; null for the others. */
  internal fun says(now: Long, zone: ZoneId): Pair<String, String>? {
    val stage = when (this) { RAINING -> RainFollow.Stage.RAINING; EASING -> RainFollow.Stage.EASING; DRY -> RainFollow.Stage.STOPPED; STOPS -> RainFollow.Stage.STOPPING; UNSURE -> RainFollow.Stage.UNSURE; else -> return null }
    val slots = slots(now, now)
    if (this == UNSURE) return RainFollow.Says(stage, intensity, RainOutlook.End.Unknown, null, now).let { RainFollowText.title(it, zone) to RainFollowText.detail(it, now, null, zone) }
    val end = if (this == DRY) RainOutlook.End.At(now) else (RainOutlook.read(slots, now) as RainOutlook.Ahead.Rain).end
    val after = RainOutlook.after(slots, (end as RainOutlook.End.At).at, now)
    if (this == STOPS) return RainStop.Says(true, end, after, intensity, now).let { RainStopText.title(it, now, zone) to RainStopText.detail(it, now, null, zone) }
    return RainFollow.Says(stage, intensity, end, after, now).let { RainFollowText.title(it, zone) to RainFollowText.detail(it, now, null, zone) }
  }
  internal fun slots(now: Long, startAt: Long): List<NowcastSlot> {
    val rain = rates.flatMap { (minutes, rate) -> List(minutes) { rate } }
    val before = ((startAt - now) / NowcastRules.MINUTE).toInt()
    return List(NowcastRules.REACH_MINUTES) { i ->
      NowcastSlot(now + i * NowcastRules.MINUTE, now + (i + 1) * NowcastRules.MINUTE, if (i - before in rain.indices) rain[i - before] else 0.0, null) }
  }

  companion object {
    /** Each stage and its minute since the first: all four are about the same rain, and say the same end. */
    val LIFE = listOf(MODERATE to 0, RAINING to 15, EASING to 25, DRY to 55)
    val OTHERS = listOf(UNSURE, STOPS, RADAR, HEAVIER, WORSE, GAPS, BEGINS, LIGHT, HEAVY)
  }
}

/** The words of the notices and of Ajustes. */
object NowcastText {
  const val BEGINS = "Está empezando a llover"
  fun title(startAt: Long, zone: ZoneId): String = "Lluvia probable ${near(startAt, zone)}"
  fun heavier(startAt: Long, zone: ZoneId): String = "Se larga fuerte ${near(startAt, zone)}"

  fun worse(startAt: Long, zone: ZoneId): String = "Viene más fuerte ${near(startAt, zone)}"

  /** [detail] with the confidence, only when the line has room for it: nothing else is cut for it. The time is in the title. */
  fun brief(detail: String, trust: NowcastConfidence.Trust?): String =
    trust?.let { "$detail · confianza ${it.level.text}" }?.takeIf { it.length <= BRIEF } ?: detail
  private const val BRIEF = 46
  /** «Más fuerte ~15:40 · Confianza alta». */
  fun more(strongest: String?, level: NowcastConfidence?): String? =
    listOfNotNull(strongest?.let { "Más fuerte $it" }, level?.let { "Confianza ${it.text}" }).joinToString(" · ").ifEmpty { null }
  fun sources(trust: NowcastConfidence.Trust): String = (listOf(RainbowNowcast.NAME) + trust.also.map { it.text }).joinToString(", ")

  /** A time, not «in 15 minutes»: the notice may be read later. To the nearest five minutes. */
  internal fun near(at: Long, zone: ZoneId): String = "cerca de ${least(at + 150_000L, zone)}"
  /** «las 18:10», never later than [at]: for «al menos hasta». */
  internal fun least(at: Long, zone: ZoneId): String {
    val local = Instant.ofEpochMilli(Math.floorDiv(at, 300_000L) * 300_000L).atZone(zone)
    return "${if (local.hour == 1) "la" else "las"} ${local.hour}:${local.minute.toString().padStart(2, '0')}"
  }

  fun byRadar(home: String?) = listOfNotNull("Según el radar", home?.let { "en $it, tu localidad habitual" }).joinToString(" · ")

  /** «Fuerte · unos 40 min · 8 mm». [lasts]: [RainOutlook.lasts]. [home]: the place, only when it is not where the phone is; last, so that a narrow line cuts nothing else. */
  fun detail(intensity: HourlyRain.Intensity, lasts: String?, home: String?) = listOfNotNull(intensity.word.replaceFirstChar(Char::uppercase), lasts,
    home?.let { "en $it, tu localidad habitual" }).joinToString(" · ")

  /** Beside the name of the app: who forecasts it and, again, the place that is not the phone's. */
  fun source(home: String?) = listOfNotNull(home, RainbowNowcast.NAME).joinToString(" · ")

  const val NOTED_BEFORE = "Ya lo habías anotado hace menos de media hora."
  /** What «Está lloviendo y no me avisó» answers. */
  fun noted(cause: NowcastRules.Cause?, delivery: NowcastLog.Delivery? = null): String = "Anotado. " + when (cause?.kind) {
    NowcastRules.Cause.Kind.UNDELIVERED -> "La lluvia estaba prevista, pero el aviso no te llegó: " + when (delivery) {
      NowcastLog.Delivery.BLOCKED -> "Android tiene bloqueadas las notificaciones."
      NowcastLog.Delivery.SILENCED -> "lo silenció una escena."
      else -> "no se pudo mostrar."
    }
    NowcastRules.Cause.Kind.RETRACTED -> "Hubo un aviso y se retiró."
    NowcastRules.Cause.Kind.RULE -> "Rainbow la preveía, pero la regla la frenó: ${cause.why?.text}."
    NowcastRules.Cause.Kind.NEAR -> "Apareció con menos de 3 minutos de margen."
    NowcastRules.Cause.Kind.NO_CHECK -> "No hubo una consulta en los 25 minutos anteriores${cause.gap?.let { " (${it.text})" }.orEmpty()}."
    NowcastRules.Cause.Kind.UNSEEN -> "Rainbow no la veía."
    NowcastRules.Cause.Kind.NO_DATA -> "No hubo datos útiles: los de Rainbow tenían más de 30 minutos."
    null -> "No se puede saber la causa."
  }

  const val EXAMPLE_FAILED = "No se pudo mostrar el ejemplo."

  fun question(record: NowcastLog.Record, now: Long, zone: ZoneId): String = when (record.kind) {
    NowcastLog.Kind.DETECTED -> "${RainbowNowcast.NAME} marcaba lluvia ${moment(record.startAt, now, zone)}, sin aviso previo."
    NowcastLog.Kind.RADAR -> "El radar ${SinarameRadar.NAME} preveía lluvia ${moment(record.expectedAt, now, zone, "cerca de")}."
    else -> "${RainbowNowcast.NAME} preveía lluvia ${moment(record.expectedAt, now, zone, "cerca de")}."
  }

  /** What the radar said in the last check, for a question asked about there and soon after; null otherwise. */
  fun seen(said: RadarNote?, now: Long, zone: ZoneId): String? {
    val note = looked(said, now) ?: return null
    // With the time of its image, not that of the check (1.124.0).
    return (if (note.frameAt > 0) "en la imagen de ${moment(note.frameAt, now, zone).removePrefix("a ")} " else "${moment(note.at, now, zone)} ") + if (note.view == RadarNote.View.DRY) "no veía lluvia en camino hasta ${least(note.validUntil, zone)}"
      else "veía llegar lluvia ${moment(note.startAt, now, zone, "cerca de")}"
  }
  internal const val SEEN_AGE = 15 * NowcastRules.MINUTE

  /** What the radar said a while ago, when it said something and its image is still recent. */
  internal fun looked(said: RadarNote?, now: Long): RadarNote? = said?.takeIf { note ->
    note.view != RadarNote.View.NONE && (note.view == RadarNote.View.ARRIVAL || note.dryAt(now)) && now - note.at in 0..SEEN_AGE && (note.frameAt == 0L || now - note.frameAt in 0..RadarReading.FRAME_AGE) }
  /** What the radar last said, if it was about [point]. */
  internal fun about(state: NowcastState, point: WeatherPoint): RadarNote? = state.radar?.takeIf { note ->
    state.last?.let { abs(it.at - note.at) <= NowcastRules.MINUTE && it.point.distanceTo(point) <= NowcastRules.CONFIRM_KM } == true }

  /** [minutes] with what the last check says against a dry window: the rain a trusted radar saw coming. */
  internal fun doubted(minutes: RainOutlook.Minutes, said: RadarNote?, now: Long) = looked(said, now)?.takeIf { it.trusted }.let { note -> minutes.copy(
    arrival = note?.takeIf { it.view == RadarNote.View.ARRIVAL }?.startAt, dryUntil = note?.takeIf { it.view == RadarNote.View.DRY }?.validUntil) }

  /** The radar in use, its last image and whether it is still learning. */
  fun radar(note: RadarNote?, now: Long, zone: ZoneId): String {
    if (note == null) return "Todavía no se consultó ningún radar."
    if (note.radar == null) return "Fuera de alcance: no hay un radar a ${RadarSites.REACH_KM.toInt()} km o menos."
    return listOfNotNull("En uso: ${RadarSites.name(note.radar)}",
      if (note.frameAt > 0) "último cuadro, ${moment(note.frameAt, now, zone)}" else "todavía sin cuadros",
      if (note.learned < RadarClutter.NEEDED) "aprendiendo (${note.learned} de ${RadarClutter.NEEDED})" else null).joinToString(" · ") + "." +
      (note.problem?.let { " Último error, ${moment(note.errorAt, now, zone)}: $it" } ?: "")
  }

  /** «a las 16:20», with the date when it is not today. */
  fun moment(at: Long, now: Long, zone: ZoneId, before: String = "a"): String {
    val local = Instant.ofEpochMilli(at).atZone(zone)
    val day = if (local.toLocalDate() == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) "" else "el ${local.dayOfMonth}/${local.monthValue} "
    return "$day$before ${if (local.hour == 1) "la" else "las"} ${local.hour}:${local.minute.toString().padStart(2, '0')}"
  }
}

/** The network is back after a check that failed without it (1.118.0): one job, once. */
class RainNowcastNetworkJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL) {
      try {
        runCatching { WorkerThreadAwait.await { withTimeoutOrNull(RainNowcastReceiver.WORK_MILLIS) { RainNowcastScheduler.networkBack(applicationContext) } } }
          .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      } finally {
        jobFinished(params, false)
      }
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean = false
}

/** The alarm, the answers to «¿Llovió?» and the moments the alarm must be armed again. */
class RainNowcastReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    // The example was tapped: Android closed it and there is nothing else to do.
    if (intent.action == RainNowcastScheduler.ACTION_EXAMPLE) return
    val app = context.applicationContext
    val start = if (intent.action == RainNowcastScheduler.ACTION_TICK) RainNowcastScheduler.Start.of(intent) else null
    val pending = goAsync()
    val finished = AtomicBoolean(false)
    val finish = { if (finished.compareAndSet(false, true)) runCatching { pending?.finish() } }
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    val watchdog = Runnable { finish() }
    handler.postDelayed(watchdog, BROADCAST_MILLIS)
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL) {
      try {
        runCatching {
          when (intent.action) {
            RainNowcastScheduler.ACTION_TICK -> WorkerThreadAwait.await { withTimeoutOrNull(start!!.room()) { RainNowcastScheduler.tick(app, start) } }
            RainNowcastScheduler.ACTION_ANSWER -> NowcastLog.Answer.entries.firstOrNull { it.name == intent.getStringExtra(RainNowcastScheduler.EXTRA_ANSWER) }
              ?.let { RainNowcastScheduler.answer(app, intent.getLongExtra(RainNowcastScheduler.EXTRA_ID, 0L), it) }
            RainNowcastScheduler.ACTION_DISMISSED -> RainNowcastScheduler.dismissed(app, intent.getLongExtra(RainNowcastScheduler.EXTRA_ID, 0L))
            else -> RainNowcastScheduler.rearm(app, NowcastRun.Arm.SYSTEM)
          }
        }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      } finally {
        handler.removeCallbacks(watchdog)
        finish()
      }
    }
  }

  internal companion object {
    /** 3 s for the position, 7 s for the source (the radar, at the same time, as many, and the rest 6 s) and 3 s for the points around, with room to save; the broadcast ends before 20 s in any case. */
    const val WORK_MILLIS = 15_000L
    const val BROADCAST_MILLIS = 18_000L
  }
}
