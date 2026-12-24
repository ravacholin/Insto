package com.example.phone

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.provider.CalendarContract
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import java.io.File
import java.util.Calendar
import java.util.concurrent.Executors
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Ajustes › Sugerencias proactivas (1.46.0): each one has its own switch, off by default, and the rain notice its time,
 * days, span «afuera» and threshold. Kept in the preferences `proactive`.
 */
class ProactiveSettings(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("proactive", Context.MODE_PRIVATE)

  fun scenesOn(): Boolean = prefs.getBoolean("scenes", false)
  fun rainOn(): Boolean = prefs.getBoolean("rain", false)
  fun setScenes(on: Boolean) = prefs.edit().putBoolean("scenes", on).apply()
  fun setRain(on: Boolean) = prefs.edit().putBoolean("rain", on).apply()
  /** 1.58.0: the evening notice before a holiday with an alarm set, on by default, and its time (21:00). */
  fun holidaysOn(): Boolean = prefs.getBoolean("holidays", true)
  fun setHolidays(on: Boolean) = prefs.edit { putBoolean("holidays", on) }
  fun holidayMinute(): Int = prefs.getInt("holidays.minute", Holidays.DEFAULT_NOTICE_MINUTE).coerceIn(0, 24 * 60 - 1)
  fun setHolidayMinute(minute: Int) = prefs.edit { putInt("holidays.minute", minute.coerceIn(0, 24 * 60 - 1)) }
  /** 1.61.0: the reverse notice, the evening before a working day without an alarm; off by default, at the same time. */
  fun workdayAlarmOn(): Boolean = prefs.getBoolean("holidays.workday", false)
  fun setWorkdayAlarm(on: Boolean) = prefs.edit { putBoolean("holidays.workday", on) }
  /** Anything that needs the proactive alarm. */
  fun anyOn(): Boolean = scenesOn() || rainOn() || holidaysOn() || workdayAlarmOn()

  fun rain(): RainSettings = RainSettings(
    prefs.getInt("rain.alert", 7 * 60 + 30).coerceIn(0, 24 * 60 - 1),
    prefs.getStringSet("rain.days", null)?.mapNotNull { it.toIntOrNull() }?.filter { it in Calendar.SUNDAY..Calendar.SATURDAY }?.toSet()
      ?: (Calendar.SUNDAY..Calendar.SATURDAY).toSet(),
    prefs.getInt("rain.from", 8 * 60).coerceIn(0, 24 * 60),
    prefs.getInt("rain.until", 20 * 60).coerceIn(0, 24 * 60),
    prefs.getInt("rain.threshold", 60).takeIf { it in RainSettings.THRESHOLDS } ?: 60,
  )

  fun saveRain(settings: RainSettings) {
    prefs.edit().putInt("rain.alert", settings.alertMinute).putStringSet("rain.days", settings.days.map { it.toString() }.toSet())
      .putInt("rain.from", settings.outFrom).putInt("rain.until", settings.outUntil).putInt("rain.threshold", settings.threshold).apply()
  }
}

/**
 * The Android side of the proactive suggestions (1.46.0): reads where the phone is ([PlaceTriggers], wifi and, without
 * it, 150 m proximity), the person's own calendars and the forecast ([com.example.phone.weather.DeviceWeatherQueries],
 * SMN then its backup), applies [SceneSuggestionRules] and [RainAlertRules], and posts local notifications. Never
 * WhatsApp, the log or Instinct; nothing runs on its own. One exact alarm, armed again after a reboot, an update or a
 * clock change, like [SceneReceiver] and the reminders. Works off the main thread.
 */
object ProactiveScheduler {
  const val ACTION_TICK = "com.example.phone.PROACTIVE_TICK"
  const val ACTION_NETWORK = "com.example.phone.PROACTIVE_NETWORK"
  const val ACTION_RAIN_NETWORK = "com.example.phone.PROACTIVE_RAIN_NETWORK"
  const val ACTION_DISMISS_SCENE = "com.example.phone.PROACTIVE_DISMISS_SCENE"
  const val ACTION_DISMISS_RAIN = "com.example.phone.PROACTIVE_DISMISS_RAIN"
  const val ACTION_DISMISS_HOLIDAY = "com.example.phone.PROACTIVE_DISMISS_HOLIDAY"
  const val ACTION_DISMISS_WORKDAY = "com.example.phone.PROACTIVE_DISMISS_WORKDAY"
  const val EXTRA_SCENE = "scene"
  const val EXTRA_ENDS_AT = "endsAt"
  const val EXTRA_MINUTES = "minutes"
  const val STATE_FILE = "proactive-state.json"
  const val SCENE_CHANNEL = "insto_proactive_scenes"
  const val RAIN_CHANNEL = "insto_proactive_rain"
  const val HOLIDAY_CHANNEL = "insto_proactive_holidays"
  const val SCENE_NOTIFICATION = 46_001
  const val RAIN_NOTIFICATION = 46_002
  const val HOLIDAY_NOTIFICATION = 46_003
  const val WORKDAY_NOTIFICATION = 46_004
  private const val CALENDAR_GROUP_MILLIS = 10_000L
  /** The real time; tests replace it. */
  internal var clock: () -> Long = System::currentTimeMillis

  private val worker by lazy { Executors.newSingleThreadExecutor { Thread(it, "insto-proactivas") } }
  private val lock = Any()
  /** Whether this process left the callback registered; null until it knows (another process may have left one). */
  @Volatile private var networkWatched: Boolean? = null

  /** Something changed (a network, a proximity alert, the app opened, a setting): evaluate on the worker. */
  fun signal(context: Context) {
    val app = context.applicationContext
    if (!ProactiveSettings(app).anyOn()) { worker.execute { runCatching { disarm(app) } }; return }
    worker.execute { runCatching { evaluate(app) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) } }
  }

  /**
   * The process's own monitor saw the network change (1.95.0, [NetworkMoves]): the scenes hear of a wifi reached or
   * left, and a rain notice waiting for Internet of its return. What was already suggested is not suggested again.
   */
  internal fun networkChanged(context: Context, move: NetworkMoves.Move) {
    val app = context.applicationContext
    worker.execute {
      runCatching {
        val settings = ProactiveSettings(app)
        val rainWaits = move.backOnline && settings.rainOn() &&
          state(app).let { it.rainRetryOffline && it.rainRetryPending(ProactiveState.day(clock())) }
        if (move.wifiChanged && settings.scenesOn() || rainWaits) evaluate(app)
      }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    }
  }

  // ---- State -----------------------------------------------------------------------------------------------------

  private fun file(context: Context) = File(context.noBackupFilesDir, STATE_FILE)

  fun state(context: Context): ProactiveState = synchronized(lock) {
    runCatching { DurableFiles.readOrSetAside(file(context), ProactiveState()) { ProactiveState.decode(it) } }.getOrDefault(ProactiveState())
  }

  private fun update(context: Context, change: (ProactiveState) -> ProactiveState): ProactiveState = synchronized(lock) {
    val next = change(state(context))
    runCatching { DurableFiles.writeAtomically(file(context), next.encode()) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    next
  }

  private fun count(context: Context, key: LocalCounters.Key) {
    LocalCounters.add(key)
    runCatching { LocalCountersStore(context).flush() }
  }

  /** A scene was ended by hand or undone (1.46.0): it is not suggested again for 3 hours. */
  fun sceneEnded(context: Context, scene: String) {
    val app = context.applicationContext
    runCatching { update(app) { it.ended(scene, clock()).copy(current = it.current?.takeIf { c -> SceneParser.key(c.scene) != SceneParser.key(scene) }) } }
  }

  /** «Activar» (notification or chip): counted, and the suggestion is no longer on screen. */
  fun accepted(context: Context) {
    val app = context.applicationContext
    count(app, LocalCounters.Key.PROACTIVE_SCENE_ACCEPTED)
    update(app) { it.copy(current = null) }
    runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(SCENE_NOTIFICATION) }
  }

  /** «Ahora no», a swipe or a long press on the chip: not suggested again today. */
  fun dismissed(context: Context, scene: String) {
    val app = context.applicationContext
    count(app, LocalCounters.Key.PROACTIVE_SCENE_DISMISSED)
    val now = clock()
    update(app) { it.dismissedNow(scene, ProactiveState.day(now)) }
    runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(SCENE_NOTIFICATION) }
  }

  fun rainOpened(context: Context) {
    count(context.applicationContext, LocalCounters.Key.PROACTIVE_RAIN_ACCEPTED)
    runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(RAIN_NOTIFICATION) }
  }

  /** The panel's chip (1.46.0): the suggestion still valid, its scene not on. Null otherwise. */
  fun chip(context: Context, now: Long = clock()): HabitSuggestions.Suggestion? {
    val app = context.applicationContext
    if (!ProactiveSettings(app).scenesOn()) return null
    val current = state(app).valid(now) ?: return null
    if (SceneRunner(app).active()?.let { SceneParser.key(it.name) == SceneParser.key(current.scene) } == true) return null
    val seconds = SceneSuggestionRules.seconds(current.endsAt, current.defaultMinutes, now)
    return HabitSuggestions.Suggestion("proactive:" + SceneParser.key(current.scene),
      "Activar " + SceneText.title(current.scene).replaceFirstChar { it.lowercase() } +
        (current.endsAt?.takeIf { seconds > 0 }?.let { " hasta las " + ArrivalText.clock(it) } ?: ""),
      PhoneCommand.Scene(current.scene, seconds), HabitSuggestions.Kind.PROACTIVE)
  }

  // ---- Evaluation --------------------------------------------------------------------------------------------------

  fun evaluate(context: Context) {
    val app = context.applicationContext
    val settings = ProactiveSettings(app)
    val now = clock()
    val wakes = ArrayList<Long>()
    if (settings.scenesOn()) scenes(app, now)?.let(wakes::add) else { syncPlaces(app, emptySet()); watchNetwork(app, false) }
    if (settings.rainOn()) rain(app, settings.rain(), now)?.let(wakes::add) else watchRainNetwork(app, false)
    if (settings.holidaysOn() || settings.workdayAlarmOn())
      runCatching { holiday(app, settings.holidaysOn(), settings.workdayAlarmOn(), settings.holidayMinute(), now) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull()?.let(wakes::add)
    arm(app, wakes.filter { it > now }.minOrNull())
  }

  private fun scenes(app: Context, now: Long): Long? {
    val stored = runCatching { SceneStore(app).readStrict() }.getOrNull()
    val scenes = suggested(stored.orEmpty())
    val places = scenes.flatMap { it.places }.mapNotNull { Place.alias(it) }.toSet()
    syncPlaces(app, places.takeIf { stored != null })
    watchNetwork(app, places.any { PlaceTriggers.source(app, it) == PlaceTriggers.WIFI && PlaceTriggers.wifi(app, it) != null })
    if (scenes.isEmpty()) return null
    val seen = if (places.isEmpty()) emptyMap() else runCatching { PlaceTriggers.presence(app, now) }.getOrDefault(emptyMap())
    val here = places.associate { place -> place.alias to (seen[place.code] == true) }
    val events = if (SceneSuggestionRules.readsCalendar(true, scenes, calendarAllowed(app)))
      events(app, now, SceneSuggestionRules.HORIZON_MILLIS) else null
    val day = ProactiveState.day(now)
    var suggestion: SceneSuggestionRules.Suggestion? = null
    val state = update(app) { previous ->
      val located = previous.forDay(day).located(here, now)
      suggestion = SceneSuggestionRules.decide(now, ProactiveState.minuteOfDay(now), day, scenes, located.presence, events.orEmpty(),
        SceneRunner(app).active()?.name, located)
      suggestion?.let { located.suggestedNow(it, day, now) } ?: located
    }
    suggestion?.let { notifyScene(app, it); count(app, LocalCounters.Key.PROACTIVE_SCENE_SHOWN) }
    val wifiCheck = if (places.isEmpty()) null else runCatching { PlaceTriggers.nextCheck(app, now) }.getOrNull()
    return listOfNotNull(SceneSuggestionRules.nextCheck(now, scenes, state.presence, events), wifiCheck).minOrNull()
  }

  private fun suggested(scenes: List<SceneDefinition>): List<SceneSuggestionRules.Scene> = scenes.filter { !it.suggest.isEmpty }
    .map { SceneSuggestionRules.Scene(it.name, it.suggest.places, it.suggest.keywords, it.defaultMinutes) }

  private fun calendarAllowed(app: Context): Boolean =
    app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

  /** Since when a change of the calendar waits for [CALENDAR_GROUP_MILLIS]: a sync tells dozens at once. */
  private val calendarQueued = java.util.concurrent.atomic.AtomicBoolean(false)

  /**
   * The calendar changed, or can be read now (1.101.0, [InstinctStateWatcher]): the scenes' next check follows the event
   * added, moved or cancelled. One evaluation per burst, and none unless a scene waits for an event.
   */
  fun calendarChanged(context: Context) {
    val app = context.applicationContext
    if (!ProactiveSettings(app).scenesOn() || !calendarQueued.compareAndSet(false, true)) return
    com.example.BackgroundScope.scope.launch {
      kotlinx.coroutines.delay(CALENDAR_GROUP_MILLIS)
      // Before reading: a change that arrives from here on asks again.
      calendarQueued.set(false)
      worker.execute {
        runCatching {
          val scenes = suggested(SceneStore(app).readStrict())
          if (SceneSuggestionRules.readsCalendar(ProactiveSettings(app).scenesOn(), scenes, calendarAllowed(app))) evaluate(app)
        }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      }
    }
  }

  /**
   * The person's own timed events around now (1 h back, [aheadMillis] ahead: 6 h for «hasta que termine…», [UntilWatch]);
   * never subscriptions, all-day or declined.
   */
  internal fun events(app: Context, now: Long, aheadMillis: Long = 6 * 60 * 60_000L): List<SceneSuggestionRules.CalendarRow> {
    if (!calendarAllowed(app)) return emptyList()
    val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().also {
      android.content.ContentUris.appendId(it, now - 60 * 60_000L)
      android.content.ContentUris.appendId(it, now + aheadMillis)
    }.build()
    val projection = arrayOf(CalendarContract.Instances._ID, CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN,
      CalendarContract.Instances.END, CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.CALENDAR_ACCESS_LEVEL,
      CalendarContract.Instances.SELF_ATTENDEE_STATUS, CalendarContract.Instances.STATUS)
    val rows = ArrayList<SceneSuggestionRules.CalendarRow>()
    runCatching {
      app.contentResolver.query(uri, projection, null, null, "${CalendarContract.Instances.BEGIN} ASC")?.use { c ->
        while (c.moveToNext() && rows.size < 200) rows += SceneSuggestionRules.CalendarRow(c.getLong(0).toString(), c.getString(1).orEmpty(),
          c.getLong(2), c.getLong(3), c.getInt(4) != 0, c.getInt(5),
          c.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED, c.getInt(7) == CalendarContract.Events.STATUS_CANCELED)
      }
    }
    return rows.filter(SceneSuggestionRules::own)
  }

  /**
   * The evening before a holiday or a non-working day (1.58.0): «Mañana es feriado (…) y tenés una alarma a las 7:00»,
   * when the next alarm Android knows ([AlarmManager.getNextAlarmClock]) falls tomorrow. Never changes the alarm; at
   * most one notice per holiday, marked before it is posted. The list is refreshed here once a week. 1.61.0: with
   * [workday], also the reverse, «Mañana es día laborable y no tenés ninguna alarma puesta» ([Holidays.missingAlarm]).
   */
  private fun holiday(app: Context, holidays: Boolean, workday: Boolean, noticeMinute: Int, now: Long): Long {
    val zone = java.time.ZoneId.systemDefault()
    val local = java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(now), zone)
    val snapshot = HolidayStore.read(app)
    // The weekly download runs apart and evaluates again when it ends; it never holds this worker.
    if (HolidayStore.dueInBackground(app, now)) com.example.BackgroundScope.scope.launch {
      // Each request has its own limits in [ProviderHttp]; a failure is recorded, so it is not tried again for hours.
      // Cancelación: se traga a propósito, nadie cancela este trabajo del proceso y lo que sigue no suspende.
      runCatching { HolidayStore.refresh(app, now = now) }
      if (!HolidayStore.dueInBackground(app, clock())) signal(app)
    }
    val alarm = nextAlarm(app, zone)
    val before = state(app)
    val notice = if (holidays) Holidays.notice(snapshot.list, local, noticeMinute, alarm, before.holidayNotified) else null
    if (notice != null) {
      update(app) { it.copy(holidayNotified = notice.key) }
      notifyHoliday(app, notice)
      count(app, LocalCounters.Key.HOLIDAY_NOTICE_SHOWN)
    }
    val missing = if (workday) Holidays.missingAlarm(snapshot.list, snapshot.years, local, noticeMinute, alarm, before.workdayNotified) else null
    if (missing != null) {
      update(app) { it.copy(workdayNotified = missing.key) }
      notifyWorkday(app, missing)
      count(app, LocalCounters.Key.WORKDAY_ALARM_SHOWN)
    }
    return Holidays.nextNoticeCheck(local, noticeMinute).atZone(zone).toInstant().toEpochMilli()
  }

  /**
   * The next alarm changed (1.62.0, [AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED]): the holiday and working-day
   * notices still on screen are checked again with [Holidays.stillValid]. One that is no longer true goes; the holiday
   * one says the alarm's new time. Nothing new is posted from here, and the days stay marked: no second notice.
   */
  fun alarmChanged(context: Context) {
    val app = context.applicationContext
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    val visible = runCatching { manager.activeNotifications.toList() }.getOrDefault(emptyList())
    val holiday = visible.firstOrNull { it.id == HOLIDAY_NOTIFICATION }?.let { shownHoliday(it.notification.extras) }
    val workday = visible.firstOrNull { it.id == WORKDAY_NOTIFICATION }?.let { shownWorkday(it.notification.extras) }
    if (holiday == null && workday == null) return
    val zone = java.time.ZoneId.systemDefault()
    val alarm = nextAlarm(app, zone)
    if (workday != null && Holidays.stillValid(workday, alarm) == Holidays.Recheck.Retract) {
      runCatching { manager.cancel(WORKDAY_NOTIFICATION) }
      count(app, LocalCounters.Key.WORKDAY_ALARM_RETRACTED)
    }
    if (holiday != null) when (val recheck = Holidays.stillValid(holiday, alarm)) {
      Holidays.Recheck.Retract -> {
        runCatching { manager.cancel(HOLIDAY_NOTIFICATION) }
        count(app, LocalCounters.Key.HOLIDAY_NOTICE_RETRACTED)
      }
      is Holidays.Recheck.Correct -> {
        notifyHoliday(app, recheck.notice)
        count(app, LocalCounters.Key.HOLIDAY_NOTICE_CORRECTED)
      }
      Holidays.Recheck.Keep -> Unit
    }
  }

  private fun nextAlarm(app: Context, zone: java.time.ZoneId): java.time.LocalDateTime? =
    runCatching { app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime }.getOrNull()
      ?.let { java.time.LocalDateTime.ofInstant(java.time.Instant.ofEpochMilli(it), zone) }

  // What a posted notice said, kept in its own extras (1.62.0): read back by [alarmChanged].
  private const val EXTRA_SHOWN_DATE = "insto.notice.date"
  private const val EXTRA_SHOWN_NAME = "insto.notice.name"
  private const val EXTRA_SHOWN_KIND = "insto.notice.kind"
  private const val EXTRA_SHOWN_ALARM = "insto.notice.alarm_minute"

  private fun shownHoliday(extras: android.os.Bundle?): Holidays.Notice? = runCatching {
    val date = java.time.LocalDate.parse(extras?.getString(EXTRA_SHOWN_DATE) ?: return null)
    val name = extras.getString(EXTRA_SHOWN_NAME) ?: return null
    val kind = Holidays.Kind.valueOf(extras.getString(EXTRA_SHOWN_KIND) ?: return null)
    val minute = extras.getInt(EXTRA_SHOWN_ALARM, -1).takeIf { it in 0 until 24 * 60 } ?: return null
    Holidays.Notice(Holidays.Holiday(date, name, kind), minute / 60, minute % 60)
  }.getOrNull()

  private fun shownWorkday(extras: android.os.Bundle?): Holidays.MissingAlarm? = runCatching {
    Holidays.MissingAlarm(java.time.LocalDate.parse(extras?.getString(EXTRA_SHOWN_DATE) ?: return null))
  }.getOrNull()

  /**
   * «Abrir Reloj» and a tap on the holiday or working-day notice (1.62.0): an activity of Insto's own
   * ([OpenClockActivity]) that takes the notice away and opens the clock. An action button does not auto-cancel, and
   * since Android 12 a broadcast may not open an activity from a notification.
   */
  private fun openClock(app: Context, requestCode: Int, notificationId: Int): PendingIntent =
    PendingIntent.getActivity(app, requestCode, Intent(app, OpenClockActivity::class.java)
      .putExtra(OpenClockActivity.EXTRA_NOTIFICATION, notificationId).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  fun holidayDismissed(context: Context) {
    count(context.applicationContext, LocalCounters.Key.HOLIDAY_NOTICE_DISMISSED)
    runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(HOLIDAY_NOTIFICATION) }
  }

  fun workdayDismissed(context: Context) {
    count(context.applicationContext, LocalCounters.Key.WORKDAY_ALARM_DISMISSED)
    runCatching { context.getSystemService(NotificationManager::class.java)?.cancel(WORKDAY_NOTIFICATION) }
  }

  /** One rain attempt at a time in this process: two evaluations never ask (or notify) twice. */
  private val rainInFlight = java.util.concurrent.atomic.AtomicBoolean(false)
  @Volatile private var rainNetworkWatched: Boolean? = null

  /**
   * Today's rain notice. 1.58.0: the day is marked only once there is an answer (sent or dry), when the alert's window
   * passed, or after the one retry without data, never before asking. A first attempt without data retries once, when
   * the network returns or [RainAlertRules.RETRY_MILLIS] later, whichever comes first, still inside the window.
   */
  private fun rain(app: Context, settings: RainSettings, now: Long): Long? {
    val day = ProactiveState.day(now)
    val calendar = Calendar.getInstance().apply { timeInMillis = now }
    val before = state(app)
    val handled = before.rainDay == day
    val next = RainAlertRules.next(settings, now)
    when (RainAlertRules.due(settings, calendar.get(Calendar.DAY_OF_WEEK), ProactiveState.minuteOfDay(now),
      calendar.get(Calendar.SECOND), handled)) {
      RainAlertRules.Due.NOW -> {
        val retry = before.rainRetryPending(day)
        if (retry && !RainAlertRules.retryNow(before.rainRetryAt, before.rainRetryOffline, online(app), now)) {
          return listOfNotNull(next, before.rainRetryAt).minOrNull()
        }
        if (!rainInFlight.compareAndSet(false, true)) return listOfNotNull(next, now + RainAlertRules.RETRY_MILLIS).minOrNull()
        try {
          if (retry) count(app, LocalCounters.Key.PROACTIVE_RAIN_RETRY)
          val outcome = RainAlertRules.decide(forecast(app), settings)
          val attempt = RainAlertRules.afterAttempt(outcome, wasRetry = retry, now = now)
          val offline = !online(app)
          // Marked before the notice is posted: a crash in between loses one notice, never sends two.
          update(app) {
            if (attempt.markDay) it.copy(rainDay = day, rainRetryDay = "", rainRetryAt = 0L, rainRetryOffline = false)
            else it.copy(rainRetryDay = day, rainRetryAt = attempt.retryAt ?: 0L, rainRetryOffline = offline)
          }
          when (outcome) {
            is RainAlertRules.Outcome.Warn -> { notifyRain(app, outcome.text); count(app, LocalCounters.Key.PROACTIVE_RAIN_SHOWN) }
            RainAlertRules.Outcome.NoData -> count(app, LocalCounters.Key.PROACTIVE_RAIN_NO_DATA)
            RainAlertRules.Outcome.Dry -> Unit
          }
          watchRainNetwork(app, !attempt.markDay && offline)
          return listOfNotNull(next, attempt.retryAt).minOrNull()
        } finally {
          rainInFlight.set(false)
        }
      }
      // Off or in Doze until the span «afuera» began (or the retry fell after it): that day is skipped.
      RainAlertRules.Due.LATE_SKIP -> {
        update(app) { it.copy(rainDay = day, rainRetryDay = "", rainRetryAt = 0L, rainRetryOffline = false) }
        watchRainNetwork(app, false)
      }
      else -> if (rainNetworkWatched != false && !before.rainRetryPending(day)) watchRainNetwork(app, false)
    }
    return next
  }

  /** Today's forecast by the existing path (SMN, then its backup); null when no source answered within its budget. */
  private fun forecast(app: Context): RainAlertRules.Forecast? = runCatching {
    WorkerThreadAwait.await {
      withTimeoutOrNull(RainAlertRules.FORECAST_BUDGET_MILLIS) {
        com.example.phone.weather.DeviceWeatherQueries.of(app)
          .answer(PhoneCommand.Platform(PlatformAction.WEATHER_FORECAST, argument = com.example.phone.weather.ForecastDay.TODAY.argument))
      }
    }?.forecast?.let(RainAlertRules.Forecast::of)
  }.getOrNull()

  /** A validated network right now. */
  private fun online(app: Context): Boolean = runCatching {
    val manager = app.getSystemService(ConnectivityManager::class.java) ?: return@runCatching false
    manager.getNetworkCapabilities(manager.activeNetwork)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
  }.getOrDefault(false)

  /** Its own action: Android tells two callbacks apart by the intent, not the request code, and the wifi one replaced it. */
  private fun rainNetworkIntent(app: Context): PendingIntent = PendingIntent.getBroadcast(app, 4603,
    Intent(app, ProactiveReceiver::class.java).setAction(ACTION_RAIN_NETWORK),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

  /**
   * While a retry waits for the network (1.58.0): a network wakes the evaluation, even with Insto closed. 1.95.0: one
   * whose Internet Android already checked; the callback is spent by its first notice, and before the check the retry
   * still found the phone offline.
   */
  private fun watchRainNetwork(app: Context, wanted: Boolean) {
    val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
    if (wanted == rainNetworkWatched) return
    runCatching {
      if (wanted) manager.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        .addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED).build(),
        rainNetworkIntent(app))
      else manager.unregisterNetworkCallback(rainNetworkIntent(app))
      rainNetworkWatched = wanted
    }
  }

  // ---- Places ------------------------------------------------------------------------------------------------------

  /** The places the scenes wait for keep their proximity alerts even without a reminder ([PlaceTriggers.sync]). */
  private fun syncPlaces(app: Context, places: Set<Place>?) {
    PlaceTriggers.extraPlaces = places
    runCatching { PlaceTriggers.sync(app, InstinctContextScheduler.liveReminders(app)) }
  }

  /** The places the suggested scenes wait for; none with the suggestion off, null when the scenes cannot be read. */
  internal fun scenePlaces(app: Context): Set<Place>? =
    if (!ProactiveSettings(app).scenesOn()) emptySet()
    else runCatching { SceneStore(app).readStrict().flatMap { it.suggest.places }.mapNotNull { Place.alias(it) }.toSet() }.getOrNull()

  private fun networkIntent(app: Context): PendingIntent = PendingIntent.getBroadcast(app, 4602,
    Intent(app, ProactiveReceiver::class.java).setAction(ACTION_NETWORK),
    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

  /**
   * A wifi place: reaching and leaving a wifi wake the evaluation. With the process alive its own monitor tells
   * ([networkChanged]); this is for when it is not ([NetworkWatch]).
   */
  private fun watchNetwork(app: Context, wanted: Boolean) {
    val manager = app.getSystemService(ConnectivityManager::class.java) ?: return
    val onMobile = runCatching {
      manager.getNetworkCapabilities(manager.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true
    }.getOrDefault(false)
    val plan = NetworkWatch.plan(wanted, if (wanted) PlaceTriggers.onWifi(app) else null, onMobile)
    runCatching {
      // Registered again even when it was: its one notice may be spent, and an equal one replaces it.
      if (plan.arrival) {
        manager.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),
          networkIntent(app))
        networkWatched = true
      } else if (networkWatched != false) {
        manager.unregisterNetworkCallback(networkIntent(app))
        networkWatched = false
      }
    }
    runCatching {
      val jobs = app.getSystemService(JobScheduler::class.java) ?: return
      val pending = JobIds.pending(app, jobs, JobIds.PROACTIVE_NETWORK, ProactiveNetworkJobService::class.java)
      if (plan.departure && !pending) jobs.schedule(
        JobInfo.Builder(JobIds.PROACTIVE_NETWORK, ComponentName(app, ProactiveNetworkJobService::class.java))
          .setRequiredNetworkType(JobInfo.NETWORK_TYPE_CELLULAR).build())
      else if (!plan.departure && pending) jobs.cancel(JobIds.PROACTIVE_NETWORK)
    }
  }

  // ---- Alarm -------------------------------------------------------------------------------------------------------

  private fun tick(app: Context): PendingIntent = PendingIntent.getBroadcast(app, 4601,
    Intent(app, ProactiveReceiver::class.java).setAction(ACTION_TICK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  private fun arm(app: Context, at: Long?) {
    val alarms = app.getSystemService(AlarmManager::class.java) ?: return
    if (at == null) { runCatching { alarms.cancel(tick(app)) }; return }
    val exact = alarms.canScheduleExactAlarms()
    runCatching {
      if (exact) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tick(app))
      else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, tick(app))
    }
  }

  private fun disarm(app: Context) {
    arm(app, null)
    syncPlaces(app, emptySet())
    watchNetwork(app, false)
    watchRainNetwork(app, false)
  }

  // ---- Notifications -----------------------------------------------------------------------------------------------

  private fun channels(manager: NotificationManager) {
    manager.createNotificationChannel(NotificationChannel(SCENE_CHANNEL, "Insto · escenas sugeridas", NotificationManager.IMPORTANCE_DEFAULT).apply {
      description = "Propone activar una escena al llegar a un lugar o al empezar un evento. Nunca la activa sola."
    })
    manager.createNotificationChannel(NotificationChannel(RAIN_CHANNEL, "Insto · aviso de lluvia", NotificationManager.IMPORTANCE_LOW).apply {
      description = "«Llevá paraguas»: un aviso por día, sin sonido."
      setSound(null, null)
      enableVibration(false)
    })
    manager.createNotificationChannel(NotificationChannel(HOLIDAY_CHANNEL, "Insto · feriados", NotificationManager.IMPORTANCE_LOW).apply {
      description = "La noche anterior a un feriado, si tenés una alarma para ese día, o a un día laborable sin alarma. " +
        "Nunca cambia la alarma."
      setSound(null, null)
      enableVibration(false)
    })
  }

  private fun allowed(app: Context): Boolean =
    app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

  private fun notifyScene(app: Context, suggestion: SceneSuggestionRules.Suggestion) {
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    if (!allowed(app)) return
    channels(manager)
    val activate = PendingIntent.getActivity(app, 4611, Intent(app, com.example.assist.AssistActivity::class.java)
      .setAction(com.example.assist.AssistActivity.ACTION_PROACTIVE_SCENE).putExtra(EXTRA_SCENE, suggestion.scene)
      .putExtra(EXTRA_ENDS_AT, suggestion.endsAt ?: 0L).putExtra(EXTRA_MINUTES, suggestion.defaultMinutes)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val dismiss = PendingIntent.getBroadcast(app, 4612, Intent(app, ProactiveReceiver::class.java).setAction(ACTION_DISMISS_SCENE)
      .putExtra(EXTRA_SCENE, suggestion.scene), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val open = PendingIntent.getActivity(app, 4613, Intent(app, com.example.assist.AssistActivity::class.java)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(app, SCENE_CHANNEL)
      .setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentTitle(SceneSuggestionRules.title(suggestion.scene))
      .setContentText(SceneSuggestionRules.detail(suggestion))
      .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
      .setContentIntent(open).setDeleteIntent(dismiss).setAutoCancel(true)
      .setTimeoutAfter(SceneSuggestionRules.VALID_MILLIS)
      .addAction(0, "Activar", activate)
      .addAction(0, "Ahora no", dismiss)
      .build()
    runCatching { manager.notify(SCENE_NOTIFICATION, notification) }
  }

  private fun notifyRain(app: Context, text: String) {
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    if (!allowed(app)) return
    channels(manager)
    val forecast = PendingIntent.getActivity(app, 4621, Intent(app, com.example.assist.AssistActivity::class.java)
      .setAction(com.example.assist.AssistActivity.ACTION_PROACTIVE_FORECAST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val dismiss = PendingIntent.getBroadcast(app, 4622, Intent(app, ProactiveReceiver::class.java).setAction(ACTION_DISMISS_RAIN),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val title = text.substringBefore(':')
    val notification = NotificationCompat.Builder(app, RAIN_CHANNEL)
      .setSmallIcon(com.example.R.drawable.ic_insto_live)
      .setContentTitle(title)
      .setContentText(text.substringAfter(": "))
      .setStyle(NotificationCompat.BigTextStyle().bigText(text.substringAfter(": ")))
      .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
      .setContentIntent(forecast).setDeleteIntent(dismiss).setAutoCancel(true)
      .addAction(0, "Ver pronóstico", forecast)
      .build()
    runCatching { manager.notify(RAIN_NOTIFICATION, notification) }
  }

  private fun notifyHoliday(app: Context, notice: Holidays.Notice) {
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    if (!allowed(app)) return
    channels(manager)
    val clock = openClock(app, 4631, HOLIDAY_NOTIFICATION)
    val dismiss = PendingIntent.getBroadcast(app, 4632, Intent(app, ProactiveReceiver::class.java).setAction(ACTION_DISMISS_HOLIDAY),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(app, HOLIDAY_CHANNEL)
      .setSmallIcon(com.example.R.drawable.ic_insto_live)
      .setContentTitle(if (notice.holiday.kind.holiday) "Mañana es feriado" else "Mañana es día no laborable")
      .setContentText(notice.text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
      .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
      .setContentIntent(clock).setDeleteIntent(dismiss).setAutoCancel(true)
      .setOnlyAlertOnce(true)
      .addExtras(android.os.Bundle().apply {
        putString(EXTRA_SHOWN_DATE, notice.holiday.date.toString())
        putString(EXTRA_SHOWN_NAME, notice.holiday.name)
        putString(EXTRA_SHOWN_KIND, notice.holiday.kind.name)
        putInt(EXTRA_SHOWN_ALARM, notice.alarmHour * 60 + notice.alarmMinute)
      })
      .addAction(0, "Abrir Reloj", clock)
      .addAction(0, "Ahora no", dismiss)
      .build()
    runCatching { manager.notify(HOLIDAY_NOTIFICATION, notification) }
  }

  private fun notifyWorkday(app: Context, notice: Holidays.MissingAlarm) {
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    if (!allowed(app)) return
    channels(manager)
    val clock = openClock(app, 4641, WORKDAY_NOTIFICATION)
    val dismiss = PendingIntent.getBroadcast(app, 4642, Intent(app, ProactiveReceiver::class.java).setAction(ACTION_DISMISS_WORKDAY),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val notification = NotificationCompat.Builder(app, HOLIDAY_CHANNEL)
      .setSmallIcon(com.example.R.drawable.ic_insto_live)
      .setContentTitle("Mañana es día laborable")
      .setContentText(notice.text)
      .setStyle(NotificationCompat.BigTextStyle().bigText(notice.text))
      .setPriority(NotificationCompat.PRIORITY_LOW).setSilent(true)
      .setContentIntent(clock).setDeleteIntent(dismiss).setAutoCancel(true)
      .addExtras(android.os.Bundle().apply { putString(EXTRA_SHOWN_DATE, notice.date.toString()) })
      .addAction(0, "Abrir Reloj", clock)
      .addAction(0, "Ahora no", dismiss)
      .build()
    runCatching { manager.notify(WORKDAY_NOTIFICATION, notification) }
  }
}

/**
 * The proactive alarm, its network callback, «Ahora no» and the moments its alarm must be armed again. 1.62.0: also
 * the next alarm's change, to check the holiday and working-day notices on screen.
 */
class ProactiveReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val app = context.applicationContext
    val pending = goAsync()
    // 1.58.0: the broadcast ends within its budget, far from Android's limit, even if the work is still running. The work
    // marks nothing before it has data, so ending early (or the process being stopped) loses no day.
    val finished = java.util.concurrent.atomic.AtomicBoolean(false)
    val finish = { if (finished.compareAndSet(false, true)) runCatching { pending.finish() } }
    val handler = android.os.Handler(android.os.Looper.getMainLooper())
    val watchdog = Runnable { finish() }
    handler.postDelayed(watchdog, RainAlertRules.RECEIVER_BUDGET_MILLIS)
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL) {
      try {
        runCatching {
          when (intent.action) {
            ProactiveScheduler.ACTION_DISMISS_SCENE -> intent.getStringExtra(ProactiveScheduler.EXTRA_SCENE)?.let { ProactiveScheduler.dismissed(app, it) }
            ProactiveScheduler.ACTION_DISMISS_RAIN -> {
              LocalCounters.add(LocalCounters.Key.PROACTIVE_RAIN_DISMISSED)
              LocalCountersStore(app).flush()
            }
            ProactiveScheduler.ACTION_DISMISS_HOLIDAY -> ProactiveScheduler.holidayDismissed(app)
            ProactiveScheduler.ACTION_DISMISS_WORKDAY -> ProactiveScheduler.workdayDismissed(app)
            // 1.62.0: only takes away or corrects a notice on screen; never evaluates (nothing new is posted).
            AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED -> ProactiveScheduler.alarmChanged(app)
            else -> if (ProactiveSettings(app).anyOn()) ProactiveScheduler.evaluate(app)
          }
        }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      } finally {
        handler.removeCallbacks(watchdog)
        finish()
      }
    }
  }
}
