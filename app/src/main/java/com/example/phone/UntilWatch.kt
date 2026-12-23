package com.example.phone

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager

/**
 * The Android side of «hasta que…» (1.48.0). No service, no receiver and no alarm of its own: the condition lives in
 * the lease ([ModeLease.until], [SceneLease.until]) and is read by the callbacks that already fire the state reminders
 * and Instinct's triggers ([InstinctContextScheduler.signal]: calendar, network, proximity, audio devices;
 * [InstinctScheduler.onPhoneEvent]) and by the lease's own alarm ([TemporaryModeReceiver], [SceneReceiver]), armed at the
 * next moment worth reading. Whatever happens, the cap ends the mode.
 */
internal object UntilWatch {
  /** Whether a lease may be waiting on a condition: read from disk once, then kept by every start and end. */
  @Volatile private var known: Boolean? = null
  /** When the last signal arrived: the moment a place or the headphones changed, for «Puntualidad». */
  @Volatile private var lastSignalAt = 0L
  private val queued = java.util.concurrent.atomic.AtomicBoolean(false)

  fun mayBeWaiting(context: Context): Boolean = known ?: refresh(context)

  fun refresh(context: Context): Boolean {
    val app = context.applicationContext
    val mode = runCatching { TemporaryModeManager(app).read()?.until != null }
    val scene = runCatching { SceneRunner(app).readStrict()?.until != null }
    val waiting = mode.getOrDefault(false) || scene.getOrDefault(false)
    // A lease that could not be read is not «nothing waits» (1.95.0): asked again next time.
    known = waiting.takeIf { it || mode.isSuccess && scene.isSuccess }
    return waiting
  }

  /** A signal of the state callbacks: reads the leases off the main thread, only when one waits on a condition. */
  fun signal(context: Context) {
    val app = context.applicationContext
    if (!mayBeWaiting(app)) return
    lastSignalAt = System.currentTimeMillis()
    // Signals come in bursts (network, audio, battery): one read waiting on the worker is enough.
    if (!queued.compareAndSet(false, true)) return
    InstinctStatePublisher.background(Runnable {
      queued.set(false)
      runCatching { check(app) }
    })
  }

  /** Each lease decides on its own ([TemporaryModeManager.reconcile], [SceneRunner.reconcile]). */
  fun check(context: Context) {
    val app = context.applicationContext
    runCatching { TemporaryModeManager(app).reconcile() }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    runCatching { SceneRunner(app).reconcile() }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    refresh(app)
  }

  /** A mode started with [until]: the places it waits for keep their proximity alerts ([PlaceTriggers.sync]). */
  fun started(context: Context, until: UntilCondition) {
    known = true
    if (until.kind == UntilKind.ARRIVE || until.kind == UntilKind.LEAVE) syncPlaces(context)
  }

  /** The places a lease waits for, for [PlaceTriggers.sync]; null when a lease could not be read (1.95.0). */
  fun places(context: Context): Set<Place>? {
    if (known == false) return emptySet()
    val app = context.applicationContext
    return runCatching { listOfNotNull(TemporaryModeManager(app).read()?.until, SceneRunner(app).readStrict()?.until) }.getOrNull()
      ?.filter { it.kind == UntilKind.ARRIVE || it.kind == UntilKind.LEAVE }?.map { it.placeOf() }?.toSet()
  }

  private fun syncPlaces(context: Context) {
    val app = context.applicationContext
    runCatching { PlaceTriggers.sync(app, InstinctContextScheduler.liveReminders(app)) }
  }

  // Reading the phone, with the same readers the suggestions and the reminders use.

  /** The person's own calendar rows around [now] ([ProactiveScheduler.events]); null without the permission. */
  fun rows(context: Context, now: Long): List<SceneSuggestionRules.CalendarRow>? {
    val app = context.applicationContext
    if (app.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
    return runCatching { ProactiveScheduler.events(app, now) }.getOrNull()
  }

  fun bind(context: Context, until: UntilCondition, now: Long): UntilRules.Binding =
    if (until.bound) UntilRules.Binding.Bound(until) else UntilRules.bind(until, rows(context, now), now)

  private fun headphones(context: Context): Boolean? = runCatching {
    context.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any { InstinctAudioDevices.headphones(it.type) }
  }.getOrNull()

  private fun presence(context: Context, now: Long): Map<Int, Boolean>? = runCatching { PlaceTriggers.presence(context, now) }.getOrNull()

  /** The event's end as the calendar says now (it may have moved); null when it can no longer be read. */
  private fun eventEnd(context: Context, until: UntilCondition, now: Long): Long? =
    until.event?.let { key -> rows(context, now)?.firstOrNull { it.key == key }?.end }

  /** Why the mode cannot start with [until]: it cannot be watched, or it already holds. Null when it can. */
  fun startProblem(context: Context, until: UntilCondition, now: Long): String? {
    val app = context.applicationContext
    return when (until.kind) {
      UntilKind.ARRIVE, UntilKind.LEAVE -> PlaceTriggers.blocker(app, until.placeOf())
        ?: UntilRules.startProblem(until, presence(app, now)?.get(until.placeOf().code), null)
      UntilKind.HEADPHONES_OFF -> if (NotificationAccessService.connected == null)
        "Para ver cuándo te sacás los auriculares, activá el acceso a notificaciones de Insto."
        else UntilRules.startProblem(until, null, headphones(app))
      UntilKind.EVENT_END -> null
    }
  }

  /** Whether the condition can still be watched (the «Ahora» strip says so when it cannot). */
  fun watchable(context: Context, until: UntilCondition, now: Long): Boolean {
    val app = context.applicationContext
    return when (until.kind) {
      UntilKind.EVENT_END -> eventEnd(app, until, now) != null
      UntilKind.ARRIVE, UntilKind.LEAVE -> PlaceTriggers.blocker(app, until.placeOf()) == null
      UntilKind.HEADPHONES_OFF -> NotificationAccessService.connected != null
    }
  }

  /** What [until] means now for a lease whose cap is [capAt]. */
  fun ending(context: Context, until: UntilCondition?, capAt: Long, now: Long): UntilRules.Ending {
    if (until == null) return if (now >= capAt) UntilRules.Ending.CAP else UntilRules.Ending.WAIT
    val app = context.applicationContext
    val end = if (until.kind == UntilKind.EVENT_END) eventEnd(app, until, now) else null
    val met = UntilRules.met(until, now, end,
      if (until.kind == UntilKind.ARRIVE || until.kind == UntilKind.LEAVE) presence(app, now) else null,
      if (until.kind == UntilKind.HEADPHONES_OFF) headphones(app) else null)
    return UntilRules.decide(capAt, now, met, conditionAt(until, end, now))
  }

  private fun conditionAt(until: UntilCondition, end: Long?, now: Long): Long? =
    if (until.kind == UntilKind.EVENT_END) end else lastSignalAt.takeIf { it in (now - 60 * 60_000L)..now }

  /** The next moment worth reading for a lease with [until]: the cap, the event's (current) end, a wifi departure. */
  fun alarmAt(context: Context, capAt: Long, until: UntilCondition, now: Long): Long {
    val app = context.applicationContext
    val end = if (until.kind == UntilKind.EVENT_END) eventEnd(app, until, now) ?: until.eventEnd else null
    val place = if (until.kind == UntilKind.ARRIVE || until.kind == UntilKind.LEAVE) runCatching { PlaceTriggers.nextCheck(app, now) }.getOrNull() else null
    return UntilRules.nextCheck(capAt, end, place, now)
  }

  /** Centro de salud: how it ended (counts only, never names) and how late after the condition. */
  fun ended(context: Context, until: UntilCondition, ending: UntilRules.Ending, now: Long) {
    when (ending) {
      UntilRules.Ending.CONDITION -> {
        LocalCounters.add(LocalCounters.Key.UNTIL_CONDITION)
        val at = if (until.kind == UntilKind.EVENT_END) eventEnd(context, until, now) ?: until.eventEnd else lastSignalAt.takeIf { it > 0 }
        at?.takeIf { it <= now }?.let { Punctuality.record(context, Punctuality.Kind.UNTIL_CONDITION, Punctuality.Sample(now - it, exact = true)) }
      }
      UntilRules.Ending.CAP -> LocalCounters.add(LocalCounters.Key.UNTIL_CAP)
      UntilRules.Ending.WAIT -> Unit
    }
  }

  /** «Terminá el modo», «Terminar ahora», «Deshacer»: ended by hand. */
  fun endedByHand() = LocalCounters.add(LocalCounters.Key.UNTIL_MANUAL)
}
