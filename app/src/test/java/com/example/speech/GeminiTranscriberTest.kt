package com.example.speech

import com.example.phone.FakeHttp
import com.example.phone.HealthCode
import com.example.phone.ProviderHttp
import java.io.File
import java.util.Base64
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/** Gemini Transcribe 1 against a fake transport: the request it sends and how each answer is read. No network. */
class GeminiTranscriberTest {
  private val audio = File.createTempFile("gemini-audio", ".m4a")

  @After fun clean() {
    audio.delete()
    TranscriptionDiagnostics.reset()
    com.example.phone.LocalCounters.drain()
  }

  private fun completed(text: String) = FakeHttp.json(200, JSONObject().put("id", "v1_x").put("status", "completed")
    .put("steps", org.json.JSONArray().put(JSONObject().put("type", "model_output")
      .put("content", org.json.JSONArray().put(JSONObject().put("type", "text").put("text", text))))).toString())

  private fun failure(transcriber: GeminiTranscriber): TranscriptionException =
    runCatching { runBlocking { transcriber.transcribe(audio) } }.exceptionOrNull() as TranscriptionException

  @Test fun sendsTheRecordingInlineInVerbatimModeWithTheVocabularyAndTheKeyInAHeader() = runBlocking {
    // Not a multiple of 3 and larger than one encoding chunk: padding only at the very end.
    val bytes = ByteArray(3 * 16 * 1024 + 7) { (it * 31).toByte() }
    audio.writeBytes(bytes)
    val http = completed("No pongas la alarma a las 7, poné el temporizador de Coldplay")
    val terms = listOf("Instinct", "Coldplay", "Mercedes Sosa")
    val text = GeminiTranscriber({ " gemini-key " }, { terms }, transport = http).transcribe(audio)
    assertEquals("No pongas la alarma a las 7, poné el temporizador de Coldplay", text)
    val exchange = http.last
    assertEquals("https://generativelanguage.googleapis.com/v1beta/interactions", exchange.url)
    assertEquals("POST", exchange.request.method)
    assertEquals("gemini-key", exchange.header("x-goog-api-key"))
    assertNull("Never a Bearer token or the key in the URL", exchange.header("Authorization"))
    assertFalse(exchange.url.contains("key="))
    assertEquals(exchange.body.size.toLong(), exchange.request.body!!.contentLength())
    val json = JSONObject(exchange.bodyText())
    assertEquals("gemini-transcribe-1", json.getString("model"))
    val input = json.getJSONArray("input").getJSONObject(0)
    assertEquals("audio", input.getString("type"))
    assertEquals("audio/m4a", input.getString("mime_type"))
    assertArrayEquals(bytes, Base64.getDecoder().decode(input.getString("data")))
    val config = json.getJSONObject("generation_config").getJSONObject("transcription_config")
    assertEquals("verbatim", config.getJSONObject("mode").getString("type"))
    assertEquals(listOf("es", "en"), (0 until 2).map { config.getJSONArray("language_codes").getString(it) })
    assertEquals(terms, (0 until 3).map { config.getJSONArray("custom_vocabulary").getString(it) })
  }

  @Test fun automaticLanguageAndNoVocabularyLeaveThoseFieldsOut() = runBlocking {
    audio.writeBytes(byteArrayOf(1, 2, 3))
    val http = completed("open Spotify")
    GeminiTranscriber({ "k" }, settings = { GeminiTranscriptionSettings.of(autoLanguage = true) }, transport = http).transcribe(audio)
    val config = JSONObject(http.last.bodyText()).getJSONObject("generation_config").getJSONObject("transcription_config")
    assertFalse(config.has("language_codes"))
    assertFalse(config.has("custom_vocabulary"))
  }

  @Test fun theVocabularyNeverExceedsTheDocumentedThousandTerms() = runBlocking {
    audio.writeBytes(byteArrayOf(1))
    val http = completed("ok")
    GeminiTranscriber({ "k" }, { List(1_500) { "término $it" } }, transport = http).transcribe(audio)
    val config = JSONObject(http.last.bodyText()).getJSONObject("generation_config").getJSONObject("transcription_config")
    assertEquals(VocabularyHints.GEMINI_MAX_TERMS, config.getJSONArray("custom_vocabulary").length())
  }

  @Test fun readsTheTextOfTheModelOutputStepsAndTheOutputsShape() {
    val steps = """{"status":"completed","steps":[{"type":"user_input","content":[{"type":"text","text":"x"}]},
      {"type":"model_output","content":[{"type":"text","text":"Hello world","annotations":[{"type":"word_info"}]}]}]}"""
    assertEquals("Hello world", GeminiTranscriber.parseText(steps.toByteArray()))
    assertEquals("hola", GeminiTranscriber.parseText("""{"outputs":[{"type":"text","text":"hola"}]}""".toByteArray()))
    assertEquals("", GeminiTranscriber.parseText("""{"status":"completed","steps":[{"type":"model_output","content":[{"type":"text","text":"  "}]}]}""".toByteArray()))
    assertNull("Not finished", GeminiTranscriber.parseText("""{"status":"in_progress","steps":[]}""".toByteArray()))
    assertNull(GeminiTranscriber.parseText("""{"status":"completed","steps":[]}""".toByteArray()))
    assertNull(GeminiTranscriber.parseText("no es json".toByteArray()))
  }

  @Test fun silenceIsADoubtfulAnswerNeverAFailure() {
    audio.writeBytes(byteArrayOf(1))
    val error = failure(GeminiTranscriber({ "k" }, transport = completed("   ")))
    assertTrue(error.doubtful)
    assertFalse("A doubtful answer never goes to Groq", TranscriptionFallbackPolicy.eligibleForNextRemote(error))
  }

  @Test fun aMissingKeyIsAnAuthFailureWithoutAnyCall() {
    audio.writeBytes(byteArrayOf(1))
    val http = completed("x")
    val error = failure(GeminiTranscriber({ "  " }, transport = http))
    assertEquals(ProviderHttp.FailureKind.AUTH, error.failureKind)
    assertEquals(HealthCode.CREDENTIAL_MISSING, error.healthCode)
    assertFalse("Gemini's key problem never asks for Groq's key", error.needsKey)
    assertTrue(http.exchanges.isEmpty())
  }

  @Test fun quotaReadsRetryInfoAndADailyQuotaPausesForAnHour() {
    audio.writeBytes(byteArrayOf(1))
    val retry = """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","details":[
      {"@type":"type.googleapis.com/google.rpc.RetryInfo","retryDelay":"37s"}]}}"""
    val perMinute = failure(GeminiTranscriber({ "k" }, transport = FakeHttp.json(429, retry)))
    assertEquals(ProviderHttp.FailureKind.QUOTA, perMinute.failureKind)
    assertEquals(37_000L, perMinute.retryAfterMillis)
    val daily = """{"error":{"code":429,"status":"RESOURCE_EXHAUSTED","details":[
      {"@type":"type.googleapis.com/google.rpc.QuotaFailure","violations":[{"quotaId":"GenerateRequestsPerDayPerProjectPerModel-FreeTier"}]}]}}"""
    val perDay = failure(GeminiTranscriber({ "k" }, transport = FakeHttp.json(429, daily)))
    assertEquals(HealthCode.QUOTA, perDay.healthCode)
    assertEquals(GeminiTranscriber.DAILY_QUOTA_MILLIS, perDay.retryAfterMillis)
  }

  @Test fun statusesMapToTheKindTheChainDecidesOn() {
    audio.writeBytes(byteArrayOf(1))
    fun kind(code: Int, body: String = "{}") = failure(GeminiTranscriber({ "k" }, transport = FakeHttp.json(code, body))).failureKind
    assertEquals(ProviderHttp.FailureKind.AUTH, kind(403))
    assertEquals(ProviderHttp.FailureKind.AUTH, kind(400,
      """{"error":{"status":"INVALID_ARGUMENT","details":[{"reason":"API_KEY_INVALID"}]}}"""))
    assertEquals(ProviderHttp.FailureKind.UNAVAILABLE, kind(400, """{"error":{"status":"FAILED_PRECONDITION"}}"""))
    assertEquals("A model this key cannot reach", ProviderHttp.FailureKind.UNAVAILABLE, kind(404))
    assertEquals(ProviderHttp.FailureKind.SERVER, kind(500))
    assertEquals(ProviderHttp.FailureKind.INVALID_REQUEST, kind(400, """{"error":{"status":"INVALID_ARGUMENT"}}"""))
    assertEquals(ProviderHttp.FailureKind.INVALID_RESPONSE, failure(GeminiTranscriber({ "k" },
      transport = FakeHttp.json(200, """{"status":"failed"}"""))).failureKind)
  }

  @Test fun anAudioOverTheInlineLimitIsLeftToGroqWithoutAnyCall() {
    java.io.RandomAccessFile(audio, "rw").use { it.setLength(GeminiTranscriber.MAX_INLINE_AUDIO_BYTES + 1) }
    val http = completed("x")
    val error = failure(GeminiTranscriber({ "k" }, transport = http))
    assertEquals(ProviderHttp.FailureKind.INVALID_REQUEST, error.failureKind)
    assertFalse(error.audioRejected)
    assertTrue("Groq (24 MB) may still take it", TranscriptionFallbackPolicy.eligibleForNextRemote(error))
    assertTrue(http.exchanges.isEmpty())
  }

  @Test fun theDiagnosticsCountWithoutTheTextTheKeyOrTheVocabulary() = runBlocking {
    audio.writeBytes(byteArrayOf(1))
    GeminiTranscriber({ "secret-key" }, { listOf("Mercedes Sosa") }, transport = completed("llamá a mamá")).transcribe(audio)
    val stats = TranscriptionDiagnostics.snapshot()
    assertEquals(1, stats.gemini.answered)
    assertEquals(1, stats.gemini.lastVocabularyTerms)
    assertEquals(TranscriptionSource.GEMINI, TranscriptionDiagnostics.sourceOf(audio))
    val text = stats.toString()
    for (secret in listOf("secret-key", "llamá a mamá", "Mercedes Sosa")) assertFalse(secret, text.contains(secret))
  }
}
