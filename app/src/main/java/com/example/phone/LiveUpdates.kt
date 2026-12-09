package com.example.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.provider.Settings
import androidx.core.os.HandlerCompat
import com.example.clock.LocalClockController
import com.example.ui.NowStrip
import com.example.ui.NowStripSources
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * The ongoing notifications for the timers, the stopwatch and the scenes with an end from «Ahora» ([NowStripSources]):
 * ordinary notifications, the same on every Android version Insto supports. See docs/NOTIFICACIONES-EN-CURSO.md.
 *
 * Pure: from the strip's items, the moment and the switches, what to show. [LiveUpdatePublisher] posts it.
 */
object LiveUpdatePlan {
  data class Settings(val enabled: Boolean = true, val stopwatch: Boolean = true)

  enum class Action(val label: String) {
    PAUSE("Pausar"), ADD_MINUTE("+1 min"), CANCEL("Cancelar"), RESUME("Seguir"), RESET("Poner en cero"), END("Terminar"),
  }

  /**
   * The notification. The system's chronometer counts down to [countdownTo] or up from [countupFrom], with no polling;
   * with neither, the body says the frozen time. [timeoutAt]: it goes by itself then (the next event, the timer's alarm
   * or the end of the scene, publishes again). [more]: the other things in course, in the body.
   */
  data class Shown(
    val item: NowStrip.Item,
    val title: String,
    val body: String?,
    val countdownTo: Long?,
    val countupFrom: Long?,
    val actions: List<Action>,
    val more: Int,
    val timeoutAt: Long?,
    /** 1.55.0: a timer's bar on Android 16 (Notification.ProgressStyle); null for anything else or an unknown total. */
    val progress: Progress? = null,
  )

  /** 1.55.0: how much of a timer has run, [elapsedMs] of [totalMs] («+1 min» lengthens both, so it never goes back). */
  data class Progress(val totalMs: Long, val elapsedMs: Long)

  /** While a running timer's bar is shown, it is posted again once a minute; never polled faster. */
  const val PROGRESS_REFRESH_MS = 60_000L

  /**
   * 1.55.0: how much of a timer has run at [now]; frozen when paused. Null without a known total or past its end (the
   * alarm's own event takes over).
   */
  fun progress(item: NowStrip.Item, now: Long): Progress? {
    val total = item.totalMs?.takeIf { it > 0L && item.kind == NowStrip.Kind.TIMER } ?: return null
    val remaining = item.paused ?: (item.until - now).takeIf { it > 0L } ?: return null
    return Progress(total, (total - remaining).coerceIn(0L, total))
  }

  /** When to post again only for the bar: a minute from now while a running timer shows one; null otherwise. */
  fun nextProgressRefresh(shown: Shown?, now: Long): Long? {
    if (shown?.progress == null || shown.item.kind != NowStrip.Kind.TIMER || shown.item.paused != null) return null
    return (now + PROGRESS_REFRESH_MS).takeIf { it < shown.item.until }
  }

  /**
   * Only temporary things: a timer, the stopwatch (if its switch is on), a mode or a scene with an end. A mode counts in
   * «+N en curso» but is never shown here: its own notice ([TemporaryModeService], ID 43) says it, with «Terminar».
   */
  fun eligible(item: NowStrip.Item, now: Long, settings: Settings): Boolean = when (item.kind) {
    NowStrip.Kind.TIMER -> item.paused != null || item.until in (now + 1) until NowStrip.OPEN_ENDED
    NowStrip.Kind.STOPWATCH -> settings.stopwatch && (item.paused != null || item.since != null)
    NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> item.until in (now + 1) until NowStrip.OPEN_ENDED
    NowStrip.Kind.PENDING, NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> false
  }

  /**
   * Timers take priority: first the nearest end, then the paused timer with the least time left; then the scene that ends
   * first, then the stopwatch. Never a mode: it has its own notice, and two notifications for one mode would be one too many.
   */
  fun protagonist(items: List<NowStrip.Item>): NowStrip.Item? {
    val timers = items.filter { it.kind == NowStrip.Kind.TIMER }
    return timers.filter { it.paused == null }.minByOrNull { it.until }
      ?: timers.minByOrNull { it.paused ?: Long.MAX_VALUE }
      ?: items.filter { it.kind == NowStrip.Kind.SCENE }.minByOrNull { it.until }
      ?: items.firstOrNull { it.kind == NowStrip.Kind.STOPWATCH && it.since != null && it.paused == null }
      ?: items.firstOrNull { it.kind == NowStrip.Kind.STOPWATCH }
  }

  fun plan(items: List<NowStrip.Item>, now: Long, settings: Settings, zone: TimeZone = TimeZone.getDefault()): Shown? {
    if (!settings.enabled) return null
    val shown = items.filter { eligible(it, now, settings) }
    val item = protagonist(shown) ?: return null
    val more = shown.size - 1
    val frozen = item.paused?.let { NowStrip.time(item, now) }
    val paused = frozen != null
    val summary = if (more > 0) "+$more en curso" else null
    return when (item.kind) {
      NowStrip.Kind.TIMER -> Shown(item, item.label,
        body = line(if (paused) "Pausado · $frozen restantes" else "Termina a las ${clock(item.until, zone)}", summary),
        countdownTo = item.until.takeUnless { paused }, countupFrom = null,
        actions = if (paused) listOf(Action.RESUME, Action.CANCEL) else listOf(Action.PAUSE, Action.ADD_MINUTE, Action.CANCEL),
        more = more, timeoutAt = item.until.takeUnless { paused }, progress = progress(item, now))
      NowStrip.Kind.STOPWATCH -> Shown(item, "Cronómetro",
        // 1.59.1: always a line of text, also while it runs.
        body = line(frozen?.let { "Pausado · $it" } ?: "En marcha", summary),
        countdownTo = null, countupFrom = item.since.takeUnless { paused },
        actions = if (paused) listOf(Action.RESUME, Action.RESET) else listOf(Action.PAUSE),
        more = more, timeoutAt = null)
      else -> Shown(item, item.label,
        body = line(item.blind ?: item.condition?.let { "Hasta que $it o hasta las ${clock(item.until, zone)}" }
          ?: "Hasta las ${clock(item.until, zone)}", summary),
        countdownTo = item.until.takeIf { item.condition == null }, countupFrom = null,
        actions = listOf(Action.END), more = more, timeoutAt = item.until)
    }
  }

  enum class Status(val text: String) {
    OK("Avisos en curso: activos"),
    APP_BLOCKED("Avisos en curso: notificaciones de Insto bloqueadas"),
    CHANNEL_BLOCKED("Avisos en curso: categoría «Insto · en curso» bloqueada"),
    OFF("Avisos en curso: apagados"),
  }

  fun status(enabled: Boolean, canNotify: Boolean, channelBlocked: Boolean): Status = when {
    !enabled -> Status.OFF
    !canNotify -> Status.APP_BLOCKED
    channelBlocked -> Status.CHANNEL_BLOCKED
    else -> Status.OK
  }

  /** Where the switches are, as Ajustes and the search show it. */
  const val WHERE = "Ajustes › Notificaciones en curso"

  /** 1.60.0, Centro de salud: the fix in one line when they cannot show; null when they show (or are off on purpose). */
  fun fix(status: Status): String? = when (status) {
    Status.APP_BLOCKED -> "Habilitá las notificaciones de Insto en $WHERE."
    Status.CHANNEL_BLOCKED -> "Habilitá la categoría «Insto · en curso» en $WHERE."
    Status.OK, Status.OFF -> null
  }

  /**
   * 1.59.1: why a stopwatch that just started will not show in the notifications, said with «Cronómetro en marcha»;
   * null when it can show. Before, a blocked notification was dropped in silence and Insto only confirmed the start.
   */
  fun stopwatchHidden(status: Status, settings: Settings): String? {
    if (status == Status.OK && !settings.stopwatch)
      return "No lo vas a ver en las notificaciones: el interruptor «Cronómetro en las notificaciones» está apagado en $WHERE."
    return timerHidden(status)
  }

  /**
   * 1.60.0: the same for a timer that starts or goes on: why it will not show in the notifications, from the switches
   * and what Android says of Insto's notifications; null when it can show. It never reads the active notifications.
   */
  fun timerHidden(status: Status): String? {
    val why = when (status) {
      Status.OFF -> "los avisos en curso están apagados; encendelos en $WHERE."
      Status.APP_BLOCKED -> "Android bloqueó las notificaciones de Insto; habilitalas en $WHERE."
      Status.CHANNEL_BLOCKED -> "la categoría «Insto · en curso» está bloqueada; habilitala en $WHERE."
      Status.OK -> return null
    }
    return "No lo vas a ver en las notificaciones: $why"
  }

  private fun line(vararg parts: String?): String? = parts.filterNotNull().joinToString(" · ").ifEmpty { null }

  private fun clock(at: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { "%d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }
}

/** The two switches of Ajustes › Notificaciones en curso. Both on by default; they travel in Android's backup. */
class LiveUpdateSettings(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences("live_updates", Context.MODE_PRIVATE)

  fun read() = LiveUpdatePlan.Settings(prefs.getBoolean("enabled", true), prefs.getBoolean("stopwatch", true))
  fun setEnabled(on: Boolean) { prefs.edit().putBoolean("enabled", on).apply(); LiveUpdates.refresh(app) }
  fun setStopwatch(on: Boolean) { prefs.edit().putBoolean("stopwatch", on).apply(); LiveUpdates.refresh(app) }
}

/**
 * When a source changes (a timer, the stopwatch, a mode, a scene, a boot, the switches), the ongoing notifications are
 * read again and posted, updated or cancelled. Off the main thread, and calls close together collapse into one. Never polled.
 */
object LiveUpdates {
  /** The timers' and scenes' ongoing notification. A mode is never in it: it has its own ([TemporaryModeService]). */
  const val NOTIFICATION_ID = 52
  /**
   * 1.59.1: the stopwatch has its own notification, beside the timers', modes' and scenes' one. Before, it shared ID 52
   * and was shown only when nothing else was; on a moto g with Android 16 it never appeared at all.
   */
  const val STOPWATCH_NOTIFICATION_ID = 53
  const val CHANNEL = "insto_live"
  private const val DELAY_MS = 150L
  private val token = Any()
  private val handler by lazy { Handler(HandlerThread("insto-live-updates").apply { start() }.looper) }

  fun refresh(context: Context) {
    val app = context.applicationContext
    runCatching {
      handler.removeCallbacksAndMessages(token)
      HandlerCompat.postDelayed(handler, { publishNow(app) }, token, DELAY_MS)
    }
  }

  /**
   * 1.55.0: post again at [at] only to move a timer's bar, on the same handler and token as [refresh], so any event
   * before then replaces it. Best effort: if the process goes, the next event posts the bar where it is.
   */
  internal fun refreshAt(context: Context, at: Long) {
    val app = context.applicationContext
    runCatching {
      handler.removeCallbacksAndMessages(token)
      HandlerCompat.postDelayed(handler, { publishNow(app) }, token, (at - System.currentTimeMillis()).coerceAtLeast(DELAY_MS))
    }
  }

  /**
   * 1.60.4: why the stopwatch that just started or went on will not show in the notifications. First the known reasons
   * (notifications blocked, a switch off). Otherwise it publishes nothing itself: the save already called [refresh], the
   * same path as a timer's. Off the main thread it waits for that publication and for Android's active notifications
   * [StopwatchNotificationDiagnostics.CHECK_AFTER_MS] later (never at once: Android posts them asynchronously), and says
   * so if the 53 is not there; null when it is, on the main thread or when it took too long.
   */
  fun stopwatchProblem(context: Context): String? {
    val since = System.currentTimeMillis()
    val app = context.applicationContext
    val settings = LiveUpdateSettings(app).read()
    LiveUpdatePlan.stopwatchHidden(status(app, settings.enabled), settings)?.let { return it }
    if (Looper.myLooper() == Looper.getMainLooper()) return null
    return StopwatchNotificationProbe.awaitReply(since, DELAY_MS + StopwatchNotificationDiagnostics.CHECK_AFTER_MS + 1_350L)
  }

  /** 1.60.4: [block] in [delayMs], on this thread and apart from [refresh]'s token, so no refresh drops it. Best effort. */
  internal fun later(context: Context, delayMs: Long, block: (Context) -> Unit) {
    val app = context.applicationContext
    runCatching { handler.postDelayed({ block(app) }, delayMs) }
  }

  /** At once, on this (background) thread: for receivers whose process may end right after. */
  fun publishNow(context: Context) {
    runCatching { LiveUpdatePublisher.publish(context.applicationContext) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  /**
   * 1.60.0: why a timer that just started or went on will not show in the notifications; null when it can. Reads only
   * the switches and Android's settings, never the active notifications. The save itself already published.
   */
  fun timerProblem(context: Context): String? {
    val app = context.applicationContext
    return LiveUpdatePlan.timerHidden(status(app))
  }

  fun openNotificationSettings(context: Context, channel: Boolean = false): Boolean {
    val pkg = context.packageName
    if (channel && openSettings(context, Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, pkg).putExtra(Settings.EXTRA_CHANNEL_ID, CHANNEL))) return true
    if (openSettings(context, Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, pkg))) return true
    return openSettings(context, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
  }

  private fun openSettings(context: Context, intent: Intent): Boolean = runCatching {
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    true
  }.getOrDefault(false)

  fun needsNotificationPermission(context: Context): Boolean =
    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED

  fun status(context: Context, enabled: Boolean = LiveUpdateSettings(context).read().enabled): LiveUpdatePlan.Status = LiveUpdatePlan.status(
    enabled = enabled,
    canNotify = !needsNotificationPermission(context) &&
      context.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true,
    channelBlocked =
      context.getSystemService(NotificationManager::class.java)
        ?.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE,
  )
}

internal object LiveUpdatePublisher {
  @Synchronized fun publish(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val settings = LiveUpdateSettings(context).read()
    val now = System.currentTimeMillis()
    val status = LiveUpdates.status(context, settings.enabled)
    val items = if (status == LiveUpdatePlan.Status.OK) NowStripSources.read(context, now) else emptyList()
    // 1.59.1: the stopwatch first and on its own, so a failure in the other notification never hides it.
    val stopwatch = items.filter { it.kind == NowStrip.Kind.STOPWATCH }
    // 1.60.4: each pass is recorded for the Centro de salud («Notificación del cronómetro»), with its plan, notify()'s
    // outcome and a read of the active notifications 2.5 s after a publication.
    var plan = "sin calcular"
    var notified: String? = null
    var cancelled = false
    runCatching {
      val watch = LiveUpdatePlan.plan(stopwatch, now, settings)
      plan = watch?.let { StopwatchNotificationDiagnostics.describe(it) }
        ?: StopwatchNotificationDiagnostics.whyNoPlan(status, settings, stopwatch, now) ?: "sin plan"
      if (watch == null) { cancelled = true; manager.cancel(LiveUpdates.STOPWATCH_NOTIFICATION_ID) }
      else {
        val notification = runCatching { build(context, watch, now) }
          .getOrElse { plan += " · falló al armarla: ${StopwatchNotificationDiagnostics.notifyResult(it)}"; throw it }
        val error = runCatching { manager.notify(LiveUpdates.STOPWATCH_NOTIFICATION_ID, notification) }.exceptionOrNull()
        notified = StopwatchNotificationDiagnostics.notifyResult(error)
        error?.let { throw it }
      }
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    StopwatchNotificationProbe.record(context, StopwatchNotificationDiagnostics.Pass(now, Thread.currentThread().name, plan, notified, cancelled))
    // A mode counts in «+N en curso» but never shows here (LiveUpdatePlan.protagonist): only a mode, and this one goes.
    val shown = if (items.isEmpty()) null else LiveUpdatePlan.plan(items - stopwatch.toSet(), now, settings)

    if (shown == null) manager.cancel(LiveUpdates.NOTIFICATION_ID)
    else manager.notify(LiveUpdates.NOTIFICATION_ID, build(context, shown, now))
    // 1.55.0: the bar of a running timer moves once a minute; pause, «+1 min», cancel and the end post it themselves.
    if (Build.VERSION.SDK_INT >= 36) LiveUpdatePlan.nextProgressRefresh(shown, now)?.let { LiveUpdates.refreshAt(context, it) }
  }

  private const val CHANNEL_NAME = "Insto · en curso"
  private const val CHANNEL_DESCRIPTION = "Temporizadores, cronómetro y escenas con fin"

  /**
   * Created once; afterwards only its name and description are brought up to date (Android keeps the importance, the
   * sound and whatever the person changed). Same id as always, so no setting is lost.
   */
  private fun channel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    val existing = manager.getNotificationChannel(LiveUpdates.CHANNEL)
    if (existing != null && existing.name?.toString() == CHANNEL_NAME && existing.description == CHANNEL_DESCRIPTION) return
    manager.createNotificationChannel(NotificationChannel(LiveUpdates.CHANNEL, CHANNEL_NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
      setSound(null, null)
      enableVibration(false)
      setShowBadge(false)
      description = CHANNEL_DESCRIPTION
    })
  }

  /**
   * The same for the timers, the scenes and (1.60.4) the stopwatch: what differs comes from the plan alone. [actionIntent]:
   * the buttons' intents; «Probar variantes» gives some that do nothing.
   */
  internal fun build(
    context: Context, shown: LiveUpdatePlan.Shown, now: Long,
    actionIntent: (NowStrip.Item, LiveUpdatePlan.Action) -> PendingIntent = { item, action -> LiveUpdateReceiver.intent(context, item, action) },
  ): Notification {
    channel(context)
    // 1.60.6: a timer's or the stopwatch's opens the clock sheet over the app the person was in, on that item.
    val open = if (com.example.clock.ClockSheet.opens(shown.item.kind)) com.example.clock.ClockSheetActivity.intent(context, shown.item)
      else PendingIntent.getActivity(context, 0, Intent(context, com.example.MainActivity::class.java)
        .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val builder = Notification.Builder(context, LiveUpdates.CHANNEL)
    builder.setSmallIcon(com.example.R.drawable.ic_insto_live)
      .setContentTitle(shown.title)
      .setContentIntent(open)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setCategory(if (shown.item.kind == NowStrip.Kind.TIMER || shown.item.kind == NowStrip.Kind.STOPWATCH)
        Notification.CATEGORY_STOPWATCH else Notification.CATEGORY_STATUS)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
    shown.body?.let(builder::setContentText)
    when {
      shown.countdownTo != null -> builder.setWhen(shown.countdownTo).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
      shown.countupFrom != null -> builder.setWhen(shown.countupFrom).setShowWhen(true).setUsesChronometer(true)
      else -> builder.setShowWhen(false)
    }
    shown.timeoutAt?.let { builder.setTimeoutAfter((it - now).coerceAtLeast(1_000L)) }
    shown.actions.forEach { action ->
      builder.addAction(Notification.Action.Builder(null, action.label, actionIntent(shown.item, action)).build())
    }
    // 1.55.0: Android 16 draws a timer's bar from 0 to its whole duration; the chronometer stays as it is. If the bar
    // fails, the notification goes without it, never not at all.
    val bar: Notification.Style? = if (Build.VERSION.SDK_INT >= 36) shown.progress?.let { p ->
      runCatching { progressStyle(p) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull()
    } else null
    if (bar != null) {
      val withBar = runCatching { builder.setStyle(bar).build() }
        .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull()
      if (withBar != null) return withBar
      builder.setStyle(null)
    }
    return builder.build()
  }
}

/**
 * 1.55.0: one segment as long as the whole timer, in seconds, and the progress at what has run. The segments have no
 * color of their own: the notification's. One bar, not one segment per «+1 min»: the store keeps the whole duration with
 * the minutes already added in, not how many there were.
 */
@androidx.annotation.RequiresApi(36)
private fun progressStyle(progress: LiveUpdatePlan.Progress): Notification.ProgressStyle {
  val total = (progress.totalMs / 1000L).coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
  val elapsed = (progress.elapsedMs / 1000L).toInt().coerceIn(0, total)
  return Notification.ProgressStyle()
    .setProgressSegments(listOf(Notification.ProgressStyle.Segment(total)))
    .setProgress(elapsed)
}

/**
 * 1.60.6: what a button of the ongoing notifications does, the same from the notification ([LiveUpdateReceiver]) and
 * from the clock sheet ([com.example.clock.ClockSheetActivity]). Off the main thread; the caller then publishes
 * ([LiveUpdates.publishNow]). Null when the action does not apply to that kind.
 */
object LiveUpdateActions {
  fun act(context: Context, kind: NowStrip.Kind, action: LiveUpdatePlan.Action, detail: String): PhoneActionResult? = when (kind) {
    NowStrip.Kind.TIMER -> if (detail.isBlank()) null else when (action) {
      LiveUpdatePlan.Action.PAUSE -> PhoneCommand.TimerControl(TimerOp.PAUSE, id = detail)
      LiveUpdatePlan.Action.RESUME -> PhoneCommand.TimerControl(TimerOp.RESUME, id = detail)
      LiveUpdatePlan.Action.ADD_MINUTE -> PhoneCommand.TimerControl(TimerOp.ADD, seconds = 60, id = detail)
      LiveUpdatePlan.Action.CANCEL -> PhoneCommand.TimerControl(TimerOp.CANCEL, id = detail)
      else -> null
    }?.let { LocalClockController.control(context, it) }
    // «Poner en cero» is an explicit button: no question.
    NowStrip.Kind.STOPWATCH -> when (action) {
      LiveUpdatePlan.Action.PAUSE -> StopwatchOp.PAUSE
      LiveUpdatePlan.Action.RESUME -> StopwatchOp.RESUME
      LiveUpdatePlan.Action.RESET -> StopwatchOp.RESET
      else -> null
    }?.let { LocalClockController.stopwatch(context, it, confirmed = true) }
    // The same «Terminar» as the mode's own notice (kept for buttons posted by an earlier version).
    NowStrip.Kind.MODE -> if (action == LiveUpdatePlan.Action.END) TemporaryModeManager(context).end(force = true) else null
    NowStrip.Kind.SCENE -> if (action == LiveUpdatePlan.Action.END && detail.isNotBlank()) SceneRunner(context).end(detail) else null
    else -> null
  }
}

/** The buttons of the ongoing notifications: the same paths as the panel and the ringing timer's buttons. Not exported. */
class LiveUpdateReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.getStringExtra(EXTRA_ACTION)?.let { runCatching { LiveUpdatePlan.Action.valueOf(it) }.getOrNull() } ?: return
    val kind = intent.getStringExtra(EXTRA_KIND)?.let { runCatching { NowStrip.Kind.valueOf(it) }.getOrNull() } ?: return
    val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
    val app = context.applicationContext
    val pending = goAsync()
    Thread({
      try {
        runCatching { LiveUpdateActions.act(app, kind, action, detail) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
        LiveUpdates.publishNow(app)
      } finally { pending.finish() }
    }, "insto-live-update").start()
  }

  companion object {
    private const val ACTION = "com.example.phone.LIVE_UPDATE_ACTION"
    private const val EXTRA_ACTION = "action"
    private const val EXTRA_KIND = "kind"
    private const val EXTRA_DETAIL = "detail"

    /**
     * 1.60.4, «Probar variantes»: a button that does nothing (no extras: [onReceive] drops it), one per test ID and action.
     */
    fun testIntent(context: Context, id: Int, action: LiveUpdatePlan.Action): PendingIntent =
      PendingIntent.getBroadcast(context, 0, Intent(context, LiveUpdateReceiver::class.java).setAction("$ACTION.TEST")
        .setData(Uri.fromParts("insto-live-test", "$id/${action.name}", null)),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Immutable, with the item in its data, so two timers never share a button. */
    fun intent(context: Context, item: NowStrip.Item, action: LiveUpdatePlan.Action): PendingIntent =
      PendingIntent.getBroadcast(context, 0, Intent(context, LiveUpdateReceiver::class.java).setAction(ACTION)
        .setData(Uri.fromParts("insto-live", "${action.name}/${item.id}", null))
        .putExtra(EXTRA_ACTION, action.name).putExtra(EXTRA_KIND, item.kind.name).putExtra(EXTRA_DETAIL, item.detail),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }
}
