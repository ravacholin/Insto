package com.example.clock

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.alarmvoice.AlarmVoiceStopService
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.StopwatchOp
import com.example.phone.TimerOp
import java.util.UUID

/**
 * Insto's own timers and stopwatch (1.51.0), instead of handing them to the Reloj app: Insto knows what is left, can
 * pause, resume, add time and cancel each timer by its name, and rings itself ([TimerRingingService]). The state lives in
 * [LocalClockStore]; each running timer has one exact alarm that [LocalClockReceiver] receives.
 */
object LocalClockController {
  /** A timer that ended while the phone was off is still rung up to this late; older ones are dropped. */
  private const val LATE_LIMIT = 15 * 60_000L
  private const val FIRE = "com.example.clock.TIMER_FIRE"
  private val lock = Any()

  fun now(context: Context) = ClockNow(SystemClock.elapsedRealtime(), System.currentTimeMillis(),
    Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1))

  fun timers(context: Context): List<LocalTimer> = synchronized(lock) { LocalClockStore(context).timers() }
  fun stopwatch(context: Context): LocalStopwatch = synchronized(lock) { LocalClockStore(context).stopwatch() }

  fun startTimer(context: Context, seconds: Int, label: String): PhoneActionResult = synchronized(lock) {
    val store = LocalClockStore(context)
    val now = now(context)
    when (val change = LocalTimers.start(store.timers(), UUID.randomUUID().toString(), seconds, label, now)) {
      is LocalTimers.Change.Rejected -> rejected(change.message)
      is LocalTimers.Change.Done -> {
        store.saveTimers(change.timers)
        val exact = arm(context, change.timer, now)
        val name = change.timer.label.ifBlank { null }?.let { "«$it» " } ?: ""
        done("Temporizador ${name}de ${ClockSpeech.duration(change.timer.durationMs)} en marcha." + inexact(exact))
      }
    }
  }.also {
    changed(context)
    if (it.verifiedLocally) AlarmVoiceStopService.refreshTimerStandby(context)
  }

  fun control(context: Context, command: PhoneCommand.TimerControl): PhoneActionResult = synchronized(lock) {
    val store = LocalClockStore(context)
    val timers = store.timers()
    val now = now(context)
    if (command.operation == TimerOp.STATUS && command.label.isBlank() && command.id.isBlank())
      return done(ClockSpeech.timers(timers, now))
    val timer = when (val selection = LocalTimers.select(timers, command.label, command.id)) {
      is LocalTimers.Selection.One -> selection.timer
      is LocalTimers.Selection.Many -> return rejected(ClockSpeech.which(selection.timers))
      LocalTimers.Selection.None -> return rejected(when {
        timers.isEmpty() -> "No hay temporizadores corriendo."
        command.id.isNotBlank() -> LocalTimers.GONE
        else -> "No encontré el temporizador «${command.label}». ${ClockSpeech.timers(timers, now)}"
      })
    }
    val change = when (command.operation) {
      TimerOp.STATUS -> return done(ClockSpeech.status(timer, now))
      TimerOp.PAUSE -> LocalTimers.pause(timers, timer.id, now)
      TimerOp.RESUME -> LocalTimers.resume(timers, timer.id, now)
      TimerOp.ADD -> LocalTimers.add(timers, timer.id, command.seconds * 1000L, now)
      TimerOp.CANCEL -> LocalTimers.cancel(timers, timer.id)
    }
    if (change is LocalTimers.Change.Rejected) return rejected(change.message)
    change as LocalTimers.Change.Done
    store.saveTimers(change.timers)
    disarm(context, timer.id)
    val exact = if (change.timer.state == LocalTimerState.RUNNING && command.operation != TimerOp.CANCEL) arm(context, change.timer, now) else true
    if (timer.state == LocalTimerState.RINGING) TimerRingingService.update(context)
    val name = change.timer.label.ifBlank { null }?.let { "«$it»" } ?: "de ${ClockSpeech.duration(timer.durationMs)}"
    done(when (command.operation) {
      TimerOp.PAUSE -> "Temporizador $name pausado; le faltan ${ClockSpeech.duration(change.timer.remainingMs)}."
      TimerOp.RESUME -> "Temporizador $name en marcha; le faltan ${ClockSpeech.duration(change.timer.remainingMs)}."
      TimerOp.ADD -> "Le sumé ${ClockSpeech.duration(command.seconds * 1000L)} al temporizador $name; " +
        "le faltan ${ClockSpeech.duration(change.timer.remaining(now))}." + inexact(exact)
      TimerOp.CANCEL -> if (timer.state == LocalTimerState.RINGING) "Temporizador $name detenido." else "Temporizador $name cancelado."
      TimerOp.STATUS -> error("handled above")
    })
  }.also {
    changed(context)
    AlarmVoiceStopService.refreshTimerStandby(context,
      mayStart = command.operation == TimerOp.RESUME || command.operation == TimerOp.ADD)
  }

  /** «Descartá el timer» (TIMER_DISMISS): the ringing one, or the only one; with several, asks which. */
  fun dismiss(context: Context): PhoneActionResult = control(context, PhoneCommand.TimerControl(TimerOp.CANCEL))

  fun list(context: Context): PhoneActionResult = synchronized(lock) { done(ClockSpeech.timers(LocalClockStore(context).timers(), now(context))) }

  fun stopwatch(context: Context, operation: StopwatchOp, confirmed: Boolean): PhoneActionResult = synchronized(lock) {
    val store = LocalClockStore(context)
    val current = store.stopwatch()
    val now = now(context)
    val shown = ClockSpeech.duration(current.elapsed(now))
    when (operation) {
      StopwatchOp.START, StopwatchOp.RESUME -> when {
        current.running -> done("El cronómetro ya está corriendo: lleva $shown.")
        else -> {
          store.saveStopwatch(current.start(now))
          done(if (current.idle) "Cronómetro en marcha." else "Cronómetro en marcha otra vez, desde $shown.")
        }
      }
      StopwatchOp.PAUSE -> if (!current.running) rejected(if (current.idle) "El cronómetro no está corriendo." else "El cronómetro ya está pausado en $shown.")
        else {
          val paused = current.pause(now)
          store.saveStopwatch(paused)
          done("Cronómetro pausado en ${ClockSpeech.duration(paused.accumulatedMs)}.")
        }
      StopwatchOp.RESET -> when {
        current.idle -> done("El cronómetro ya está en cero.")
        !confirmed -> PhoneActionResult("¿Pongo el cronómetro en cero? Lleva $shown.", confirmation = PhoneCommand.Stopwatch(operation),
          outcome = PhoneActionOutcome.NEEDS_INPUT)
        else -> { store.saveStopwatch(current.reset()); done("Cronómetro en cero.") }
      }
      StopwatchOp.STATUS -> done(when {
        current.idle -> "El cronómetro está en cero."
        current.running -> "El cronómetro lleva $shown."
        else -> "El cronómetro está pausado en $shown."
      })
    }
  }.also { changed(context) }

  /** The alarm of timer [id] went off. */
  internal fun fire(context: Context, id: String): Unit = synchronized<Unit>(lock) {
    val store = LocalClockStore(context)
    val now = now(context)
    val timers = store.timers()
    val timer = timers.firstOrNull { it.id == id && it.state == LocalTimerState.RUNNING } ?: return
    when (val change = LocalTimers.ring(timers, id, now)) {
      is LocalTimers.Change.Done -> { store.saveTimers(change.timers); TimerRingingService.update(context) }
      // Delivered early (an inexact alarm): wait for the real end.
      is LocalTimers.Change.Rejected -> { arm(context, timer, now) }
    }
  }.also { com.example.phone.LiveUpdates.publishNow(context) }

  /** «Detener» while ringing: every ringing timer goes. */
  internal fun stopRinging(context: Context): Unit = synchronized<Unit>(lock) {
    val store = LocalClockStore(context)
    store.saveTimers(store.timers().filterNot { it.state == LocalTimerState.RINGING })
  }.also {
    changed(context)
    AlarmVoiceStopService.refreshTimerStandby(context, mayStart = false)
  }

  /** «+1 min» while ringing: every ringing timer starts again with one more minute. */
  internal fun snoozeRinging(context: Context, ms: Long = 60_000L): Unit = synchronized<Unit>(lock) {
    val store = LocalClockStore(context)
    val now = now(context)
    var timers = store.timers()
    for (timer in timers.filter { it.state == LocalTimerState.RINGING }) {
      val change = LocalTimers.add(timers, timer.id, ms, now) as? LocalTimers.Change.Done ?: continue
      timers = change.timers
      arm(context, change.timer, now)
    }
    store.saveTimers(timers)
  }.also {
    changed(context)
    AlarmVoiceStopService.refreshTimerStandby(context)
  }

  internal fun ringing(context: Context): List<LocalTimer> = timers(context).filter { it.state == LocalTimerState.RINGING }

  /** After a reboot, an update or a change of the exact-alarm permission: every running timer gets its alarm again. */
  fun rearm(context: Context): Unit = synchronized<Unit>(lock) {
    val store = LocalClockStore(context)
    val now = now(context)
    var timers = store.timers()
    var rings = false
    for (timer in timers) {
      if (timer.state == LocalTimerState.RINGING) {
        // A ring the process lost: Android ended the service, so ring again only if it is recent.
        if (now.wall - timer.endsAtWall > LATE_LIMIT) timers = timers.filterNot { it.id == timer.id } else rings = true
        continue
      }
      if (timer.state != LocalTimerState.RUNNING) continue
      if (timer.remaining(now) > LocalTimers.RING_TOLERANCE) { arm(context, timer, now); continue }
      val late = timer.overdue(now)
      val change = LocalTimers.ring(timers, timer.id, now) as? LocalTimers.Change.Done
      timers = if (late > LATE_LIMIT || change == null) timers.filterNot { it.id == timer.id } else { rings = true; change.timers }
    }
    store.saveTimers(timers)
    if (rings) TimerRingingService.update(context)
  }.also { changed(context) }

  /**
   * 1.53.0, Centro de salud: whether every running timer still has its alarm in Android (lost after a force stop or
   * an update that cleared them). Reads only; [rearm] repairs it.
   */
  fun allArmed(context: Context): Boolean = LocalClockStore(context).timers().filter { it.state == LocalTimerState.RUNNING }
    .all { pendingIntent(context, it.id, PendingIntent.FLAG_NO_CREATE) != null }

  /** Arms [timer]'s alarm; false when Android only allows an inexact one. */
  private fun arm(context: Context, timer: LocalTimer, now: ClockNow): Boolean {
    val manager = context.getSystemService(AlarmManager::class.java) ?: return false
    val intent = pendingIntent(context, timer.id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return false
    val sameBoot = timer.boot >= 0 && timer.boot == now.boot
    val type = if (sameBoot) AlarmManager.ELAPSED_REALTIME_WAKEUP else AlarmManager.RTC_WAKEUP
    val at = if (sameBoot) timer.endsAtElapsed else timer.endsAtWall
    val exact = Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()
    return runCatching {
      if (exact) manager.setExactAndAllowWhileIdle(type, at, intent) else manager.setAndAllowWhileIdle(type, at, intent)
      exact
    }.getOrElse { manager.setAndAllowWhileIdle(type, at, intent); false }
  }

  private fun disarm(context: Context, id: String) {
    pendingIntent(context, id, PendingIntent.FLAG_NO_CREATE)?.let {
      context.getSystemService(AlarmManager::class.java)?.cancel(it)
      it.cancel()
    }
  }

  private fun pendingIntent(context: Context, id: String, flags: Int): PendingIntent? =
    PendingIntent.getBroadcast(context, 0, Intent(context, LocalClockReceiver::class.java).setAction(FIRE)
      .setData(Uri.fromParts("insto-timer", id, null)), flags or PendingIntent.FLAG_IMMUTABLE)

  internal fun receive(context: Context, intent: Intent) {
    when (intent.action) {
      FIRE -> intent.data?.schemeSpecificPart?.let { fire(context, it) }
      Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED, Intent.ACTION_TIME_CHANGED,
      AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> {
        rearm(context)
        // 1.52.0: a boot or an update: published now, on this receiver's thread, before its process may end.
        com.example.phone.LiveUpdates.publishNow(context)
      }
    }
  }

  /**
   * 1.52.0: after a save, outside [lock] (the strip's sources read the clocks again): the Live Update follows. An early
   * `return` inside the lock (a status, a refusal) changed nothing and skips it.
   */
  private fun changed(context: Context) = com.example.phone.LiveUpdates.refresh(context)

  private fun inexact(exact: Boolean) =
    if (exact) "" else " Android no me deja usar alarmas exactas, así que puede sonar con unos minutos de demora; activalas en Ajustes."

  private fun done(message: String) = PhoneActionResult(message, verifiedLocally = true)
  private fun rejected(message: String) = PhoneActionResult(message, outcome = PhoneActionOutcome.REJECTED)

  internal fun startService(context: Context, intent: Intent) {
    runCatching { ContextCompat.startForegroundService(context, intent) }
  }
}
