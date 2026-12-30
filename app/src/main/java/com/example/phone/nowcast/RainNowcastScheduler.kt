package com.example.phone.nowcast

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import com.example.assist.AssistActivity
import com.example.phone.DurableFiles
import com.example.phone.LocalCounters
import com.example.phone.LocalCountersStore
import com.example.phone.SceneRunner
import com.example.phone.SwallowedFailures
import com.example.phone.WorkerThreadAwait
import com.example.phone.weather.AlertCheck
import com.example.phone.weather.AndroidWeatherLocation
import com.example.phone.weather.DeviceWeatherQueries
import com.example.phone.weather.HourlyRain
import com.example.phone.weather.SmnAlert
import com.example.phone.weather.SmnAlertText
import com.example.phone.weather.SmnAlerts
import com.example.phone.weather.SmnWeatherService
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
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull

/** «Lluvia inminente (prueba)» (1.107.0): its switches, in the preferences of the proactive suggestions, and its key. */
class RainNowcastSettings(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences("proactive", Context.MODE_PRIVATE)
  private val keys = GroqKeyStore(app, "rainbow")

  fun keyStatus(): StoredKey.Status = keys.read().status
  internal fun key(): String? = readKey(keys)?.takeIf { it.isNotBlank() }
  internal fun saveKey(value: String) = keys.save(value.trim())
  internal fun clearKey() = keys.clear()

  internal fun switched(): Boolean = prefs.getBoolean(ON, false)
  /** On only with a key. Reads the key from disk: off the main thread. */
  fun on(): Boolean = switched() && key() != null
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

  companion object {
    /** Tests replace it: there is no Android Keystore there. */
    internal var readKey: (GroqKeyStore) -> String? = GroqKeyStore::readValue
    const val ON = "nowcast"
    const val FROM = "nowcast.from"
    const val UNTIL = "nowcast.until"
    const val SCENE = "nowcast.quiet_in_scene"
    const val RADAR = "nowcast.radar_confirms"
  }
}

/**
 * The Android side of «Lluvia inminente (prueba)» (1.107.0), apart from [com.example.phone.ProactiveScheduler]: one
 * alarm, one receiver and files of its own. Each alarm asks [RainNowcastSource] and [SinarameRadar] about where the phone
 * is, applies [NowcastRules] and arms the next one; nothing stays running in between. What is decided is on disk before anything is
 * notified: a process that dies there loses a notice, never repeats it.
 */
object RainNowcastScheduler {
  const val ACTION_TICK = "com.example.phone.RAIN_NOWCAST_TICK"
  const val ACTION_ANSWER = "com.example.phone.RAIN_NOWCAST_ANSWER"
  const val EXTRA_ID = "nowcast.id"
  const val EXTRA_ANSWER = "nowcast.answer"
  const val STATE_FILE = "rain-nowcast-state.json"
  const val LOG_FILE = "rain-nowcast-log.json"
  const val ACTION_EXAMPLE = "com.example.phone.RAIN_NOWCAST_EXAMPLE"
  const val NOTICE_CHANNEL = RainNoticeChannel.ID
  const val QUESTION_CHANNEL = "insto_rain_nowcast_question"
  const val NOTICE_NOTIFICATION = 47_001
  const val QUESTION_NOTIFICATION = 47_002
  const val EXAMPLE_NOTIFICATION = 47_003
  private const val REQUEST_TICK = 4_701
  private const val REQUEST_OPEN = 4_711
  private const val REQUEST_ANSWER = 4_721
  private const val REQUEST_EXAMPLE = 4_731
  private const val EXAMPLE_LIFE = NowcastRules.MINUTE
  private const val EXAMPLE_AHEAD = 15 * NowcastRules.MINUTE
  /** The other two sources only set the pace: they never hold the check. */
  private const val SIGNALS_MILLIS = 6_000L
  /**
   * The parts of an alarm that wait for each other, within [RainNowcastReceiver.WORK_MILLIS]: the position (the limit of
   * [WeatherLocationPolicy]), Rainbow's answer and the points around.
   */
  internal const val ASK_MILLIS = 7_000L
  internal const val AROUND_MILLIS = 3_000L
  /** A question waits this long for the source, and its answer serves the next one for this long. */
  private const val QUESTION_MILLIS = 6_000L
  private const val QUESTION_KEPT = 5 * NowcastRules.MINUTE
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
    SinarameRadar(app.noBackupFilesDir, save, downloaded = { count(app, LocalCounters.Key.NOWCAST_RADAR, it) }).look(place.point, attentive, clock())
  }

  /** Whether it rained at the SMN's station nearest to a point. */
  internal var stationFor: suspend (Context, WeatherPoint) -> StationRain? = { app, point -> DeviceWeatherQueries.of(app).stationRain(point) }

  private val lock = Any()
  private val running = AtomicBoolean(false)
  /** Changes when the feature is turned on or off or its key changes: an answer asked before that is dropped. */
  private val generation = AtomicLong()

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

  private fun zone(): ZoneId = ZoneId.systemDefault()
  private fun today(now: Long) = Instant.ofEpochMilli(now).atZone(zone()).toLocalDate()

  private fun count(app: Context, key: LocalCounters.Key, amount: Int = 1) {
    LocalCounters.add(key, amount.toLong())
    runCatching { LocalCountersStore(app).flush() }
  }

  // ---- What the settings do (off the main thread) --------------------------------------------------------------------

  /** Turns it on or off. False when it cannot be on: there is no key. Off cancels the alarm and what is on screen. */
  fun setOn(context: Context, on: Boolean): Boolean {
    val app = context.applicationContext
    val settings = RainNowcastSettings(app)
    if (on && settings.key() == null) return false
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

  /** Another key may work where the last one was rejected or had no requests left. */
  fun saveKey(context: Context, value: String) {
    val app = context.applicationContext
    synchronized(lock) {
      RainNowcastSettings(app).saveKey(value)
      generation.incrementAndGet()
      forget()
      update(app) { it.copy(keyRejected = false, pausedUntil = 0L, pausedBy = null, error = null, errorAt = 0L) }
    }
    rearm(app)
  }

  fun clearKey(context: Context) {
    val app = context.applicationContext
    RainNowcastSettings(app).clearKey()
    synchronized(lock) { forget() }
    setOn(app, false)
  }

  /** A restored backup may say «on» on a phone without the key, which never travels: it stays off. */
  fun restored(context: Context) {
    val app = context.applicationContext
    val settings = RainNowcastSettings(app)
    if (settings.switched() && settings.key() == null) setOn(app, false) else rearm(app)
  }

  /** «Está lloviendo y no me avisó». False when the same rain was just noted. */
  fun omission(context: Context): Boolean {
    val app = context.applicationContext
    val now = clock()
    val said = state(app).radar?.takeIf { now - it.at in 0..NowcastRules.RADAR_RECENT }?.said()
    var added = false
    var closed = emptyList<Long>()
    updateLog(app) { log ->
      log.omission(now, said)?.also { noted ->
        added = true
        // The same rain, already asked about: the person has just answered.
        val open = noted.records.filter { it.answer == NowcastLog.Answer.PENDING }.map { it.id }.toSet()
        closed = log.records.filter { it.answer == NowcastLog.Answer.PENDING && it.id !in open }.map { it.id }
      } ?: log
    }
    cancelQuestions(app, closed)
    if (added) count(app, LocalCounters.Key.NOWCAST_OMISSION)
    return added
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
    val asked = generation.get()
    val reply = ask(app, place(app))?.reply ?: return "No se pudo guardar la cuenta de consultas. No se consultó."
    synchronized(lock) {
      if (generation.get() == asked) update(app) { state ->
        when (reply) {
          is NowcastReply.Forecast -> state.answered(clock())
          is NowcastReply.Failed -> state.failed(reply, clock())
        }
      }
    }
    rearm(app)
    return when (reply) {
      is NowcastReply.Forecast -> "Rainbow respondió: ${reply.slots.size} tramos de pronóstico."
      is NowcastReply.Failed -> reply.error.text
    }
  }

  // ---- «¿Cuándo llueve?» ---------------------------------------------------------------------------------------------

  /** The last forecasts, of a question or of the alarm (1.112.0), by rounded point: only for the next question, never for the alarm. */
  private val forecasts = HashMap<WeatherPoint, RainOutlook.Minutes>()
  /** The one the notice on screen was given or last changed with, and where: what tapping it must show. */
  private var noticed: Pair<WeatherPoint, RainOutlook.Minutes>? = null

  private fun kept(point: WeatherPoint, tapped: Boolean, now: Long): RainOutlook.Minutes? = synchronized(lock) {
    forecasts.values.removeAll { now - it.fetchedAt !in 0..QUESTION_KEPT }
    noticed?.takeIf { (at, forecast) -> tapped && now - forecast.fetchedAt in 0..NOTICE_KEPT && at.distanceTo(point) <= NowcastRules.CONFIRM_KM }?.second
      ?: forecasts[point]
  }

  private fun forget() {
    forecasts.clear()
    noticed = null
  }

  /**
   * 1.111.0: Rainbow's next four hours at [point], for the question, with the notice on or off. Null when there is no
   * key, it was rejected, requests are paused or over the own limit, or nothing arrived in [QUESTION_MILLIS]. The
   * request counts like any other and its failures stay as in [probe]; the last check, the notices, the log and the
   * pace are not touched. [own]: the person's place, where the score of the notice says something. [tapped]: from the
   * notice, which must be answered with its own forecast.
   */
  suspend fun minutes(context: Context, point: WeatherPoint, own: Boolean, tapped: Boolean = false): RainOutlook.Minutes? {
    val app = context.applicationContext
    if (RainNowcastSettings(app).key() == null) return null
    val place = NowcastPlace.of(point, home = false)
    val now = clock()
    val state = state(app)
    val forecast = kept(place.point, tapped, now) ?: run {
      if (state.keyRejected || state.pausedUntil > now || state.usage.at(today(now)).blockedUntil(zone()) != null) return null
      val asked = generation.get()
      var uncounted = false
      val reply = withTimeoutOrNull(QUESTION_MILLIS) { ask(app, place)?.reply.also { uncounted = it == null } }
        ?: if (uncounted) return null else NowcastReply.Failed(NowcastError.NETWORK)
      val at = clock()
      val read = (reply as? NowcastReply.Forecast)?.let { RainOutlook.Minutes(it.slots, at) }
      synchronized(lock) {
        if (generation.get() != asked) return null
        // A city the source does not cover says nothing about the notice's own place.
        val elsewhere = !own && (reply as? NowcastReply.Failed)?.error == NowcastError.NO_COVERAGE
        if (!elsewhere) runCatching {
          update(app) { if (reply is NowcastReply.Failed) it.failed(reply, at) else it.answered(at) }
        }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
        read?.let { forecasts[place.point] = it }
      }
      if (read == null) rearm(app)
      read ?: return null
    }
    val score = if (own) log(app).rainbow() else null
    return forecast.copy(radar = NowcastText.seen(state, place, now, zone()), record = score?.takeIf { it.answered >= SCORE_MIN }?.hits())
  }

  // ---- The work of an alarm --------------------------------------------------------------------------------------------

  /** One run: the questions that are due, the check if its time came, and the next alarm. One at a time. */
  suspend fun tick(context: Context) {
    val app = context.applicationContext
    if (!running.compareAndSet(false, true)) return
    try {
      if (!RainNowcastSettings(app).on()) { synchronized(lock) { disarm(app) }; return }
      val now = clock()
      val asked = generation.get()
      val question = runCatching { log(app).due(now, zone()).isNotEmpty() }.getOrDefault(false)
      var due = false
      // The next alarm is armed before asking anything: a process that dies in between does not end the chain.
      update(app) { stored ->
        val state = stored.normalized(now)
        due = NowcastRules.due(state, RainNowcastSettings(app).hours(), now, zone(), question)
        val ran = state.copy(lastRunAt = now)
        if (due) NowcastRules.paced(ran.copy(checkedAt = now), state.attentive, now) else ran
      }
      arm(app)
      if (due) runCatchingCancellable { consult(app, asked) }
        .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      // After the check, whose answer may leave nothing to ask.
      runCatchingCancellable { questions(app, checked = due) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      arm(app)
    } finally {
      running.set(false)
    }
  }

  /** One answer of the source and what is needed to decide with it, as many times as other data arrives. */
  private class Reply(val place: NowcastPlace, slots: List<NowcastSlot>, val reading: NowcastRules.Reading, val now: Long, val snapshot: Long?, val radarConfirms: Boolean,
    private val answered: () -> Set<Long>) {
    val minutes = RainOutlook.Minutes(slots, now)
    fun decide(before: NowcastState, radar: RadarNote?, around: NowcastRules.Around?) =
      NowcastRules.decide(before, reading, place, now, radar, radarConfirms, snapshot, around, answered())
    fun attentive(signals: Signals?) = NowcastRules.attentive(reading, null, signals?.percent, signals?.warning, now)
  }

  /** The state a decision was made from, for what arrives after it. */
  private class Done(val before: NowcastState, val decision: NowcastRules.Decision, val visible: Boolean)

  /**
   * A notice that meets the rule goes out with Rainbow's answer: Open-Meteo, the SMN and the radar are not waited for,
   * unless the radar is what confirms it, and what they say is added after (1.112.0).
   */
  private suspend fun consult(app: Context, asked: Long): Unit = coroutineScope {
    val place = place(app)
    val signals = async { place?.let { signalsFor(it) } ?: Signals() }
    val radar = async { place?.let { radar(app, it, asked) } }
    val station = async { place?.takeIf { runCatching { log(app).watching(clock()) }.getOrDefault(false) }?.let { station(app, it.point) } }
    val answer = ask(app, place, snapshot = true)
    if (answer == null) {
      coroutineContext.cancelChildren()
      return@coroutineScope
    }
    val now = clock()
    val slots = (answer.reply as? NowcastReply.Forecast)?.slots
    val reading = slots?.let { NowcastRules.read(it, now) }
    if (reading == null || place == null) {
      failed(app, asked, answer.reply as? NowcastReply.Failed ?: NowcastReply.Failed(NowcastError.MALFORMED), now, signals.await(), radar.await())
      station.await()?.let { rain -> observe(app, asked, rain, place?.home == true) }
      return@coroutineScope
    }
    val reply = Reply(place, slots, reading, now, answer.snapshot, RainNowcastSettings(app).radarConfirms()) { log(app).answered() }
    var heard: RadarNote? = null
    var around: NowcastRules.Around? = null
    var decision = reply.decide(state(app), null, null)
    if (decision.notice == null && reply.radarConfirms) {
      heard = radar.await()
      decision = reply.decide(state(app), heard, null)
    }
    if (decision.askAround && reading.onset != null) {
      around = around(app, asked, place, reading.onset, now)
      decision = reply.decide(state(app), heard, around)
    }
    if (decision.notice == null) commit(app, asked, reply, radar.await(), around, signals.await())
    else commit(app, asked, reply, heard, around, null)?.let { settle(app, asked, reply, it, radar.await(), around, signals.await()) }
    station.await()?.let { observe(app, asked, it, place.home) }
  }

  private fun observe(app: Context, asked: Long, rain: StationRain, home: Boolean) = synchronized(lock) {
    if (wanted(app, asked)) updateLog(app) { it.observed(rain, home, clock()) }
    Unit
  }

  /** Null, and then the person is asked, when the SMN does not answer or says nothing of the rain there. */
  private suspend fun station(app: Context, point: WeatherPoint): StationRain? =
    runCatchingCancellable { withTimeoutOrNull(SIGNALS_MILLIS) { stationFor(app, point) } }.getOrNull()

  private fun failed(app: Context, asked: Long, failure: NowcastReply.Failed, now: Long, signals: Signals, radar: RadarNote?) = synchronized(lock) {
    if (!wanted(app, asked)) return@synchronized
    // Without Rainbow there is nothing to compare: what the radar said is kept, and no prediction of its own.
    count(app, LocalCounters.Key.NOWCAST_FAILED)
    val attentive = NowcastRules.attentive(null, state(app).last, signals.percent, signals.warning, now)
    update(app) { NowcastRules.pacedAfter(failure.error, it.failed(failure, now).heard(radar), attentive, now) }
    Unit
  }

  /** Decides on what is on disk now and does it. Null when the feature was turned off, or its key changed, while the answers were on their way. */
  private fun commit(app: Context, asked: Long, reply: Reply, radar: RadarNote?, around: NowcastRules.Around?, signals: Signals?): Done? = synchronized(lock) {
    if (!wanted(app, asked)) return@synchronized null
    val now = reply.now
    val before = state(app)
    val decision = reply.decide(before, radar, around)
    val silenced = decision.notice != null && RainNowcastSettings(app).quietInScene() && SceneRunner(app).active() != null
    val visible = decision.notice != null && !silenced && allowed(app)
    forecasts[reply.place.point] = reply.minutes
    // First the state, which stops a second notice; then the record; the notification last.
    update(app) { NowcastRules.paced(decision.state.answered(now).heard(radar), reply.attentive(signals), now) }
    record(app, decision, before, reply, radar, when {
      silenced -> NowcastLog.Notice.SILENCED
      visible -> NowcastLog.Notice.SHOWN
      else -> NowcastLog.Notice.NOT_SHOWN
    })
    if (decision.retract != null) {
      if (shown(app, decision.retract)) runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTICE_NOTIFICATION) }
      count(app, LocalCounters.Key.NOWCAST_RETRACTED)
    }
    val alert = signals?.alert(now)
    // Only the one still on screen: whoever dismissed it does not get it again.
    decision.moved?.let {
      if (shown(app, it.id)) {
        noticed = reply.place.point to reply.minutes
        notifyRain(app, it.id, it.startAt, it.heaviest, reply.place, alert, now, update = true)
      }
    }
    decision.notice?.let {
      if (visible) {
        noticed = reply.place.point to reply.minutes
        notifyRain(app, it.id, it.startAt, it.heaviest, reply.place, alert, now)
        count(app, LocalCounters.Key.NOWCAST_SHOWN)
      } else if (silenced) count(app, LocalCounters.Key.NOWCAST_SILENCED)
    }
    Done(before, decision, visible)
  }

  /** What arrived after a notice was given: the pace, what the radar said of that rain and the SMN's warning, without a sound. */
  private fun settle(app: Context, asked: Long, reply: Reply, done: Done, radar: RadarNote?, around: NowcastRules.Around?, signals: Signals) = synchronized(lock) {
    val notice = done.decision.notice ?: return@synchronized
    if (!wanted(app, asked)) return@synchronized
    val now = reply.now
    val radarRain = reply.decide(done.before, radar, around).state.radarRain
    update(app) { NowcastRules.paced(it.copy(radarRain = radarRain).heard(radar), reply.attentive(signals), now) }
    radar?.said()?.let { said -> updateLog(app) { it.seconded(notice.id, said) } }
    val alert = signals.alert(now)
    if (alert != null && done.visible && shown(app, notice.id)) notifyRain(app, notice.id, notice.startAt, notice.heaviest, reply.place, alert, now, update = true)
  }

  /** The four points around, at the same time and counted before they leave. Whatever goes wrong, the notice goes out as without them. */
  private suspend fun around(app: Context, asked: Long, place: NowcastPlace, onset: NowcastRules.Onset, now: Long): NowcastRules.Around {
    val points = NowcastRules.surroundings(place.point)
    val counted = runCatching {
      synchronized(lock) {
        if (!wanted(app, asked)) return@synchronized false
        var room = false
        update(app) { state ->
          val usage = state.usage.at(today(now))
          room = usage.roomAround()
          state.copy(usage = if (room) usage.plus(points.size) else usage)
        }
        room
      }
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }.getOrDefault(false)
    if (!counted) return NowcastRules.Around.Failed
    count(app, LocalCounters.Key.NOWCAST_QUERY, points.size)
    val source = sourceFor(app)
    val replies = coroutineScope {
      points.map { point -> async { runCatchingCancellable { withTimeoutOrNull(AROUND_MILLIS) { source.forecast(point) } }.getOrNull() } }.awaitAll()
    }
    return NowcastRules.around(onset, replies.map { reply -> (reply as? NowcastReply.Forecast)?.let { NowcastRules.read(it.slots, now) } })
  }

  private fun record(app: Context, decision: NowcastRules.Decision, before: NowcastState, reply: Reply, radar: RadarNote?, notice: NowcastLog.Notice) {
    val said = radar?.said()
    val place = reply.place
    val now = reply.now
    val previous = before.last?.takeIf { (it.home == null || it.home == place.home) && it.point.distanceTo(place.point) <= NowcastRules.CONFIRM_KM }
    // It was already dry in the check before, so nothing was missed before the notice.
    val watch = NowcastLog.Watch(previous?.takeIf { it.raining == false && now - it.at in 0..NowcastLog.WATCH_GAP }?.at ?: now, now)
    var detected = false
    updateLog(app) { stored ->
      var log = stored.checked(now, place.home, reply.reading.raining, near = previous != null)
      decision.retract?.let { log = log.retracted(it) }
      decision.moved?.let { log = log.moved(it.id, it.startAt) }
      decision.notice?.let {
        log = log.predicted(NowcastLog.Record(it.id, it.startAt, peak = it.peak, reason = it.reason, home = place.home, notice = notice, radar = said,
          around = it.around, watch = watch))
      }
      decision.radarOnly?.let {
        log = log.plus(NowcastLog.Record(it.id ?: now, it.startAt, NowcastLog.Kind.RADAR, home = place.home, notice = NowcastLog.Notice.NOT_SHOWN, radar = said,
          watch = watch))
      }
      decision.seconded?.let { id -> if (said != null) log = log.seconded(id, said) }
      if (decision.missed) {
        // What the radar says now is of rain already falling: what counts is what it said before.
        val earlier = before.radar?.takeIf { now - it.at in 0..NowcastRules.RADAR_RECENT }?.said()
        log = log.detected(now, place.home, earlier).also { detected = it != log }
      }
      log
    }
    if (detected) count(app, LocalCounters.Key.NOWCAST_DETECTED)
    if (decision.radarOnly != null) count(app, LocalCounters.Key.NOWCAST_RADAR_ONLY)
  }

  private fun wanted(app: Context, asked: Long) = generation.get() == asked && RainNowcastSettings(app).on()

  /** Whatever goes wrong with the radar, the check goes on without it. */
  private suspend fun radar(app: Context, place: NowcastPlace, asked: Long): RadarNote? = runCatchingCancellable {
    radarFor(app, place, state(app).attentive) { write ->
      synchronized(lock) { wanted(app, asked).also { if (it) write() } }
    }
  }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull()

  private class Asked(val reply: NowcastReply, val snapshot: Long? = null)

  /**
   * One request within the own limit, counted before it leaves; null when it could not be counted. With [snapshot] it
   * also asks, at the same time, how new the source's data is: that is not counted, and its failure changes nothing.
   */
  private suspend fun ask(app: Context, place: NowcastPlace?, snapshot: Boolean = false): Asked? {
    if (place == null) return Asked(NowcastReply.Failed(NowcastError.NO_PLACE))
    val now = clock()
    var blocked: Long? = null
    val counted = runCatching {
      update(app) { state ->
        val usage = state.usage.at(today(now))
        blocked = usage.blockedUntil(zone())
        state.copy(usage = if (blocked == null) usage.plus(1) else usage)
      }
    }
    if (counted.isFailure) {
      counted.exceptionOrNull()?.let { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
      return null
    }
    blocked?.let { return Asked(NowcastReply.Failed(NowcastError.CAP, it - now)) }
    count(app, LocalCounters.Key.NOWCAST_QUERY)
    val source = sourceFor(app)
    if (!snapshot) return Asked(source.forecast(place.point))
    return coroutineScope {
      val renewed = async { runCatchingCancellable { withTimeoutOrNull(RainbowNowcast.SNAPSHOT_MILLIS) { source.snapshot() } }.getOrNull() }
      val reply = withTimeoutOrNull(ASK_MILLIS) { source.forecast(place.point) } ?: NowcastReply.Failed(NowcastError.NETWORK)
      Asked(reply, renewed.await())
    }
  }

  /**
   * Where the phone is, whatever the weather mode: a position under 10 minutes old or one of up to 3 seconds, the
   * limits of [WeatherLocationPolicy], and then what [NowcastPlace.phone] still accepts. Never the anchored point of the
   * weather cards. Otherwise the habitual locality, also when the location permission was taken away.
   */
  private suspend fun place(app: Context): NowcastPlace? {
    val android = AndroidWeatherLocation(app)
    val fix = WeatherFixResolver(WeatherLocationPolicy(), clock, SystemClock::elapsedRealtime, android::permitted, android::last, android::current)
      .resolve()
    NowcastPlace.phone(fix.position, fix.fix, state(app).last.takeIf { android.permitted() }, clock())?.let { return it }
    return DeviceWeatherQueries.of(app).homePlace()?.let { (name, point) -> NowcastPlace.of(point, home = true, name) }
  }

  /** [alerts]: the SMN's short-term warnings in force at the place, newest first; null when they could not be read. */
  internal class Signals(val percent: Int? = null, val alerts: List<SmnAlert>? = null) {
    val warning: Boolean? get() = alerts?.isNotEmpty()
    fun alert(now: Long): SmnAlert? = alerts?.firstOrNull { SmnAlerts.current(it, now) }
  }

  /** Open-Meteo's hours and the SMN's warnings, from the caches of the weather answers. Null for what failed. */
  private suspend fun signals(place: NowcastPlace): Signals = coroutineScope {
    val service = SmnWeatherService.shared
    val now = clock()
    val percent = async {
      runCatchingCancellable {
        withTimeoutOrNull(SIGNALS_MILLIS) { service.hourly(place.point) }
          ?.let { HourlyRain.window(it.hours, now, now + NowcastRules.HOURLY_AHEAD).mapNotNull { hour -> hour.probability }.maxOrNull() }
      }.getOrNull()
    }
    val alerts = async {
      runCatchingCancellable {
        (withTimeoutOrNull(SIGNALS_MILLIS) { service.alerts(place.point) } as? AlertCheck.Checked)?.active
      }.getOrNull()
    }
    Signals(percent.await(), alerts.await())
  }

  // ---- «¿Llovió?» --------------------------------------------------------------------------------------------------------

  /** What Rainbow and the SMN settle together is not asked. [checked]: this run asked the source, and the station with it. */
  private suspend fun questions(app: Context, checked: Boolean) {
    val now = clock()
    val last = state(app).last?.takeIf { !checked && it.home != null && now - it.at in 0..NowcastLog.WATCH_GAP && log(app).due(now, zone()).isNotEmpty() }
    val rain = last?.let { station(app, it.point) }
    var due = emptyList<NowcastLog.Record>()
    updateLog(app) { stored ->
      val log = (if (rain == null) stored else stored.observed(rain, last.home == true, now)).settled(now).expired(now)
      due = log.due(now, zone())
      due.fold(log) { all, record -> all.asked(record.id, now) }
    }
    if (allowed(app)) due.forEach { notifyQuestion(app, it, now) }
  }

  fun answer(context: Context, id: Long, answer: NowcastLog.Answer) {
    val app = context.applicationContext
    updateLog(app) { it.expired(clock()).answered(id, answer) }
    cancelQuestions(app, listOf(id))
  }

  /** The notice was tapped. */
  fun opened(context: Context) = count(context.applicationContext, LocalCounters.Key.NOWCAST_OPENED)

  // ---- Alarm ---------------------------------------------------------------------------------------------------------------

  /** Arms the alarm again from what is saved, without asking anything: a boot, an update, a clock change, Insto opened. */
  fun rearm(context: Context) {
    val app = context.applicationContext
    synchronized(lock) {
      if (!RainNowcastSettings(app).on()) { disarm(app); return }
      val now = clock()
      update(app) { it.normalized(now) }
      arm(app)
    }
  }

  private fun tickIntent(app: Context, flags: Int = PendingIntent.FLAG_UPDATE_CURRENT): PendingIntent? = PendingIntent.getBroadcast(app, REQUEST_TICK,
    Intent(app, RainNowcastReceiver::class.java).setAction(ACTION_TICK), flags or PendingIntent.FLAG_IMMUTABLE)

  /**
   * One pending alarm (the same PendingIntent replaces it), at least [NowcastRules.ALARM_GAP] after the last run: six an
   * hour at most, of the 72 exact ones Android lets an app have while idle. Without the exact alarms permission it uses
   * an ordinary alarm: the inexact ones allowed while idle are very few, and the timers and reminders need them.
   */
  private fun arm(app: Context) = synchronized(lock) {
    val alarms = app.getSystemService(AlarmManager::class.java) ?: return@synchronized
    val settings = RainNowcastSettings(app)
    if (!settings.on()) return@synchronized disarm(app)
    val at = NowcastRules.alarmAt(state(app), settings.hours(), log(app).nextQuestion(zone()), clock(), zone()) ?: return@synchronized disarm(app)
    val intent = tickIntent(app) ?: return@synchronized
    runCatching {
      if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, intent)
      else alarms.set(AlarmManager.RTC_WAKEUP, at, intent)
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    Unit
  }

  private fun disarm(app: Context) {
    val pending = tickIntent(app, PendingIntent.FLAG_NO_CREATE) ?: return
    app.getSystemService(AlarmManager::class.java)?.cancel(pending)
    pending.cancel()
  }

  private fun stop(app: Context) {
    disarm(app)
    val open = log(app).records.filter { it.answer == NowcastLog.Answer.PENDING }.map { it.id }
    runCatching { app.getSystemService(NotificationManager::class.java)?.run { cancel(NOTICE_NOTIFICATION); cancel(EXAMPLE_NOTIFICATION) } }
    noticed = null
    cancelQuestions(app, open)
    update(app) { it.stopped() }
    SinarameRadar.forgetFrames(app.noBackupFilesDir)
    updateLog(app) { it.closed() }
  }

  // ---- Notifications ---------------------------------------------------------------------------------------------------------

  private fun allowed(app: Context): Boolean =
    app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

  private fun manager(app: Context): NotificationManager? = app.getSystemService(NotificationManager::class.java)?.apply {
    RainNoticeChannel.ensure(app, this)
    createNotificationChannel(NotificationChannel(QUESTION_CHANNEL, "Insto · ¿llovió? (prueba)", NotificationManager.IMPORTANCE_LOW).apply {
      description = "Después de cada lluvia prevista, para medir si acierta. Sin sonido."
      setSound(null, null)
      enableVibration(false)
    })
  }

  /** Whether the notice on screen is [id]: there is one at a time, and it may be of the other origin. Up to 1.111.0 it did not say. */
  private fun shown(app: Context, id: Long): Boolean = runCatching {
    app.getSystemService(NotificationManager::class.java)?.activeNotifications
      ?.any { it.id == NOTICE_NOTIFICATION && it.notification.extras.getLong(EXTRA_ID, id) == id }
  }.getOrNull() == true

  /** [peak]: the highest rate expected of the whole rain. [update]: the notice on screen changes without a sound. */
  private fun notifyRain(app: Context, id: Long, startAt: Long, peak: Double, place: NowcastPlace, alert: SmnAlert?, now: Long, update: Boolean = false) {
    val open = PendingIntent.getActivity(app, REQUEST_OPEN, Intent(app, AssistActivity::class.java)
      .setAction(AssistActivity.ACTION_NOWCAST_RAIN).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = rainNotice(app, NowcastText.title(startAt, zone()), HourlyRain.intensityOf(peak.toBigDecimal()), NowcastText.detail(peak, place),
      alert?.let(SmnAlertText::line), alert?.let { NowcastText.expanded(peak, place, it) })
      .setContentIntent(open).setOnlyAlertOnce(update)
      .addExtras(android.os.Bundle().apply { putLong(EXTRA_ID, id) })
      .setTimeoutAfter(startAt + NowcastRules.NOTICE_LIFE - now)
      .build()
    runCatching { manager(app)?.notify(NOTICE_NOTIFICATION, notification) }
  }

  /**
   * What a notice and its example share: the channel, the words and the drawing. The words also go in the extras, for the
   * watches and the accessibility services. Without the views, the notice goes out as up to 1.114.1.
   */
  private fun rainNotice(app: Context, title: String, intensity: HourlyRain.Intensity, detail: String, alert: String? = null, expanded: String? = null) =
    NotificationCompat.Builder(app, NOTICE_CHANNEL)
      .setSmallIcon(com.example.R.drawable.ic_insto_live)
      .setContentTitle(title).setContentText(detail).setAutoCancel(true)
      .apply {
        runCatching { RainNoticeViews.collapsed(app, intensity, title, detail) to RainNoticeViews.open(app, intensity, title, detail, alert) }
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
   */
  fun example(context: Context, intensity: HourlyRain.Intensity): String? {
    val app = context.applicationContext
    val manager = app.getSystemService(NotificationManager::class.java) ?: return NowcastText.EXAMPLE_FAILED
    if (!allowed(app) || !manager.areNotificationsEnabled()) return NowcastText.EXAMPLE_NOT_ALLOWED
    return runCatching {
      RainNoticeChannel.ensure(app, manager)
      if (manager.getNotificationChannel(NOTICE_CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return NowcastText.EXAMPLE_BLOCKED
      // A notification with nothing to open is not closed by a tap.
      val close = PendingIntent.getBroadcast(app, REQUEST_EXAMPLE, Intent(app, RainNowcastReceiver::class.java).setAction(ACTION_EXAMPLE),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
      manager.notify(EXAMPLE_NOTIFICATION, rainNotice(app, "Ejemplo · ${NowcastText.title(clock() + EXAMPLE_AHEAD, zone())}", intensity,
        NowcastText.detail(intensity, null)).setContentIntent(close).setTimeoutAfter(EXAMPLE_LIFE).build())
    }.fold({ null }) {
      SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it)
      NowcastText.EXAMPLE_FAILED
    }
  }

  private fun notifyQuestion(app: Context, record: NowcastLog.Record, now: Long) {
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
    runCatching { manager(app)?.notify(record.id.toString(), QUESTION_NOTIFICATION, notification) }
  }

  private fun cancelQuestions(app: Context, ids: List<Long>) {
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    ids.forEach { id -> runCatching { manager.cancel(id.toString(), QUESTION_NOTIFICATION) } }
  }
}

/** The words of the notices and of Ajustes. */
object NowcastText {
  /** A time, not «in 15 minutes»: the notice may be read later. To the nearest five minutes. */
  fun title(startAt: Long, zone: ZoneId): String {
    val local = Instant.ofEpochMilli(Math.floorDiv(startAt + 150_000L, 300_000L) * 300_000L).atZone(zone)
    return "Lluvia probable cerca de ${if (local.hour == 1) "la" else "las"} ${local.hour}:${local.minute.toString().padStart(2, '0')}"
  }

  /** The place only when it is not where the phone is. */
  fun detail(peak: Double, place: NowcastPlace) = detail(HourlyRain.intensityOf(peak.toBigDecimal()), place.name?.takeIf { place.home })
  fun detail(intensity: HourlyRain.Intensity, home: String?) = listOfNotNull(intensity.word.replaceFirstChar(Char::uppercase),
    home?.let { "en $it, tu localidad habitual" }, RainbowNowcast.NAME).joinToString(" · ")

  /** The same, with the SMN's short-term warning in force. */
  fun expanded(peak: Double, place: NowcastPlace, alert: SmnAlert) = "${detail(peak, place)}\n${SmnAlertText.line(alert)}"

  const val EXAMPLE_NOT_ALLOWED = "No se puede mostrar: Insto no tiene permiso para enviar notificaciones."
  const val EXAMPLE_BLOCKED = "No se puede mostrar: en los ajustes de Android está bloqueada la categoría «${RainNoticeChannel.NAME}»."
  const val EXAMPLE_FAILED = "No se pudo mostrar el ejemplo."

  fun question(record: NowcastLog.Record, now: Long, zone: ZoneId): String = when (record.kind) {
    NowcastLog.Kind.DETECTED -> "${RainbowNowcast.NAME} marcaba lluvia ${moment(record.startAt, now, zone)}, sin aviso previo."
    NowcastLog.Kind.RADAR -> "El radar ${SinarameRadar.NAME} preveía lluvia ${moment(record.expectedAt, now, zone, "cerca de")}."
    else -> "${RainbowNowcast.NAME} preveía lluvia ${moment(record.expectedAt, now, zone, "cerca de")}."
  }

  /** What the radar said in the last check, for a question asked about there and soon after; null otherwise. */
  fun seen(state: NowcastState, place: NowcastPlace, now: Long, zone: ZoneId): String? {
    val note = state.radar?.takeIf { it.view != RadarNote.View.NONE && now - it.at in 0..SEEN_AGE } ?: return null
    val last = state.last?.takeIf { abs(it.at - note.at) <= NowcastRules.MINUTE && it.point.distanceTo(place.point) <= NowcastRules.CONFIRM_KM }
    if (last == null) return null
    return "${moment(note.at, now, zone)} " + if (note.view == RadarNote.View.DRY) "no veía lluvia en camino"
      else "veía llegar lluvia ${moment(note.startAt, now, zone, "cerca de")}"
  }
  private const val SEEN_AGE = 15 * NowcastRules.MINUTE

  /** The radar in use, its last image and whether it is still learning. */
  fun radar(note: RadarNote?, now: Long, zone: ZoneId): String {
    if (note == null) return "Todavía no se consultó ningún radar."
    if (note.radar == null) return "Fuera de alcance: no hay un radar a ${RadarSites.REACH_KM.toInt()} km o menos."
    return listOfNotNull("En uso: ${RadarSites.name(note.radar)}",
      if (note.frameAt > 0) "último cuadro, ${moment(note.frameAt, now, zone)}" else "todavía sin cuadros",
      if (note.learned < RadarClutter.NEEDED) "aprendiendo (${note.learned} de ${RadarClutter.NEEDED})" else null).joinToString(" · ") + "." +
      (note.error?.let { " Último error, ${moment(note.errorAt, now, zone)}: ${it.text}" } ?: "")
  }

  /** «a las 16:20», with the date when it is not today. */
  fun moment(at: Long, now: Long, zone: ZoneId, before: String = "a"): String {
    val local = Instant.ofEpochMilli(at).atZone(zone)
    val day = if (local.toLocalDate() == Instant.ofEpochMilli(now).atZone(zone).toLocalDate()) "" else "el ${local.dayOfMonth}/${local.monthValue} "
    return "$day$before ${if (local.hour == 1) "la" else "las"} ${local.hour}:${local.minute.toString().padStart(2, '0')}"
  }
}

/** The alarm, the answers to «¿Llovió?» and the moments the alarm must be armed again. */
class RainNowcastReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    // The example was tapped: Android closed it and there is nothing else to do.
    if (intent.action == RainNowcastScheduler.ACTION_EXAMPLE) return
    val app = context.applicationContext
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
            RainNowcastScheduler.ACTION_TICK -> WorkerThreadAwait.await { withTimeoutOrNull(WORK_MILLIS) { RainNowcastScheduler.tick(app) } }
            RainNowcastScheduler.ACTION_ANSWER -> NowcastLog.Answer.entries.firstOrNull { it.name == intent.getStringExtra(RainNowcastScheduler.EXTRA_ANSWER) }
              ?.let { RainNowcastScheduler.answer(app, intent.getLongExtra(RainNowcastScheduler.EXTRA_ID, 0L), it) }
            else -> RainNowcastScheduler.rearm(app)
          }
        }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      } finally {
        handler.removeCallbacks(watchdog)
        finish()
      }
    }
  }

  internal companion object {
    /** 3 s for the position, 7 s for the source (the radar and the rest, at the same time, 6 s) and 3 s for the points around, with room to save; the broadcast ends before 20 s in any case. */
    const val WORK_MILLIS = 15_000L
    const val BROADCAST_MILLIS = 18_000L
  }
}
