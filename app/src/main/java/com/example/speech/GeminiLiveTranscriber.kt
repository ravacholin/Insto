package com.example.speech

import com.example.audio.PcmTap
import com.example.phone.HealthCode
import com.example.phone.ProviderHttp
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** One WebSocket, as the Live session needs it. The production one is OkHttp's ([OkHttpLiveSockets]). */
interface LiveSocket {
  /** Queues a text frame without blocking; false when the socket is closing or its queue is full. */
  fun send(text: String): Boolean
  /** Bytes queued and not yet written: the transmission is saturated when this keeps growing. */
  fun queueSize(): Long
  fun close(code: Int, reason: String?)
  fun cancel()
}

/** Events of one [LiveSocket], from the socket's own thread. */
interface LiveSocketListener {
  fun onOpen()
  fun onMessage(text: String)
  fun onClosed(code: Int, reason: String)
  /** The upgrade was refused ([httpCode], with the start of its [body]) or the transport failed ([httpCode] null). */
  fun onFailure(error: Throwable, httpCode: Int?, body: String?)
}

fun interface LiveSocketFactory {
  /** Starts connecting and returns at once: nothing here blocks on the network. */
  fun open(url: String, listener: LiveSocketListener): LiveSocket
}

/**
 * OkHttp's WebSocket, on the app's shared pool and dispatcher ([ProviderHttp.sharedBase]): the connection is made on
 * OkHttp's threads and [LiveSocket.send] only queues, so neither the capture thread nor Main ever waits for the
 * network. No timing listener: neither the URL (it carries the key, as the Live documentation asks) nor any payload is
 * ever logged.
 */
object OkHttpLiveSockets : LiveSocketFactory {
  private val client: OkHttpClient by lazy {
    ProviderHttp.sharedBase().newBuilder()
      .connectTimeout(TranscriptionFallbackPolicy.LIVE_CONNECT_MILLIS, TimeUnit.MILLISECONDS)
      .writeTimeout(10, TimeUnit.SECONDS)
      // Frames arrive only when there is something to say: the session's own limits bound every wait instead.
      .readTimeout(0, TimeUnit.MILLISECONDS)
      .callTimeout(0, TimeUnit.MILLISECONDS)
      .retryOnConnectionFailure(false)
      .build()
  }

  override fun open(url: String, listener: LiveSocketListener): LiveSocket {
    val answered = java.util.concurrent.atomic.AtomicBoolean()
    val socket = client.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
      override fun onOpen(webSocket: WebSocket, response: Response) { answered.set(true); listener.onOpen() }
      override fun onMessage(webSocket: WebSocket, text: String) = listener.onMessage(text)
      // The server may send JSON in binary frames: it is read the same way.
      override fun onMessage(webSocket: WebSocket, bytes: okio.ByteString) = listener.onMessage(bytes.utf8())
      override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
        webSocket.close(1000, null)
        listener.onClosed(code, reason)
      }
      override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = listener.onClosed(code, reason)
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
        if (response != null) answered.set(true)
        val body = response?.let { runCatching { it.peekBody(4_096).string() }.getOrNull() }
        listener.onFailure(t, response?.code, body)
      }
    })
    return object : LiveSocket {
      override fun send(text: String) = socket.send(text)
      override fun queueSize() = socket.queueSize()
      override fun close(code: Int, reason: String?) { socket.close(code, reason) }
      override fun cancel() {
        // OkHttp runs a WebSocket without the client's event listener: an abandoned connection is reported here.
        if (!answered.get()) ProviderHttp.suspectConnections()
        socket.cancel()
      }
    }
  }
}

/** What the person sees while speaking: final segments ([committed]) and the provisional rest ([interim]). */
data class LivePartial(val committed: String, val interim: String) {
  val text: String get() = GeminiLiveProtocol.append(committed, interim)
  /** Part of the text may still change. */
  val provisional: Boolean get() = interim.isNotBlank()
}

/** Durations of one Live session, monotonic milliseconds. Null: that stage was not reached. */
data class LiveTimings(
  /** From the session's start (the microphone opening) to `setupComplete`. */
  val connectMillis: Long? = null,
  /** From the first audio sent to the first text (provisional or final). */
  val firstPartialMillis: Long? = null,
  /** From the end of the utterance (`activityEnd`) to the final transcription. */
  val finalMillis: Long? = null,
)

/** Why a Live session did not give the final text. Counts and the Centro de salud only. */
enum class LiveFailure(val id: String) {
  CONNECT_TIMEOUT("connect_timeout"), DISCONNECTED("disconnected"), OVERFLOW("overflow"),
  FINAL_TIMEOUT("final_timeout"), AUTH("auth"), QUOTA("quota"), UNAVAILABLE("unavailable"), REJECTED("rejected"),
  SERVER("server"), INCOMPLETE("incomplete"), NO_KEY("no_key"), OFFLINE("offline");

  /** The transport kind, for the circuits and the chain. */
  internal val kind: ProviderHttp.FailureKind get() = when (this) {
    CONNECT_TIMEOUT, FINAL_TIMEOUT -> ProviderHttp.FailureKind.TIMEOUT
    DISCONNECTED, OVERFLOW, OFFLINE -> ProviderHttp.FailureKind.NETWORK
    AUTH, NO_KEY -> ProviderHttp.FailureKind.AUTH
    QUOTA -> ProviderHttp.FailureKind.QUOTA
    UNAVAILABLE -> ProviderHttp.FailureKind.UNAVAILABLE
    REJECTED -> ProviderHttp.FailureKind.INVALID_REQUEST
    SERVER -> ProviderHttp.FailureKind.SERVER
    INCOMPLETE -> ProviderHttp.FailureKind.INVALID_RESPONSE
  }

  /** Nothing was asked of the provider (no key, no network): a skip, not a failure of Live. */
  val skipped: Boolean get() = this == NO_KEY || this == OFFLINE

  companion object {
    internal fun of(kind: ProviderHttp.FailureKind): LiveFailure = when (kind) {
      ProviderHttp.FailureKind.AUTH -> AUTH
      ProviderHttp.FailureKind.QUOTA -> QUOTA
      ProviderHttp.FailureKind.UNAVAILABLE -> UNAVAILABLE
      ProviderHttp.FailureKind.INVALID_REQUEST -> REJECTED
      ProviderHttp.FailureKind.SERVER -> SERVER
      ProviderHttp.FailureKind.TIMEOUT -> DISCONNECTED
      else -> DISCONNECTED
    }
  }
}

/** How one Live session ended. Exactly one per session. */
sealed interface LiveOutcome {
  val timings: LiveTimings
  /** [visible]: the text on screen taken at a manual cut, not a final the server closed. */
  data class Text(val text: String, override val timings: LiveTimings, val visible: Boolean = false) : LiveOutcome
  /** Live answered correctly and heard nothing: doubtful, never a reason to ask another model. */
  data class Empty(override val timings: LiveTimings) : LiveOutcome
  data class Failed(val failure: LiveFailure, override val timings: LiveTimings) : LiveOutcome
  data class Cancelled(override val timings: LiveTimings) : LiveOutcome
}

/**
 * One streaming transcription of one utterance: one WebSocket, opened when the microphone opens and closed when the
 * final text arrives, the session is cancelled or anything goes wrong. It is the capture's [PcmTap]:
 *
 * - [onFrame] (capture thread) only offers the frame to a bounded buffer ([TranscriptionFallbackPolicy.LIVE_BUFFER_FRAMES]):
 *   the frames said before `setupComplete` wait there; a full buffer abandons Live (the recording is intact);
 * - a sender on [dispatcher] waits for `setupComplete` (at most [TranscriptionFallbackPolicy.LIVE_CONNECT_MILLIS]
 *   from the start), sends `activityStart`, then 100 ms chunks; it abandons Live when the socket's queue saturates;
 * - [onEnd] (the capture decided the end) sends the last chunk and `activityEnd`; [await] waits for the end of the
 *   turn at most the finalization limit and gives the final segments joined. The end of the turn is `turnComplete`
 *   or, since the transcription model does not promise one, the final text settled: after `activityEnd`, final text
 *   and no provisional text pending for [settleMillis]. Without this, a turn without `turnComplete` would wait the
 *   whole limit and send the same recording to Transcribe 1 too.
 *
 * A failure at any point ends the session at once with [LiveOutcome.Failed]: whoever awaits it goes on with the
 * recording. Late events of an ended session are ignored. Never two outcomes, never a provisional text as final.
 */
class LiveTranscriptionSession internal constructor(
  private val scope: CoroutineScope,
  private val sockets: LiveSocketFactory,
  private val key: () -> String?,
  private val setupMessage: () -> String,
  private val configured: () -> Boolean,
  private val online: () -> Boolean,
  private val clock: () -> Long,
  private val dispatcher: CoroutineDispatcher,
  private val bufferFrames: Int = TranscriptionFallbackPolicy.LIVE_BUFFER_FRAMES,
  private val connectMillis: Long = TranscriptionFallbackPolicy.LIVE_CONNECT_MILLIS,
  private val maxQueueBytes: Long = TranscriptionFallbackPolicy.LIVE_MAX_QUEUE_BYTES,
  private val settleMillis: Long = TranscriptionFallbackPolicy.LIVE_SETTLE_MILLIS,
  private val quietMillis: Long = TranscriptionFallbackPolicy.LIVE_SETTLE_QUIET_MILLIS,
) : PcmTap {
  private val frames = Channel<ShortArray>(bufferFrames)
  private val setupDone = CompletableDeferred<Unit>()
  private val outcome = CompletableDeferred<LiveOutcome>()
  private val partialState = MutableStateFlow<LivePartial?>(null)
  /** What the person is saying, as Live hears it. Display only: never a command, never sent anywhere. */
  val partial: StateFlow<LivePartial?> = partialState

  private val lock = Any()
  private var socket: LiveSocket? = null
  /** onOpen came before [socket] was stored (a socket may open synchronously): the setup is sent once it is. */
  private var openPending = false
  private var sender: Job? = null
  private val startedAt = clock()
  @Volatile private var connected: Long? = null
  @Volatile private var firstAudioAt: Long? = null
  @Volatile private var firstPartial: Long? = null
  @Volatile private var activityEndAt: Long? = null
  @Volatile private var ended = false
  private var committed = ""
  /** The provisional text not yet made final: while there is one, the turn is not over. */
  private var interim = ""
  private var settle: Job? = null
  /**
   * Bumped by every text event, under [lock]: a settle armed for an older text does not end the turn (its job may be
   * past its delay when the new text arrives, and cancelling it would not stop it).
   */
  private var textGeneration = 0L
  /** When the last text event (provisional or final) arrived, under [lock]. */
  private var lastTextAt: Long? = null
  /** Hash of the key this session used (never the key), for a circuit that a rejected key keeps open. */
  @Volatile internal var keyFingerprint: Int? = null
    private set
  /** Frames handed over by the capture, for the audio length. */
  @Volatile var frameCount = 0L
    private set

  val done: Boolean get() = outcome.isCompleted
  /** Already failed: the caller does not wait for it. */
  val failedEarly: LiveOutcome.Failed? get() = failure
  @Volatile private var failure: LiveOutcome.Failed? = null
  val timings: LiveTimings get() = LiveTimings(
    connectMillis = connected?.let { it - startedAt },
    firstPartialMillis = firstPartial?.let { first -> firstAudioAt?.let { (first - it).coerceAtLeast(0) } },
    finalMillis = null,
  )

  internal fun start() {
    sender = scope.launch(dispatcher) { run() }
  }

  private suspend fun run() {
    try {
      // The key is read here, off the capture and Main threads; Gemini switched off or without a key is a skip.
      if (!configured()) return fail(LiveFailure.NO_KEY)
      // «Solo local» (docs/MODELOS-IA.md): the socket never opens; a skip, like Gemini switched off.
      try { com.example.ai.AiModelCenter.requireRemote() } catch (_: com.example.phone.DecisionException) { return fail(LiveFailure.NO_KEY) }
      if (!online()) return fail(LiveFailure.OFFLINE)
      val token = key()?.trim()?.takeIf { it.isNotEmpty() } ?: return fail(LiveFailure.NO_KEY)
      keyFingerprint = token.hashCode()
      if (done) return
      val opened = sockets.open(GeminiLiveProtocol.URL + "?key=" + java.net.URLEncoder.encode(token, "UTF-8"), listener)
      val openedAlready = synchronized(lock) {
        if (done) { opened.cancel(); return }
        socket = opened
        openPending
      }
      // The socket opened before it was stored here: the setup goes now, still first and once.
      if (openedAlready) opened.send(setupMessage())
      val left = connectMillis - (clock() - startedAt)
      if (withTimeoutOrNull(left.coerceAtLeast(1)) { setupDone.await() } == null) return fail(LiveFailure.CONNECT_TIMEOUT)
      stream(opened)
    } catch (cancelled: CancellationException) {
      throw cancelled
    } catch (_: Exception) {
      fail(LiveFailure.DISCONNECTED)
    }
  }

  private suspend fun stream(socket: LiveSocket) {
    val chunk = ShortArray(GeminiLiveProtocol.CHUNK_SAMPLES)
    var fill = 0
    var started = false
    fun send(text: String): Boolean {
      if (done) return false
      if (!socket.send(text)) { fail(LiveFailure.DISCONNECTED); return false }
      // The network does not keep up: the queue would only grow and the final would come too late.
      if (socket.queueSize() > maxQueueBytes) { fail(LiveFailure.OVERFLOW); return false }
      return true
    }
    fun flush(): Boolean {
      if (fill == 0) return true
      if (!started) {
        if (!send(GeminiLiveProtocol.activityStart())) return false
        started = true
        firstAudioAt = clock()
      }
      val ok = send(GeminiLiveProtocol.audio(chunk, 0, fill))
      fill = 0
      return ok
    }
    for (next in frames) {
      var offset = 0
      while (offset < next.size) {
        val count = minOf(next.size - offset, chunk.size - fill)
        System.arraycopy(next, offset, chunk, fill, count)
        fill += count
        offset += count
        if (fill == chunk.size && !flush()) return
      }
    }
    // The capture closed the buffer: the utterance ended whole.
    if (done) return
    if (!flush()) return
    if (!started) return fail(LiveFailure.INCOMPLETE)
    activityEndAt = clock()
    if (send(GeminiLiveProtocol.activityEnd())) settleIfFinal()
  }

  private val listener = object : LiveSocketListener {
    override fun onOpen() {
      if (done) return
      val current = synchronized(lock) { socket ?: run { openPending = true; null } } ?: return
      current.send(setupMessage())
    }
    override fun onMessage(text: String) {
      if (done) return
      for (event in GeminiLiveProtocol.parse(text)) when (event) {
        GeminiLiveProtocol.Event.SetupComplete -> { if (connected == null) connected = clock(); setupDone.complete(Unit) }
        is GeminiLiveProtocol.Event.Interim -> publish(interim = event.text)
        is GeminiLiveProtocol.Event.Final -> {
          synchronized(lock) { committed = GeminiLiveProtocol.append(committed, event.text) }
          publish(interim = "")
        }
        GeminiLiveProtocol.Event.TurnComplete -> if (activityEndAt != null) finishTurn()
        is GeminiLiveProtocol.Event.GoAway, GeminiLiveProtocol.Event.Unknown -> Unit
      }
      if (activityEndAt != null) settleIfFinal()
    }
    override fun onClosed(code: Int, reason: String) {
      if (done) return
      // A close before the final: whatever the server says, this utterance is incomplete on Live.
      fail(if (code == 1000 || code == 1001) LiveFailure.DISCONNECTED else LiveFailure.of(GeminiLiveProtocol.closeKind(code, reason)))
    }
    override fun onFailure(error: Throwable, httpCode: Int?, body: String?) {
      if (done) return
      fail(if (httpCode == null) LiveFailure.DISCONNECTED else LiveFailure.of(GeminiLiveProtocol.handshakeKind(httpCode, body)))
    }
  }

  private fun publish(interim: String) {
    val text = synchronized(lock) {
      this.interim = interim.trim()
      textGeneration++
      lastTextAt = clock()
      committed
    }
    if (firstPartial == null && (interim.isNotBlank() || text.isNotBlank())) firstPartial = clock()
    partialState.value = LivePartial(text, interim.trim())
  }

  /**
   * After `activityEnd`: with final text and nothing provisional pending, the turn ends [settleMillis] later unless
   * something new arrives (which starts the wait again); provisional text pending waits for its final. When no text
   * arrived after `activityEnd`, the turn also waits until [quietMillis] after the last text
   * ([TranscriptionFallbackPolicy.LIVE_SETTLE_QUIET_MILLIS]).
   */
  private fun settleIfFinal() {
    if (done) return
    synchronized(lock) {
      settle?.cancel()
      val end = activityEndAt
      settle = if (end != null && committed.isNotBlank() && interim.isEmpty()) {
        val armed = textGeneration
        val now = clock()
        val quiet = lastTextAt?.takeIf { it <= end }?.let { it + quietMillis - now } ?: 0L
        val wait = maxOf(settleMillis, quiet)
        scope.launch(dispatcher) { delay(wait); finishTurn(armed) }
      } else null
    }
  }

  /**
   * Ends the turn with the final text. [armed]: the text generation a settle was armed for; a newer text event means
   * the wait is not over (checked under [lock], with the text read and the outcome set in the same step, so a text
   * event lands either before, and is part of the outcome, or after, and is ignored as late).
   */
  private fun finishTurn(armed: Long? = null) {
    val completed = synchronized(lock) {
      if (armed != null && armed != textGeneration) return
      val text = committed.trim()
      val timings = timings.copy(finalMillis = activityEndAt?.let { clock() - it })
      outcome.complete(if (text.isEmpty()) LiveOutcome.Empty(timings) else LiveOutcome.Text(text, timings))
    }
    if (completed) close(1000)
  }

  /** Ends the session as failed (once): the buffer is dropped, the socket cancelled. */
  internal fun fail(failure: LiveFailure) {
    val failed = LiveOutcome.Failed(failure, timings)
    if (!outcome.complete(failed)) return
    this.failure = failed
    partialState.value = null
    frames.cancel()
    synchronized(lock) { socket }?.cancel()
    sender?.cancel()
  }

  /** Closed, edited, a new capture, another session or «Cancelar»: nothing more is sent nor applied. */
  fun cancel() {
    if (!outcome.complete(LiveOutcome.Cancelled(timings))) return
    partialState.value = null
    frames.cancel()
    close(1000)
    sender?.cancel()
  }

  private fun close(code: Int) {
    synchronized(lock) { socket }?.let { runCatching { it.close(code, null) } }
  }

  /**
   * The final text, at most [limitMillis] from now (the finalization limit). A session that already failed answers at
   * once; one that does not answer in time fails with [LiveFailure.FINAL_TIMEOUT].
   *
   * [manualCut]: the person ended the utterance with the button while Live was still hearing (background noise keeps
   * the capture open), so what they saw is what they meant to say. Live gets [manualMillis] to make it final; past that,
   * the text on screen (final and provisional) is the transcription, instead of sending the recording to Transcribe 1.
   * With nothing on screen it waits as usual.
   */
  suspend fun await(limitMillis: Long, manualCut: Boolean = false,
    manualMillis: Long = TranscriptionFallbackPolicy.LIVE_MANUAL_CUT_MILLIS): LiveOutcome {
    if (!ended) fail(LiveFailure.INCOMPLETE)
    val limit = limitMillis.coerceAtLeast(1)
    if (manualCut) {
      val first = minOf(limit, manualMillis.coerceAtLeast(1))
      withTimeoutOrNull(first) { outcome.await() }?.let { return it }
      if (takeVisible()) return outcome.await()
      return withTimeoutOrNull((limit - first).coerceAtLeast(1)) { outcome.await() }
        ?: run { fail(LiveFailure.FINAL_TIMEOUT); outcome.await() }
    }
    return withTimeoutOrNull(limit) { outcome.await() }
      ?: run { fail(LiveFailure.FINAL_TIMEOUT); outcome.await() }
  }

  /** The text on screen (final and provisional) as the outcome, when there is any; false with nothing heard. */
  private fun takeVisible(): Boolean {
    if (done) return true
    val text = synchronized(lock) { GeminiLiveProtocol.append(committed, interim) }.trim()
    if (text.isEmpty()) return false
    val timings = timings.copy(finalMillis = activityEndAt?.let { clock() - it })
    if (outcome.complete(LiveOutcome.Text(text, timings, visible = true))) close(1000)
    return true
  }

  /** Seconds of audio handed over, from the frame count. */
  val audioMillis: Long get() = frameCount * 20

  // ---- PcmTap: the capture thread. Never blocks. ----

  override fun onFrame(frame: ShortArray) {
    if (done) return
    frameCount++
    if (frames.trySend(frame).isFailure && !done) fail(LiveFailure.OVERFLOW)
  }

  override fun onEnd(complete: Boolean) {
    ended = complete
    if (complete) frames.close() else fail(LiveFailure.INCOMPLETE)
  }
}

/**
 * Gemini Transcribe Live 1 for the panel's microphone (docs/TRANSCRIPCION-GEMINI-LIVE.md): opens one
 * [LiveTranscriptionSession] per capture, with the person's Gemini key, the vocabulary of the same sources as
 * Transcribe 1 ([VocabularyHintProvider.cachedLiveTerms]) and the same languages, and keeps its own circuit
 * ([breaker]) while respecting the restrictions of the whole key held by Gemini Transcribe 1's ([shared]: a rejected key or a quota).
 */
class GeminiLiveTranscriber(
  private val key: () -> String?,
  private val vocabulary: () -> List<String> = { emptyList() },
  private val settings: () -> GeminiTranscriptionSettings = { GeminiTranscriptionSettings() },
  private val configured: () -> Boolean = { true },
  private val online: () -> Boolean = { true },
  val breaker: TranscriptionCircuitBreaker = TranscriptionCircuitBreaker.geminiLive,
  private val shared: TranscriptionCircuitBreaker = TranscriptionCircuitBreaker.gemini,
  private val sockets: LiveSocketFactory = OkHttpLiveSockets,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  private val dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
  /** A started session and the circuit attempt it holds. */
  class Started internal constructor(
    val session: LiveTranscriptionSession, internal val attempt: com.example.phone.CircuitAttempt?,
    internal val owner: GeminiLiveTranscriber,
  ) {
    /** The outcome reached the circuits and the diagnostics: never twice. */
    internal val recorded = java.util.concurrent.atomic.AtomicBoolean(false)
  }

  /**
   * A session for the capture that starts now, or null when Live must not even connect: its circuit is open, or Gemini
   * Transcribe 1's holds a rejected key or a quota. Cheap and non-blocking: the key, the network and the connection are
   * handled by the session on [dispatcher].
   */
  fun start(scope: CoroutineScope): Started? {
    if (shared.sharedRestriction() != null) return null
    val attempt = breaker.acquire(null) ?: return null
    val session = LiveTranscriptionSession(scope, sockets, key,
      setupMessage = { GeminiLiveProtocol.setup(settings().languageCodes, vocabulary()) },
      configured = configured, online = online, clock = clock, dispatcher = dispatcher)
    session.start()
    TranscriptionDiagnostics.safely { liveStarted() }
    return Started(session, attempt, this)
  }

  /**
   * 1.80.0: one Live stream for a whole dictation ([LiveDictationStream]): the same key, vocabulary, languages, sockets
   * and circuits as the panel's sessions. Null when Live must not even connect (its circuit open, or the key restricted
   * in Gemini Transcribe 1's): the dictation then takes the usual chain from its first phrase. The circuit attempt ends
   * once, when the stream ends: a key, quota or model failure opens it as for a panel session; a dictation that heard
   * nothing and failed nothing does not count.
   */
  fun dictation(scope: CoroutineScope): LiveDictationStream? {
    if (shared.sharedRestriction() != null) return null
    val attempt = breaker.acquire(null) ?: return null
    val recorded = java.util.concurrent.atomic.AtomicBoolean(false)
    lateinit var stream: LiveDictationStream
    stream = LiveDictationStream(scope, sockets, key,
      setupMessage = { GeminiLiveProtocol.setup(settings().languageCodes, vocabulary()) },
      configured = configured, online = online, clock = clock, dispatcher = dispatcher,
      onEnded = { failure, heard ->
        if (recorded.compareAndSet(false, true)) when {
          failure == null || failure.skipped -> if (heard) breaker.complete(attempt, null) else breaker.abandon(attempt)
          failure == LiveFailure.AUTH -> {
            breaker.complete(attempt, ProviderHttp.FailureKind.UNAVAILABLE, null, null, exception(failure))
            shared.keyRejectedElsewhere(stream.keyFingerprint, exception(failure))
          }
          failure in setOf(LiveFailure.QUOTA, LiveFailure.UNAVAILABLE) ->
            breaker.complete(attempt, failure.kind, null, null, exception(failure))
          // A cut that reconnecting did not fix: the phrases went to the next engine; a technical failure for the circuit.
          else -> if (heard) breaker.complete(attempt, null) else breaker.complete(attempt, failure.kind, null, null, exception(failure))
        }
      })
    stream.start()
    return stream
  }

  /**
   * Records how [started] ended in the circuits and the diagnostics. A rejected key opens Gemini Transcribe 1's
   * circuit too (same key); a quota is Live's only: Transcribe 1 is skipped for this request by the caller.
   */
  fun complete(started: Started, outcome: LiveOutcome, speechToFinalMillis: Long?) {
    if (!started.recorded.compareAndSet(false, true)) return
    val attempt = started.attempt
    when (outcome) {
      is LiveOutcome.Text, is LiveOutcome.Empty -> attempt?.let { breaker.complete(it, null) }
      is LiveOutcome.Cancelled -> attempt?.let(breaker::abandon)
      is LiveOutcome.Failed -> {
        val failure = outcome.failure
        // A rejected key pauses Live like a model it cannot reach (10 minutes); the key itself is Gemini Transcribe
        // 1's circuit's to hold until it changes (its fingerprint is read there, never on this thread).
        val kind = if (failure == LiveFailure.AUTH) ProviderHttp.FailureKind.UNAVAILABLE else failure.kind
        if (failure.skipped) attempt?.let(breaker::abandon)
        else attempt?.let { breaker.complete(it, kind, null, null, exception(failure)) }
        if (failure == LiveFailure.AUTH) shared.keyRejectedElsewhere(started.session.keyFingerprint, exception(failure))
      }
    }
    TranscriptionDiagnostics.safely { liveEnded(outcome, speechToFinalMillis) }
  }

  companion object {
    /** The exception a Live failure is reported as (Centro de salud, chain attempts). Never the server's text. */
    fun exception(failure: LiveFailure): TranscriptionException {
      val (message, code) = when (failure) {
        LiveFailure.AUTH, LiveFailure.NO_KEY -> "Gemini rechazó la clave para Gemini Transcribe Live 1." to HealthCode.CREDENTIAL_REJECTED
        LiveFailure.QUOTA -> "Gemini Transcribe Live 1 alcanzó su cuota." to HealthCode.QUOTA
        LiveFailure.UNAVAILABLE -> "Gemini Transcribe Live 1 no está disponible para esta clave." to HealthCode.MODEL
        LiveFailure.CONNECT_TIMEOUT, LiveFailure.FINAL_TIMEOUT -> "Gemini Transcribe Live 1 tardó demasiado." to HealthCode.TIMEOUT
        LiveFailure.DISCONNECTED, LiveFailure.OVERFLOW, LiveFailure.OFFLINE -> "Se cortó la conexión con Gemini Transcribe Live 1." to HealthCode.NETWORK
        else -> "Gemini Transcribe Live 1 no completó la transcripción." to HealthCode.RESPONSE
      }
      return TranscriptionException(message, false, code, failure.kind).apply { provider = TranscriptionSource.GEMINI_LIVE }
    }
  }
}
