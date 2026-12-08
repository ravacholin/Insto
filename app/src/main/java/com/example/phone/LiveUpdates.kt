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
import androidx.annotation.RequiresApi
import com.example.clock.LocalClockController
import com.example.ui.NowStrip
import com.example.ui.NowStripSources
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * Live Updates de Android 16 (1.52.0): what Insto left running for a while, as a chip in the status bar, on the lock
 * screen and on the always-on display. Another view of the strip «Ahora» ([NowStripSources]): only what ends or counts
 * (timers, the stopwatch, a mode or a scene with an end), one notification at a time. See docs/LIVE-UPDATES.md.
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
  )

  /** Only temporary things: a timer, the stopwatch (if its switch is on), a mode or a scene with an end. */
  fun eligible(item: NowStrip.Item, now: Long, settings: Settings): Boolean = when (item.kind) {
    NowStrip.Kind.TIMER -> item.paused != null || item.until in (now + 1) until NowStrip.OPEN_ENDED
    NowStrip.Kind.STOPWATCH -> settings.stopwatch && (item.paused != null || item.since != null)
    NowStrip.Kind.MODE, NowStrip.Kind.SCENE -> item.until in (now + 1) until NowStrip.OPEN_ENDED
    NowStrip.Kind.PENDING, NowStrip.Kind.PLACE_REMINDER, NowStrip.Kind.STATE_REMINDER -> false
  }

  /**
   * Which one is shown: the nearest real end (a running timer, a mode or a scene with an end); without one, the running
   * stopwatch; then a paused timer (the one with least left), then the paused stopwatch.
   */
  fun protagonist(items: List<NowStrip.Item>): NowStrip.Item? {
    fun ends(it: NowStrip.Item) = it.paused == null && it.kind != NowStrip.Kind.STOPWATCH
    return items.filter(::ends).minByOrNull { it.until }
      ?: items.firstOrNull { it.kind == NowStrip.Kind.STOPWATCH && it.since != null && it.paused == null }
      ?: items.filter { it.kind == NowStrip.Kind.TIMER && it.paused != null }.minByOrNull { it.paused!! }
      ?: items.firstOrNull { it.kind == NowStrip.Kind.STOPWATCH }
  }

  fun plan(items: List<NowStrip.Item>, now: Long, settings: Settings, zone: TimeZone = TimeZone.getDefault()): Shown? {
    if (!settings.enabled) return null
    val shown = items.filter { eligible(it, now, settings) }
    val item = protagonist(shown) ?: return null
    val more = shown.size - 1
    val paused = item.paused != null
    val summary = if (more > 0) "+$more en curso" else null
    return when (item.kind) {
      NowStrip.Kind.TIMER -> Shown(item, item.label,
        body = line(if (paused) "Pausado" else "Termina a las ${clock(item.until, zone)}", summary),
        chip = if (paused) NowStrip.time(item, now) else null,
        countdownTo = item.until.takeUnless { paused }, countupFrom = null,
        actions = if (paused) listOf(Action.RESUME, Action.CANCEL) else listOf(Action.PAUSE, Action.ADD_MINUTE, Action.CANCEL),
        more = more, timeoutAt = item.until.takeUnless { paused })
      NowStrip.Kind.STOPWATCH -> Shown(item, "Cronómetro",
        body = line(if (paused) "Pausado" else null, summary),
        chip = if (paused) NowStrip.time(item, now) else null,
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
    ACTIVE("Live Updates: activas"),
    BLOCKED("Live Updates: bloqueadas por Android"),
    /** Android does not promote them (blocked, or the phone lacks the chip): posted as an ordinary ongoing notice. */
    NOT_PROMOTED("Live Updates: sin chip; se ven como notificación común"),
    OFF("Live Updates: apagadas"),
    UNAVAILABLE("Live Updates: no disponibles en esta versión de Android"),
  }

  fun status(sdk: Int, enabled: Boolean, canPromote: Boolean, notifications: Boolean): Status = when {
    sdk < 36 -> Status.UNAVAILABLE
    !enabled -> Status.OFF
    !notifications -> Status.BLOCKED
    !canPromote -> Status.NOT_PROMOTED
    else -> Status.ACTIVE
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
 * Below Android 16 it does nothing.
 */
object LiveUpdates {
  /** The Live Update's own notification; a mode that is the protagonist uses its service's instead. */
  const val NOTIFICATION_ID = 52
  const val CHANNEL = "insto_live"
  private const val DELAY_MS = 150L
  private val token = Any()
  private val handler by lazy { Handler(HandlerThread("insto-live-updates").apply { start() }.looper) }

  fun refresh(context: Context) {
    if (Build.VERSION.SDK_INT < 36) return
    val app = context.applicationContext
    runCatching {
      handler.removeCallbacksAndMessages(token)
      handler.postDelayed({ publishNow(app) }, token, DELAY_MS)
    }
  }

  /** At once, on this (background) thread: for receivers whose process may end right after. */
  fun publishNow(context: Context) {
    if (Build.VERSION.SDK_INT < 36) return
    runCatching { LiveUpdatePublisher.publish(context.applicationContext) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  fun canPromote(context: Context): Boolean = Build.VERSION.SDK_INT >= 36 &&
    runCatching { context.getSystemService(NotificationManager::class.java).canPostPromotedNotifications() }.getOrDefault(false)

  /**
   * Android's page for this app's Live Updates; where the phone lacks it, the app's notification settings, and last the
   * app's info. Returns false only when none opened.
   */
  fun openPromotionSettings(context: Context): Boolean {
    val pkg = context.packageName
    val candidates = buildList {
      if (Build.VERSION.SDK_INT >= 36) add(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg))
      if (Build.VERSION.SDK_INT >= 26) add(Intent(android.provider.Settings.ACTION_APP_NOTIFICATION_SETTINGS)
        .putExtra(android.provider.Settings.EXTRA_APP_PACKAGE, pkg))
      add(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", pkg, null)))
    }
    return candidates.any { intent ->
      runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true }.getOrDefault(false)
    }
  }

  fun canNotify(context: Context): Boolean = Build.VERSION.SDK_INT < 33 ||
    context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED

  fun status(context: Context): LiveUpdatePlan.Status = LiveUpdatePlan.status(Build.VERSION.SDK_INT,
    LiveUpdateSettings(context).read().enabled, canPromote(context), canNotify(context))

  /**
   * The mode's ongoing notice ([TemporaryModeService], ID 43): the promoted one when the mode is the protagonist, its
   * own otherwise. Never two notifications for the same mode.
   */
  fun modeNotification(context: Context, lease: ModeLease?): Notification {
    if (Build.VERSION.SDK_INT >= 36) runCatching { LiveUpdatePublisher.modeNotification(context) }.getOrNull()?.let { return it }
    return TemporaryModeService.notification(context, lease)
  }
}

@RequiresApi(36)
internal object LiveUpdatePublisher {
  /** The last plan posted for the mode, so its service builds the same one when Android asks again. */
  @Volatile private var modeShown: LiveUpdatePlan.Shown? = null

  fun publish(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java) ?: return
    val settings = LiveUpdateSettings(context).read()
    // Without promotion the same notice still goes out, as an ordinary ongoing one with the system's countdown: a timer
    // must never vanish from view just because Android (or the phone's maker) withholds the chip.
    val allowed = LiveUpdates.canNotify(context)
    val now = System.currentTimeMillis()
    val shown = if (allowed) LiveUpdatePlan.plan(NowStripSources.read(context, now), now, settings) else null
    // A mode that is the protagonist goes only on its service's notice, never on the Live Update's own.
    val mode = shown?.takeIf { it.item.kind == NowStrip.Kind.MODE }
    modeShown = mode
    if (manager.activeNotifications.any { it.id == TemporaryModeService.NOTIFICATION_ID }) {
      val lease = runCatching { TemporaryModeManager(context).read() }.getOrNull()
      // Only while the service still shows it: a mode that just ended leaves nothing behind.
      if (lease != null) manager.notify(TemporaryModeService.NOTIFICATION_ID,
        mode?.let { build(context, it, now, timeout = false) } ?: TemporaryModeService.notification(context, lease))
    }
    if (shown == null || mode != null) manager.cancel(LiveUpdates.NOTIFICATION_ID)
    else manager.notify(LiveUpdates.NOTIFICATION_ID, build(context, shown, now, timeout = true))
  }

  fun modeNotification(context: Context): Notification? = modeShown?.let { build(context, it, System.currentTimeMillis(), timeout = false) }

  private fun channel(context: Context) {
    val manager = context.getSystemService(NotificationManager::class.java)
    if (manager.getNotificationChannel(LiveUpdates.CHANNEL) != null) return
    manager.createNotificationChannel(NotificationChannel(LiveUpdates.CHANNEL, "Insto · en curso", NotificationManager.IMPORTANCE_DEFAULT).apply {
      setSound(null, null)
      enableVibration(false)
      setShowBadge(false)
      description = "Temporizadores, cronómetro, modos y escenas con fin, en la barra de estado"
    })
  }

  fun build(context: Context, shown: LiveUpdatePlan.Shown, now: Long, timeout: Boolean): Notification {
    channel(context)
    val open = PendingIntent.getActivity(context, 0, Intent(context, com.example.MainActivity::class.java)
      .setAction(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val builder = Notification.Builder(context, LiveUpdates.CHANNEL)
      .setSmallIcon(com.example.R.drawable.ic_insto_live)
      .setContentTitle(shown.title)
      .setContentIntent(open)
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setRequestPromotedOngoing(true)
      .setCategory(if (shown.item.kind == NowStrip.Kind.TIMER || shown.item.kind == NowStrip.Kind.STOPWATCH)
        Notification.CATEGORY_STOPWATCH else Notification.CATEGORY_STATUS)
      .setVisibility(Notification.VISIBILITY_PUBLIC)
    shown.body?.let(builder::setContentText)
    shown.chip?.let(builder::setShortCriticalText)
    when {
      shown.countdownTo != null -> builder.setWhen(shown.countdownTo).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
      shown.countupFrom != null -> builder.setWhen(shown.countupFrom).setShowWhen(true).setUsesChronometer(true)
      else -> builder.setShowWhen(false)
    }
    if (timeout) shown.timeoutAt?.let { builder.setTimeoutAfter((it - now).coerceAtLeast(1_000L)) }
    shown.actions.forEach { action ->
      builder.addAction(Notification.Action.Builder(null, action.label, LiveUpdateReceiver.intent(context, shown.item, action)).build())
    }
    val notification = builder.build()
    if (com.example.BuildConfig.DEBUG && !notification.hasPromotableCharacteristics())
      android.util.Log.w("InstoLiveUpdates", "La notificación de ${shown.item.kind} no cumple lo que Android pide para promoverla.")
    return notification
  }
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
