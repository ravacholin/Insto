package com.example.speech

import com.example.audio.FloatingAudioCapture
import com.example.audio.finishOn
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.TreeMap

/**
 * Dictado (the pencil of the pill and of Insto Main): everything the person says is transcribed, phrase by phrase,
 * until the pencil is touched again; then the whole text is shown to be copied. Nothing is interpreted, run or sent.
 *
 * It reuses the panel's capture ([FloatingAudioCapture]: AudioRecord, WebRTC VAD, AAC) and transcription chain
 * ([transcribe], the one chosen in Ajustes). Each pause ends a phrase ([VoiceSessionPolicy.State.SEND]): that phrase is
 * transcribed in the background while the microphone opens again for the next one. The phrases keep their order
 * whatever order their transcriptions finish in. [stop] keeps what is being said (the phrase in progress is finished,
 * not discarded) and waits for every transcription; [close] throws everything away.
 */
class DictationController(
  private val scope: CoroutineScope,
  private val capture: FloatingAudioCapture,
  private val transcribe: suspend (java.io.File) -> String,
  private val io: CoroutineDispatcher,
  private val pollMillis: Long = POLL_MILLIS,
  /** «IA»: the finished text reworked by a model following the person's instruction ([DictationRewriter]). */
  private val rewriter: (suspend (text: String, instruction: String) -> DictationRewriter.Outcome)? = null,
) {
  enum class Phase { OFF, LISTENING, FINISHING, DONE }

  data class State(
    val phase: Phase = Phase.OFF,
    /** What has been transcribed so far, in the order it was said. */
    val text: String = "",
    /** The person is speaking right now (a phrase is being recorded). */
    val hearing: Boolean = false,
    /** Phrases still being transcribed. */
    val pending: Int = 0,
    /** Phrases that could not be transcribed. */
    val failed: Int = 0,
    val error: String? = null,
    /** «IA» is working on the text. */
    val rewriting: Boolean = false,
    /** The text before the last edit or «IA», for «Deshacer». */
    val previous: String? = null,
    /** Why «IA» could not work the text; the text is untouched. */
    val rewriteError: String? = null,
  ) {
    val active: Boolean get() = phase == Phase.LISTENING || phase == Phase.FINISHING
    /** The finished text can be edited, reworked with «IA» or restored. */
    val editable: Boolean get() = phase == Phase.DONE && !rewriting
  }

  private val mutableState = MutableStateFlow(State())
  val state: StateFlow<State> = mutableState
  val active: Boolean get() = mutableState.value.active

  private var loop: Job? = null
  private var rewrite: Job? = null
  private val transcriptions = mutableListOf<Job>()
  private val phrases = TreeMap<Int, String>()
  private var nextPhrase = 0
  private var stopRequested = false
  /** Bumped by [start] and [close]: a transcription of an older dictation changes nothing. */
  private var generation = 0

  /** Starts listening. False when the microphone could not be opened ([State.error] says so). */
  fun start(): Boolean {
    if (active) return true
    close()
    val dictation = generation
    if (!openMicrophone()) {
      mutableState.value = State(error = MICROPHONE_UNAVAILABLE)
      return false
    }
    mutableState.value = State(phase = Phase.LISTENING)
    loop = scope.launch { listen(dictation) }
    return true
  }

  /** The pencil again: the phrase in progress is kept, and the whole text is shown once every phrase is transcribed. */
  fun stop() {
    if (mutableState.value.phase != Phase.LISTENING) return
    stopRequested = true
    mutableState.value = mutableState.value.copy(phase = Phase.FINISHING, hearing = false)
  }

  /** Closed or discarded: the microphone stops and nothing of this dictation is kept. */
  fun close() {
    // The capture is shared with the panel: only a dictation's own microphone is stopped here.
    val owned = mutableState.value.active
    generation++
    loop?.cancel()
    loop = null
    rewrite?.cancel()
    rewrite = null
    transcriptions.forEach { it.cancel() }
    transcriptions.clear()
    phrases.clear()
    nextPhrase = 0
    stopRequested = false
    if (owned) capture.cancel()
    mutableState.value = State()
  }

  /** «Editar», saved: the finished text becomes [text]. Only once the dictation is done; nothing changes otherwise. */
  fun edit(text: String): Boolean {
    val now = mutableState.value
    if (!now.editable) return false
    if (text == now.text) return true
    mutableState.value = now.copy(text = text, previous = now.text, rewriteError = null)
    return true
  }

  /** «Deshacer»: the text before the last edit or «IA». */
  fun undo() {
    val now = mutableState.value
    val previous = now.previous ?: return
    if (!now.editable) return
    mutableState.value = now.copy(text = previous, previous = null, rewriteError = null)
  }

  /**
   * «IA»: the finished text is reworked following [instruction]. Once at a time; a [close] or a new dictation drops
   * the late answer. A failure leaves the text as it was and says why.
   */
  fun rewrite(instruction: String): Boolean {
    val worker = rewriter ?: return false
    val now = mutableState.value
    if (!now.editable || now.text.isBlank()) return false
    if (instruction.isBlank()) {
      mutableState.value = now.copy(rewriteError = DictationRewriter.EMPTY_INSTRUCTION)
      return false
    }
    val dictation = generation
    val source = now.text
    mutableState.value = now.copy(rewriting = true, rewriteError = null)
    rewrite = scope.launch {
      val outcome = try {
        withContext(io) { worker(source, instruction) }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        DictationRewriter.Outcome.Failed(error.message?.takeIf { it.isNotBlank() } ?: DictationRewriter.INVALID)
      }
      if (dictation != generation) return@launch
      val current = mutableState.value
      mutableState.value = when (outcome) {
        is DictationRewriter.Outcome.Done ->
          current.copy(text = outcome.text, previous = source, rewriting = false, rewriteError = null)
        is DictationRewriter.Outcome.Failed -> current.copy(rewriting = false, rewriteError = outcome.message)
      }
      rewrite = null
    }
    return true
  }

  private fun openMicrophone(): Boolean {
    // The panel's speculation, Live stream and text hints belong to its requests, not to a dictation.
    capture.setPcmTap(null)
    capture.setSpeculationListener(null)
    capture.setInitialListen(LISTEN_WINDOW_MS)
    return capture.start().isSuccess
  }

  private suspend fun listen(dictation: Int) {
    while (scope.isActive && dictation == generation) {
      if (stopRequested) {
        handOver(finishCapture(dictation), dictation)
        finishing(dictation)
        return
      }
      val sample = capture.snapshot
      if (sample.error != null) {
        handOver(finishCapture(dictation), dictation)
        finishing(dictation, sample.error)
        return
      }
      when (sample.state) {
        VoiceSessionPolicy.State.SEND, VoiceSessionPolicy.State.IDLE -> {
          handOver(finishCapture(dictation), dictation)
          if (dictation != generation) return
          if (stopRequested) { finishing(dictation); return }
          if (!openMicrophone()) { finishing(dictation, MICROPHONE_UNAVAILABLE); return }
        }
        else -> {
          val hearing = sample.state == VoiceSessionPolicy.State.RECORDING
          if (mutableState.value.hearing != hearing) mutableState.value = mutableState.value.copy(hearing = hearing)
        }
      }
      delay(pollMillis)
    }
  }

  /** Blocking finalization off the caller's thread; a recording handed over after a [close] is deleted. */
  private suspend fun finishCapture(dictation: Int): RecordedAudio? {
    val audio = try {
      capture.finishOn(io)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      null
    }
    if (dictation != generation) { audio?.file?.delete(); return null }
    return audio
  }

  private fun handOver(audio: RecordedAudio?, dictation: Int) {
    if (audio == null || dictation != generation) return
    val index = nextPhrase++
    mutableState.value = mutableState.value.copy(pending = mutableState.value.pending + 1)
    transcriptions += scope.launch {
      var text: String? = null
      var failure: String? = null
      try {
        text = withContext(io) { transcribe(audio.file) }.trim()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        failure = error.message?.takeIf { it.isNotBlank() } ?: TRANSCRIPTION_FAILED
      } finally {
        withContext(NonCancellable + io) { audio.file.delete() }
      }
      if (dictation != generation) return@launch
      if (!text.isNullOrEmpty()) phrases[index] = text
      val now = mutableState.value
      mutableState.value = now.copy(
        text = phrases.values.joinToString(" "),
        pending = (now.pending - 1).coerceAtLeast(0),
        failed = now.failed + if (failure != null) 1 else 0,
        error = failure ?: now.error,
      )
    }
  }

  private suspend fun finishing(dictation: Int, error: String? = null) {
    if (dictation != generation) return
    mutableState.value = mutableState.value.copy(phase = Phase.FINISHING, hearing = false,
      error = error ?: mutableState.value.error)
    transcriptions.toList().joinAll()
    if (dictation != generation) return
    transcriptions.clear()
    stopRequested = false
    loop = null
    mutableState.value = mutableState.value.copy(phase = Phase.DONE, pending = 0)
  }

  companion object {
    /** How often the capture's state is read. */
    const val POLL_MILLIS = 50L
    /** A long silence only reopens the microphone; the dictation goes on until the pencil is touched. */
    const val LISTEN_WINDOW_MS = 60_000L
    const val MICROPHONE_UNAVAILABLE = "Micrófono no disponible. Volvé a intentarlo."
    const val TRANSCRIPTION_FAILED = "No se pudo transcribir una parte."
  }
}
