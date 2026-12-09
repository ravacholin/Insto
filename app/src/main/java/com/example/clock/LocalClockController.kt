package com.example.clock

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import androidx.core.content.ContextCompat
import com.example.alarmvoice.AlarmVoiceStopService
import com.example.phone.PhoneActionOutcome
import com.example.phone.PhoneActionResult
import com.example.phone.PhoneCommand
import com.example.phone.StopwatchOp
import com.example.phone.SwallowedFailures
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
        // 1.54.0: the id goes back with the result, so a voice correction («no, de 15») replaces this timer.
        done(started(change.timer) + inexact(exact)).copy(timerId = change.timer.id)
      }
    }
  }.also {
    changed(context)
    if (it.verifiedLocally) AlarmVoiceStopService.refreshTimerStandby(context)
  }.let { visible(context, it) }

  /**
   * 1.54.0, a voice correction of a timer: «poné un timer de 10 minutos» → «no, de 15». The timer [previousId] is
   * cancelled (stopped, if it was ringing) and the corrected one starts, in one step under the lock; with [previousId]
   * gone, only the new one starts and the result says so ([PhoneActionResult.previousTimerGone]).
   */
  fun replaceTimer(context: Context, previousId: String?, seconds: Int, label: String): PhoneActionResult = synchronized(lock) {
    val store = LocalClockStore(context)
    val now = now(context)
    val timers = store.timers()
    val previous = previousId?.let { id -> timers.firstOrNull { it.id == id } }
    when (val change = LocalTimers.replace(timers, previous?.id, UUID.randomUUID().toString(), seconds, label, now)) {
      is LocalTimers.Change.Rejected -> rejected(change.message)
      is LocalTimers.Change.Done -> {
        store.saveTimers(change.timers)
        previous?.let { disarm(context, it.id) }
        val exact = arm(context, change.timer, now)
        if (previous?.state == LocalTimerState.RINGING) TimerRingingService.update(context)
        done(started(change.timer) + inexact(exact)).copy(timerId = change.timer.id, previousTimerGone = previous == null)
      }
    }
  }.also {
    changed(context)
    if (it.verifiedLocally) AlarmVoiceStopService.refreshTimerStandby(context)
  }.let { visible(context, it) }

  /**
   * 1.60.0: a timer that starts or goes on says, in the same reply, why it will not show in the notifications (Insto's
   * notifications or their category blocked, the switch off), as the stopwatch does; the reply is unchanged when it
   * shows. Outside [lock]; it reads the settings, never the active notifications.
   */
  private fun visible(context: Context, result: PhoneActionResult): PhoneActionResult {
    if (!result.verifiedLocally) return result
    val problem = runCatching { com.example.phone.LiveUpdates.timerProblem(context) }.getOrNull() ?: return result
    return result.copy(message = result.message + " " + problem)
  }

  private fun started(timer: LocalTimer): String {
    val name = timer.label.ifBlank { null }?.let { "«$it» " } ?: ""
    return "Temporizador ${name}de ${ClockSpeech.duration(timer.durationMs)} en marcha."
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
  }.let { if (command.operation == TimerOp.RESUME) visible(context, it) else it }

  /** «Descartá el timer» (TIMER_DISMISS): the ringing one, or the only one; with several, asks which. */
  fun dismiss(context: Context): PhoneActionResult = control(context, PhoneCommand.TimerControl(TimerOp.CANCEL))

  fun list(context: Context): PhoneActionResult = synchronized(lock) { done(ClockSpeech.timers(LocalClockStore(context).timers(), now(context))) }

  /**
   * On a start or a resume, when its notification cannot show, the reply says why
   * ([com.example.phone.LiveUpdates.stopwatchProblem]). 1.60.4: the notification is published only by the save's
   * [changed], the same path as a timer's; nothing publishes it at once any more.
   */
  fun stopwatch(context: Context, operation: StopwatchOp, confirmed: Boolean): PhoneActionResult {
    // 1.60.5: the stopwatch has no queries. «Ver», «mostrar», «abrí el cronómetro», whatever path it came by (grammar,
    // AI, a learned phrase), starts it; so does «ponelo en cero» when it already is ([StopwatchCommands]).
    val effective = StopwatchCommands.effective(operation, stopwatch(context))
    val result = changeStopwatch(context, effective, confirmed)
    if ((effective != StopwatchOp.START && effective != StopwatchOp.RESUME) || !result.verifiedLocally) return result
    val problem = runCatching { com.example.phone.LiveUpdates.stopwatchProblem(context) }
      .getOrElse { "No pude publicar su notificación (${it::class.java.simpleName}: ${it.message?.take(160)})." }
    return if (problem == null) result else result.copy(message = result.message + " " + problem)
  }

  private fun changeStopwatch(context: Context, operation: StopwatchOp, confirmed: Boolean): PhoneActionResult = synchronized(lock) {
    val store = LocalClockStore(context)
    val current = store.stopwatch()
    val now = now(context)
    val shown = ClockSpeech.duration(current.elapsed(now))
    when (operation) {
      StopwatchOp.START, StopwatchOp.RESUME -> when {
        current.running -> done("El cronómetro ya está corriendo: lleva $shown.")
        else -> {
          store.saveStopwatch(current.start(now))
          val started = if (current.idle) "Cronómetro en marcha." else "Cronómetro en marcha otra vez, desde $shown."
          done(started)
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
      StopwatchOp.STATUS -> done("El cronómetro lleva $shown.")
    }
  }.also { changed(context) }

  /** The alarm of timer [id] went off. */
  internal fun fire(context: Context, id: String): Unit = synchronized<Unit>(lock) {
    val store = LocalClockStore(context)
    val now = now(context)
    val timers = store.timers()
    val timer = timers.firstOrNull { it.id == id && it.state == LocalTimerState.RUNNING } ?: return
    when (val change = LocalTimers.ring(timers, id, now)) {
      is LocalTimers.Change.Done -> { store.saveTimers(change.timers); ringNow(context) }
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
    if (rings) ringNow(context)
  }.also { changed(context) }

  /**
   * 1.54.0: at the start of a process (Application.onCreate), off the main thread. A process that died while a timer
   * rang, or a force stop (which drops the app's alarms), is repaired here and not only at the next boot. Only when a
   * timer runs or rings; the store is read without touching anything to decide. A process started by a timer's own
   * alarm is safe: [fire] and [rearm] share [lock], and whichever comes second finds the timer already ringing.
   */
  fun rearmOnStart(context: Context) {
    val timers = timers(context)
    // 1.60.0: [rearm] publishes the ongoing notifications itself; with only paused timers or the stopwatch, they are
    // published here once, so the list and the bar are up to date without waiting for the next event.
    if (LocalTimers.needsRearm(timers)) rearm(context)
    else if (timers.isNotEmpty() || !stopwatch(context).idle) changed(context)
  }

  /**
   * Rings now: a wake lock until [TimerRingingService.onStartCommand], or, when Android refuses to start the service
   * from the background (an inexact alarm, a process started for something else), the fallback notification, which
   * sounds and opens [TimerRingingActivity] by itself.
   */
  private fun ringNow(context: Context) {
    TimerWakeLock.acquire(context)
    if (!TimerRingingService.update(context)) {
      TimerWakeLock.release()
      TimerRingingService.fallback(context)
    }
  }

  /**
   * 1.53.0, Centro de salud: whether every running timer still has its alarm in Android (lost after a force stop or
   * an update that cleared them). Reads only; [rearm] repairs it.
   *
   * 1.54.0: a running timer whose end already passed is not armed, although Android keeps its PendingIntent after the
   * alarm went off. FLAG_ONE_SHOT would drop it by itself, but it is part of the PendingIntent's identity: the alarms
   * armed by an earlier version could no longer be found to cancel them. The time check is enough.
   */
  fun allArmed(context: Context): Boolean {
    val now = now(context)
    return LocalClockStore(context).timers().filter { it.state == LocalTimerState.RUNNING }
      .all { !LocalTimers.pastDue(it, now) && pendingIntent(context, it.id, PendingIntent.FLAG_NO_CREATE) != null }
  }

  /** Arms [timer]'s alarm; false when Android only allows an inexact one. */
  private fun arm(context: Context, timer: LocalTimer, now: ClockNow): Boolean {
    val manager = context.getSystemService(AlarmManager::class.java) ?: return false
    val intent = pendingIntent(context, timer.id, PendingIntent.FLAG_UPDATE_CURRENT) ?: return false
    val sameBoot = timer.boot >= 0 && timer.boot == now.boot
    val type = if (sameBoot) AlarmManager.ELAPSED_REALTIME_WAKEUP else AlarmManager.RTC_WAKEUP
    val at = if (sameBoot) timer.endsAtElapsed else timer.endsAtWall
    val exact = manager.canScheduleExactAlarms()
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
   * 1.52.0: after a save, outside [lock] (the strip's sources read the clocks again): the ongoing notifications follow. An early
   * `return` inside the lock (a status, a refusal) changed nothing and skips it.
   */
  private fun changed(context: Context) = com.example.phone.LiveUpdates.refresh(context)

  private fun inexact(exact: Boolean) =
    if (exact) "" else " Android no me deja usar alarmas exactas, así que puede sonar con unos minutos de demora; activalas en Ajustes."

  private fun done(message: String) = PhoneActionResult(message, verifiedLocally = true)
  private fun rejected(message: String) = PhoneActionResult(message, outcome = PhoneActionOutcome.REJECTED)

  /**
   * Whether Android accepted the start. 1.54.0: a refusal (from the background, Android 12 or later, without the
   * exemption of an exact alarm) is noted in the Centro de salud; the caller decides on a fallback.
   */
  internal fun startService(context: Context, intent: Intent): Boolean =
    runCatching { ContextCompat.startForegroundService(context, intent) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
      .isSuccess
}
