package com.example.audio

/**
 * End-pointing over per-frame WebRTC VAD decisions, with monotonic elapsed times. Independent of Android and of
 * the audio device, so every rule is tested with simulated time.
 *
 * The capture feeds raw VAD decisions (no smoothing inside the VAD library): the hysteresis is here.
 *
 * - Onset: speech frames open a candidate. It becomes a recording only after [ONSET_VOICED_MS] of voiced frames
 *   with gaps under [ONSET_GAP_MS]; otherwise it is discarded. Clicks and single knocks do not start a recording.
 *   The capture keeps the candidate's frames plus [PREROLL_MS] before it, so first syllables are preserved.
 * - End: the trailing silence grows with the length of the utterance ([SHORT_TRAILING_MS], [MEDIUM_TRAILING_MS],
 *   [LONG_TRAILING_MS]) and with its continuity: once the speaker paused [HESITATION_MS] or more and resumed, the
 *   next pause needs that length plus [PAUSE_MARGIN_MS], up to [MAX_ADAPTIVE_MS].
 * - Text (1.72.0, only with Gemini Live): what Live heard, as a [TextEndpointHint]. A text that ends where a sentence
 *   cannot end («poné una alarma para») waits [MAX_ADAPTIVE_MS]; a final text that closes a sentence («.», «!», «?»),
 *   stable for [TEXT_STABLE_MS], that the local parser already recognizes as a whole order, of a short utterance
 *   without hesitations, ends after
 *   [TEXT_TRAILING_MS] instead of [SHORT_TRAILING_MS]. Without Live (or without text) nothing changes. The text only
 *   moves the end of the recording: it is never executed from here.
 *
 * Constants were calibrated on real WebRTC VAD decisions over real Spanish speech, in quiet, low-voice and noisy
 * conditions: docs/VOICE-CAPTURE.md and VoiceCaptureTraceTest.
 */
class VoiceSessionPolicy(
  /**
   * How long to wait for a voice before giving up silently. The follow-up listening (1.40.0) waits 6 s; the silence
   * wait of a recording that already started ([trailingSilenceMs]) is never shortened.
   */
  private val initialListenMs: Long = INITIAL_LISTEN_MS,
) {
  enum class State { LISTENING, RECORDING, SEND, IDLE }
  /** How the text hint changed the end of the recording (1.72.0): sooner, or later than without it. */
  enum class TextEffect { EARLY, LONGER }
  private var state = State.LISTENING

  /** Start of the unconfirmed speech candidate, or null. The capture keeps audio from [PREROLL_MS] before it. */
  var candidateStartMs: Long? = null
    private set
  private var candidateVoicedMs = 0L
  private var candidateLastMs = 0L
  private var firstSpeechMs: Long? = null
  var lastSpeechMs = 0L
    private set
  /** Longest pause inside the utterance so far: a pause the speaker resumed after. */
  var longestPauseMs = 0L
    private set

  private var hint: TextEndpointHint? = null
  /** Set when the recording ends by silence: whether the text hint moved that end, or null. */
  var endedBy: TextEffect? = null
    private set
  /** When [hint] last changed, in this policy's elapsed time. */
  private var hintSinceMs = 0L

  /**
   * What Live heard so far (1.72.0), read on the capture thread every frame; null without Live or without text. A new
   * text (or a change between provisional and final) restarts its stability.
   */
  fun textHint(next: TextEndpointHint?, elapsedMs: Long) {
    if (next == hint) return
    hint = next
    hintSinceMs = elapsedMs
  }

  /** The trailing silence for this moment: [trailingSilenceMs] adjusted by the text hint, if any. */
  fun trailingSilenceMs(elapsedMs: Long): Long {
    val base = trailingSilenceMs
    val text = hint ?: return base
    if (TextEndpointHint.unfinished(text.text)) return maxOf(base, MAX_ADAPTIVE_MS)
    val span = lastSpeechMs - (firstSpeechMs ?: lastSpeechMs)
    val early = text.final && text.recognized && text.closed && longestPauseMs < HESITATION_MS && span < MEDIUM_SPAN_MS &&
      hintSinceMs >= lastSpeechMs && elapsedMs - hintSinceMs >= TEXT_STABLE_MS
    return if (early) minOf(base, TEXT_TRAILING_MS) else base
  }

  /** The trailing silence from duration and pauses only (no text hint). */
  val trailingSilenceMs: Long get() {
    val span = lastSpeechMs - (firstSpeechMs ?: lastSpeechMs)
    val base = when {
      span < MEDIUM_SPAN_MS -> SHORT_TRAILING_MS
      span < LONG_SPAN_MS -> MEDIUM_TRAILING_MS
      else -> LONG_TRAILING_MS
    }
    if (longestPauseMs < HESITATION_MS) return base
    return maxOf(base, minOf(longestPauseMs + PAUSE_MARGIN_MS, MAX_ADAPTIVE_MS))
  }

  /** Whether speech was confirmed, or a candidate is pending: manual send may keep that audio. */
  val hasSpeech: Boolean get() = firstSpeechMs != null || candidateStartMs != null

  fun update(elapsedMs: Long, speech: Boolean): State {
    when (state) {
      State.IDLE, State.SEND -> state = State.IDLE
      State.LISTENING -> listen(elapsedMs, speech)
      State.RECORDING -> {
        if (speech) {
          longestPauseMs = maxOf(longestPauseMs, elapsedMs - lastSpeechMs - FRAME_MS)
          lastSpeechMs = elapsedMs
        } else {
          val trailing = trailingSilenceMs(elapsedMs)
          if (elapsedMs - lastSpeechMs >= trailing) {
            state = State.SEND
            val base = trailingSilenceMs
            endedBy = when {
              trailing < base -> TextEffect.EARLY
              trailing > base -> TextEffect.LONGER
              else -> null
            }
          }
        }
      }
    }
    return state
  }

  private fun listen(elapsedMs: Long, speech: Boolean) {
    if (speech) {
      if (candidateStartMs == null) { candidateStartMs = elapsedMs; candidateVoicedMs = 0 }
      candidateVoicedMs += FRAME_MS
      candidateLastMs = elapsedMs
      if (candidateVoicedMs >= ONSET_VOICED_MS) {
        state = State.RECORDING
        firstSpeechMs = candidateStartMs
        lastSpeechMs = elapsedMs
      }
    } else if (candidateStartMs != null && elapsedMs - candidateLastMs >= ONSET_GAP_MS) {
      candidateStartMs = null
    }
    // A candidate in progress may finish confirming after the initial window.
    if (state == State.LISTENING && candidateStartMs == null && elapsedMs >= initialListenMs) state = State.IDLE
  }

  /** Manual send: needs detected speech, confirmed or still a candidate. */
  fun sendNow(): State {
    state = when (state) {
      State.RECORDING -> State.SEND
      State.LISTENING -> if (candidateStartMs != null) State.SEND else State.LISTENING
      State.SEND -> State.IDLE
      State.IDLE -> State.IDLE
    }
    return state
  }

  fun cancel() { state = State.IDLE }

  /** The [lastSpeechMs] the last speculation was started for, or null: one speculation per pause. */
  var speculatedSpeechMs: Long? = null
    private set

  /**
   * «Transcripción anticipada»: whether to transcribe the utterance now, during a pause, instead of after the whole
   * trailing silence. True once per pause, when recording, after [SPECULATE_AFTER_MS] of silence, for an utterance
   * shorter than [LONG_SPAN_MS]; a true answer records the pause, so asking again for it answers false. When the
   * voice resumes, [lastSpeechMs] moves on: the earlier speculation is stale ([speculationCurrent] is false) and the
   * next pause may start another one. Does not change when the recording ends.
   */
  fun shouldSpeculate(elapsedMs: Long): Boolean {
    if (state != State.RECORDING) return false
    if (elapsedMs - lastSpeechMs < SPECULATE_AFTER_MS) return false
    if (lastSpeechMs - (firstSpeechMs ?: lastSpeechMs) >= LONG_SPAN_MS) return false
    if (speculatedSpeechMs == lastSpeechMs) return false
    speculatedSpeechMs = lastSpeechMs
    return true
  }

  /** Whether the last speculation still covers the whole utterance: no speech since it started. */
  val speculationCurrent: Boolean get() = speculatedSpeechMs != null && speculatedSpeechMs == lastSpeechMs

  companion object {
    /** WebRTC VAD frame: 320 samples at 16 kHz. */
    const val FRAME_MS = 20L
    const val INITIAL_LISTEN_MS = 4_000L
    /** Voiced time that confirms an utterance: above clicks and knocks (≤ 120 ms runs), below a short word. */
    const val ONSET_VOICED_MS = 160L
    /** A candidate whose speech stops this long before confirming was noise. */
    const val ONSET_GAP_MS = 300L
    /** Audio kept before the first voiced frame: VAD onsets lag real speech by up to 460 ms when the voice is low. */
    const val PREROLL_MS = 500L
    const val MEDIUM_SPAN_MS = 4_000L
    const val LONG_SPAN_MS = 12_000L
    /** Covers natural gaps inside commands and 600 ms hesitations, measured up to 1040 ms after VAD. */
    const val SHORT_TRAILING_MS = 1_100L
    const val MEDIUM_TRAILING_MS = 1_600L
    const val LONG_TRAILING_MS = 2_400L
    const val HESITATION_MS = 600L
    const val PAUSE_MARGIN_MS = 400L
    const val MAX_ADAPTIVE_MS = 2_000L
    /**
     * Silence after which a speculative transcription starts. Below [SHORT_TRAILING_MS], so it runs during the wait
     * for the end of the utterance; above the 300–400 ms gaps between words, so it rarely starts mid-sentence.
     */
    const val SPECULATE_AFTER_MS = 450L
    /**
     * With a text hint: how long a final, recognized text must stay unchanged, and the trailing silence it allows. Above
     * the 300–400 ms gaps between words and the 600 ms hesitations ([HESITATION_MS]); see docs/VOICE-CAPTURE.md for
     * the replay on the traces.
     */
    const val TEXT_STABLE_MS = 300L
    const val TEXT_TRAILING_MS = 800L
    /** Hard limit of one recording. */
    const val MAX_RECORDING_MS = 300_000L
  }
}

/**
 * What Gemini Live heard of the utterance so far, for [VoiceSessionPolicy.textHint] (1.72.0): [text] (final plus
 * provisional), [final] when nothing provisional is pending, [recognized] when the local parser already reads [text]
 * as a whole order. A hint for the end of the recording only: it is never an order.
 */
data class TextEndpointHint(val text: String, val final: Boolean, val recognized: Boolean) {
  /**
   * Live closed the sentence with «.», «!» or «?». Without it a recognized order may still be the start of a longer
   * one («poné música» before «de Coldplay»): the replay of the traces cuts 600 ms pauses when that is ignored.
   */
  val closed: Boolean get() = text.trimEnd().lastOrNull()?.let { it == '.' || it == '!' || it == '?' } == true

  companion object {
    /**
     * Words a Spanish order does not end with: prepositions, articles, possessives, conjunctions and clitics before
     * their verb («poné una alarma para», «llamá a», «decile que», «no me»). Also a trailing comma.
     */
    private val UNFINISHED = setOf(
      "a", "al", "ante", "con", "de", "del", "desde", "en", "entre", "hacia", "hasta", "para", "por", "sin", "sobre", "tras",
      "el", "la", "los", "las", "un", "una", "unos", "unas", "mi", "mis", "tu", "tus", "su", "sus", "este", "esta",
      "y", "e", "o", "u", "ni", "pero", "que", "porque", "si", "cuando", "mientras",
      "me", "te", "se", "le", "les", "lo", "nos",
    )

    fun unfinished(text: String): Boolean {
      val trimmed = text.trim()
      if (trimmed.isEmpty()) return false
      if (trimmed.endsWith(",")) return true
      val last = trimmed.trimEnd('.', '!', '?', '…', '¡', '¿', ' ').substringAfterLast(' ').lowercase(java.util.Locale.ROOT)
      return last in UNFINISHED
    }
  }
}
