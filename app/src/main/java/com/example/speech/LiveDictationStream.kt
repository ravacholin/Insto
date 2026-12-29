package com.example.speech

import com.example.audio.PcmTap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Gemini Transcribe Live 1 as the first engine of a dictation (1.80.0, docs/DICTADO-Y-CUENTAS.md): one WebSocket for the
 * whole dictation and one turn (`activityStart` … `activityEnd`) per phrase, instead of a connection per pause. The
 * dictation's capture decides where each phrase ends ([com.example.audio.VoiceSessionPolicy]); its recording is kept as
 * the fallback until Live confirms that phrase's text.
 *
 * Everything (frames from the capture thread, the server's events from OkHttp's threads, deadlines) goes through one
 * [inbox] read by one loop, so the state needs no lock and every event lands in a known order:
 *
 * - a phrase starts its turn only once the previous turn is finished, so a final text always belongs to the turn being
 *   transcribed; meanwhile its frames wait, bounded ([bufferFrames]);
 * - a turn ends with `turnComplete` or with its final text settled ([settleMillis] after `activityEnd`, nothing
 *   provisional pending). Past [finalizeMillis] it fails if Live heard words in it, and is [Outcome.Empty] if Live
 *   heard none (`turnComplete` is not promised for a turn without speech). Either way the connection is replaced, so
 *   a late text of that turn can never be read as the next one's;
 * - a cut connection fails the phrase in progress only; the next phrase reconnects, at most [maxReconnects] times. A
 *   connection older than [sessionMillis] is replaced between phrases (the provider closes a session at 10 minutes);
 *   an idle connection the provider closes (120 s without audio) is opened again without counting as a cut;
 * - a key rejected, a quota or the model unavailable stop Live for the rest of the dictation ([gaveUp]).
 *
 * A failed phrase is never retried here: [Phrase.await] says so and the dictation transcribes that phrase's recording
 * with the next engine. Nothing is ever sent but the dictation's own audio; nothing is interpreted.
 */
class LiveDictationStream internal constructor(
  private val scope: CoroutineScope,
  private val sockets: LiveSocketFactory,
  private val key: () -> String?,
  private val setupMessage: () -> String,
  private val configured: () -> Boolean,
  private val online: () -> Boolean,
  private val clock: () -> Long,
  private val dispatcher: CoroutineDispatcher,
  private val onEnded: (LiveFailure?, Boolean) -> Unit = { _, _ -> },
  private val bufferFrames: Int = TranscriptionFallbackPolicy.LIVE_BUFFER_FRAMES,
  private val connectMillis: Long = TranscriptionFallbackPolicy.LIVE_CONNECT_MILLIS,
  private val maxQueueBytes: Long = TranscriptionFallbackPolicy.LIVE_MAX_QUEUE_BYTES,
  private val settleMillis: Long = TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS,
  private val finalizeMillis: Long = FINALIZE_MILLIS,
  private val sessionMillis: Long = SESSION_MILLIS,
  private val maxReconnects: Int = MAX_RECONNECTS,
) {
  /** How one phrase ended on Live. */
  sealed interface Outcome {
    data class Text(val text: String, val firstPartialMillis: Long?, val finalMillis: Long?) : Outcome
    /** Live finished the turn and heard nothing. */
    data object Empty : Outcome
    /** Live did not give the text: the phrase's recording takes the next engine. */
    data class Failed(val failure: LiveFailure) : Outcome
  }

  /** The tap of one phrase's capture: the frames go to [inbox]; never blocks the capture thread. */
  inner class Phrase internal constructor(val index: Int) : PcmTap {
    internal val outcome = CompletableDeferred<Outcome>()
    internal val pending = ArrayList<ShortArray>()
    internal val chunk = ShortArray(GeminiLiveProtocol.CHUNK_SAMPLES)
    internal var fill = 0
    internal var started = false
    internal var ended = false
    internal var startedAt: Long? = null
    internal var endAt: Long? = null
    internal var firstPartialAt: Long? = null
    internal var committed = ""
    internal var interim = ""

    override fun onFrame(frame: ShortArray) { if (!outcome.isCompleted) inbox.trySend(Item.Frame(this, frame)) }
    override fun onEnd(complete: Boolean) { inbox.trySend(Item.End(this, complete)) }

    /** The phrase's text, at most [limitMillis] from now; past it, failed. */
    suspend fun await(limitMillis: Long): Outcome =
      withTimeoutOrNull(limitMillis.coerceAtLeast(1)) { outcome.await() }
        ?: run { inbox.trySend(Item.Abandon(this, LiveFailure.FINAL_TIMEOUT)); Outcome.Failed(LiveFailure.FINAL_TIMEOUT) }
  }

  private sealed interface Item {
    data class Begin(val phrase: Phrase) : Item
    class Frame(val phrase: Phrase, val samples: ShortArray) : Item
    data object Advance : Item
    data class End(val phrase: Phrase, val complete: Boolean) : Item
    data class Abandon(val phrase: Phrase, val failure: LiveFailure) : Item
    data class Opened(val connection: Int) : Item
    data class Server(val connection: Int, val events: List<GeminiLiveProtocol.Event>) : Item
    data class Lost(val connection: Int, val failure: LiveFailure) : Item
    data class ConnectDeadline(val connection: Int) : Item
    data class Settle(val phrase: Phrase, val generation: Long) : Item
    data class FinalDeadline(val phrase: Phrase) : Item
    data object Close : Item
  }

  private val inbox = Channel<Item>(Channel.UNLIMITED)
  private val partialState = MutableStateFlow("")
  /** What Live hears of the phrase being transcribed (final and provisional). Display only. */
  val partial: StateFlow<String> = partialState

  /** Connections opened again after the first one (a cut, a rotation, a turn that did not end). */
  @Volatile var reconnects = 0
    private set
  /** Live will not be used again in this dictation (key, quota, model, offline, too many reconnections). */
  @Volatile var gaveUp: LiveFailure? = null
    private set

  private var loop: Job? = null
  private var socket: LiveSocket? = null
  private var connection = 0
  private var connecting = false
  private var ready = false
  private var connectedAt = 0L
  private var connections = 0
  /** Phrases or connections lost to a cut; past [maxReconnects], Live stops for this dictation. */
  private var cuts = 0
  private var nextIndex = 0
  private var turn: Phrase? = null
  private var textGeneration = 0L
  private var heardText = false
  private val waiting = ArrayDeque<Phrase>()
  private var keyRead: String? = null
  /** Hash of the key used (never the key), for a circuit that a rejected key keeps open. */
  @Volatile internal var keyFingerprint: Int? = null
    private set

  internal fun start() { loop = scope.launch(dispatcher) { run() } }

  /**
   * The tap for the next phrase, or null once Live gave up: that phrase goes straight to the next engine. From any
   * thread: the number and the place in [inbox] are taken together, so the turns keep the order they were asked in.
   */
  @Synchronized fun phrase(): Phrase? {
    if (gaveUp != null) return null
    val phrase = Phrase(nextIndex++)
    if (inbox.trySend(Item.Begin(phrase)).isFailure) return null
    return phrase
  }

  /** The dictation ended or closed: nothing more is sent; a phrase still waiting fails. */
  fun close() { inbox.trySend(Item.Close) }

  private suspend fun run() {
    var failure: LiveFailure? = null
    try {
      for (item in inbox) {
        if (item == Item.Close) break
        handle(item)
      }
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      failure = LiveFailure.DISCONNECTED
    } finally {
      inbox.close()
      val left = listOfNotNull(turn) + waiting
      left.forEach { it.outcome.complete(Outcome.Failed(failure ?: LiveFailure.DISCONNECTED)) }
      waiting.clear()
      turn = null
      socket?.let { runCatching { it.close(1000, null) } }
      socket = null
      partialState.value = ""
      onEnded(gaveUp ?: failure, heardText)
    }
  }

  private suspend fun handle(item: Item) {
    when (item) {
      is Item.Begin -> { waiting.addLast(item.phrase); advance() }
      is Item.Frame -> frame(item.phrase, item.samples)
      is Item.End -> end(item.phrase, item.complete)
      is Item.Abandon -> abandon(item.phrase, item.failure)
      is Item.Opened -> if (item.connection == connection) socket?.send(setupMessage())
      is Item.Server -> if (item.connection == connection) item.events.forEach { server(it) }
      is Item.Lost -> if (item.connection == connection) lost(item.failure)
      is Item.ConnectDeadline -> if (item.connection == connection && connecting && !ready) lost(LiveFailure.CONNECT_TIMEOUT)
      is Item.Settle -> settle(item.phrase, item.generation)
      is Item.FinalDeadline -> if (item.phrase === turn && !item.phrase.outcome.isCompleted) {
        val phrase = item.phrase
        // Live got the whole phrase and heard no word in it (a cough, a door, noise the VAD took for a voice): there
        // is nothing to recover. Sending that audio to the next engine only invents text («Gracias por ver el video»).
        val silent = phrase.committed.isBlank() && phrase.interim.isEmpty() && phrase.firstPartialAt == null
        finish(phrase, if (silent) Outcome.Empty else Outcome.Failed(LiveFailure.FINAL_TIMEOUT))
        // Its text may still come: on a new connection it cannot be read as the next phrase's. A silent turn is not
        // a cut: it does not bring Live closer to giving up.
        if (!silent) cuts++
        drop()
        advance()
      }
      Item.Advance -> advance()
      Item.Close -> Unit
    }
  }

  private suspend fun frame(phrase: Phrase, samples: ShortArray) {
    if (phrase.outcome.isCompleted) return
    if (phrase === turn && ready) { stream(phrase, samples); return }
    if (phrase.pending.size >= bufferFrames) { abandon(phrase, LiveFailure.OVERFLOW); return }
    phrase.pending += samples
    // The first audio of the next phrase: its turn can start.
    if (turn == null && waiting.firstOrNull() === phrase) advance()
  }

  private suspend fun end(phrase: Phrase, complete: Boolean) {
    if (phrase.outcome.isCompleted) return
    if (!complete) { abandon(phrase, LiveFailure.INCOMPLETE); return }
    phrase.ended = true
    if (phrase === turn && ready) closeTurn(phrase)
    else if (!phrase.started && phrase.pending.isEmpty()) {
      // Nothing was said: nothing is sent, and there is no text to wait for.
      waiting.remove(phrase)
      phrase.outcome.complete(Outcome.Empty)
      advance()
    } else advance()
  }

  private fun abandon(phrase: Phrase, failure: LiveFailure) {
    if (phrase.outcome.isCompleted) return
    waiting.remove(phrase)
    if (phrase === turn) {
      finish(phrase, Outcome.Failed(failure))
      // The turn was left open on the server: a new connection for the next phrase.
      drop()
    } else phrase.outcome.complete(Outcome.Failed(failure))
  }

  /** Starts the next phrase's turn when the connection is ready and no turn is in progress. */
  private suspend fun advance() {
    if (turn != null || waiting.isEmpty()) return
    if (gaveUp != null) { failWaiting(gaveUp!!); return }
    val heard = waiting.first().pending.isNotEmpty() || waiting.first().ended
    if (heard && socket != null && ready && clock() - connectedAt >= sessionMillis) drop()
    // The connection opens at once, so the first words do not wait for it.
    if (socket == null) { connect(); return }
    if (!ready) return
    // A turn opens with its first audio, never empty while the person is silent.
    if (!heard) return
    val next = waiting.removeFirst()
    turn = next
    partialState.value = ""
    if (!send(GeminiLiveProtocol.activityStart())) return
    next.started = true
    next.startedAt = clock()
    val buffered = next.pending.toList()
    next.pending.clear()
    for (samples in buffered) if (!stream(next, samples)) return
    if (next.ended) closeTurn(next)
  }

  private fun stream(phrase: Phrase, samples: ShortArray): Boolean {
    var offset = 0
    while (offset < samples.size) {
      val count = minOf(samples.size - offset, phrase.chunk.size - phrase.fill)
      System.arraycopy(samples, offset, phrase.chunk, phrase.fill, count)
      phrase.fill += count
      offset += count
      if (phrase.fill == phrase.chunk.size && !flush(phrase)) return false
    }
    return true
  }

  private fun flush(phrase: Phrase): Boolean {
    if (phrase.fill == 0) return true
    val ok = send(GeminiLiveProtocol.audio(phrase.chunk, 0, phrase.fill))
    phrase.fill = 0
    return ok
  }

  private fun closeTurn(phrase: Phrase) {
    if (!flush(phrase)) return
    if (!send(GeminiLiveProtocol.activityEnd())) return
    phrase.endAt = clock()
    scope.launch(dispatcher) { delay(finalizeMillis); inbox.trySend(Item.FinalDeadline(phrase)) }
    armSettle(phrase)
  }

  private fun send(text: String): Boolean {
    val current = socket ?: run { lost(LiveFailure.DISCONNECTED); return false }
    if (!current.send(text)) { lost(LiveFailure.DISCONNECTED); return false }
    if (current.queueSize() > maxQueueBytes) { lost(LiveFailure.OVERFLOW); return false }
    return true
  }

  private suspend fun connect() {
    if (connecting) return
    // An idle connection closed by the provider (120 s without audio) costs nothing; cut phrases do.
    if (cuts > maxReconnects) { giveUp(LiveFailure.DISCONNECTED); return }
    if (connections > 0) reconnects++
    connections++
    connecting = true
    ready = false
    val id = ++connection
    if (!configured()) { giveUp(LiveFailure.NO_KEY); return }
    if (!online()) { giveUp(LiveFailure.OFFLINE); return }
    val token = keyRead ?: key()?.trim()?.takeIf { it.isNotEmpty() }
    if (token == null) { giveUp(LiveFailure.NO_KEY); return }
    keyRead = token
    keyFingerprint = token.hashCode()
    val listener = object : LiveSocketListener {
      override fun onOpen() { inbox.trySend(Item.Opened(id)) }
      override fun onMessage(text: String) { inbox.trySend(Item.Server(id, GeminiLiveProtocol.parse(text))) }
      override fun onClosed(code: Int, reason: String) {
        inbox.trySend(Item.Lost(id, if (code == 1000 || code == 1001) LiveFailure.DISCONNECTED
          else LiveFailure.of(GeminiLiveProtocol.closeKind(code, reason))))
      }
      override fun onFailure(error: Throwable, httpCode: Int?, body: String?) {
        inbox.trySend(Item.Lost(id, if (httpCode == null) LiveFailure.DISCONNECTED
          else LiveFailure.of(GeminiLiveProtocol.handshakeKind(httpCode, body))))
      }
    }
    socket = try {
      sockets.open(GeminiLiveProtocol.URL + "?key=" + java.net.URLEncoder.encode(token, "UTF-8"), listener)
    } catch (_: Exception) {
      connecting = false
      giveUp(LiveFailure.DISCONNECTED)
      return
    }
    scope.launch(dispatcher) { delay(connectMillis); inbox.trySend(Item.ConnectDeadline(id)) }
  }

  private suspend fun server(event: GeminiLiveProtocol.Event) {
    when (event) {
      GeminiLiveProtocol.Event.SetupComplete -> if (!ready) {
        ready = true
        connecting = false
        connectedAt = clock()
        advance()
      }
      is GeminiLiveProtocol.Event.Interim -> turn?.takeIf { it.started }?.let { text(it, interim = event.text.trim()) }
      is GeminiLiveProtocol.Event.Final -> turn?.takeIf { it.started }?.let {
        it.committed = GeminiLiveProtocol.append(it.committed, event.text)
        text(it, interim = "")
      }
      GeminiLiveProtocol.Event.TurnComplete -> turn?.takeIf { it.endAt != null }?.let { finishText(it) }
      // The provider will close soon: the next phrase opens a new connection.
      is GeminiLiveProtocol.Event.GoAway -> if (turn == null) drop() else connectedAt = Long.MIN_VALUE / 2
      GeminiLiveProtocol.Event.Unknown -> Unit
    }
  }

  private fun text(phrase: Phrase, interim: String) {
    phrase.interim = interim
    textGeneration++
    if (phrase.firstPartialAt == null && (interim.isNotEmpty() || phrase.committed.isNotBlank())) phrase.firstPartialAt = clock()
    partialState.value = GeminiLiveProtocol.append(phrase.committed, interim).trim()
    if (phrase.endAt != null) armSettle(phrase)
  }

  private fun armSettle(phrase: Phrase) {
    if (phrase.committed.isBlank() || phrase.interim.isNotEmpty()) return
    val generation = textGeneration
    scope.launch(dispatcher) { delay(settleMillis); inbox.trySend(Item.Settle(phrase, generation)) }
  }

  private suspend fun settle(phrase: Phrase, generation: Long) {
    if (phrase !== turn || generation != textGeneration || phrase.interim.isNotEmpty()) return
    finishText(phrase)
  }

  private suspend fun finishText(phrase: Phrase) {
    val text = phrase.committed.trim()
    if (text.isNotEmpty()) heardText = true
    val firstPartial = phrase.firstPartialAt?.let { at -> phrase.startedAt?.let { (at - it).coerceAtLeast(0) } }
    finish(phrase, if (text.isEmpty()) Outcome.Empty else Outcome.Text(text, firstPartial, phrase.endAt?.let { clock() - it }))
    advance()
  }

  private fun finish(phrase: Phrase, outcome: Outcome) {
    phrase.outcome.complete(outcome)
    if (turn === phrase) { turn = null; partialState.value = "" }
  }

  /** The connection was cut: the phrase in progress fails; the next one reconnects. */
  private fun lost(failure: LiveFailure) {
    if (turn != null || connecting) cuts++
    turn?.let { finish(it, Outcome.Failed(failure)) }
    socket?.cancel()
    socket = null
    ready = false
    connecting = false
    if (failure in FINAL) giveUp(failure)
    else if (waiting.isNotEmpty()) inbox.trySend(Item.Advance)
  }

  /** Replaces the connection at a phrase boundary (rotation, a turn that did not end). */
  private fun drop() {
    socket?.let { runCatching { it.close(1000, null) } }
    socket = null
    ready = false
    connecting = false
    connection++
  }

  private fun giveUp(failure: LiveFailure) {
    if (gaveUp == null) gaveUp = failure
    connecting = false
    turn?.let { finish(it, Outcome.Failed(failure)) }
    failWaiting(failure)
  }

  private fun failWaiting(failure: LiveFailure) {
    while (waiting.isNotEmpty()) waiting.removeFirst().outcome.complete(Outcome.Failed(failure))
  }

  companion object {
    /** After `activityEnd`, how long a phrase's text may take before its recording goes to the next engine. */
    const val FINALIZE_MILLIS = 4_000L
    /** A connection is replaced between phrases before the provider's 10-minute limit. */
    const val SESSION_MILLIS = 9 * 60_000L
    const val MAX_RECONNECTS = 3
    private val FINAL = setOf(LiveFailure.AUTH, LiveFailure.QUOTA, LiveFailure.UNAVAILABLE, LiveFailure.NO_KEY, LiveFailure.OFFLINE)
  }
}
