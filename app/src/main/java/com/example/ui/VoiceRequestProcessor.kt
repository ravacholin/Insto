package com.example.ui

import com.example.audio.RecordedAudio
import com.example.audio.VoiceCaptureAudioFocus
import com.example.audio.VoiceSessionPolicy
import com.example.audio.VoiceLatency
import com.example.phone.AndroidHealthChecks
import com.example.phone.CapabilityHealthRuntime
import com.example.phone.HealthCode
import com.example.phone.HealthStage
import com.example.phone.LocalCounters
import com.example.session.SessionState
import com.example.speech.FallbackAudioTranscriber
import com.example.speech.LiveResult
import com.example.speech.LiveTranscriptionController
import com.example.speech.LocalTranscriptionException
import com.example.speech.RemoteAttempt
import com.example.speech.Transcription
import com.example.speech.TranscriptionDiagnostics
import com.example.speech.TranscriptionException
import com.example.speech.TranscriptionFallbackPolicy
import com.example.speech.TranscriptionHealth
import com.example.speech.TranscriptionSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * What happens to a floating voice request after the capture ends, up to its transcript: the recording is finished
 * (or a retained one reused), then transcribed by Gemini Transcribe Live 1's single final text, an early
 * transcription of the same utterance, or the fallback chain ([FallbackAudioTranscriber]). Doubtful transcripts,
 * failures, cancellations, the Centro de salud, the diagnostics, the counters and the voice latency are handled here.
 *
 * Extracted from [MainViewModel.sendFloatingAudio] without changing behaviour. It holds no request state of its own:
 * the request's identity, retained audio and transcript and the «transcribing» flag stay in [session]
 * ([FloatingSessionController]); the latency shown stays in [latencies]. What the transcript means (the router, the
 * agent, the panel's choices) stays in the view model, which acts on the [Finished] and [Outcome] returned here.
 */
internal class VoiceRequestProcessor(
  private val session: FloatingSessionController,
  private val live: LiveTranscriptionController,
  private val transcriber: FallbackAudioTranscriber,
  private val latencies: PanelLatencies,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val clock: () -> Long,
  private val geminiConfigured: () -> Boolean,
  /** Tests: the code each remote transcription reports (read at each report: the hook is set after construction). */
  private val healthObserver: () -> ((HealthCode) -> Unit)?,
) {
  /** Finalizes the current capture, reports its status and hands a current transcription to routing. */
  fun submit(scope: CoroutineScope, screenshot: Boolean, begin: () -> Long, resetRecognition: () -> Unit,
    route: suspend (Long, Outcome, Finished.Ready) -> Unit) {
    session.job?.cancel()
    session.job = null
    VoiceCaptureAudioFocus.extend(VoiceCaptureAudioFocus.Owner.INTERACTION)
    val reused = session.pendingAudio != null
    val speculation = if (!reused && !screenshot) session.takeSpeculation(session.generation)
      else { session.discardSpeculation(); null }
    val streamed = if (reused) null else live.take(session.generation)
    val capture = session.capture
    val manualCut = streamed != null && capture.snapshot.state == VoiceSessionPolicy.State.RECORDING
    val generation = begin()
    val started = clock()
    val endpoint = capture.snapshot.speechEndAtMs?.let { (started - it).coerceAtLeast(0) }
    val latency = if (reused) floatingState.value.voiceLatency ?: VoiceLatency() else VoiceLatency(endpointMs = endpoint)
    session.paused = false
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null,
      status = if (screenshot) "Transcribiendo…" else "Interpretando tu audio…", needsGroqKey = false,
      voiceLatency = latency, instinctChoice = null)
    session.job = scope.launch {
      val health = CapabilityHealthRuntime.current()
      val request = Request(generation, speculation, streamed, manualCut, latency, started, health, health?.localRef(generation))
      val ready = when (val finished = finish(request)) {
        Finished.Stale -> return@launch
        Finished.Missing -> {
          session.lifecycle.transition(generation, SessionState.FAILED)
          floatingState.value = floatingState.value.copy(mode = FloatingMode.IDLE,
            error = capture.snapshot.error ?: "No se pudo finalizar el audio. Activá el micrófono para volver a grabar.")
          return@launch
        }
        Finished.Paused -> {
          session.lifecycle.transition(generation, SessionState.IDLE)
          floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY, status = "Audio guardado.")
          return@launch
        }
        is Finished.Ready -> finished
      }
      resetRecognition()
      when (val outcome = transcribe(request, ready)) {
        Outcome.Interrupted -> if (generation == session.generation) {
          floatingState.value = floatingState.value.copy(mode = FloatingMode.AUDIO_READY,
            error = "La interpretación se interrumpió. El audio se conserva para reintentar.", status = null)
        }
        Outcome.Abandoned -> Unit
        is Outcome.Failed -> {
          session.lifecycle.transition(generation, SessionState.IDLE)
          route(generation, outcome, ready)
        }
        is Outcome.Text -> route(generation, outcome, ready)
      }
    }
  }

  /**
   * One voice request, as [MainViewModel.sendFloatingAudio] prepared it before launching: the early transcription and
   * the Live session taken for this capture (null for a retry of retained audio or a screenshot), whether the button
   * cut the capture while it still heard voice, and the latency so far.
   */
  class Request(
    val generation: Long,
    val speculation: FloatingSessionController.Speculation?,
    val live: LiveTranscriptionController.Taken?,
    val manualCut: Boolean,
    val latency: VoiceLatency,
    val sendStarted: Long,
    val health: CapabilityHealthRuntime?,
    val executionRef: String?,
  )

  /** The recording of a request, once the capture was finalized. */
  sealed interface Finished {
    /** Another request began meanwhile: the recording, the speculation and the Live session were dropped. */
    data object Stale : Finished
    /** The recorder gave nothing back: reported to the Centro de salud; nothing is left to transcribe. */
    data object Missing : Finished
    /** The panel went to the background meanwhile: the audio is retained ([FloatingSessionController.pendingAudio]). */
    data object Paused : Finished
    class Ready(val audio: RecordedAudio, val reusedAudio: Boolean, val finalLastSpeechMs: Long?) : Finished
  }

  /** How the transcription of a [Finished.Ready] recording ended. */
  sealed interface Outcome {
    /** Cancelled (a pause, a close, «Cancelar», a cancelled Live session): the audio is kept for a retry. */
    data object Interrupted : Outcome
    /** Ended after the request stopped being the current one, or while paused: nothing applies. */
    data object Abandoned : Outcome
    /**
     * Failed or doubtful ([TranscriptionException.doubtful]), already reported. [fallbackActive]: the phone's
     * recognizer was in the chain when the request started.
     */
    class Failed(val failure: Exception, val fallbackActive: Boolean) : Outcome {
      val transcriptionError: TranscriptionException? get() = failure as? TranscriptionException
    }
    /**
     * The text to route. [local]: the phone's recognizer wrote it (now, or the retained transcript of a local one);
     * [remoteSource]: the remote engine that did otherwise. [reusedTranscript]: a retry of a retained transcript.
     */
    class Text(
      val text: String, val local: Transcription?, val remoteSource: TranscriptionSource, val reusedTranscript: Boolean,
    ) : Outcome
  }

  /** The last transcription made on the phone, to recognize its text when a retry reuses it. */
  private var lastLocalTranscription: Transcription? = null

  /** The recording to transcribe: the retained one, or the capture finished off the main thread. */
  suspend fun finish(request: Request): Finished {
    if (!session.lifecycle.isCurrent(request.generation)) { drop(request); return Finished.Stale }
    val reusedAudio = session.pendingAudio != null
    val finalizationStarted = clock()
    val audio = try {
      session.pendingAudio ?: session.finishCapture()
    } catch (cancelled: CancellationException) {
      drop(request)
      throw cancelled
    } catch (_: Exception) {
      null
    }
    val finalLastSpeechMs = session.capture.snapshot.lastSpeechMs
    if (request.generation != session.generation) {
      audio?.file?.delete(); drop(request); return Finished.Stale
    }
    if (audio == null) {
      drop(request)
      request.health?.report("microphone", HealthCode.MICROPHONE,
        stage = HealthStage.CAPTURE, executionRef = request.executionRef)
      return Finished.Missing
    }
    session.pendingAudio = audio
    if (!reusedAudio) CapabilityHealthRuntime.current()?.report("microphone",
      HealthCode.VERIFIED, clock() - finalizationStarted, HealthStage.CAPTURE)
    if (!reusedAudio) latencies.updateVoiceLatency(request.latency.copy(finalizationMs = clock() - finalizationStarted))
    if (session.shouldRetainFinalizedAudio(request.generation)) {
      drop(request)
      return Finished.Paused
    }
    return Finished.Ready(audio, reusedAudio, finalLastSpeechMs)
  }

  /**
   * Transcribes [ready]: the retained transcript, else the early transcription when the recording ended with the same
   * speech, else Live's final text, else the fallback chain. Sets [FloatingSessionController.transcribing] while it
   * runs.
   */
  suspend fun transcribe(request: Request, ready: Finished.Ready): Outcome {
    val audio = ready.audio
    val health = request.health
    val executionRef = request.executionRef
    session.transcribing = true
    val retainedTranscript = session.pendingTranscript
    val reusedTranscript = retainedTranscript != null
    // From the cut on: with a speculation this is only what is still left to wait, so the gain shows in latency.
    val transcriptionStarted = clock()
    val fallbackActive = transcriber.active()
    var result: Transcription? = null
    // The recording whose transcription is used: the early copy when its answer replaces the final upload.
    var transcribedFile = audio.file
    val transcript = try {
      retainedTranscript ?: request.speculation?.let { taken ->
        session.awaitSpeculation(taken, ready.finalLastSpeechMs)?.also { transcribedFile = taken.file }
      } ?: try {
        // Live first: its final transcription, or the reason the recording goes to the chain instead.
        var fallback: LiveResult.Fallback? = null
        val heard = request.live?.let { taken ->
          when (val outcome = awaitLiveFinal(taken, audio, request)) {
            is LiveResult.Text -> Transcription(outcome.text, TranscriptionSource.GEMINI_LIVE, remoteMillis = outcome.millis)
            // Live worked and heard nothing: doubtful, like an empty Transcribe 1 answer; nobody else is asked.
            is LiveResult.Doubtful -> throw TranscriptionException.doubtful().also {
              it.provider = TranscriptionSource.GEMINI_LIVE
            }
            LiveResult.Cancelled -> throw CancellationException("Live cancelado")
            is LiveResult.Fallback -> { fallback = outcome; null }
          }
        }
        (heard ?: transcriber.transcribeDetailed(audio.file, fallback?.spentMillis ?: 0,
          fallback?.skip.orEmpty(), listOfNotNull(fallback?.attempt))).also {
          require(it.text.isNotBlank()) { "La grabación no produjo una transcripción." }
          result = it
          // A provider failed and the next one (or the phone) took over: each failure still counts for its own
          // check in the Centro de salud (Gemini Transcribe 1 or Groq).
          reportAttempts(it.attempts, executionRef)
          TranscriptionDiagnostics.safely {
            chain(it.source.takeIf { source -> source != TranscriptionSource.LOCAL }, it.remoteMillis, it.attempts)
          }
        }.text
      } catch (failure: Exception) {
        if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
        reportFailure(failure, health, executionRef, transcriptionStarted)
        throw failure
      }
    } catch (cancelled: CancellationException) {
      if (session.lifecycle.isCurrent(request.generation)) {
        live.clearPartial()
        session.transcribing = false
      }
      return Outcome.Interrupted
    } catch (failure: Exception) {
      if (!current(request)) return Outcome.Abandoned
      live.clearPartial()
      session.transcribing = false
      return Outcome.Failed(failure, fallbackActive)
    }
    if (!current(request)) return Outcome.Abandoned
    live.clearPartial()
    session.transcribing = false
    // A retry of a local transcript is still a local request (same text, same confidence).
    val local = result?.takeIf { it.source == TranscriptionSource.LOCAL }
      ?: lastLocalTranscription?.takeIf { reusedTranscript && it.text == transcript }
    if (local != null) lastLocalTranscription = local
    if (!reusedTranscript && local == null) healthObserver()?.invoke(HealthCode.VERIFIED)
    // The remote provider that wrote the text: the chain's answer, or for an early transcription the one recorded
    // as having accepted that copy (Groq when unknown, as before Gemini).
    val remoteSource = result?.source?.takeIf { local == null }
      ?: TranscriptionDiagnostics.sourceOf(transcribedFile) ?: TranscriptionSource.GROQ
    if (!reusedTranscript) {
      CapabilityHealthRuntime.current()?.report(
        if (local != null) AndroidHealthChecks.LOCAL_TRANSCRIPTION else TranscriptionHealth.id(remoteSource),
        HealthCode.VERIFIED, local?.localMillis ?: (clock() - transcriptionStarted), HealthStage.TRANSCRIPTION,
        executionRef = request.executionRef)
      if (result == null && local == null) TranscriptionDiagnostics.safely {
        chain(remoteSource, clock() - transcriptionStarted, emptyList())
      }
      if (local != null) {
        LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LOCAL)
        local.fallbackReason?.let { LocalCounters.add(LocalCounters.Key.fallback(it)) }
      }
      latencies.updateVoiceLatency(floatingState.value.voiceLatency!!.copy(transcriptionMs = clock() - transcriptionStarted))
      // «Calidad y latencia»: which recognizer wrote the text used (Groq Turbo, Groq Large V3 or Vosk). Count only.
      TranscriptionDiagnostics.safely { used(transcribedFile, local = local != null) }
    }
    return Outcome.Text(transcript, local, remoteSource, reusedTranscript)
  }

  /** The request is still the current one, active and not paused: its result may apply. */
  private suspend fun current(request: Request) =
    request.generation == session.generation && currentCoroutineContext().isActive && !session.paused

  /** The early transcription and the Live session of a request that ends without them. */
  private fun drop(request: Request) {
    request.speculation?.let(session::dropSpeculation)
    request.live?.let(live::drop)
  }

  /** A failed transcription in the Centro de salud, the diagnostics and the counters. Doubtful is a success there. */
  private fun reportFailure(failure: Exception, health: CapabilityHealthRuntime?, executionRef: String?, started: Long) {
    val transcriptionFailure = failure as? TranscriptionException
    transcriptionFailure?.let { error ->
      reportAttempts(error.attempts, executionRef)
      TranscriptionDiagnostics.safely {
        chain(null, null, error.attempts + listOfNotNull(error.provider?.takeIf { !error.doubtful }?.let { source ->
          RemoteAttempt(source, failure = error) }))
      }
    }
    val failedProvider = transcriptionFailure?.provider ?: TranscriptionSource.GROQ
    // Low confidence (Part B, TranscriptionConfidence): the provider answered well, so the health records success
    // and no other recognizer runs; the audio is kept and never sent on its own.
    if (failure is TranscriptionException && failure.doubtful) {
      healthObserver()?.invoke(HealthCode.VERIFIED)
      health?.report(TranscriptionHealth.id(failedProvider), HealthCode.VERIFIED,
        clock() - started, HealthStage.TRANSCRIPTION, executionRef = executionRef)
      LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_DOUBTFUL)
      return
    }
    val code = when (failure) {
      is TranscriptionException -> failure.healthCode
      is TimeoutCancellationException -> HealthCode.TIMEOUT
      else -> HealthCode.INTERPRETATION
    }
    // Every provider skipped (no network, open circuits, local not installed): no provider failure to report.
    if (transcriptionFailure?.remoteSkipped != true) {
      healthObserver()?.invoke(code)
      health?.report(TranscriptionHealth.id(failedProvider), code, clock() - started,
        HealthStage.TRANSCRIPTION, executionRef = executionRef)
    }
    transcriptionFailure?.localFailure?.let { local -> reportLocalFailure(local, executionRef) }
  }

  /** Each remote provider that failed before another recognizer answered, on its own Centro de salud check. */
  private fun reportAttempts(attempts: List<RemoteAttempt>, executionRef: String?) {
    for (attempt in attempts) {
      val failure = attempt.failure ?: continue
      healthObserver()?.invoke(failure.healthCode)
      CapabilityHealthRuntime.current()?.report(TranscriptionHealth.id(attempt.source), failure.healthCode,
        attempt.millis, null, executionRef = executionRef)
    }
  }

  /** What the local recognizer could not do, for the Centro de salud and the counters. No audio, no text. */
  private fun reportLocalFailure(failure: LocalTranscriptionException, executionRef: String?) {
    val code = when (failure.kind) {
      LocalTranscriptionException.Kind.NOT_INSTALLED -> HealthCode.MODEL_FILES
      LocalTranscriptionException.Kind.MODEL_LOAD -> HealthCode.MODEL_LOAD
      LocalTranscriptionException.Kind.TIMEOUT -> HealthCode.TIMEOUT
      else -> HealthCode.NO_RESULT
    }
    LocalCounters.add(if (failure.kind == LocalTranscriptionException.Kind.TOO_LONG) LocalCounters.Key.LOCAL_TOO_LONG
      else LocalCounters.Key.LOCAL_FAILED)
    CapabilityHealthRuntime.current()?.report(AndroidHealthChecks.LOCAL_TRANSCRIPTION, code, stage = HealthStage.TRANSCRIPTION,
      executionRef = executionRef)
  }

  /**
   * Waits for the single final transcription of the Live session [taken] (at most the finalization limit, inside the
   * chain's global budget), records its latencies and, when Live fails, says discreetly which engine takes the
   * recording. Never blocks the main thread: the wait suspends.
   */
  private suspend fun awaitLiveFinal(
    taken: LiveTranscriptionController.Taken, audio: RecordedAudio, request: Request,
  ): LiveResult {
    val endpointMs = request.latency.endpointMs
    val limit = TranscriptionFallbackPolicy.liveFinalizationMillis(taken.session.audioMillis, audio.file.length())
    val outcome = live.finish(taken, limit, request.manualCut) { endpointMs?.let { it + clock() - request.sendStarted } }
    val timings = when (outcome) {
      is LiveResult.Text -> outcome.timings
      is LiveResult.Doubtful -> outcome.timings
      is LiveResult.Fallback -> outcome.timings
      LiveResult.Cancelled -> null
    }
    val speechToFinal = if (outcome is LiveResult.Text || outcome is LiveResult.Doubtful)
      endpointMs?.let { it + clock() - request.sendStarted } else null
    if (timings != null) floatingState.value.voiceLatency?.let {
      latencies.updateVoiceLatency(it.copy(liveConnectMs = timings.connectMillis, liveFirstPartialMs = timings.firstPartialMillis,
        liveFinalMs = speechToFinal))
    }
    if (outcome is LiveResult.Text) TranscriptionDiagnostics.safely {
      acceptedBy(audio.file, TranscriptionDiagnostics.Source.GEMINI_LIVE)
    }
    if (outcome is LiveResult.Fallback && outcome.attempt.failure != null && session.transcribing) {
      val next = if (TranscriptionSource.GEMINI in outcome.skip || !geminiConfigured())
        TranscriptionSource.GROQ else TranscriptionSource.GEMINI
      floatingState.value = floatingState.value.copy(status = transcribingWith(next))
    }
    return outcome
  }

  companion object {
    /** The discreet line of a fallback: which engine transcribes the recording now. */
    fun transcribingWith(source: TranscriptionSource) = "Transcribiendo con ${source.label}…"
  }
}
