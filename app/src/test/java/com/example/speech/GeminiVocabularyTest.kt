package com.example.speech

import com.example.phone.FakeHttp
import com.example.phone.MusicRehearPrompt
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Gemini's vocabulary (same sources as Whisper's prompt, without its limits) and the music second hearing. */
class GeminiVocabularyTest {
  private val audio = File.createTempFile("music-audio", ".m4a").apply { writeBytes(byteArrayOf(1, 2, 3)) }

  @After fun clean() {
    audio.delete()
    TranscriptionDiagnostics.reset()
    com.example.phone.LocalCounters.drain()
  }

  @Test fun keepsThePromptsPriorityWithoutItsSixHundredCharactersOrTwelveMusicNames() {
    val music = List(50) { "Artista número uno $it" }
    val apps = List(60) { "Aplicación con nombre largo $it" }
    val terms = VocabularyHints.geminiVocabulary(routines = listOf("Arranque"), places = listOf("casa"),
      learnedPhrases = listOf("abrí el reproductor"), apps = apps, contacts = listOf("Inés"), includeContacts = true,
      custom = listOf("Ñandú"), music = music)
    assertEquals(listOf("Instinct", "WhatsApp", "Spotify", "YouTube", "linterna", "cronómetro", "temporizador", "alarma",
      "No molestar", "Ñandú"), terms.take(10))
    assertEquals("Every music name, not 12", music, terms.subList(10, 60))
    assertTrue("Far beyond Whisper's 600 characters", terms.sumOf { it.length } > 2_000)
    assertEquals(listOf("Arranque", "casa", "abrí el reproductor"), terms.subList(60, 63))
    assertEquals("Inés", terms.last())
    val whisper = VocabularyHints.build(apps = apps, music = music)!!
    assertTrue(whisper.length <= 600)
  }

  @Test fun liveGetsThePersonsOwnNamesFirstAndAShorterListFromTheSameSources() {
    val music = List(250) { "Artista $it" }
    val apps = List(600) { "Aplicación $it" }
    val terms = VocabularyHints.liveVocabulary(routines = listOf("Arranque"), places = listOf("casa"),
      learnedPhrases = listOf("abrí el reproductor"), apps = apps, contacts = listOf("Inés"), includeContacts = true,
      custom = listOf("Ñandú"), music = music)
    assertEquals(VocabularyHints.LIVE_MAX_TERMS, terms.size)
    // Fixed words, the dictionary, the contact, routines, places and phrases never fall off the list.
    assertEquals(listOf("Ñandú", "Inés", "Arranque", "casa", "abrí el reproductor"), terms.subList(9, 14))
    // Then up to 200 music names, then the apps until the limit: the apps' tail is what is cut.
    assertEquals(music.take(VocabularyHints.GEMINI_MUSIC_TERMS), terms.subList(14, 14 + VocabularyHints.GEMINI_MUSIC_TERMS))
    assertEquals(apps.take(VocabularyHints.LIVE_MAX_TERMS - 14 - VocabularyHints.GEMINI_MUSIC_TERMS),
      terms.drop(14 + VocabularyHints.GEMINI_MUSIC_TERMS))
    // Contacts only when allowed; the same cleaning as Transcribe 1 (no phone numbers, no repeats).
    val private = VocabularyHints.liveVocabulary(contacts = listOf("Inés"), routines = listOf("Café", "CAFE!", "llamá al 1155667788"),
      fixedTerms = emptyList())
    assertEquals(listOf("Café"), private)
    // Transcribe 1 keeps its own list.
    assertEquals(VocabularyHints.GEMINI_MAX_TERMS, VocabularyHints.geminiVocabulary(music = music, apps = apps + List(400) { "Otra $it" }).size)
  }

  @Test fun cleansLikeThePromptAndStopsAtTheDocumentedLimits() {
    val terms = VocabularyHints.geminiVocabulary(routines = listOf("Café", "CAFE!", "llamá al 1155667788", "  ",
      "línea\u0000rota", "x".repeat(VocabularyHints.GEMINI_TERM_CHARS + 1)), fixedTerms = emptyList())
    assertEquals(listOf("Café", "línea rota"), terms)
    val many = VocabularyHints.geminiVocabulary(apps = List(2_000) { "app $it" })
    assertEquals(VocabularyHints.GEMINI_MAX_TERMS, many.size)
    assertFalse(VocabularyHints.geminiVocabulary(contacts = listOf("Inés")).contains("Inés"))
  }

  @Test fun musicNamesForGeminiPutConfirmedFirstAndKeepUpToTwoHundred() {
    val top = List(300) { "Top $it" }
    val terms = VocabularyHints.geminiMusicTerms(listOf("Soda Stereo", "soda stéreo"), listOf("Soda Stereo") + top)
    assertEquals("Soda Stereo", terms.first())
    assertEquals(VocabularyHints.GEMINI_MUSIC_TERMS, terms.size)
    assertEquals(1, terms.count { it.equals("Soda Stereo", ignoreCase = true) })
  }

  @Test fun theMusicPromptsNamesRoundTrip() {
    val prompt = MusicRehearPrompt.build(listOf(MusicRehearPrompt.Reference("Los Abuelos de la Nada", 0.9),
      MusicRehearPrompt.Reference("Charly García", 0.8)))!!
    assertEquals(listOf("Los Abuelos de la Nada", "Charly García"), MusicRehearPrompt.names(prompt))
    assertTrue(MusicRehearPrompt.names("otra cosa").isEmpty())
  }

  private fun interaction(text: String) = """{"status":"completed","steps":[{"type":"model_output","content":[{"type":"text","text":"$text"}]}]}"""

  @Test fun theMusicSecondHearingUsesGeminiWithTheNamesAsVocabulary() = runBlocking {
    val gemini = FakeHttp.json(200, interaction("poné Charly García"))
    val groq = FakeHttp.json(200, """{"text":"poné charli garcía"}""")
    val rehear = MusicRehearTranscriber({ "groq" }, { GroqTranscriptionSettings() }, TranscriptionCircuitBreaker(), groq,
      geminiEnabled = { true }, geminiKey = { "gemini" }, geminiBreaker = TranscriptionCircuitBreaker(), geminiTransport = gemini)
    val prompt = MusicRehearPrompt.build(listOf(MusicRehearPrompt.Reference("Charly García", 0.9)))!!
    val result = rehear.transcribe(audio, prompt)
    assertEquals("poné Charly García", result.text)
    assertEquals(GeminiTranscriber.MODEL, result.model)
    assertTrue(groq.exchanges.isEmpty())
    val vocabulary = JSONObject(gemini.last.bodyText()).getJSONObject("generation_config")
      .getJSONObject("transcription_config").getJSONArray("custom_vocabulary")
    assertEquals("Charly García", vocabulary.getString(0))
    assertEquals("Not a general transcription", 0, TranscriptionDiagnostics.snapshot().gemini.requests)
  }

  @Test fun aFailingGeminiLeavesTheSecondHearingToGroqAndADoubtfulOneDoesNot() = runBlocking {
    val prompt = MusicRehearPrompt.build(listOf(MusicRehearPrompt.Reference("Fito Páez", 0.9)))!!
    val groq = FakeHttp.json(200, """{"text":"poné Fito Páez"}""")
    val failing = MusicRehearTranscriber({ "groq" }, { GroqTranscriptionSettings() }, TranscriptionCircuitBreaker(), groq,
      geminiEnabled = { true }, geminiKey = { "gemini" }, geminiBreaker = TranscriptionCircuitBreaker(),
      geminiTransport = FakeHttp.json(503, "{}"))
    assertEquals("poné Fito Páez", failing.transcribe(audio, prompt).text)
    assertEquals(1, groq.exchanges.size)

    val silentGroq = FakeHttp.json(200, """{"text":"inventado"}""")
    val doubtful = MusicRehearTranscriber({ "groq" }, { GroqTranscriptionSettings() }, TranscriptionCircuitBreaker(), silentGroq,
      geminiEnabled = { true }, geminiKey = { "gemini" }, geminiBreaker = TranscriptionCircuitBreaker(),
      geminiTransport = FakeHttp.json(200, interaction("")))
    val result = doubtful.transcribe(audio, prompt)
    assertNull(result.text)
    assertEquals("dudosa", result.failure)
    assertTrue(silentGroq.exchanges.isEmpty())

    val off = MusicRehearTranscriber({ "groq" }, { GroqTranscriptionSettings() }, TranscriptionCircuitBreaker(), groq,
      geminiEnabled = { false }, geminiKey = { "gemini" }, geminiTransport = FakeHttp.json(200, interaction("x")))
    assertEquals("Groq selected: exactly Groq", "poné Fito Páez", off.transcribe(audio, prompt).text)
  }
}
