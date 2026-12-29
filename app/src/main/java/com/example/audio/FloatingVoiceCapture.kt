package com.example.audio

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.SystemClock
import com.konovalov.vad.webrtc.VadWebRTC
import com.konovalov.vad.webrtc.config.FrameSize
import com.konovalov.vad.webrtc.config.Mode
import com.konovalov.vad.webrtc.config.SampleRate
import java.io.File
import java.util.ArrayDeque
import kotlin.concurrent.thread
import kotlin.math.abs

/** 16 kHz mono PCM source. [read] blocks like `AudioRecord.read`: samples read, or a negative error code. */
internal interface CaptureInput {
  fun read(buffer: ShortArray, offset: Int, size: Int): Int
  /** Android silenced this client: another app took the microphone. */
  val silenced: Boolean
  fun stop()
  fun release()
}

/** Raw per-frame speech decision. */
internal interface SpeechDetector {
  fun isSpeech(frame: ShortArray): Boolean
  fun close()
}

internal interface FrameWriter {
  fun write(frame: ShortArray)
  fun close()
}

/**
 * Each session owns its device and its file; cancelling never waits for codec finalization on Main.
 *
 * The device, the VAD and the encoder are replaceable only to test the session lifecycle on the JVM; the app always
 * uses AudioRecord, WebRTC VAD and AAC.
 */
class FloatingVoiceCapture internal constructor(
  private val directory: () -> File,
  private val openInput: () -> CaptureInput,
  private val newDetector: () -> SpeechDetector,
  private val newWriter: (File) -> FrameWriter,
  private val clock: () -> Long,
  /** 1.58.0: true before the microphone opens, false when the capture ends ([VoiceCaptureAudioFocus]). */
  private val audioFocus: (Boolean) -> Unit = {},
) : FloatingAudioCapture {
  constructor(context: Context) : this(
    directory = { File(context.cacheDir, "voice_notes") },
    openInput = ::openMicrophone,
    newDetector = ::webRtcDetector,
    newWriter = { file -> AacAudioWriter(file).let { writer -> object : FrameWriter {
      override fun write(frame: ShortArray) = writer.write(frame)
      override fun close() = writer.close()
    } } },
    clock = SystemClock::elapsedRealtime,
    audioFocus = { take ->
      VoiceCaptureAudioFocus.install(context)
      if (take) VoiceCaptureAudioFocus.acquire(VoiceCaptureAudioFocus.Owner.CAPTURE)
      else VoiceCaptureAudioFocus.release(VoiceCaptureAudioFocus.Owner.CAPTURE)
    },
  )

  data class Snapshot(
    val state: VoiceSessionPolicy.State = VoiceSessionPolicy.State.LISTENING,
    val elapsedMs: Long = 0,
    val amplitude: Float = 0f,
    val error: String? = null,
    val speechEndAtMs: Long? = null,
    /** [VoiceSessionPolicy.lastSpeechMs] once speech is recorded: identifies a speculation of this utterance. */
    val lastSpeechMs: Long? = null,
    /** Whether Live's text moved the end of this recording ([VoiceSessionPolicy.endedBy]), once it ended. */
    val endpoint: VoiceSessionPolicy.TextEffect? = null,
  )
  /** A speculative copy of the utterance until [lastSpeechMs]; [delivered] once its listener has it. */
  private class Speculation(val lastSpeechMs: Long, val file: File) { var delivered = false }
  private class Session(
    val input: CaptureInput, val listener: SpeculationListener?, val initialListenMs: Long = VoiceSessionPolicy.INITIAL_LISTEN_MS,
    val tap: PcmTap? = null, val id: Long,
  ) {
    var output: File? = null
    var directory: File? = null
    /** Guarded by the session: speculations, the current one and whether the session ended. */
    val speculations = mutableListOf<Speculation>()
    var currentSpeculation: Long? = null
    var ended = false
    @Volatile var cancelled = false
    var worker: Thread? = null
    @Volatile var running = false
    @Volatile var hasSpeech = false
    @Volatile var finalized = false
    /** Set by [finish]: speech still being confirmed is written instead of discarded. */
    @Volatile var keepPending = false
    @Volatile var snapshot = Snapshot()
    /** What Live heard of this utterance, set from another thread ([setTextHint]). */
    @Volatile var textHint: TextEndpointHint? = null
  }
  @Volatile private var active: Session? = null
  @Volatile private var lastSnapshot = Snapshot()
  private var latestCapture = 0L
  @Volatile private var speculationListener: SpeculationListener? = null

  override fun setSpeculationListener(listener: SpeculationListener?) { speculationListener = listener }
  @Volatile private var initialListen: Long? = null
  override fun setInitialListen(millis: Long?) { initialListen = millis }
  @Volatile private var pcmTap: PcmTap? = null
  override fun setPcmTap(tap: PcmTap?) { pcmTap = tap }
  override fun setTextHint(hint: TextEndpointHint?) { active?.textHint = hint }
  /** The same device, rules and codec, for a dictation. The panel's own recording never shares the microphone with it. */
  override fun phrases(): PhraseCapture = DictationMicrophone(directory, openInput, newDetector, newWriter, audioFocus,
    // Asked again while it is held only pushes its watchdog further: a dictation may be longer than its limit.
    stillListening = { if (VoiceCaptureAudioFocus.active()) VoiceCaptureAudioFocus.acquire(VoiceCaptureAudioFocus.Owner.CAPTURE) },
    beforeStart = ::cancel)
  override val snapshot: Snapshot get() = active?.snapshot ?: lastSnapshot

  override fun start(): Result<Unit> = runCatching {
    cancel()
    val id = synchronized(this) {
      lastSnapshot = Snapshot()
      ++latestCapture
    }
    // Other audio pauses before the microphone opens; a denied focus still records.
    audioFocus(true)
    val session = Session(openInput(), speculationListener, initialListen ?: VoiceSessionPolicy.INITIAL_LISTEN_MS, pcmTap, id)
    active = session
    val detector = newDetector()
    try {
      val dir = directory().apply { mkdirs() }
      session.directory = dir
      session.output = File.createTempFile("instinct_", ".m4a", dir)
      session.running = true
      session.worker = thread(name = "InstinctVoiceCapture") { capture(session, detector) }
      // Old recordings are swept after the microphone is already capturing, off the caller's thread.
      val current = session.output
      thread(name = "InstinctVoiceSweep", isDaemon = true) {
        val cutoff = System.currentTimeMillis() - 24 * 60 * 60 * 1000L
        runCatching {
          dir.listFiles()?.filter { stale(it, current, cutoff) }?.forEach { it.delete() }
        }
      }
      Unit
    } catch (failure: Throwable) {
      session.running = false
      detector.close()
      throw failure
    }
  }.onFailure { cancel(); audioFocus(false) }

  private fun capture(session: Session, detector: SpeechDetector) {
    val policy = VoiceSessionPolicy(session.initialListenMs)
    // Before confirmation: the pre-roll plus the unconfirmed candidate, so first syllables are kept.
    val pending = ArrayDeque<ShortArray>()
    val frame = ShortArray(FRAME_SAMPLES)
    val started = clock()
    var writer: FrameWriter? = null
    var failure: Throwable? = null
    // «Transcripción anticipada»: the PCM of the utterance (pre-roll, candidate and written frames), only with a
    // listener. Utterances that speculate are shorter than 12 s; past this bound no copy is made.
    val utterance = if (session.listener != null) ShortArray(MAX_SPECULATION_SAMPLES) else null
    var utteranceSize = 0
    var utteranceOverflow = false
    fun keep(frame: ShortArray) {
      if (utterance == null || utteranceOverflow) return
      if (utteranceSize + frame.size > utterance.size) { utteranceOverflow = true; return }
      System.arraycopy(frame, 0, utterance, utteranceSize, frame.size)
      utteranceSize += frame.size
    }
    // Live transcription: the same frames as the recording, handed over without blocking (a failing tap is dropped).
    var tap = session.tap
    fun tap(frame: ShortArray) {
      val current = tap ?: return
      try { current.onFrame(frame) } catch (_: Throwable) { tap = null }
    }
    fun open() = newWriter(checkNotNull(session.output)).also { opened ->
      writer = opened
      session.hasSpeech = true
      // The pending frames are copies: once written they are the tap's.
      while (pending.isNotEmpty()) pending.removeFirst().also { opened.write(it); keep(it); tap(it) }
    }
    try {
      var offset = 0
      var frames = 0
      while (session.running) {
        val read = session.input.read(frame, offset, frame.size - offset)
        if (!session.running) break
        check(read > 0) { "Se interrumpió la captura del micrófono ($read)" }
        offset += read
        if (offset < frame.size) continue
        offset = 0
        // `silenced` asks the audio server over Binder; once every few frames is enough to notice it.
        if (++frames % SILENCE_CHECK_FRAMES == 0)
          check(!session.input.silenced) { "Android silenció el micrófono. Reactivá la escucha cuando esté disponible." }
        val speech = detector.isSpeech(frame)
        val elapsed = clock() - started
        policy.textHint(session.textHint, elapsed)
        val state = policy.update(elapsed, speech)
        val current = writer
        if (current != null) { current.write(frame); keep(frame); if (tap != null) tap(frame.copyOf()) }
        else {
          pending.addLast(frame.copyOf())
          val candidateFrames = policy.candidateStartMs?.let { ((elapsed - it) / VoiceSessionPolicy.FRAME_MS).toInt() + 1 } ?: 0
          val keep = minOf(PREROLL_FRAMES + candidateFrames, MAX_PENDING_FRAMES)
          while (pending.size > keep) pending.removeFirst()
          if (state == VoiceSessionPolicy.State.RECORDING || state == VoiceSessionPolicy.State.SEND) open()
        }
        if (utterance != null && writer != null && state == VoiceSessionPolicy.State.RECORDING) {
          // The voice resumed after a copy: that copy no longer covers the utterance.
          val previous = synchronized(session) { session.currentSpeculation }
          if (previous != null && previous != policy.lastSpeechMs) invalidateSpeculation(session, previous)
          if (!utteranceOverflow && policy.shouldSpeculate(elapsed))
            speculate(session, policy.lastSpeechMs, utterance.copyOf(utteranceSize))
        }
        session.snapshot = Snapshot(state, elapsed, frame.maxOf { abs(it.toInt()) } / 32768f,
          speechEndAtMs = if (session.hasSpeech) started + policy.lastSpeechMs else null,
          lastSpeechMs = if (session.hasSpeech) policy.lastSpeechMs else null,
          endpoint = if (state == VoiceSessionPolicy.State.SEND) policy.endedBy else null)
        if (state == VoiceSessionPolicy.State.IDLE || state == VoiceSessionPolicy.State.SEND) break
        check(elapsed < VoiceSessionPolicy.MAX_RECORDING_MS) { "Límite de 5 minutos alcanzado. Podés enviar el audio guardado." }
      }
    } catch (error: Throwable) {
      failure = error
    }
    try {
      // A manual send or a microphone failure keeps speech that was still being confirmed.
      if (writer == null && policy.candidateStartMs != null && pending.isNotEmpty() && (session.keepPending || failure != null)) open()
    } catch (error: Throwable) {
      if (failure == null) failure = error
    }
    try {
      writer?.close()
      session.finalized = writer != null
    } catch (error: Throwable) {
      if (failure == null) failure = error
    }
    failure?.let { session.snapshot = session.snapshot.copy(error = it.localizedMessage ?: "Error de micrófono o codificación") }
    // Only a delivered copy of exactly the recorded utterance survives the session: its listener may reuse it.
    endSpeculations(session, keep = if (failure == null && !session.cancelled && session.finalized) policy.lastSpeechMs else null)
    tap?.let { runCatching { it.onEnd(failure == null && !session.cancelled && session.finalized) } }
    session.running = false
    runCatching { session.input.stop() }
    detector.close()
  }

  override fun finish(): RecordedAudio? = takeFinalization()()

  override fun takeFinalization(): () -> RecordedAudio? {
    val session = synchronized(this) {
      detach()?.also { audioFocus(false) }
    } ?: return { null }
    session.keepPending = true
    stopInput(session)
    return { finish(session) }
  }

  private fun finish(session: Session): RecordedAudio? {
    awaitRelease(session)
    synchronized(this) { if (session.id == latestCapture) lastSnapshot = session.snapshot }
    val file = session.output
    return if (session.hasSpeech && session.finalized && file != null && file.length() > 0) {
      RecordedAudio(file, "audio/mp4")
    } else { file?.delete(); null }
  }

  override fun cancel() {
    val session = detach() ?: return
    audioFocus(false)
    session.cancelled = true
    stopInput(session) // Stop the microphone immediately; discard the file off Main.
    thread(name = "InstinctVoiceDiscard") {
      awaitRelease(session)
      session.output?.delete()
    }
  }

  /** Copies the utterance into a second AAC file off the capture thread; the recording in progress is not touched. */
  private fun speculate(session: Session, lastSpeechMs: Long, pcm: ShortArray) {
    synchronized(session) { if (session.ended) return; session.currentSpeculation = lastSpeechMs }
    thread(name = "InstinctVoiceSpeculation", isDaemon = true) {
      val dir = session.directory ?: return@thread
      val file = runCatching { File.createTempFile(SPECULATION_PREFIX, ".m4a", dir) }.getOrNull() ?: return@thread
      val speculation = Speculation(lastSpeechMs, file)
      synchronized(session) {
        if (session.ended || session.currentSpeculation != lastSpeechMs) { file.delete(); return@thread }
        session.speculations += speculation
      }
      val encoded = runCatching {
        val copy = newWriter(file)
        try {
          var offset = 0
          while (offset < pcm.size) {
            val end = minOf(offset + FRAME_SAMPLES, pcm.size)
            copy.write(pcm.copyOfRange(offset, end))
            offset = end
          }
        } finally { copy.close() }
      }.isSuccess
      synchronized(session) {
        if (!encoded || session.ended || session.currentSpeculation != lastSpeechMs || speculation !in session.speculations) {
          session.speculations.remove(speculation)
          file.delete()
          return@thread
        }
        speculation.delivered = true
        // Under the lock: an invalidation of this copy can only reach the listener after it.
        runCatching { session.listener?.onSpeculation(file, lastSpeechMs) }
      }
    }
  }

  private fun invalidateSpeculation(session: Session, lastSpeechMs: Long) = synchronized(session) {
    if (session.currentSpeculation == lastSpeechMs) session.currentSpeculation = null
    val stale = session.speculations.filter { it.lastSpeechMs == lastSpeechMs }
    session.speculations.removeAll(stale)
    stale.forEach { it.file.delete() }
    if (stale.any { it.delivered }) runCatching { session.listener?.onSpeculationInvalidated(lastSpeechMs) }
  }

  /** The session ended: every copy is deleted, except a delivered one of exactly [keep], which its listener owns. */
  private fun endSpeculations(session: Session, keep: Long?) = synchronized(session) {
    session.ended = true
    session.currentSpeculation = null
    session.speculations.forEach { if (!(it.delivered && it.lastSpeechMs == keep)) it.file.delete() }
    session.speculations.clear()
  }

  private fun detach(): Session? = synchronized(this) { active.also { active = null } }

  private fun stopInput(session: Session) {
    session.running = false
    runCatching { session.input.stop() }
  }

  private fun awaitRelease(session: Session) {
    session.worker?.join()
    runCatching { session.input.release() }
  }

  internal companion object {
    const val FRAME_SAMPLES = 320
    val PREROLL_FRAMES = (VoiceSessionPolicy.PREROLL_MS / VoiceSessionPolicy.FRAME_MS).toInt()
    /** An unconfirmed candidate lasts about two seconds at most; this only bounds memory. */
    const val MAX_PENDING_FRAMES = 250
    /** How often the capture asks Android whether it silenced the microphone: every 200 ms instead of every 20 ms. */
    const val SILENCE_CHECK_FRAMES = 10
    /** 12 s of 16 kHz mono PCM: the longest utterance that speculates ([VoiceSessionPolicy.LONG_SPAN_MS]). */
    const val MAX_SPECULATION_SAMPLES = 192_000
    /** Speculative copies share the folder and the 24 h sweep of the recordings ("instinct_" prefix). */
    const val SPECULATION_PREFIX = "instinct_spec_"

    /**
     * The 24 h sweep: recordings ("instinct_", speculative copies included) and the working copies of waiting requests
     * ([com.example.phone.PendingRequestStore.STAGED_PREFIX]), never the one recording now.
     */
    fun stale(file: File, current: File?, cutoff: Long): Boolean =
      (file.name.startsWith("instinct_") || file.name.startsWith(com.example.phone.PendingRequestStore.STAGED_PREFIX)) &&
        file != current && file.lastModified() < cutoff
    /**
     * One second of 16 kHz mono PCM. When speech is confirmed the AAC encoder starts and the pre-roll is written at
     * once; a 200 ms buffer could overrun meanwhile and lose the first words.
     */
    const val MIC_BUFFER_BYTES = 32_000

    @SuppressLint("MissingPermission")
    fun openMicrophone(): CaptureInput {
      val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
      check(minimum > 0) { "El micrófono no admite audio de 16 kHz" }
      val device = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
        AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, MIC_BUFFER_BYTES))
      try {
        check(device.state == AudioRecord.STATE_INITIALIZED) { "Micrófono no disponible" }
        device.startRecording()
        check(device.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Micrófono no disponible" }
      } catch (failure: Throwable) {
        runCatching { device.stop() }
        device.release()
        throw failure
      }
      return object : CaptureInput {
        override fun read(buffer: ShortArray, offset: Int, size: Int) =
          device.read(buffer, offset, size, AudioRecord.READ_BLOCKING)
        override val silenced: Boolean get() =
          device.activeRecordingConfiguration?.isClientSilenced == true
        override fun stop() = device.stop()
        override fun release() = device.release()
      }
    }

    /**
     * Raw per-frame decisions: VoiceSessionPolicy owns the hysteresis. With the library's smoothing (60 ms / 0 ms)
     * a single non-speech frame reset the onset count, and VERY_AGGRESSIVE dropped most of a low voice in noise.
     * AGGRESSIVE keeps noise rejection without that loss (docs/VOICE-CAPTURE.md).
     */
    fun webRtcDetector(): SpeechDetector {
      val vad = VadWebRTC(SampleRate.SAMPLE_RATE_16K, FrameSize.FRAME_SIZE_320,
        Mode.AGGRESSIVE, speechDurationMs = 0, silenceDurationMs = 0)
      return object : SpeechDetector {
        override fun isSpeech(frame: ShortArray) = vad.isSpeech(frame)
        override fun close() = vad.close()
      }
    }
  }
}
