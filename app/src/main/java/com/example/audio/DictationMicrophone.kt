package com.example.audio

import java.io.File
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.concurrent.thread

/**
 * The microphone of a dictation (1.113.0): one AudioRecord, open from the start to the end. At each pause only the
 * file, the phrase's detector and its tap change; reading never stops, so nothing said between two phrases is missed.
 *
 * Two threads per dictation. The reader opens the device, reads it, decides where each phrase ends
 * ([VoiceSessionPolicy], the same rules and times as always) and gives every frame to one phrase, in order. The encoder
 * creates, writes and closes the files, so a slow codec or disk never holds the reading. Time is counted in audio
 * read, not in clock time: a late reader decides the same.
 *
 * As always, what is recorded is the voice with [VoiceSessionPolicy.PREROLL_MS] before it; a longer silence between
 * two phrases belongs to none. A phrase that reaches [maxFrames] without a pause is cut there: the next one goes on
 * with the very next frame, already recording.
 */
internal class DictationMicrophone(
  private val directory: () -> File,
  private val openInput: () -> CaptureInput,
  private val newDetector: () -> SpeechDetector,
  private val newWriter: (File) -> FrameWriter,
  /** True once before the microphone opens, false once when it closes. */
  private val audioFocus: (Boolean) -> Unit = {},
  /** Still listening: called about once a minute, for the focus' safety net. */
  private val stillListening: () -> Unit = {},
  private val beforeStart: () -> Unit = {},
  private val maxFrames: Int = (VoiceSessionPolicy.MAX_RECORDING_MS / VoiceSessionPolicy.FRAME_MS).toInt(),
) : PhraseCapture {
  private class Phrase(val tap: PcmTap?) {
    /** Reader: the phrase has a voice, and its frames go to its file. */
    @Volatile var spoken = false
    var closed = false
    var frames = 0
    /** Encoder, until [done]. */
    var file: File? = null
    var writer: FrameWriter? = null
    var failed = false
    var whole = false
    val done = CountDownLatch(1)

    fun finish(): File? {
      done.await()
      val recording = file ?: return null
      if (whole && recording.length() > 0) return recording
      recording.delete()
      return null
    }
    fun captured() = CapturedPhrase(tap, { spoken }, ::finish)
  }

  /** Guarded by itself: [closed], [current], [stopping], [input]. */
  private class Session(val listenMillis: Long, val taps: () -> PcmTap?) {
    val closed = ArrayDeque<Phrase>()
    var current: Phrase? = null
    var input: CaptureInput? = null
    @Volatile var stopping = false
    @Volatile var cancelled = false
    @Volatile var opened = false
    @Volatile var hearing = false
    @Volatile var error: String? = null
    @Volatile var encoderFailure: Throwable? = null
    val encoder: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "InstinctDictationEncoder") }
  }

  @Volatile private var session: Session? = null
  private var reader: Thread? = null

  override val hearing get() = session?.hearing == true
  override val error get() = session?.error
  override val opened get() = session?.opened == true

  override fun start(listenMillis: Long, tap: () -> PcmTap?): Result<Unit> = runCatching {
    cancel()
    beforeStart()
    val next = Session(listenMillis, tap)
    val previous = reader
    session = next
    // The device opens there, once the previous dictation has released its own: never two at once.
    reader = thread(name = "InstinctDictation") {
      previous?.join()
      read(next)
    }
  }

  override fun poll(): CapturedPhrase? {
    val now = session ?: return null
    return synchronized(now) { now.closed.pollFirst() }?.captured()
  }

  override fun stop(): List<CapturedPhrase> {
    val now = session ?: return emptyList()
    session = null
    val left = synchronized(now) {
      now.stopping = true
      (now.closed + listOfNotNull(now.current)).also { now.closed.clear(); now.current = null }
    }
    release(now)
    return left.map { it.captured() }
  }

  override fun cancel() {
    val now = session ?: return
    session = null
    synchronized(now) { now.stopping = true; now.cancelled = true }
    release(now)
  }

  /** The microphone stops now, on the caller's thread; the reader releases the device and finishes the files. */
  private fun release(session: Session) {
    session.hearing = false
    synchronized(session) { session.input }?.let { runCatching { it.stop() } }
  }

  private fun read(session: Session) {
    var failure: Throwable? = null
    var input: CaptureInput? = null
    var detector: SpeechDetector? = null
    var phrase: Phrase? = null
    var policy = VoiceSessionPolicy(session.listenMillis)
    // Before confirmation: the pre-roll plus the unconfirmed candidate, so first syllables are kept.
    val pending = ArrayDeque<ShortArray>()
    var focus = false
    try {
      if (session.stopping) return
      focus = true
      audioFocus(true)
      input = openInput()
      synchronized(session) { session.input = input }
      detector = newDetector()
      phrase = begin(session) ?: return
      session.opened = true
      val buffer = ShortArray(FloatingVoiceCapture.FRAME_SAMPLES)
      var offset = 0
      var frames = 0L
      /** Where [policy]'s time starts. */
      var since = 0L
      while (!session.stopping) {
        session.encoderFailure?.let { throw IllegalStateException(NOT_WRITTEN, it) }
        val read = input.read(buffer, offset, buffer.size - offset)
        if (read <= 0) {
          if (session.stopping) break
          error("Se interrumpió la captura del micrófono ($read)")
        }
        offset += read
        if (offset < buffer.size) continue
        offset = 0
        frames++
        if (frames % FloatingVoiceCapture.SILENCE_CHECK_FRAMES == 0L)
          check(!input.silenced) { "Android silenció el micrófono. Reactivá la escucha cuando esté disponible." }
        if (frames % FOCUS_FRAMES == 0L) stillListening()
        val frame = buffer.copyOf()
        val elapsed = (frames - since) * VoiceSessionPolicy.FRAME_MS
        val state = policy.update(elapsed, checkNotNull(detector).isSpeech(frame))
        val current = checkNotNull(phrase)
        if (current.spoken) write(session, current, frame)
        else {
          pending.addLast(frame)
          val candidate = policy.candidateStartMs?.let { ((elapsed - it) / VoiceSessionPolicy.FRAME_MS).toInt() + 1 } ?: 0
          val keep = minOf(FloatingVoiceCapture.PREROLL_FRAMES + candidate, FloatingVoiceCapture.MAX_PENDING_FRAMES)
          while (pending.size > keep) pending.removeFirst()
          if (state == VoiceSessionPolicy.State.RECORDING || state == VoiceSessionPolicy.State.SEND) open(session, current, pending)
        }
        if (!session.stopping) session.hearing = state == VoiceSessionPolicy.State.RECORDING
        val ended = state == VoiceSessionPolicy.State.SEND
        val cut = !ended && current.frames >= maxFrames
        if (ended || cut) {
          end(session, current, complete = true)
          if (!handOver(session, current)) break
          phrase = begin(session) ?: break
        }
        // A cut goes on inside the same voice: the same rules keep counting and the next frame is already recorded.
        if (cut) open(session, checkNotNull(phrase), pending)
        if (ended || state == VoiceSessionPolicy.State.IDLE) {
          policy = VoiceSessionPolicy(session.listenMillis)
          since = frames
          detector.close()
          detector = null
          detector = newDetector()
        }
      }
    } catch (error: Throwable) {
      failure = error
    } finally {
      session.hearing = false
      runCatching { input?.stop() }
      runCatching { input?.release() }
      runCatching { detector?.close() }
      if (focus) runCatching { audioFocus(false) }
      phrase?.takeIf { !it.closed }?.let { last ->
        // Speech still being confirmed is kept, not discarded.
        if (!last.spoken && policy.candidateStartMs != null && !session.cancelled) open(session, last, pending)
        end(session, last, complete = last.spoken && !session.cancelled)
        if (last.spoken) handOver(session, last)
      }
      if (session.cancelled) {
        val left = synchronized(session) { (session.closed + listOfNotNull(session.current, phrase)).distinct() }
        session.encoder.execute { left.forEach { it.file?.delete() } }
      }
      session.encoder.shutdown()
      failure?.takeIf { !session.stopping }?.let {
        session.error = if (session.opened) it.localizedMessage ?: "Error de micrófono o codificación" else PhraseCapture.UNAVAILABLE
      }
    }
  }

  /** Null when [stop] came first: there is no next phrase. */
  private fun begin(session: Session): Phrase? {
    // Only this thread asks for the taps, so they keep the order of the phrases.
    val phrase = Phrase(runCatching { session.taps() }.getOrNull())
    return synchronized(session) {
      if (session.stopping) null else phrase.also { session.current = it }
    }
  }

  /** The phrase is over and waits to be taken. False when [stop] already took it as the last one. */
  private fun handOver(session: Session, phrase: Phrase): Boolean = synchronized(session) {
    if (session.stopping) return false
    session.closed.addLast(phrase)
    session.current = null
    true
  }

  private fun open(session: Session, phrase: Phrase, pending: ArrayDeque<ShortArray>) {
    phrase.spoken = true
    session.encoder.execute {
      try {
        val file = File.createTempFile("instinct_dictation_", ".m4a", directory().apply { mkdirs() })
        phrase.file = file
        phrase.writer = newWriter(file)
      } catch (error: Throwable) { fail(session, phrase, error) }
    }
    while (pending.isNotEmpty()) write(session, phrase, pending.removeFirst())
  }

  private fun write(session: Session, phrase: Phrase, frame: ShortArray) {
    phrase.frames++
    phrase.tap?.let { tap -> runCatching { tap.onFrame(frame.copyOf()) } }
    session.encoder.execute {
      if (!phrase.failed) try { phrase.writer?.write(frame) } catch (error: Throwable) { fail(session, phrase, error) }
    }
  }

  private fun end(session: Session, phrase: Phrase, complete: Boolean) {
    phrase.closed = true
    phrase.tap?.let { tap -> runCatching { tap.onEnd(complete) } }
    session.encoder.execute {
      try {
        phrase.writer?.let { it.close(); phrase.whole = true }
      } catch (error: Throwable) { fail(session, phrase, error) } finally { phrase.done.countDown() }
    }
  }

  /** What was written until here may still be a whole file ([end]); the dictation stops and says why. */
  private fun fail(session: Session, phrase: Phrase, error: Throwable) {
    phrase.failed = true
    session.encoderFailure = error
  }

  private companion object {
    /** About a minute of audio. */
    const val FOCUS_FRAMES = 3_000L
    const val NOT_WRITTEN = "No se pudo grabar en el teléfono. Liberá espacio y probá de nuevo."
  }
}
