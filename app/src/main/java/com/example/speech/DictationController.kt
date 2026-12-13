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
 *
 * 1.80.0: with «Gemini Live + Transcribe», Live goes first ([live]): one connection for the whole dictation and one turn
 * per phrase ([LiveDictationStream]), on the same capture (its PCM tap: no second microphone). What Live hears shows as
 * provisional text ([State.interim]); a phrase's final text becomes part of [State.text] in its place. Each phrase's
 * recording is kept until Live confirms it: when Live fails that phrase, only that recording goes to the usual chain
 * ([transcribe]: Transcribe 1, Groq, Vosk) and its text lands in the same place. A phrase no engine could transcribe
 * leaves the dictation marked incomplete ([State.incomplete]), never shown as whole. Times and counts go to
 * [DictationMetrics].
 */
class DictationController(
  private val scope: CoroutineScope,
  private val capture: FloatingAudioCapture,
  private val transcribe: suspend (java.io.File) -> String,
  private val io: CoroutineDispatcher,
  private val pollMillis: Long = POLL_MILLIS,
  /** «IA»: the finished text reworked by a model following the person's instruction ([DictationRewriter]). */
  private val rewriter: (suspend (text: String, instruction: String) -> DictationRewriter.Outcome)? = null,
  /** Where the last finished dictation went, shown first next time ([Destination]). */
  private val destinations: DestinationMemory = DestinationMemory.InMemory(),
  /** 1.80.0: Live for this dictation, or null when it is not the chosen engine or cannot be used now. */
  private val live: (CoroutineScope) -> LiveDictationStream? = { null },
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  private val metrics: DictationMetrics = DictationMetrics.shared,
) {
  enum class Phase { OFF, LISTENING, FINISHING, DONE }

  /** The engine transcribing the phrases now: Live, or the usual chain of recordings. */
  enum class Engine { LIVE, CHAIN }

  /**
   * Where a finished dictation goes (1.79.0): «Mandar a…» (WhatsApp, always confirmed), «Nota», «Al Dot» (the agent's
   * channel) and «Copiar», the only one that touches the clipboard. [REPLY]: the answer to «respondele a X», only for a
   * dictation started for it.
   */
  enum class Destination { SEND, NOTE, AGENT, COPY, REPLY;
    companion object {
      /** The order without a last destination. */
      val DEFAULT = listOf(SEND, NOTE, AGENT, COPY)
    }
  }

  /** Remembers the last destination used. Small and local; the text itself is never stored here. */
  interface DestinationMemory {
    fun read(): Destination?
    fun write(destination: Destination)

    class InMemory(private var last: Destination? = null) : DestinationMemory {
      override fun read() = last
      override fun write(destination: Destination) { last = destination }
    }
  }

  /**
   * A destination chosen for the text on screen at that moment. It stays valid only while that same text is shown:
   * an edit, an «IA» answer, an undo, a new dictation or a close invalidates it ([isCurrent]), so a late rewrite never
   * changes what is about to be sent.
   */
  data class Delivery(val destination: Destination, val text: String, val replyTo: String?,
    internal val generation: Int, internal val revision: Int)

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
    /** «Respondele a X» without a text: the dictation is the answer to X («Respuesta a X»). */
    val replyTo: String? = null,
    /** The last destination used, shown first. */
    val lastDestination: Destination? = null,
    /** 1.80.0: what Live hears of the phrase in progress, not yet final. Shown apart; never part of [text]. */
    val interim: String = "",
    val engine: Engine = Engine.CHAIN,
    /** Phrases whose recording is being transcribed by the next engine because Live did not confirm them. */
    val recovering: Int = 0,
    /** Live stopped during this dictation and the chain took over. */
    val switched: Boolean = false,
  ) {
    /** Some phrase could not be transcribed by any engine: the text is not the whole dictation. */
    val incomplete: Boolean get() = failed > 0

    /** The state as the card names it (1.80.0): only what is really happening. */
    val label: String? get() = when (phase) {
      Phase.OFF -> null
      Phase.LISTENING -> when {
        recovering > 0 -> "Recuperando fragmento"
        switched && pending > 0 -> "Cambiando de motor"
        engine == Engine.LIVE -> "Transcribiendo en vivo"
        else -> "Escuchando"
      }
      Phase.FINISHING -> if (recovering > 0) "Recuperando fragmento" else "Finalizando"
      Phase.DONE -> if (incomplete) "Dictado incompleto" else "Dictado listo"
    }

    val active: Boolean get() = phase == Phase.LISTENING || phase == Phase.FINISHING
    /** The finished text can be edited, reworked with «IA» or restored. */
    val editable: Boolean get() = phase == Phase.DONE && !rewriting

    /** The destination chips: only for a finished text, never while «IA» works. */
    val choosable: Boolean get() = editable && text.isNotBlank()

    /** The chips in order: the reply first when there is one, then the last one used, then the usual order. */
    val destinations: List<Destination> get() {
      val usual = listOfNotNull(lastDestination?.takeIf { it != Destination.REPLY }) + Destination.DEFAULT
      return (listOfNotNull(Destination.REPLY.takeIf { replyTo != null }) + usual).distinct()
    }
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
  /** Bumped by every change of the finished text (an edit, «IA», an undo): a chosen destination keeps its own text. */
  private var revision = 0
  /** 1.80.0: this dictation's Live stream, its relay of provisional text and the tap of the phrase being captured. */
  private var stream: LiveDictationStream? = null
  private var relay: Job? = null
  private var phraseTap: LiveDictationStream.Phrase? = null
  private var session: DictationMetrics.Session? = null
  private var stopAt: Long? = null

  /**
   * Starts listening. False when the microphone could not be opened ([State.error] says so). [replyTo]: the dictation
   * is the answer to that person («respondele a Juan»).
   */
  fun start(replyTo: String? = null): Boolean {
    if (active) return true
    close()
    val dictation = generation
    val opened = runCatching { live(scope) }.getOrNull()
    stream = opened
    if (!openMicrophone()) {
      closeStream()
      mutableState.value = State(error = MICROPHONE_UNAVAILABLE, lastDestination = destinations.read())
      return false
    }
    val engine = if (opened != null) Engine.LIVE else Engine.CHAIN
    session = DictationMetrics.Session(engine, clock())
    mutableState.value = State(phase = Phase.LISTENING, replyTo = replyTo, lastDestination = destinations.read(), engine = engine)
    opened?.let { relayPartial(it, dictation) }
    loop = scope.launch { listen(dictation) }
    return true
  }

  /** What Live hears, shown as provisional text while this dictation listens. */
  private fun relayPartial(stream: LiveDictationStream, dictation: Int) {
    relay = scope.launch {
      stream.partial.collect { heard ->
        if (dictation != generation || !mutableState.value.active) return@collect
        if (heard.isNotEmpty()) session?.let { if (it.firstPartialAt == null) it.firstPartialAt = clock() }
        if (mutableState.value.interim != heard) mutableState.value = mutableState.value.copy(interim = heard)
      }
    }
  }

  private fun closeStream() {
    relay?.cancel()
    relay = null
    stream?.close()
    stream = null
    phraseTap = null
  }

  /** The pencil again: the phrase in progress is kept, and the whole text is shown once every phrase is transcribed. */
  fun stop() {
    if (mutableState.value.phase != Phase.LISTENING) return
    stopRequested = true
    stopAt = clock()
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
    closeStream()
    session = null
    stopAt = null
    if (owned) capture.cancel()
    mutableState.value = State(lastDestination = destinations.read())
  }

  /**
   * The person chose where the finished text goes: the text on screen now. Null while it cannot go (not finished,
   * «IA» working, nothing written). [REPLY][Destination.REPLY] only for a dictation started as an answer.
   */
  fun choose(destination: Destination): Delivery? {
    val now = mutableState.value
    if (!now.choosable) return null
    if (destination == Destination.REPLY && now.replyTo == null) return null
    if (destination != Destination.REPLY) destinations.write(destination)
    mutableState.value = now.copy(lastDestination = destinations.read())
    return Delivery(destination, now.text, now.replyTo, generation, revision)
  }

  /** Whether [delivery] still holds the text on screen: same dictation, no edit, «IA» or undo since it was chosen. */
  fun isCurrent(delivery: Delivery): Boolean {
    val now = mutableState.value
    return delivery.generation == generation && delivery.revision == revision && now.phase == Phase.DONE &&
      !now.rewriting && now.text == delivery.text
  }

  /** «Editar», saved: the finished text becomes [text]. Only once the dictation is done; nothing changes otherwise. */
  fun edit(text: String): Boolean {
    val now = mutableState.value
    if (!now.editable) return false
    if (text == now.text) return true
    revision++
    mutableState.value = now.copy(text = text, previous = now.text, rewriteError = null)
    return true
  }

  /** «Deshacer»: the text before the last edit or «IA». */
  fun undo() {
    val now = mutableState.value
    val previous = now.previous ?: return
    if (!now.editable) return
    revision++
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
    // A destination chosen before «IA» no longer holds the text on screen.
    revision++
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
        is DictationRewriter.Outcome.Done -> {
          revision++
          current.copy(text = outcome.text, previous = source, rewriting = false, rewriteError = null)
        }
        is DictationRewriter.Outcome.Failed -> current.copy(rewriting = false, rewriteError = outcome.message)
      }
      rewrite = null
    }
    return true
  }

  private fun openMicrophone(): Boolean {
    // The panel's speculation and text hints belong to its requests, not to a dictation. 1.80.0: the tap is this
    // dictation's own Live stream, one turn per phrase, or none.
    phraseTap = stream?.phrase()
    if (phraseTap == null && stream?.gaveUp != null) liveGaveUp()
    capture.setPcmTap(phraseTap)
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
    val livePhrase = phraseTap
    phraseTap = null
    if (audio == null || dictation != generation) return
    val index = nextPhrase++
    val endedAt = clock()
    mutableState.value = mutableState.value.copy(pending = mutableState.value.pending + 1)
    transcriptions += scope.launch {
      var text: String? = null
      var failure: String? = null
      var recovering = false
      try {
        // Live first: the recording waits, untouched, until Live confirms this phrase or gives it up.
        if (livePhrase != null) when (val outcome = livePhrase.await(LIVE_PHRASE_LIMIT_MS)) {
          is LiveDictationStream.Outcome.Text -> text = outcome.text.trim()
          LiveDictationStream.Outcome.Empty -> text = ""
          is LiveDictationStream.Outcome.Failed -> Unit
        }
        if (dictation != generation) return@launch
        if (text == null) {
          if (livePhrase != null) {
            recovering = true
            session?.let { it.switches++ }
            if (stream?.gaveUp != null) liveGaveUp()
            mutableState.value = mutableState.value.copy(recovering = mutableState.value.recovering + 1)
          }
          text = withContext(io) { transcribe(audio.file) }.trim()
          if (recovering) session?.let { it.recovered++ }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        failure = error.message?.takeIf { it.isNotBlank() } ?: TRANSCRIPTION_FAILED
        session?.let { it.lost++ }
      } finally {
        withContext(NonCancellable + io) { audio.file.delete() }
      }
      if (dictation != generation) return@launch
      session?.consolidations?.add(clock() - endedAt)
      if (!text.isNullOrEmpty()) phrases[index] = text
      val now = mutableState.value
      mutableState.value = now.copy(
        text = phrases.values.joinToString(" "),
        pending = (now.pending - 1).coerceAtLeast(0),
        recovering = if (recovering) (now.recovering - 1).coerceAtLeast(0) else now.recovering,
        failed = now.failed + if (failure != null) 1 else 0,
        error = failure ?: now.error,
      )
    }
  }

  /** Live will not be used again in this dictation: the next phrases go to the chain, without an error on screen. */
  private fun liveGaveUp() {
    val now = mutableState.value
    if (now.engine == Engine.LIVE) mutableState.value = now.copy(engine = Engine.CHAIN, switched = true, interim = "")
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
    val reconnects = stream?.reconnects ?: 0
    closeStream()
    val finished = clock()
    session?.let { metrics.record(it.copyEnded(finished, stopAt?.let { stop -> finished - stop }, reconnects)) }
    session = null
    stopAt = null
    mutableState.value = mutableState.value.copy(phase = Phase.DONE, pending = 0, recovering = 0, interim = "")
  }

  companion object {
    /** How often the capture's state is read. */
    const val POLL_MILLIS = 50L
    /** A long silence only reopens the microphone; the dictation goes on until the pencil is touched. */
    const val LISTEN_WINDOW_MS = 60_000L
    const val MICROPHONE_UNAVAILABLE = "Micrófono no disponible. Volvé a intentarlo."
    const val TRANSCRIPTION_FAILED = "No se pudo transcribir una parte."
    /** How long a phrase waits for Live before its recording goes to the next engine (the stream fails it sooner). */
    const val LIVE_PHRASE_LIMIT_MS = 8_000L
  }
}
