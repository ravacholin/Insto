package com.example.audio

import java.io.File

/**
 * A phrase of a dictation whose capture ended. [tap] is the one that got its frames. [finish] waits for its recording
 * (never on Main) and gives it, or null when there is none; after it, [spoken] says whether there was a voice.
 */
class CapturedPhrase(val tap: PcmTap?, private val voiced: () -> Boolean, val finish: () -> File?) {
  val spoken: Boolean get() = voiced()
}

/** What a dictation needs from the microphone (1.113.0): phrases in the order they were said, until [stop]. */
interface PhraseCapture {
  /** The person is speaking now. */
  val hearing: Boolean
  /** Why it stopped listening by itself. What was said until then still comes out of [poll] and [stop]. */
  val error: String?
  /** Whether the microphone got to open. */
  val opened: Boolean

  /** [tap] gives each phrase's tap, one at a time and in order. [listenMillis]: [VoiceSessionPolicy]'s initial window. */
  fun start(listenMillis: Long, tap: () -> PcmTap?): Result<Unit>
  /** The next phrase already closed, or null. */
  fun poll(): CapturedPhrase?
  /** Closes the microphone now and gives everything not taken yet, the phrase in progress last. */
  fun stop(): List<CapturedPhrase>
  /** Closes the microphone and deletes what was not taken. */
  fun cancel()

  companion object { const val UNAVAILABLE = "Micrófono no disponible. Volvé a intentarlo." }
}

/** The dictation over a capture of one recording at a time, which starts again after each phrase. */
internal class PhraseByPhrase(private val capture: FloatingAudioCapture) : PhraseCapture {
  private var taps: () -> PcmTap? = { null }
  private var tap: PcmTap? = null
  private var listenMillis = 0L
  private var closed: String? = null
  /** The capture runs, so [stop] has a phrase to take; false between a phrase and the next start. */
  private var running = false

  override val hearing get() = closed == null && capture.snapshot.state == VoiceSessionPolicy.State.RECORDING
  override val error get() = closed ?: capture.snapshot.error
  override val opened get() = true

  override fun start(listenMillis: Long, tap: () -> PcmTap?): Result<Unit> {
    this.listenMillis = listenMillis
    taps = tap
    closed = null
    return open().onSuccess { running = true }
  }

  private fun open(): Result<Unit> {
    // The panel's speculation and text hints belong to its requests, not to a dictation.
    tap = taps()
    capture.setPcmTap(tap)
    capture.setSpeculationListener(null)
    capture.setInitialListen(listenMillis)
    return capture.start()
  }

  private fun claim(): CapturedPhrase {
    val finalization = capture.takeFinalization()
    var file: File? = null
    return CapturedPhrase(tap, { file != null }) { finalization()?.file.also { file = it } }.also { tap = null }
  }

  override fun poll(): CapturedPhrase? {
    if (closed != null) return null
    if (!running) {
      // The phrase taken before has finished its file by now: the next one starts.
      if (open().isSuccess) running = true else closed = PhraseCapture.UNAVAILABLE
      return null
    }
    if (error != null) return null
    val state = capture.snapshot.state
    if (state != VoiceSessionPolicy.State.SEND && state != VoiceSessionPolicy.State.IDLE) return null
    running = false
    return claim()
  }

  override fun stop(): List<CapturedPhrase> {
    val claimable = running && closed == null
    running = false
    return if (claimable) listOf(claim()) else emptyList()
  }

  override fun cancel() {
    running = false
    capture.cancel()
  }
}
