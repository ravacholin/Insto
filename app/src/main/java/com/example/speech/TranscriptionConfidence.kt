package com.example.speech

import org.json.JSONArray
import org.json.JSONObject

/**
 * Whether a Whisper transcription looks invented (typically on silence, noise or music) rather than heard. Uses only
 * the per-segment metadata of `verbose_json`, never the text: there is no list of «typical hallucination» phrases.
 *
 * A segment is doubtful as silence when [NO_SPEECH_PROB] and [AVG_LOGPROB] both say so, or doubtful as a repetition
 * when [COMPRESSION_RATIO] says so. A transcription is rejected only when every segment is doubtful; one sound
 * segment accepts it. Missing metadata never rejects: without segments, or without a field, the text is accepted
 * as before. The thresholds are Whisper's standard ones (see docs/VOICE-CAPTURE.md) and live only here.
 */
object TranscriptionConfidence {
  /** Whisper's `no_speech_threshold`: above it, the model thinks the window holds no speech… */
  const val NO_SPEECH_PROB = 0.6
  /** …and Whisper's `logprob_threshold`: below it, the decoded text itself is unlikely. Both are needed. */
  const val AVG_LOGPROB = -1.0
  /** Whisper's `compression_ratio_threshold`: above it, the text repeats itself (a loop of the decoder). */
  const val COMPRESSION_RATIO = 2.4

  data class Segment(
    val start: Double? = null,
    val end: Double? = null,
    val noSpeechProb: Double? = null,
    val avgLogprob: Double? = null,
    val compressionRatio: Double? = null,
    /** The decoding temperature Whisper ended up using for this window (it raises it from 0 when decoding fails). */
    val temperature: Double? = null,
  ) {
    val doubtfulSilence: Boolean
      get() = noSpeechProb != null && avgLogprob != null && noSpeechProb > NO_SPEECH_PROB && avgLogprob < AVG_LOGPROB
    val doubtfulRepetition: Boolean get() = compressionRatio != null && compressionRatio > COMPRESSION_RATIO
    val doubtful: Boolean get() = doubtfulSilence || doubtfulRepetition
  }

  /** The segments of a `verbose_json` response; empty when the response has none or they cannot be read. */
  fun segments(response: JSONObject): List<Segment> {
    val array = response.opt("segments") as? JSONArray ?: return emptyList()
    return (0 until array.length()).mapNotNull { index ->
      val item = array.opt(index) as? JSONObject ?: return@mapNotNull null
      Segment(item.number("start"), item.number("end"), item.number("no_speech_prob"), item.number("avg_logprob"),
        item.number("compression_ratio"), item.number("temperature"))
    }
  }

  /** True only when there is at least one segment and all of them are doubtful. */
  fun rejects(segments: List<Segment>): Boolean = segments.isNotEmpty() && segments.all { it.doubtful }

  private fun JSONObject.number(name: String): Double? =
    (opt(name) as? Number)?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() }
}
