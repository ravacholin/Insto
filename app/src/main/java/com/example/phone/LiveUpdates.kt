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
import android.provider.Settings
import androidx.core.os.HandlerCompat
import com.example.clock.LocalClockController
import com.example.ui.NowStrip
import com.example.ui.NowStripSources
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * One ongoing notification for the timers, stopwatch and timed modes or scenes from «Ahora» ([NowStripSources]).
 * Android can also promote the notification to a status bar chip. See docs/LIVE-UPDATES.md.
 *
 * Pure: from the strip's items, the moment and the switches, what to show. [LiveUpdatePublisher] posts it.
 */
object LiveUpdatePlan {
  data class Settings(val enabled: Boolean = true, val stopwatch: Boolean = true)

  enum class Action(val label: String) {
    PAUSE("Pausar"), ADD_MINUTE("+1 min"), CANCEL("Cancelar"), RESUME("Seguir"), RESET("Poner en cero"), END("Terminar"),
  }

  /**
   * The notification. [chip] is the chip's fixed text; null when the system's chronometer draws it, counting down to
   * [countdownTo] or up from [countupFrom], with no polling. [timeoutAt]: it goes by itself then (the next event, the
   * timer's alarm or the end of the mode, publishes again). [more]: the other things in course, in the body.
   */
  data class Shown(
    val item: NowStrip.Item,
    val title: String,
    val body: String?,
    val chip: String?,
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

  /** Only temporary things: a timer, the stopwatch (if its switch is on), a mode or a scene with an end. */
  fun eligible(item: NowStrip.Item, now: Long, settings: Settings): Boolean = when (item.kind) {
    NowStrip.Kind.TIMER -> item.paused != null || item.until in (now + 1) until NowStrip.OPEN_ENDED
    NowStrip.Kind.STOPWATCH -> settings.stopwatch && (item.paused != null || item.since != null)
    NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> item.until in (now + 1) until NowStrip.OPEN_ENDED
    NowStrip.Kind.PENDING, NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> false
  }

  /** Timers take priority: first the nearest end, then the paused timer with the least time left. */
  fun protagonist(items: List<NowStrip.Item>): NowStrip.Item? {
    val timers = items.filter { it.kind == NowStrip.Kind.TIMER }
    return timers.filter { it.paused == null }.minByOrNull { it.until }
      ?: timers.minByOrNull { it.paused ?: Long.MAX_VALUE }
      ?: items.filter { it.kind == NowStrip.Kind.MODE || it.kind == NowStrip.Kind.SCENE }.minByOrNull { it.until }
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
        chip = frozen,
        countdownTo = item.until.takeUnless { paused }, countupFrom = null,
        actions = if (paused) listOf(Action.RESUME, Action.CANCEL) else listOf(Action.PAUSE, Action.ADD_MINUTE, Action.CANCEL),
        more = more, timeoutAt = item.until.takeUnless { paused }, progress = progress(item, now))
      NowStrip.Kind.STOPWATCH -> Shown(item, "Cronómetro",
        // 1.59.1: always a line of text, also while it runs.
        body = line(frozen?.let { "Pausado · $it" } ?: "En marcha", summary),
        chip = frozen,
        countdownTo = null, countupFrom = item.since.takeUnless { paused },
        actions = if (paused) listOf(Action.RESUME, Action.RESET) else listOf(Action.PAUSE),
        more = more, timeoutAt = null)
      else -> Shown(item, item.label,
        body = line(item.blind ?: item.condition?.let { "Hasta que $it o hasta las ${clock(item.until, zone)}" }
          ?: "Hasta las ${clock(item.until, zone)}", summary),
        chip = item.conditionShort ?: item.condition?.let { "hasta que $it" },
        countdownTo = item.until.takeIf { item.condition == null }, countupFrom = null,
        actions = listOf(Action.END), more = more, timeoutAt = item.until)
    }
  }

  enum class Status(val text: String) {
    PROMOTION_AVAILABLE("Avisos en curso: chip disponible"),
    STANDARD("Avisos en curso: notificación común"),
    APP_BLOCKED("Avisos en curso: notificaciones de Insto bloqueadas"),
    CHANNEL_BLOCKED("Avisos en curso: categoría «Insto · en curso» bloqueada"),
    OFF("Avisos en curso: apagados"),
  }

  fun status(enabled: Boolean, canNotify: Boolean, channelBlocked: Boolean, canPromote: Boolean): Status = when {
    !enabled -> Status.OFF
    !canNotify -> Status.APP_BLOCKED
    channelBlocked -> Status.CHANNEL_BLOCKED
    canPromote -> Status.PROMOTION_AVAILABLE
    else -> Status.STANDARD
  }

  /**
   * 1.59.1: why a stopwatch that just started will not show in the notifications, said with «Cronómetro en marcha»;
   * null when it can show. Before, a blocked notification was dropped in silence and Insto only confirmed the start.
   */
  fun stopwatchHidden(status: Status, settings: Settings): String? {
    val where = "Ajustes › Activación › En la barra de estado"
    val why = when {
      status == Status.OFF -> "los avisos en curso están apagados; encendelos en $where."
      status == Status.APP_BLOCKED -> "Android bloqueó las notificaciones de Insto; habilitalas en $where."
      status == Status.CHANNEL_BLOCKED -> "la categoría «Insto · en curso» está bloqueada; habilitala en $where."
      !settings.stopwatch -> "el interruptor «Cronómetro» está apagado en $where."
      else -> return null
    }
    return "No lo vas a ver en las notificaciones: $why"
  }

  private fun line(vararg parts: String?): String? = parts.filterNotNull().joinToString(" · ").ifEmpty { null }

  private fun clock(at: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { "%d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }
}

/** The two switches of Ajustes › En la barra de estado. Both on by default; they travel in Android's backup. */
class LiveUpdateSettings(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences("live_updates", Context.MODE_PRIVATE)

  fun read() = LiveUpdatePlan.Settings(prefs.getBoolean("enabled", true), prefs.getBoolean("stopwatch", true))
  fun setEnabled(on: Boolean) { prefs.edit().putBoolean("enabled", on).apply(); LiveUpdates.refresh(app) }
  fun setStopwatch(on: Boolean) { prefs.edit().putBoolean("stopwatch", on).apply(); LiveUpdates.refresh(app) }
}

/**
 * When a source changes (a timer, the stopwatch, a mode, a scene, a boot, the switches), the Live Update is read again
 * and posted, updated or cancelled. Off the main thread, and calls close together collapse into one. Never polled.
 */
object LiveUpdates {
  /** The Live Update's own notification; a mode that is the protagonist uses its service's instead. */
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
   * 1.59.2: publishes the stopwatch now and checks that Android keeps it. Null when it is showing; otherwise the step that
   * failed, in plain words, said with «Cronómetro en marcha». Off the main thread it waits up to [wait] ms for Android,
   * which posts notifications asynchronously.
   */
  fun stopwatchProblem(context: Context, wait: Long = 1_500L): String? {
    val app = context.applicationContext
    val settings = LiveUpdateSettings(app).read()
    LiveUpdatePlan.stopwatchHidden(status(app, settings.enabled), settings)?.let { return it }
    publishNow(app)
    val manager = app.getSystemService(NotificationManager::class.java) ?: return null
    val main = android.os.Looper.myLooper() == android.os.Looper.getMainLooper()
    val until = System.currentTimeMillis() + if (main) 0L else wait
    while (true) {
      val active = manager.activeNotifications
      if (active.any { it.id == STOPWATCH_NOTIFICATION_ID }) return null
      if (System.currentTimeMillis() >= until) {
        val channel = manager.getNotificationChannel(CHANNEL)
        return "Pero Android no muestra su notificación. Diagnóstico: paso «${LiveUpdatePublisher.stopwatchStep}», " +
          "categoría con importancia ${channel?.importance ?: "sin crear"}, activas ${active.map { it.id }.sorted()}, " +
          "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})."
      }
      Thread.sleep(100)
    }
  }

  /** At once, on this (background) thread: for receivers whose process may end right after. */
  fun publishNow(context: Context) {
    runCatching { LiveUpdatePublisher.publish(context.applicationContext) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  fun supportsPromotion(): Boolean = Build.VERSION.SDK_INT >= 36 &&
    Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1

  private fun canPromote(context: Context): Boolean = Build.VERSION.SDK_INT >= 36 && supportsPromotion() &&
    runCatching {
      context.getSystemService(NotificationManager::class.java)?.canPostPromotedNotifications() == true
    }.getOrDefault(false)

  /**
   * Android's page for this app's Live Updates; where the phone lacks it, the app's notification settings, and last the
   * app's info. Returns false only when none opened.
   */
  fun openPromotionSettings(context: Context): Boolean =
    (Build.VERSION.SDK_INT >= 36 && supportsPromotion() && openSettings(context,
      Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName))) ||
      openNotificationSettings(context)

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
    canPromote = canPromote(context),
  )

  /**
   * The mode's ongoing notice ([TemporaryModeService], ID 43): the promoted one when the mode is the protagonist, its
   * own otherwise. Never two notifications for the same mode.
   */
  fun modeNotification(context: Context, lease: ModeLease?): Notification {
    if (lease != null) runCatching { LiveUpdatePublisher.modeNotification(context) }.getOrNull()?.let { return it }
    return TemporaryModeService.notification(context, lease)
  }
}

internal object LiveUpdatePublisher {
  /** The last plan posted for the mode, so its service builds the same one when Android asks again. */
  @Volatile private var modeShown: LiveUpdatePlan.Shown? = null
  /** 1.59.2: what the last publication of the stopwatch did, for [LiveUpdates.stopwatchProblem]. */
  @Volatile internal var stopwatchStep: String = "nunca se publicó"

  @Synchronized fun publish(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val settings = LiveUpdateSettings(context).read()
    val now = System.currentTimeMillis()
    val status = LiveUpdates.status(context, settings.enabled)
    val canPromote = status == LiveUpdatePlan.Status.PROMOTION_AVAILABLE
    val items = if (canPromote || status == LiveUpdatePlan.Status.STANDARD) NowStripSources.read(context, now) else emptyList()
    // 1.59.1: the stopwatch first and on its own, so a failure in the other notification never hides it.
    val stopwatch = items.filter { it.kind == NowStrip.Kind.STOPWATCH }
    runCatching {
      val watch = LiveUpdatePlan.plan(stopwatch, now, settings)
      stopwatchStep = when {
        status != LiveUpdatePlan.Status.STANDARD && !canPromote -> "estado ${status.name}"
        stopwatch.isEmpty() -> "sin cronómetro en «Ahora»"
        watch == null -> "el plan no lo muestra (interruptor ${settings.stopwatch})"
        else -> "publicado"
      }
      if (watch == null) manager.cancel(LiveUpdates.STOPWATCH_NOTIFICATION_ID)
      else manager.notify(LiveUpdates.STOPWATCH_NOTIFICATION_ID, build(context, watch, now, timeout = false, requestPromotion = canPromote))
    }.onFailure {
      stopwatchStep = "falló: ${it::class.java.simpleName}: ${it.message?.take(160)}"
      SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it)
    }
    val shown = if (items.isEmpty()) null else LiveUpdatePlan.plan(items - stopwatch.toSet(), now, settings)
    val previousMode = modeShown
    val mode = shown?.takeIf { canPromote && it.item.kind == NowStrip.Kind.MODE }
    modeShown = mode

    if (shown == null || shown.item.kind == NowStrip.Kind.MODE) manager.cancel(LiveUpdates.NOTIFICATION_ID)
    else manager.notify(LiveUpdates.NOTIFICATION_ID, build(context, shown, now, timeout = true, requestPromotion = canPromote))
    // 1.55.0: the bar of a running timer moves once a minute; pause, «+1 min», cancel and the end post it themselves.
    if (Build.VERSION.SDK_INT >= 36) LiveUpdatePlan.nextProgressRefresh(shown, now)?.let { LiveUpdates.refreshAt(context, it) }

    if ((mode != null || previousMode != null) && manager.activeNotifications.any { it.id == TemporaryModeService.NOTIFICATION_ID }) {
      val lease = runCatching { TemporaryModeManager(context).read() }.getOrNull()
      if (lease != null) manager.notify(TemporaryModeService.NOTIFICATION_ID, LiveUpdates.modeNotification(context, lease))
    }
  }

  fun modeNotification(context: Context): Notification? = modeShown?.let {
    build(context, it, System.currentTimeMillis(), timeout = false, requestPromotion = true)
  }

  private fun channel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (manager.getNotificationChannel(LiveUpdates.CHANNEL) != null) return
    manager.createNotificationChannel(NotificationChannel(LiveUpdates.CHANNEL, "Insto · en curso", NotificationManager.IMPORTANCE_DEFAULT).apply {
      setSound(null, null)
      enableVibration(false)
      setShowBadge(false)
      description = "Temporizadores, cronómetro, modos y escenas con fin"
    })
  }

  private fun build(
    context: Context, shown: LiveUpdatePlan.Shown, now: Long, timeout: Boolean, requestPromotion: Boolean,
  ): Notification {
    channel(context)
    val open = PendingIntent.getActivity(context, 0, Intent(context, com.example.MainActivity::class.java)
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
    if (timeout) {
      shown.timeoutAt?.let { builder.setTimeoutAfter((it - now).coerceAtLeast(1_000L)) }
    }
    shown.actions.forEach { action ->
      builder.addAction(Notification.Action.Builder(null, action.label, LiveUpdateReceiver.intent(context, shown.item, action)).build())
    }
    // 1.55.0: Android 16 draws a timer's bar from 0 to its whole duration; the chronometer and the chip stay as they are.
    val bar: Notification.Style? = if (Build.VERSION.SDK_INT >= 36) shown.progress?.let { p ->
      runCatching { progressStyle(p) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull()
    } else null
    if (bar != null) builder.setStyle(bar)
    if (requestPromotion && Build.VERSION.SDK_INT >= 36 &&
      Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) {
      // Notification.Builder mutates the notification it builds. Keep an independent ordinary copy.
      val standard = builder.build().clone()
      return runCatching {
        builder.setRequestPromotedOngoing(true)
        shown.chip?.let(builder::setShortCriticalText)
        // The chip comes first: if the bar kept the notification from being promoted, it goes without the bar.
        builder.build().takeIf { it.hasPromotableCharacteristics() }
          ?: bar?.let { builder.setStyle(null); builder.build().takeIf { it.hasPromotableCharacteristics() } }
      }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }.getOrNull() ?: standard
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

/** The buttons of the Live Update: the same paths as the panel and the ringing timer's buttons. Not exported. */
class LiveUpdateReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val action = intent.getStringExtra(EXTRA_ACTION)?.let { runCatching { LiveUpdatePlan.Action.valueOf(it) }.getOrNull() } ?: return
    val kind = intent.getStringExtra(EXTRA_KIND)?.let { runCatching { NowStrip.Kind.valueOf(it) }.getOrNull() } ?: return
    val detail = intent.getStringExtra(EXTRA_DETAIL).orEmpty()
    val app = context.applicationContext
    val pending = goAsync()
    Thread({
      try {
        runCatching { act(app, kind, action, detail) }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
        LiveUpdates.publishNow(app)
      } finally { pending.finish() }
    }, "insto-live-update").start()
  }

  private fun act(context: Context, kind: NowStrip.Kind, action: LiveUpdatePlan.Action, detail: String) {
    when (kind) {
      NowStrip.Kind.TIMER -> if (detail.isNotBlank()) LocalClockController.control(context, when (action) {
        LiveUpdatePlan.Action.PAUSE -> PhoneCommand.TimerControl(TimerOp.PAUSE, id = detail)
        LiveUpdatePlan.Action.RESUME -> PhoneCommand.TimerControl(TimerOp.RESUME, id = detail)
        LiveUpdatePlan.Action.ADD_MINUTE -> PhoneCommand.TimerControl(TimerOp.ADD, seconds = 60, id = detail)
        LiveUpdatePlan.Action.CANCEL -> PhoneCommand.TimerControl(TimerOp.CANCEL, id = detail)
        else -> return
      })
      // «Poner en cero» is an explicit button: no question.
      NowStrip.Kind.STOPWATCH -> LocalClockController.stopwatch(context, when (action) {
        LiveUpdatePlan.Action.PAUSE -> StopwatchOp.PAUSE
        LiveUpdatePlan.Action.RESUME -> StopwatchOp.RESUME
        LiveUpdatePlan.Action.RESET -> StopwatchOp.RESET
        else -> return
      }, confirmed = true)
      // The same «Terminar» as the mode's own notice.
      NowStrip.Kind.MODE -> if (action == LiveUpdatePlan.Action.END) TemporaryModeManager(context).end(force = true)
      NowStrip.Kind.SCENE -> if (action == LiveUpdatePlan.Action.END && detail.isNotBlank()) SceneRunner(context).end(detail)
      else -> Unit
    }
  }

  companion object {
    private const val ACTION = "com.example.phone.LIVE_UPDATE_ACTION"
    private const val EXTRA_ACTION = "action"
    private const val EXTRA_KIND = "kind"
    private const val EXTRA_DETAIL = "detail"

    /** Immutable, with the item in its data, so two timers never share a button. */
    fun intent(context: Context, item: NowStrip.Item, action: LiveUpdatePlan.Action): PendingIntent =
      PendingIntent.getBroadcast(context, 0, Intent(context, LiveUpdateReceiver::class.java).setAction(ACTION)
        .setData(Uri.fromParts("insto-live", "${action.name}/${item.id}", null))
        .putExtra(EXTRA_ACTION, action.name).putExtra(EXTRA_KIND, item.kind.name).putExtra(EXTRA_DETAIL, item.detail),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
  }
}
