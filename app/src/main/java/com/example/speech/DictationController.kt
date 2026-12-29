package com.example.speech

import com.example.audio.CapturedPhrase
import com.example.audio.FloatingAudioCapture
import com.example.audio.PhraseCapture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Dictado (the pencil of the pill and of Insto Main): everything the person says is transcribed, phrase by phrase,
 * until the pencil is touched again; then the whole text is shown to be copied. Nothing is interpreted, run or sent.
 *
 * It uses the panel's device, rules and codec ([PhraseCapture]: AudioRecord, WebRTC VAD, AAC) and transcription chain
 * ([transcribe], the one chosen in Ajustes). Each pause ends a phrase: that phrase is transcribed in the background
 * while the microphone, open for the whole dictation (1.113.0), goes on with the next one. The phrases keep their order
 * whatever order their transcriptions finish in. [stop] keeps what is being said (the phrase in progress is finished,
 * not discarded) and waits for every transcription.
 *
 * 1.113.0: nothing said is lost. Each phrase's recording goes to the [store] before it is transcribed and is deleted
 * only once its text is written; every change of the text is written too. [close] leaves the screen and keeps the
 * dictation; [discard] deletes it. A phrase without text waits there for «Reintentar» ([retry]), and a transcription
 * that arrives late completes its own dictation, never another one on screen.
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
  capture: FloatingAudioCapture,
  private val transcribe: suspend (File) -> String,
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
  /** Where dictations are kept (1.113.0). Without one (only in tests) they live and end with the screen. */
  private val store: DictationStore? = null,
  private val today: () -> Long = System::currentTimeMillis,
) {
  enum class Phase { OFF, LISTENING, FINISHING, DONE }

  /** Why a dictation stopped listening, when it was not the person finishing it (1.113.0). */
  enum class Stop {
    /** Insto left the screen, or the screen went off. */
    AWAY,
    /** The assistant was closed, or Modo banco took the microphone. */
    CLOSED,
  }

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
    /** Phrases without text: those that can be tried again, and the [lost] ones. */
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
    /** 1.113.0: which dictation this is ([DictationRecord.id]). */
    val id: String? = null,
    /** Of [failed], the phrases whose recording is gone too: nothing left to try again. */
    val lost: Int = 0,
    /** «Reintentar» is working. */
    val retrying: Boolean = false,
    /** Recovered text went to the end, because the text had already been changed. */
    val appended: Boolean = false,
    /** The last write of this dictation failed: it is only on screen. */
    val unsaved: Boolean = false,
    /** The finished text that was on screen went to «Últimos dictados» when this one started. */
    val keptPrevious: Boolean = false,
    val stopped: Stop? = null,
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
    /** The finished text can be edited, reworked with «IA» or restored: not while recovered text may still arrive. */
    val editable: Boolean get() = phase == Phase.DONE && !rewriting && !retrying
    val retryable: Boolean get() = phase == Phase.DONE && !rewriting && !retrying && failed > lost

    /** The destination chips: only for a finished text, never while «IA» works. */
    val choosable: Boolean get() = phase == Phase.DONE && !rewriting && text.isNotBlank()

    /** The chips in order: the reply first when there is one, then the last one used, then the usual order. */
    val destinations: List<Destination> get() {
      val usual = listOfNotNull(lastDestination?.takeIf { it != Destination.REPLY }) + Destination.DEFAULT
      return (listOfNotNull(Destination.REPLY.takeIf { replyTo != null }) + usual).distinct()
    }
  }

  private val microphone: PhraseCapture = capture.phrases()
  private val mutableState = MutableStateFlow(State())
  val state: StateFlow<State> = mutableState
  val active: Boolean get() = mutableState.value.active

  private var loop: Job? = null
  private var rewrite: Job? = null
  private val transcriptions = mutableListOf<Job>()
  /** The dictation on screen; the same changes go to the [store]. */
  private var record = NONE
  private var nextPhrase = 0
  /** Phrases being transcribed for the first time, and dictations being retried: by dictation, they outlive the screen. */
  private val inFlight = HashSet<Pair<String, Int>>()
  private val retrying = HashSet<String>()
  /** What was not taken yet when [stop] closed the microphone, the phrase in progress last. */
  private var rest: List<Phrase> = emptyList()
  private var stopRequested = false
  /** Bumped by [start] and [close]: a transcription of an older dictation changes nothing. */
  private var generation = 0
  /** Bumped by every change of the finished text (an edit, «IA», an undo): a chosen destination keeps its own text. */
  private var revision = 0
  /** 1.80.0: this dictation's Live stream and its relay of provisional text. */
  private var stream: LiveDictationStream? = null
  private var relay: Job? = null
  private var session: DictationMetrics.Session? = null
  private var stopAt: Long? = null

  /** A phrase whose capture ended. [finished]: its recording, or null without one; [kept]: the same, already stored. */
  private class Phrase(val index: Int, val captured: CapturedPhrase, val finished: Deferred<File?>, val kept: Deferred<File?>) {
    val live = captured.tap as? LiveDictationStream.Phrase
  }

  /**
   * Starts listening. False when the microphone could not be opened, or a finished text on screen is not saved yet
   * ([State.error] says so); that text then stays. [replyTo]: the dictation is the answer to that person
   * («respondele a Juan»).
   */
  fun start(replyTo: String? = null): Boolean {
    if (active) return true
    if (!leaveSaved()) return false
    val before = mutableState.value.phase == Phase.DONE && store != null && !record.empty
    close()
    val dictation = generation
    val opened = runCatching { live(scope) }.getOrNull()
    stream = opened
    // One turn per phrase, asked for by the capture alone and in order (1.113.0: from its own thread).
    if (microphone.start(LISTEN_WINDOW_MS) { opened?.phrase() }.isFailure) {
      closeStream()
      mutableState.value = State(error = MICROPHONE_UNAVAILABLE, lastDestination = destinations.read(), keptPrevious = before)
      return false
    }
    val engine = if (opened != null) Engine.LIVE else Engine.CHAIN
    session = DictationMetrics.Session(engine, clock())
    record = DictationRecord(DictationRecord.newId(), today(), replyTo = replyTo)
    store?.show(record.id)
    mutableState.value = State(phase = Phase.LISTENING, replyTo = replyTo, lastDestination = destinations.read(), engine = engine,
      id = record.id, keptPrevious = before)
    opened?.let { if (it.gaveUp != null) liveGaveUp(); relayPartial(it, dictation) }
    loop = scope.launch { listen(dictation) }
    return true
  }

  /** «Últimos dictados»: a stored dictation back on the card, finished. The microphone stays closed. */
  fun open(id: String): Boolean {
    if (active) return false
    if (record.id == id) return true
    val stored = store?.records?.value?.firstOrNull { it.id == id } ?: return false
    if (!leaveSaved()) return false
    close()
    record = stored
    store.show(id)
    mutableState.value = State(phase = Phase.DONE, replyTo = stored.replyTo, lastDestination = destinations.read(), id = id)
    if (stored.announce) apply(id) { it.copy(announce = false) } else publish()
    return true
  }

  /** The finished text on screen may give its place: it is written. If not, the card says so and writes it again. */
  private fun leaveSaved(): Boolean {
    val kept = store ?: return true
    val id = record.id
    if (mutableState.value.phase != Phase.DONE || record.empty || kept.saved(id)) return true
    mutableState.value = mutableState.value.copy(error = NOT_SAVED)
    watch(id, kept.flush(id))
    return false
  }

  /** The same change on the dictation on screen, if it is still [id], and on the stored one. */
  private fun apply(id: String, change: (DictationRecord) -> DictationRecord): Deferred<Boolean>? {
    if (record.id == id) {
      record = change(record)
      publish()
    }
    return store?.update(id, change)?.also { watch(id, it) }
  }

  private fun watch(id: String, write: Deferred<Boolean>) {
    scope.launch {
      write.join()
      showSaved(id)
    }
  }

  private fun showSaved(id: String) {
    if (record.id != id) return
    val unsaved = store?.unwritten(id) == true
    val now = mutableState.value
    mutableState.value = now.copy(unsaved = unsaved, error = now.error.takeIf { it != NOT_SAVED || unsaved })
  }

  /** The record's part of the state. */
  private fun publish() {
    val id = record.id
    val open = record.fragments.filter { it.phrase == DictationRecord.Phrase.WAITING && id to it.index in inFlight }
    val now = mutableState.value
    if (now.text != record.text) revision++
    mutableState.value = now.copy(text = record.text, previous = record.previous, pending = open.size,
      failed = record.waiting.size - open.size + record.lost, lost = record.lost, retrying = id in retrying)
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
  }

  /**
   * The pencil again: the microphone closes now, the phrase in progress is kept, and the whole text is shown once every
   * phrase is transcribed. [reason]: why, when the person did not ask for it.
   */
  fun stop(reason: Stop? = null) {
    if (mutableState.value.phase != Phase.LISTENING) return
    stopRequested = true
    stopAt = clock()
    rest = microphone.stop().map(::claim)
    mutableState.value = mutableState.value.copy(phase = Phase.FINISHING, hearing = false, stopped = reason)
  }

  /**
   * Leaves the screen. The dictation stays stored: a finished one as it is; one still going stops, keeps the phrase in
   * progress and waits unfinished in «Últimos dictados». Without a [store] nothing is kept.
   */
  fun close() {
    if (active && store != null) {
      val id = record.id
      val left = rest + microphone.stop().map(::claim)
      store.scope.launch {
        left.forEach { it.kept.join() }
        store.update(id) { it.copy(status = DictationRecord.Status.INTERRUPTED, announce = true) }
      }
    }
    reset(cancel = store == null)
    store?.show(null)
  }

  /** «Descartar», confirmed: the text and every recording of this dictation are deleted. */
  fun discard() {
    val id = record.id.takeIf { mutableState.value.id != null }
    reset(cancel = true)
    if (id != null) store?.discard(id)
    store?.show(null)
  }

  private fun reset(cancel: Boolean) {
    // The capture is shared with the panel: only a dictation's own microphone is stopped here.
    val owned = mutableState.value.active
    generation++
    loop?.cancel()
    loop = null
    rewrite?.cancel()
    rewrite = null
    if (cancel) transcriptions.forEach { it.cancel() }
    transcriptions.clear()
    record = NONE
    nextPhrase = 0
    rest = emptyList()
    stopRequested = false
    closeStream()
    session = null
    stopAt = null
    if (owned) microphone.cancel()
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
    mutableState.value = now.copy(rewriteError = null, appended = false)
    apply(record.id) { it.edited(text) }
    return true
  }

  /** «Deshacer»: the text before the last edit or «IA». */
  fun undo() {
    val now = mutableState.value
    if (now.previous == null || !now.editable) return
    mutableState.value = now.copy(rewriteError = null, appended = false)
    apply(record.id) { it.undone() }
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
      mutableState.value = mutableState.value.copy(rewriting = false,
        rewriteError = (outcome as? DictationRewriter.Outcome.Failed)?.message)
      if (outcome is DictationRewriter.Outcome.Done) {
        revision++
        mutableState.value = mutableState.value.copy(appended = false)
        apply(record.id) { it.copy(text = outcome.text, previous = source) }
      }
      rewrite = null
    }
    return true
  }

  /**
   * «Reintentar»: the kept recordings of the phrases without text go to the usual chain ([transcribe]), in order and
   * only once at a time. Each text takes its place, or the end of a text already changed; what fails again stays kept.
   */
  fun retry(): Boolean {
    val kept = store ?: return false
    val id = record.id
    if (!mutableState.value.retryable || !retrying.add(id)) return false
    val waiting = record.waiting
    mutableState.value = mutableState.value.copy(error = null)
    publish()
    scope.launch {
      var failure: String? = null
      try {
        for (index in waiting) try {
          val recording = withContext(io) { kept.recording(id, index) }
          if (recording == null) { apply(id) { it.lost(index) }; continue }
          val text = withContext(io) { transcribe(recording) }.trim()
          if (record.id == id && record.reworked && text.isNotEmpty())
            mutableState.value = mutableState.value.copy(appended = true)
          apply(id) { it.resolved(index, text) }?.join()
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          failure = error.message?.takeIf { it.isNotBlank() } ?: TRANSCRIPTION_FAILED
        }
      } finally {
        retrying -= id
        if (record.id == id) {
          mutableState.value = mutableState.value.copy(error = failure ?: mutableState.value.error)
          publish()
        }
      }
    }
    return true
  }

  private suspend fun listen(dictation: Int) {
    while (scope.isActive && dictation == generation) {
      if (stopRequested) { finishing(dictation); return }
      // Read before the phrases: by then every phrase of a microphone that stopped by itself is already there.
      val error = microphone.error
      val phrase = microphone.poll()
      if (phrase != null) {
        if (stream?.gaveUp != null) liveGaveUp()
        handOver(claim(phrase), dictation)
        continue
      }
      if (error != null) {
        val opened = microphone.opened
        rest = microphone.stop().map(::claim)
        finishing(dictation, error, opened)
        return
      }
      val hearing = microphone.hearing
      if (mutableState.value.hearing != hearing) mutableState.value = mutableState.value.copy(hearing = hearing)
      delay(pollMillis)
    }
  }

  /**
   * Takes a phrase of the capture: its file is finished off the caller's thread and goes to the [store]. All of it in
   * the store's scope: it ends well even if the screen is destroyed meanwhile.
   */
  private fun claim(captured: CapturedPhrase): Phrase {
    val index = nextPhrase++
    val dictation = generation
    val seed = record
    val keeper = store?.scope ?: scope
    val finished = keeper.async(io) {
      withContext(NonCancellable) { runCatching { captured.finish() }.getOrNull() }
    }
    val kept = keeper.async(io) {
      val recording = finished.await()
      if (recording == null) {
        if (captured.spoken) store?.heard(seed, index)?.await()
        return@async null
      }
      if (store != null) store.adopt(seed, index, recording).await()
      else if (dictation != generation) { recording.delete(); null } else recording
    }
    return Phrase(index, captured, finished, kept)
  }

  private suspend fun handOver(phrase: Phrase, dictation: Int) {
    // Said, but without a recording (no space): only Live may still have it, and if not the text says it is missing.
    if (phrase.finished.await() == null && !phrase.captured.spoken || dictation != generation) return
    val id = record.id
    val index = phrase.index
    val endedAt = clock()
    inFlight += id to index
    record = record.heard(index)
    publish()
    transcriptions += scope.launch {
      var text: String? = null
      var failure: String? = null
      var recovering = false
      // Its own dictation's: none once another one is on screen.
      fun session() = session.takeIf { dictation == generation }
      try {
        val recording = phrase.kept.await()
        if (recording == null && !phrase.captured.spoken) return@launch
        showSaved(id)
        // Live first: the recording waits, untouched, until Live confirms this phrase or gives it up.
        if (phrase.live != null) when (val outcome = phrase.live.await(LIVE_PHRASE_LIMIT_MS)) {
          is LiveDictationStream.Outcome.Text -> text = outcome.text.trim()
          LiveDictationStream.Outcome.Empty -> text = ""
          is LiveDictationStream.Outcome.Failed -> Unit
        }
        try {
          if (text == null) {
            if (phrase.live != null) {
              recovering = true
              session()?.let { it.switches++ }
              if (dictation == generation) {
                if (stream?.gaveUp != null) liveGaveUp()
                mutableState.value = mutableState.value.copy(recovering = mutableState.value.recovering + 1)
              }
            }
            text = withContext(io) { transcribe(checkNotNull(recording) { NOT_RECORDED }) }.trim()
            if (recovering) session()?.let { it.recovered++ }
          }
        } finally {
          // With a store the recording goes only after its text is written ([DictationStore.update]).
          if (store == null) withContext(NonCancellable + io) { recording?.delete() }
        }
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        failure = error.message?.takeIf { it.isNotBlank() } ?: TRANSCRIPTION_FAILED
        session()?.let { it.lost++ }
      } finally {
        inFlight -= id to index
      }
      if (dictation == generation) {
        session()?.consolidations?.add(clock() - endedAt)
        val now = mutableState.value
        mutableState.value = now.copy(error = failure ?: now.error,
          recovering = if (recovering) (now.recovering - 1).coerceAtLeast(0) else now.recovering)
      }
      val said = text
      when {
        said != null -> apply(id) { it.resolved(index, said) }
        store == null || phrase.finished.await() == null -> apply(id) { it.lost(index) }
        record.id == id -> publish()
      }
    }
  }

  /** Live will not be used again in this dictation: the next phrases go to the chain, without an error on screen. */
  private fun liveGaveUp() {
    val now = mutableState.value
    if (now.engine == Engine.LIVE) mutableState.value = now.copy(engine = Engine.CHAIN, switched = true, interim = "")
  }

  private suspend fun finishing(dictation: Int, error: String? = null, opened: Boolean = true) {
    if (dictation != generation) return
    if (!opened) {
      // The microphone never opened: there is no dictation, only the reason.
      val before = mutableState.value.keptPrevious
      close()
      mutableState.value = mutableState.value.copy(error = error, keptPrevious = before)
      return
    }
    mutableState.value = mutableState.value.copy(phase = Phase.FINISHING, hearing = false,
      error = error ?: mutableState.value.error)
    rest.forEach { handOver(it, dictation) }
    rest = emptyList()
    if (dictation != generation) return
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
    apply(record.id) { it.copy(status = DictationRecord.Status.DONE) }?.join()
    if (dictation != generation) return
    // Closed before anything was said: there is nothing to come back to.
    if (mutableState.value.stopped == Stop.CLOSED && record.empty) { close(); return }
    showSaved(record.id)
    mutableState.value = mutableState.value.copy(phase = Phase.DONE, pending = 0, recovering = 0, interim = "")
  }

  companion object {
    private val NONE = DictationRecord("", 0L)
    /** How often the capture's state is read. */
    const val POLL_MILLIS = 50L
    /** A long silence only reopens the microphone; the dictation goes on until the pencil is touched. */
    const val LISTEN_WINDOW_MS = 60_000L
    const val MICROPHONE_UNAVAILABLE = PhraseCapture.UNAVAILABLE
    const val NOT_RECORDED = "Una parte no se pudo grabar en el teléfono."
    const val NOT_SAVED = "No se pudo guardar este dictado en el teléfono. Copialo o liberá espacio y probá de nuevo."
    const val TRANSCRIPTION_FAILED = "No se pudo transcribir una parte."
    /** How long a phrase waits for Live before its recording goes to the next engine (the stream fails it sooner). */
    const val LIVE_PHRASE_LIMIT_MS = 8_000L
  }
}
