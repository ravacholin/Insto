package com.example.phone

import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Waiting for Android to report what an action did, the pure part. The torch, a media session, the ringer and Do not
 * disturb report their new state asynchronously: right after the action a reading can still show the old one. Rather
 * than sleeping and reading again, the verifier waits for Android's own change signal (the camera's torch callback, the
 * media session's callback, the ringer and interruption-filter broadcasts) and reads again on each, up to a bounded
 * time per kind of action. Nothing here runs the action again: it only reads.
 */
object OutcomeSettling {
  const val TORCH_MILLIS = 1_500L
  const val MEDIA_MILLIS = 2_500L
  const val PLATFORM_MILLIS = 1_500L

  /** How long a result of [command] may take to show; 0 when the first reading already is all there is. */
  fun timeoutMillis(command: PhoneCommand, result: PhoneActionResult): Long {
    if (result.verifiedLocally) return 0
    if (result.outcome == PhoneActionOutcome.HANDOFF &&
      PlaybackDispatch.of(result.executionData)?.mechanism == PlaybackMechanism.SPOTIFY_API)
      return SpotifyStage.entries.sumOf { it.budget }
    val ran = result.outcome == PhoneActionOutcome.COMPLETED
    return when (command) {
      is PhoneCommand.Torch -> if (ran) TORCH_MILLIS else 0
      is PhoneCommand.TemporaryMode -> if (ran && command.kind != ModeKind.MEDIA_VOLUME) PLATFORM_MILLIS else 0
      // A media app may take the order through an intent (a handoff) and still report it through its session.
      is PhoneCommand.Media -> if ((ran || result.outcome == PhoneActionOutcome.HANDOFF) &&
        command.operation in setOf(MediaOp.PLAY, MediaOp.PAUSE, MediaOp.STOP)) MEDIA_MILLIS else 0
      // 1.50.0: a playback request sent to an app waits for its session ([MediaPlaybackCoordinator.follow]).
      is PhoneCommand.MusicSearch -> if (result.outcome == PhoneActionOutcome.HANDOFF &&
        PlaybackDispatch.of(result.executionData)?.awaits == true) MediaPlaybackCoordinator.PLAYBACK_MILLIS else 0
      is PhoneCommand.Platform -> if (ran && command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF,
          PlatformAction.VIBRATE_ON, PlatformAction.DND_ON, PlatformAction.DND_OFF)) PLATFORM_MILLIS else 0
      else -> 0
    }
  }

  /** What kind of capability a command belongs to, for its [Policy]. */
  enum class Capability {
    VOLUME, TORCH, SOUND_MODE, DND, TEMPORARY_MODE, OWN_TIMER, OWN_STOPWATCH, MEDIA, SPOTIFY, SCENE, CLOCK_ALARM, MESSAGE,
    CALL, CALENDAR, OMNIREMOTE, INSTINCT, APP, QUERY, OTHER,
  }

  /** Whether a command may be sent again, and by whom. */
  enum class Retry {
    /** Idempotent with an absolute target: Insto itself may send it once more ([ActionAssurance.recovery]). */
    AUTOMATIC_ONCE,
    /** Only when the person asks («Reintentar»), and only when nothing could have happened. */
    ON_REQUEST,
    /** Never by itself: a second send could duplicate it (a message, a call, an alarm, a timer, an event, a device). */
    NEVER,
  }

  /**
   * Insto Assurance (1.59.0): one policy per capability. [evidence]: what confirms it; [observable]: whether Insto can
   * read it back at all; [settleMillis]: how long its report may take ([timeoutMillis] for a completed dispatch);
   * [retry]; [undoable]: «Deshacer» exists ([ResultUndoPolicy]); [needsUser]: the last step is the person's (a
   * confirmation in another app, a send button). A capability that can only be delegated is never asked for proof.
   */
  data class Policy(
    val capability: Capability,
    val evidence: String,
    val observable: Boolean,
    val settleMillis: Long,
    val retry: Retry,
    val undoable: Boolean,
    val needsUser: Boolean = false,
  )

  fun policy(command: PhoneCommand): Policy {
    val completed = PhoneActionResult("", outcome = PhoneActionOutcome.COMPLETED)
    val settle = runCatching { timeoutMillis(command, completed) }.getOrDefault(0)
    val undoable = runCatching { ResultUndoPolicy.kind(command) != null }.getOrDefault(false)
    fun p(capability: Capability, evidence: String, observable: Boolean, retry: Retry, needsUser: Boolean = false) =
      Policy(capability, evidence, observable, settle, retry, undoable, needsUser)
    return when (command) {
      is PhoneCommand.Volume -> p(Capability.VOLUME, "nivel leído en AudioManager", true,
        if (command.operation == VolumeOp.SET) Retry.AUTOMATIC_ONCE else Retry.NEVER)
      is PhoneCommand.Torch -> p(Capability.TORCH, "callback de la linterna", true, Retry.AUTOMATIC_ONCE)
      is PhoneCommand.TemporaryMode, PhoneCommand.EndMode -> p(Capability.TEMPORARY_MODE, "modo temporal propio (ModeLease)", true, Retry.NEVER)
      is PhoneCommand.Timer -> p(Capability.OWN_TIMER, "temporizador propio (timerId)", true, Retry.NEVER)
      is PhoneCommand.TimerControl -> p(Capability.OWN_TIMER, "temporizador propio (timerId)", true, Retry.NEVER)
      is PhoneCommand.Stopwatch -> p(Capability.OWN_STOPWATCH, "cronómetro propio", true, Retry.NEVER)
      is PhoneCommand.Media -> p(Capability.MEDIA, "sesión multimedia", command.operation in setOf(MediaOp.PLAY, MediaOp.PAUSE, MediaOp.STOP),
        if (command.operation in setOf(MediaOp.PAUSE, MediaOp.STOP)) Retry.ON_REQUEST else Retry.NEVER)
      is PhoneCommand.MusicSearch, is PhoneCommand.SpotifySearch -> p(Capability.SPOTIFY, "sesión de la app que reproduce", true, Retry.ON_REQUEST)
      is PhoneCommand.Scene -> p(Capability.SCENE, "resultado de cada ajuste de la escena", true, Retry.NEVER)
      is PhoneCommand.Alarm -> p(Capability.CLOCK_ALARM, "ninguna: la alarma la crea la app Reloj", false, Retry.NEVER)
      is PhoneCommand.CalendarEvent -> p(Capability.CALENDAR, "fila del calendario", true, Retry.NEVER)
      is PhoneCommand.Dial -> p(Capability.CALL, "ninguna: la llamada la hace el marcador", false, Retry.NEVER, needsUser = true)
      is PhoneCommand.OpenApp -> p(Capability.APP, "Android abrió la app; nada más", false, Retry.ON_REQUEST)
      is PhoneCommand.Platform -> when {
        InstinctCapabilities.isOmniremote(command) -> p(Capability.OMNIREMOTE, "respuesta del proveedor", false, Retry.NEVER)
        command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON) ->
          p(Capability.SOUND_MODE, "modo de timbre leído en AudioManager", true, Retry.AUTOMATIC_ONCE)
        command.action in setOf(PlatformAction.DND_ON, PlatformAction.DND_OFF) ->
          p(Capability.DND, "filtro de interrupciones de Android", true, Retry.AUTOMATIC_ONCE)
        command.action == PlatformAction.MESSAGE_SEND || command.action == PlatformAction.MESSAGE_REPLY -> p(Capability.MESSAGE, "ninguna: el envío lo hace otra app", false, Retry.NEVER, needsUser = true)
        command.action == PlatformAction.CALL_DIRECT -> p(Capability.CALL, "ninguna: la llamada la hace el marcador", false, Retry.NEVER)
        command.action in setOf(PlatformAction.CALENDAR_UPDATE, PlatformAction.CALENDAR_DELETE) ->
          p(Capability.CALENDAR, "fila del calendario", true, Retry.NEVER)
        command.action in setOf(PlatformAction.ALARM_DISMISS, PlatformAction.ALARM_SNOOZE) ->
          p(Capability.CLOCK_ALARM, "ninguna: la alarma es de la app Reloj", false, Retry.NEVER)
        command.action == PlatformAction.INSTINCT_CAPABILITY -> p(Capability.INSTINCT, "acuse del agente", false, Retry.NEVER)
        command.action in setOf(PlatformAction.BATTERY, PlatformAction.ROUTINE_LIST, PlatformAction.CALENDAR_QUERY,
          PlatformAction.CALENDAR_AGENDA, PlatformAction.NOTIFICATION_LIST, PlatformAction.CAPABILITY_HEALTH) ->
          p(Capability.QUERY, "la respuesta misma", true, Retry.ON_REQUEST)
        else -> p(Capability.OTHER, "ninguna fiable", false, Retry.NEVER)
      }
      else -> p(Capability.OTHER, "ninguna fiable", false, Retry.NEVER)
    }
  }

  fun undoTimeoutMillis(reversal: Reversal, dispatched: Boolean): Long = if (!dispatched) 0 else when (reversal) {
    is Reversal.Ringer, is Reversal.Interruptions -> PLATFORM_MILLIS
    is Reversal.Torch -> TORCH_MILLIS
    is Reversal.Temporary -> if ((reversal.command as? PhoneCommand.TemporaryMode)?.kind == ModeKind.MEDIA_VOLUME) 0 else PLATFORM_MILLIS
    else -> 0
  }

  /** Only an observed success ends the wait early: anything else may still be Android's old report. */
  fun conclusive(observation: Observation): Boolean = observation.verdict == OutcomeVerdict.VERIFIED

  /**
   * Starts listening for Android's change signal and calls back on each change; null when nothing reports it. The
   * returned handle stops listening.
   */
  fun interface Watch {
    fun start(onChange: () -> Unit): AutoCloseable?
  }

  /**
   * Without a change signal (the callback or the receiver could not be registered) the state is read at this pace
   * until the limit: bounded, and only in that case.
   */
  const val POLL_MILLIS = 250L

  /**
   * Suspends until [reverify] is [conclusive] or [timeoutMillis] pass, reading again only when [watch] signals a change
   * (and once right after it starts listening, so a change between the first reading and the listener is not lost).
   * When the limit is reached, one last reading of the real state decides (a signal may have been missed or merged)
   * before the result is left unconfirmed. If [watch] cannot listen, the state is read every [POLL_MILLIS] instead.
   * Cancelling the caller stops listening at once. Nothing here runs the action again.
   */
  suspend fun settle(first: Observation, timeoutMillis: Long, watch: Watch, reverify: () -> Observation): Observation {
    if (conclusive(first) || timeoutMillis <= 0) return first
    val changes = Channel<Unit>(Channel.CONFLATED)
    val handle = runCatching { watch.start { changes.trySend(Unit) } }.getOrNull()
    try {
      var observation = reverify()
      val settled = withTimeoutOrNull(timeoutMillis) {
        while (!conclusive(observation)) {
          if (handle != null) changes.receive() else delay(POLL_MILLIS)
          observation = reverify()
        }
        true
      }
      if (settled == null) observation = reverify()
      return observation
    } finally {
      runCatching { handle?.close() }
      changes.close()
    }
  }

  /**
   * The same wait for callers already on a worker thread whose interface is blocking (Instinct's orders through
   * [ActionOutcomeVerifier.verify]): it blocks on the change signal, never sleeps, with the same final reading and
   * the same pace without a signal. Never called on the main thread; the panel and «Deshacer» use [settle].
   */
  fun settleBlocking(
    first: Observation,
    timeoutMillis: Long,
    watch: Watch,
    nanoTime: () -> Long = System::nanoTime,
    reverify: () -> Observation,
  ): Observation {
    if (conclusive(first) || timeoutMillis <= 0) return first
    val changes = Semaphore(0)
    val handle = runCatching { watch.start { changes.release() } }.getOrNull()
    try {
      var observation = reverify()
      val deadline = nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
      while (!conclusive(observation)) {
        val left = deadline - nanoTime()
        if (left <= 0) break
        val wait = if (handle != null) left else minOf(left, TimeUnit.MILLISECONDS.toNanos(POLL_MILLIS))
        if (!changes.tryAcquire(wait, TimeUnit.NANOSECONDS) && handle != null) break
        changes.drainPermits()
        observation = reverify()
      }
      // The limit: one last reading of the real state before leaving it unconfirmed.
      if (!conclusive(observation)) observation = reverify()
      return observation
    } finally {
      runCatching { handle?.close() }
    }
  }
}
