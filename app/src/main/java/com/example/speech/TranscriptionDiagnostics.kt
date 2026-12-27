package com.example.speech

import com.example.phone.HealthCalls
import com.example.phone.HealthOutcome
import com.example.phone.LocalCounters
import com.example.phone.outcome
import java.io.File
import org.json.JSONObject

/**
 * Quality and latency of the Groq transcriptions, for observation and calibration only: nothing here accepts, rejects
 * or retries a request. Process-local aggregate, like [com.example.phone.GeminiDiagnostics]: never the text, the
 * prompt, the audio or the key. The day totals that must survive a restart go to [LocalCounters] (Centro de salud).
 *
 * The Whisper numbers are not probabilities of being right: `avg_logprob` is the mean log-probability of the decoded
 * tokens, `no_speech_prob` the model's estimate that the window held no speech, `compression_ratio` how repetitive the
 * text is. They are useful compared with each other on the same phone, not as absolute thresholds.
 *
 * Four different things are counted apart: answers Groq sent ([Snapshot.requests] minus errors), answers rejected
 * (empty or doubtful), early transcriptions discarded (the person kept talking, or the panel closed) and the texts
 * Insto really used, by where they came from ([Source]). Every entry point is wrapped by [safely] at its call site:
 * a failure here never touches the transcription.
 */
object TranscriptionDiagnostics {
  /** Where the text Insto handed to the router came from. */
  enum class Source(val label: String) {
    GROQ_TURBO("Groq Large V3 Turbo"), GROQ_LARGE_V3("Groq Large V3"), VOSK("Vosk (en el teléfono)"),
    GEMINI("Gemini Transcribe 1"), GEMINI_LIVE("Gemini Transcribe Live 1");

    companion object {
      fun of(model: GroqWhisperModel) = if (model == GroqWhisperModel.TURBO) GROQ_TURBO else GROQ_LARGE_V3
    }
  }

  /** Runs a diagnostics update; whatever it throws is dropped, so it can never reject a valid transcription. */
  internal inline fun safely(block: TranscriptionDiagnostics.() -> Unit) {
    try { block() } catch (_: Throwable) { }
  }

  /** What one `verbose_json` answer says about itself. Null fields: the answer did not carry them. */
  data class Quality(
    val segments: Int = 0,
    val audioSeconds: Double? = null,
    /** The lowest `avg_logprob` among the segments (the least sure window). */
    val minAvgLogprob: Double? = null,
    val maxNoSpeechProb: Double? = null,
    val maxCompressionRatio: Double? = null,
    /** The highest temperature Whisper used: above 0 means it had to retry the decoding of some window. */
    val maxTemperature: Double? = null,
    /** At least one segment is doubtful by [TranscriptionConfidence] (a whole doubtful answer is rejected there). */
    val someDoubtful: Boolean = false,
    /** The language Whisper reports, when it reports one (useful with automatic detection). */
    val language: String? = null,
  ) {
    companion object {
      fun of(response: JSONObject, segments: List<TranscriptionConfidence.Segment>): Quality = Quality(
        segments = segments.size,
        audioSeconds = response.number("duration") ?: segments.mapNotNull { it.end }.maxOrNull(),
        minAvgLogprob = segments.mapNotNull { it.avgLogprob }.minOrNull(),
        maxNoSpeechProb = segments.mapNotNull { it.noSpeechProb }.maxOrNull(),
        maxCompressionRatio = segments.mapNotNull { it.compressionRatio }.maxOrNull(),
        maxTemperature = segments.mapNotNull { it.temperature }.maxOrNull(),
        someDoubtful = segments.any { it.doubtful },
        language = response.optString("language").trim().takeIf { it.isNotEmpty() && it.length <= 20 },
      )

      private fun JSONObject.number(name: String): Double? =
        (opt(name) as? Number)?.toDouble()?.takeIf { !it.isNaN() && !it.isInfinite() }
    }
  }

  enum class Outcome { OK, EMPTY, DOUBTFUL, ERROR }

  data class ModelStats(val requests: Long = 0, val answered: Long = 0, val totalMillis: Long = 0) {
    /** Mean latency of the requests Groq answered (empty and doubtful answers included). */
    val meanMillis: Long? get() = if (answered == 0L) null else totalMillis / answered
  }

  data class Snapshot(
    val requests: Long = 0,
    val empty: Long = 0,
    val doubtful: Long = 0,
    /** Accepted, but with at least one doubtful segment: worth looking at when calibrating. */
    val acceptedWithDoubt: Long = 0,
    val errors: Long = 0,
    val byModel: Map<GroqWhisperModel, ModelStats> = emptyMap(),
    val lastModel: GroqWhisperModel? = null,
    val lastMillis: Long? = null,
    val lastPromptChars: Int = 0,
    val lastPromptTokens: Int = 0,
    val lastQuality: Quality? = null,
    val lastError: String? = null,
    /** Early transcriptions whose answer was not used: discarded or failed. They are also in [requests]. */
    val speculationsDiscarded: Long = 0,
    /** Texts Insto handed to the router, by origin: the only count of «what was actually used». */
    val used: Map<Source, Long> = emptyMap(),
    val lastUsed: Source? = null,
    /** Gemini Transcribe 1's own requests (counted apart: the fields above stay Groq's, as before). */
    val gemini: GeminiStats = GeminiStats(),
    /** The chain, by provider: what each one did for the final recordings (never early transcriptions). */
    val providers: Map<TranscriptionSource, ProviderStats> = emptyMap(),
    /** The last provider that answered a final recording, and why the one before it did not (if any). */
    val lastProvider: TranscriptionSource? = null,
    val lastFallback: String? = null,
    val lastProviderMillis: Long? = null,
    /** Gemini Transcribe Live 1's sessions (docs/TRANSCRIPCION-GEMINI-LIVE.md). */
    val live: LiveStats = LiveStats(),
  ) {
    /** Groq answered (accepted, empty or doubtful), counting early transcriptions. */
    val received: Long get() = requests - errors
    /** Groq answered but the answer was rejected (empty, or doubtful by [TranscriptionConfidence]). */
    val rejected: Long get() = empty + doubtful
  }

  /** Gemini Transcribe 1 requests: answered (with text or empty), failed, and their latency. */
  data class GeminiStats(
    val requests: Long = 0,
    val answered: Long = 0,
    val empty: Long = 0,
    val errors: Long = 0,
    val totalMillis: Long = 0,
    val lastMillis: Long? = null,
    val lastError: String? = null,
    val lastVocabularyTerms: Int = 0,
  ) {
    val meanMillis: Long? get() = if (answered == 0L) null else totalMillis / answered
  }

  /**
   * Gemini Transcribe Live 1: sessions opened, final texts, empty finals, cancelled, and each kind of failure that sent
   * the recording to the chain; and the three latencies: connection (microphone → `setupComplete`), first partial
   * (first audio → first text) and final (end of speech → final text). Durations and counts only.
   */
  data class LiveStats(
    val sessions: Long = 0,
    val finals: Long = 0,
    val empty: Long = 0,
    val cancelled: Long = 0,
    val skipped: Long = 0,
    val disconnects: Long = 0,
    val quotas: Long = 0,
    val timeouts: Long = 0,
    val otherFailures: Long = 0,
    val connects: Long = 0,
    val connectTotalMillis: Long = 0,
    val partials: Long = 0,
    val firstPartialTotalMillis: Long = 0,
    val speechToFinalCount: Long = 0,
    val speechToFinalTotalMillis: Long = 0,
    val lastConnectMillis: Long? = null,
    val lastFirstPartialMillis: Long? = null,
    val lastSpeechToFinalMillis: Long? = null,
    val lastFailure: String? = null,
  ) {
    /** Sessions that ended in a failure and handed the recording to the chain. */
    val fallbacks: Long get() = disconnects + quotas + timeouts + otherFailures
    val meanConnectMillis: Long? get() = if (connects == 0L) null else connectTotalMillis / connects
    val meanFirstPartialMillis: Long? get() = if (partials == 0L) null else firstPartialTotalMillis / partials
    val meanSpeechToFinalMillis: Long? get() = if (speechToFinalCount == 0L) null else speechToFinalTotalMillis / speechToFinalCount
    /** Finals (with text or empty) over the sessions that reached an end other than a cancellation or a skip. */
    val successPercent: Long? get() {
      val ended = finals + empty + fallbacks
      return if (ended == 0L) null else (finals + empty) * 100 / ended
    }
  }

  /** One provider in the chain: [answered] gave the text used; [failed] and [skipped] passed the audio on. */
  data class ProviderStats(
    val answered: Long = 0,
    val failed: Long = 0,
    val skipped: Long = 0,
    val totalMillis: Long = 0,
  ) {
    val attempts: Long get() = answered + failed
    val meanMillis: Long? get() = if (answered == 0L) null else totalMillis / answered
    /** Share of the calls made to this provider that gave the text, 0..100; null before the first call. */
    val successPercent: Long? get() = if (attempts == 0L) null else answered * 100 / attempts
  }

  @Volatile private var current = Snapshot()
  fun snapshot(): Snapshot = current

  @Synchronized fun reset() {
    current = Snapshot()
    acceptedModels.clear()
  }

  /** Who accepted the last answers, by recording path, so [used] can tell Gemini, Turbo and Large V3 apart for sure. */
  private val acceptedModels = object : LinkedHashMap<String, Source>() {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Source>?) = size > 8
  }

  /** Groq accepted the transcription of [file] with [model]. */
  @Synchronized internal fun accepted(file: File, model: GroqWhisperModel) { acceptedModels[file.path] = Source.of(model) }

  /** The remote provider recorded as having accepted [file] (an early transcription included); null when unknown. */
  @Synchronized internal fun sourceOf(file: File): TranscriptionSource? = when (acceptedModels[file.path]) {
    Source.GEMINI -> TranscriptionSource.GEMINI
    Source.GEMINI_LIVE -> TranscriptionSource.GEMINI_LIVE
    Source.GROQ_TURBO, Source.GROQ_LARGE_V3 -> TranscriptionSource.GROQ
    else -> null
  }

  /** [source] accepted the transcription of [file]. */
  @Synchronized internal fun acceptedBy(file: File, source: Source) { acceptedModels[file.path] = source }

  /**
   * Insto handed to the router the text transcribed from [file]: by Vosk when [local], else by the remote model that
   * accepted it. Unknown (no accepted answer recorded for that file): not counted, never guessed.
   */
  @Synchronized internal fun used(file: File, local: Boolean) {
    val source = if (local) Source.VOSK else acceptedModels[file.path] ?: return
    current = current.copy(used = current.used + (source to (current.used[source] ?: 0L) + 1), lastUsed = source)
  }

  /** An early transcription that will not be used. */
  @Synchronized internal fun speculationDiscarded() {
    current = current.copy(speculationsDiscarded = current.speculationsDiscarded + 1)
  }

  /** One Groq request that got an answer ([Outcome.OK], [Outcome.EMPTY] or [Outcome.DOUBTFUL]). */
  @Synchronized internal fun answered(model: GroqWhisperModel, millis: Long, prompt: String?, quality: Quality?, outcome: Outcome) {
    val stats = current.byModel[model] ?: ModelStats()
    current = current.copy(
      requests = current.requests + 1,
      empty = current.empty + if (outcome == Outcome.EMPTY) 1 else 0,
      doubtful = current.doubtful + if (outcome == Outcome.DOUBTFUL) 1 else 0,
      acceptedWithDoubt = current.acceptedWithDoubt + if (outcome == Outcome.OK && quality?.someDoubtful == true) 1 else 0,
      byModel = current.byModel + (model to stats.copy(stats.requests + 1, stats.answered + 1, stats.totalMillis + millis)),
      lastModel = model, lastMillis = millis,
      lastPromptChars = prompt?.length ?: 0, lastPromptTokens = prompt?.let(VocabularyHints::estimateTokens) ?: 0,
      lastQuality = quality, lastError = null,
    )
    LocalCounters.add(if (model == GroqWhisperModel.TURBO) LocalCounters.Key.TRANSCRIPTION_GROQ_TURBO
      else LocalCounters.Key.TRANSCRIPTION_GROQ_V3)
    when (outcome) {
      Outcome.EMPTY -> LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_GROQ_EMPTY)
      Outcome.OK -> if (quality?.someDoubtful == true) LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_GROQ_SOME_DOUBT)
      else -> Unit // DOUBTFUL is counted where the panel handles it (TRANSCRIPTION_DOUBTFUL).
    }
  }

  /** A request that Groq or the network did not answer; [kind] is a class name, never the provider's body. */
  @Synchronized internal fun failed(model: GroqWhisperModel, prompt: String?, kind: String) {
    val stats = current.byModel[model] ?: ModelStats()
    current = current.copy(
      requests = current.requests + 1, errors = current.errors + 1,
      byModel = current.byModel + (model to stats.copy(requests = stats.requests + 1)),
      lastModel = model, lastMillis = null,
      lastPromptChars = prompt?.length ?: 0, lastPromptTokens = prompt?.let(VocabularyHints::estimateTokens) ?: 0,
      lastQuality = null, lastError = kind,
    )
    LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_GROQ_ERROR)
  }

  /** One Gemini Transcribe 1 request answered: with a text, or [empty] (heard nothing). Counts and latency only. */
  @Synchronized internal fun geminiAnswered(millis: Long, vocabularyTerms: Int, empty: Boolean) {
    val g = current.gemini
    current = current.copy(gemini = g.copy(requests = g.requests + 1, answered = g.answered + 1,
      empty = g.empty + if (empty) 1 else 0, totalMillis = g.totalMillis + millis, lastMillis = millis, lastError = null,
      lastVocabularyTerms = vocabularyTerms))
    LocalCounters.add(if (empty) LocalCounters.Key.TRANSCRIPTION_GEMINI_EMPTY else LocalCounters.Key.TRANSCRIPTION_GEMINI)
  }

  /** A Gemini Transcribe 1 request that failed; [kind] is a class name or an HTTP status, never a body. */
  @Synchronized internal fun geminiFailed(kind: String) {
    val g = current.gemini
    current = current.copy(gemini = g.copy(requests = g.requests + 1, errors = g.errors + 1, lastMillis = null, lastError = kind))
    LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_GEMINI_ERROR)
  }

  /** A Live session started connecting with the microphone. */
  @Synchronized internal fun liveStarted() {
    current = current.copy(live = current.live.copy(sessions = current.live.sessions + 1))
  }

  /** How a Live session ended, with its latencies; [speechToFinalMillis] from the end of speech to the final text. */
  @Synchronized internal fun liveEnded(outcome: LiveOutcome, speechToFinalMillis: Long?) {
    var l = current.live
    val t = outcome.timings
    t.connectMillis?.let { l = l.copy(connects = l.connects + 1, connectTotalMillis = l.connectTotalMillis + it, lastConnectMillis = it) }
    t.firstPartialMillis?.let { l = l.copy(partials = l.partials + 1, firstPartialTotalMillis = l.firstPartialTotalMillis + it, lastFirstPartialMillis = it) }
    speechToFinalMillis?.let {
      l = l.copy(speechToFinalCount = l.speechToFinalCount + 1, speechToFinalTotalMillis = l.speechToFinalTotalMillis + it,
        lastSpeechToFinalMillis = it)
    }
    l = when (outcome) {
      is LiveOutcome.Text -> l.copy(finals = l.finals + 1, lastFailure = null)
      is LiveOutcome.Empty -> l.copy(empty = l.empty + 1, lastFailure = null)
      is LiveOutcome.Cancelled -> l.copy(cancelled = l.cancelled + 1)
      is LiveOutcome.Failed -> when (outcome.failure) {
        LiveFailure.NO_KEY, LiveFailure.OFFLINE -> l.copy(skipped = l.skipped + 1)
        LiveFailure.DISCONNECTED, LiveFailure.OVERFLOW -> l.copy(disconnects = l.disconnects + 1, lastFailure = outcome.failure.id)
        LiveFailure.QUOTA -> l.copy(quotas = l.quotas + 1, lastFailure = outcome.failure.id)
        LiveFailure.CONNECT_TIMEOUT, LiveFailure.FINAL_TIMEOUT -> l.copy(timeouts = l.timeouts + 1, lastFailure = outcome.failure.id)
        else -> l.copy(otherFailures = l.otherFailures + 1, lastFailure = outcome.failure.id)
      }
    }
    current = current.copy(live = l)
    when (outcome) {
      is LiveOutcome.Text -> LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LIVE)
      is LiveOutcome.Empty -> LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LIVE_EMPTY)
      is LiveOutcome.Failed -> when (outcome.failure) {
        LiveFailure.NO_KEY, LiveFailure.OFFLINE -> Unit
        LiveFailure.DISCONNECTED, LiveFailure.OVERFLOW -> {
          LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LIVE_DISCONNECT)
          LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LIVE_FALLBACK)
        }
        LiveFailure.QUOTA -> {
          LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LIVE_QUOTA)
          LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LIVE_FALLBACK)
        }
        else -> LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_LIVE_FALLBACK)
      }
      is LiveOutcome.Cancelled -> Unit
    }
  }

  /** The model of each engine that answers a final recording, for the statistics by provider and model. */
  private fun call(source: TranscriptionSource, outcome: HealthOutcome, millis: Long?) = when (source) {
    TranscriptionSource.GEMINI -> HealthCalls.report("transcription", "gemini", GeminiTranscriber.MODEL, outcome, millis)
    TranscriptionSource.GEMINI_LIVE -> HealthCalls.report("live", "gemini", GeminiLiveProtocol.MODEL, outcome, millis)
    TranscriptionSource.GROQ -> HealthCalls.report("transcription", "groq", current.lastModel?.id ?: "whisper", outcome, millis)
    TranscriptionSource.LOCAL -> Unit
  }

  /**
   * The chain's outcome for one final recording: [answered] gave the text after [millis] (null: none did), after the
   * [attempts] that failed or were skipped. Feeds «Calidad y latencia» and the Centro de salud's day totals.
   */
  @Synchronized internal fun chain(answered: TranscriptionSource?, millis: Long?, attempts: List<RemoteAttempt>) {
    for (attempt in attempts) attempt.failure?.let { error ->
      call(attempt.source, if (error.doubtful) HealthOutcome.SEMANTIC else error.healthCode.outcome ?: HealthOutcome.TECHNICAL, attempt.millis)
    }
    answered?.let { call(it, HealthOutcome.VERIFIED, millis) }
    var providers = current.providers
    fun update(source: TranscriptionSource, change: (ProviderStats) -> ProviderStats) {
      providers = providers + (source to change(providers[source] ?: ProviderStats()))
    }
    for (attempt in attempts) {
      if (attempt.failure != null) update(attempt.source) { it.copy(failed = it.failed + 1) }
      else update(attempt.source) { it.copy(skipped = it.skipped + 1) }
    }
    if (answered != null) update(answered) { it.copy(answered = it.answered + 1, totalMillis = it.totalMillis + (millis ?: 0)) }
    current = current.copy(providers = providers, lastProvider = answered ?: current.lastProvider,
      lastFallback = attempts.lastOrNull()?.let { "${it.source.label}: ${it.reason.id}" },
      lastProviderMillis = if (answered != null) millis else current.lastProviderMillis)
    if (answered == TranscriptionSource.GROQ &&
      attempts.any { it.source == TranscriptionSource.GEMINI || it.source == TranscriptionSource.GEMINI_LIVE && it.failure != null })
      LocalCounters.add(LocalCounters.Key.TRANSCRIPTION_GROQ_AFTER_GEMINI)
  }
}
