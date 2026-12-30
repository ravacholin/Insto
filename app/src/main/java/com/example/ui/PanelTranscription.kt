package com.example.ui

import android.app.Application
import com.example.data.AssistantPreferences
import com.example.data.LearnedPhraseStore
import com.example.phone.GeminiSettings
import com.example.phone.NetworkAccess
import com.example.phone.networkAccess
import com.example.speech.AudioTranscriber
import com.example.speech.GeminiLiveTranscriber
import com.example.speech.GroqKeyStore
import com.example.speech.GroqTranscriber
import com.example.speech.TranscriptionCircuitBreaker
import com.example.speech.VocabularyHintProvider
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Builds the single microphone, file and music transcription chain from the current preferences. */
internal class PanelTranscription(
  private val application: Application,
  private val audioDispatcher: CoroutineDispatcher,
  audioTranscriber: AudioTranscriber?,
  geminiTranscriber: AudioTranscriber?,
  liveTranscriber: GeminiLiveTranscriber?,
  transcriptionBreaker: TranscriptionCircuitBreaker,
  geminiTranscriptionBreaker: TranscriptionCircuitBreaker,
  learnedPhrases: LearnedPhraseStore,
  private val livePreferences: () -> AssistantPreferences,
  monotonicClock: () -> Long,
  status: (String) -> Unit,
) {
  val vocabularyHints = VocabularyHintProvider(application, learnedPhrases)
  private val remoteTranscriber = audioTranscriber ?: GroqTranscriber(
    { GroqKeyStore(application).readValue() }, prompt = vocabularyHints::cached,
    settings = { livePreferences().let { com.example.speech.GroqTranscriptionSettings.of(it.effectiveWhisperModel, it.groqLanguageAuto) } },
  )
  /**
   * 1.57.0: la segunda escucha de un pedido de música que quedó sin resolver: el mismo Groq, modelo, idioma y circuito,
   * solo con un prompt musical. Null cuando una prueba reemplazó al transcriptor (no se sube nada de verdad).
   */
  val musicRehearer: com.example.phone.MusicRehearer? = if (audioTranscriber != null) null else
    com.example.speech.MusicRehearTranscriber(
      { GroqKeyStore(application).readValue() },
      { livePreferences().let { com.example.speech.GroqTranscriptionSettings.of(it.effectiveWhisperModel, it.groqLanguageAuto) } },
      transcriptionBreaker,
      geminiEnabled = {
        livePreferences().effectiveTranscriptionProvider.usesGeminiFiles && geminiTranscriptionConfigured()
      },
      geminiKey = { GeminiSettings(application).readKey() },
      geminiSettings = { com.example.speech.GeminiTranscriptionSettings.of(livePreferences().groqLanguageAuto) },
      geminiBreaker = geminiTranscriptionBreaker,
    ).let { groq ->
      com.example.phone.MusicRehearer { file, prompt ->
        val started = monotonicClock()
        val result = groq.transcribe(file, prompt)
        com.example.phone.MusicRehearing(result.text, result.model, monotonicClock() - started, result.failure)
      }
    }
  /** The local recognizer used when Groq fails («Transcripción de respaldo»). A seam for tests. */
  internal var localTranscriber: com.example.speech.LocalTranscriber = com.example.speech.VoskLocalTranscriber(application)
  /** The phone's network now. A seam for tests. */
  internal var network: () -> NetworkAccess = { application.networkAccess() }
  /** Gemini is switched on with a usable key: Gemini Transcribe 1 can be called. A seam for tests. */
  internal var geminiTranscriptionConfigured: () -> Boolean = { GeminiSettings(application).isEnabled() }
  private val groqTranscription = com.example.speech.RemoteTranscriptionProvider(
    com.example.speech.TranscriptionSource.GROQ, remoteTranscriber, transcriptionBreaker,
    keyFingerprint = { GroqKeyStore(application).readValue()?.trim().orEmpty().hashCode() },
  )
  private val geminiTranscription: com.example.speech.RemoteTranscriptionProvider? =
    (geminiTranscriber ?: if (audioTranscriber != null) null else com.example.speech.GeminiTranscriber(
      { GeminiSettings(application).readKey() }, vocabularyHints::cachedTerms,
      { com.example.speech.GeminiTranscriptionSettings.of(livePreferences().groqLanguageAuto) },
    ))?.let { gemini ->
      com.example.speech.RemoteTranscriptionProvider(com.example.speech.TranscriptionSource.GEMINI, gemini,
        geminiTranscriptionBreaker,
        keyFingerprint = { GeminiSettings(application).readKey()?.trim().orEmpty().hashCode() },
        configured = { geminiTranscriptionConfigured() })
    }

  /**
   * The chosen chain (Ajustes → Voz e IA → Transcripción): Gemini Transcribe 1 then Groq Whisper (default), Groq alone,
   * or the phone alone; the local model after the remote ones only when Groq or the network fails, as before. With
   * Groq selected, the switch off or without the model it is exactly [remoteTranscriber]. See
   * docs/TRANSCRIPCION-GEMINI.md and docs/TRANSCRIPCION-RESPALDO.md.
   */
  val files = com.example.speech.FallbackAudioTranscriber(
    chain = {
      when (livePreferences().effectiveTranscriptionProvider) {
        // Gemini Live + Transcribe: the recording and every file take Gemini Transcribe 1's chain.
        com.example.speech.TranscriptionProvider.GEMINI_LIVE, com.example.speech.TranscriptionProvider.GEMINI ->
          listOfNotNull(geminiTranscription, groqTranscription)
        com.example.speech.TranscriptionProvider.GROQ -> listOf(groqTranscription)
        com.example.speech.TranscriptionProvider.LOCAL -> emptyList()
      }
    },
    localOnly = { livePreferences().effectiveTranscriptionProvider == com.example.speech.TranscriptionProvider.LOCAL },
    local = object : com.example.speech.LocalTranscriber {
      override fun isReady() = localTranscriber.isReady()
      // Decoding and recognition are CPU work: off the main thread.
      override suspend fun transcribe(file: java.io.File) = withContext(audioDispatcher) { localTranscriber.transcribe(file) }
    },
    enabled = { livePreferences().effectiveLocalFallback },
    network = { network() },
    clock = monotonicClock,
    onLocal = {
      // Discreet: the pill's status says which recognizer is listening.
      status("Reconocimiento local…")
    },
    onCircuitOpened = { com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.TRANSCRIPTION_CIRCUIT_OPENED) },
    // Discreet: the pill's status names the engine that took the recording over.
    onNextRemote = { source, _ -> status(VoiceRequestProcessor.transcribingWith(source)) },
  )
  /**
   * Gemini Transcribe Live 1 (docs/TRANSCRIPCION-GEMINI-LIVE.md): same key, vocabulary sources and languages as Transcribe 1;
   * its own circuit. Used only with «Gemini Live + Transcribe» chosen.
   */
  private val geminiLive: com.example.speech.GeminiLiveTranscriber? = liveTranscriber ?: if (audioTranscriber != null) null else
    com.example.speech.GeminiLiveTranscriber(
      key = { GeminiSettings(application).readKey() }, vocabulary = vocabularyHints::cachedLiveTerms,
      settings = { com.example.speech.GeminiTranscriptionSettings.of(livePreferences().groqLanguageAuto) },
      configured = { geminiTranscriptionConfigured() }, online = { network() != NetworkAccess.NONE }, clock = monotonicClock,
    )
  /** The panel's Live session, bound to the capture's generation; independent of other panel work. */
  val live = com.example.speech.LiveTranscriptionController(
    { geminiLive?.takeIf { livePreferences().effectiveTranscriptionProvider.streams } }, monotonicClock)
  /** [store]: where what is dictated is kept (1.113.0); read here, off the main thread, before the first dictation. */
  fun dictation(scope: CoroutineScope, capture: com.example.audio.FloatingAudioCapture, clock: () -> Long,
    store: com.example.speech.DictationStore): com.example.speech.DictationController {
    store.load()
    val rewriter = com.example.speech.DictationRewriter(
      { GeminiSettings(application).readKey() }, { GroqKeyStore(application).readValue() })
    return com.example.speech.DictationController(scope, capture, transcribe = files::transcribe, io = audioDispatcher,
      rewriter = rewriter::rewrite, destinations = DictationDestinationMemory(application),
      live = { scope -> geminiLive?.takeIf { livePreferences().effectiveTranscriptionProvider.streams }?.dictation(scope) }, clock = clock, store = store)
  }

  /** «Recordar cómo se escribe»: the word joins the person's vocabulary, used from the next request. */
  fun remember(word: String, viewModelScope: CoroutineScope, show: (String) -> Unit) {
    val app = application
    viewModelScope.launch {
      val added = withContext(audioDispatcher) { runCatching { com.example.speech.CustomVocabularyStore.of(app).add(word) }.getOrDefault(false) }
      if (added) {
        com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.VOCABULARY_ADDED)
        vocabularyHints.invalidate()
        vocabularyHints.refresh(viewModelScope, livePreferences())
      }
      val clean = com.example.speech.CustomVocabularyStore.clean(word) ?: word
      show(if (added) "Listo, recuerdo cómo se escribe «$clean»." else "«$clean» ya estaba en tu vocabulario.")
    }
  }

}
