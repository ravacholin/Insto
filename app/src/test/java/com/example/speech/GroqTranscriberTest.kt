package com.example.speech

import com.example.phone.FakeHttp
import com.example.phone.ProviderHttp
import java.io.File
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import okhttp3.MediaType.Companion.toMediaType

class GroqTranscriberTest {
  /** Every request feeds the process-wide diagnostics and day counters: leave them as other classes expect. */
  @org.junit.After fun clearDiagnostics() {
    TranscriptionDiagnostics.reset()
    com.example.phone.LocalCounters.drain()
  }

  private fun ok(text: String) = FakeHttp.json(200, """{"text":"$text"}""")

  /** Minimal multipart reader: name -> (headers, content). Enough to check what Groq receives. */
  private fun parts(exchange: FakeHttp.Exchange): Map<String, Pair<String, ByteArray>> {
    val type = exchange.request.body!!.contentType()!!
    assertEquals("multipart", type.type)
    assertEquals("form-data", type.subtype)
    val boundary = "--" + type.parameter("boundary")!!
    val raw = exchange.body.toString(Charsets.ISO_8859_1)
    assertTrue(raw.endsWith("$boundary--\r\n"))
    return raw.split(boundary).drop(1).dropLast(1).associate { chunk ->
      val section = chunk.removePrefix("\r\n").removeSuffix("\r\n")
      val split = section.indexOf("\r\n\r\n")
      val headers = section.substring(0, split)
      val name = Regex("name=\"([^\"]+)\"").find(headers)!!.groupValues[1]
      name to (headers to section.substring(split + 4).toByteArray(Charsets.ISO_8859_1))
    }
  }

  @Test fun uploadsOnlyNonBlankPrompts() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      val hint = "Podés decir: Instinct, Café."
      for (value in listOf(hint, null, "", "   ")) {
        val http = ok("Abrí Café")
        val transcriber = GroqTranscriber({ "personal-key" }, http, prompt = { value })
        assertEquals("Abrí Café", transcriber.transcribe(file))
        val fields = parts(http.last)
        if (value.isNullOrBlank()) assertFalse("prompt" in fields)
        else assertEquals(value, fields.getValue("prompt").second.toString(Charsets.UTF_8))
      }
    } finally { file.delete() }
  }

  @Test fun originalAudioAndSpanishModelAreUploadedAsStandardMultipart() = runBlocking {
    val audio = byteArrayOf(0, 1, 2, 3, 127, -1, 13, 10)
    val file = File.createTempFile("test-audio", ".m4a").apply { writeBytes(audio) }
    try {
      val http = ok("Poné diez minutos")
      assertEquals("Poné diez minutos", GroqTranscriber({ "personal-key" }, http).transcribe(file))
      val exchange = http.last
      assertEquals("https://api.groq.com/openai/v1/audio/transcriptions", exchange.url)
      assertEquals("Bearer personal-key", exchange.header("Authorization"))
      val fields = parts(exchange)
      assertEquals(listOf("model", "language", "response_format", "temperature", "file"), fields.keys.toList())
      assertEquals("whisper-large-v3-turbo", fields.getValue("model").second.toString(Charsets.UTF_8))
      assertEquals("es", fields.getValue("language").second.toString(Charsets.UTF_8))
      assertEquals("verbose_json", fields.getValue("response_format").second.toString(Charsets.UTF_8))
      assertEquals("0", fields.getValue("temperature").second.toString(Charsets.UTF_8))
      val (headers, content) = fields.getValue("file")
      assertTrue(headers.contains("filename=\"recording.m4a\""))
      assertTrue(headers.contains("Content-Type: audio/mp4"))
      assertArrayEquals(audio, content)
      assertArrayEquals(audio, file.readBytes())
      assertFalse(exchange.bodyText().contains("personal-key"))
      // Upload limits are finite: per write, per read and for the whole call.
      assertEquals(ProviderHttp.Limits.UPLOAD.writeMillis, exchange.writeMillis)
      assertEquals(ProviderHttp.Limits.UPLOAD.readMillis, exchange.readMillis)
      assertEquals(ProviderHttp.Limits.UPLOAD.connectMillis, exchange.connectMillis)
      assertTrue(exchange.request.body!!.isOneShot())
      assertTrue(exchange.request.body!!.contentLength() > file.length())
    } finally { file.delete() }
  }
  @Test fun largeV3AndAutomaticLanguageComeFromTheSettings() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      val http = ok("Hello")
      val settings = GroqTranscriptionSettings.of(GroqWhisperModel.LARGE_V3, autoLanguage = true)
      assertEquals("Hello", GroqTranscriber({ "personal-key" }, http, settings = { settings }).transcribe(file))
      val fields = parts(http.last)
      assertEquals("whisper-large-v3", fields.getValue("model").second.toString(Charsets.UTF_8))
      assertFalse("Automatic detection sends no language", "language" in fields)
    } finally { file.delete() }
  }

  /**
   * The request of Insto 1.46.0 (before #177), built here with that version's code, copied as it was. With the
   * default settings the request sent now must be the same, part by part: names, part headers and bytes.
   */
  private fun requestOf146(file: File, prompt: () -> String?): okhttp3.RequestBody =
    okhttp3.MultipartBody.Builder().setType(okhttp3.MultipartBody.FORM)
      .addFormDataPart("model", "whisper-large-v3-turbo")
      .addFormDataPart("language", "es")
      .addFormDataPart("response_format", "verbose_json")
      .addFormDataPart("temperature", "0")
      .apply { prompt()?.takeIf { it.isNotBlank() }?.let { addFormDataPart("prompt", it) } }
      .addFormDataPart("file", "recording.m4a", object : okhttp3.RequestBody() {
        override fun contentType() = "audio/mp4".toMediaType()
        override fun contentLength() = file.length()
        override fun writeTo(sink: okio.BufferedSink) { sink.write(file.readBytes()) }
      })
      .build()

  private fun partsOf(body: okhttp3.RequestBody): List<Pair<String, String>> {
    val buffer = okio.Buffer().also(body::writeTo)
    val boundary = "--" + body.contentType()!!.parameter("boundary")!!
    return buffer.readString(Charsets.ISO_8859_1).split(boundary).drop(1).dropLast(1).map { chunk ->
      val section = chunk.removePrefix("\r\n").removeSuffix("\r\n")
      val split = section.indexOf("\r\n\r\n")
      section.substring(0, split) to section.substring(split + 4)
    }
  }

  @Test fun theDefaultRequestIsTheOneOf146() = runBlocking {
    val audio = byteArrayOf(0, 1, 2, 3, 127, -1, 13, 10)
    val file = File.createTempFile("test-audio", ".m4a").apply { writeBytes(audio) }
    try {
      val prompt = VocabularyHints.build(routines = listOf("Salir"), places = listOf("Casa"), apps = listOf("Mercado Pago"),
        custom = listOf("Jésica"))
      for (hint in listOf(prompt, null, "  ")) {
        val http = ok("Poné una alarma")
        assertEquals("Poné una alarma", GroqTranscriber({ "k" }, http, prompt = { hint }).transcribe(file))
        val sent = http.last.request.body!!
        assertEquals(partsOf(requestOf146(file) { hint }), partsOf(sent))
        assertEquals(requestOf146(file) { hint }.contentType()!!.type, sent.contentType()!!.type)
        assertEquals(requestOf146(file) { hint }.contentType()!!.subtype, sent.contentType()!!.subtype)
      }
      // And the settings a phone has without touching Ajustes are those.
      assertEquals(GroqWhisperModel.TURBO, GroqTranscriptionSettings().model)
      assertEquals("es", GroqTranscriptionSettings().language)
      assertEquals(GroqWhisperModel.TURBO, GroqWhisperModel.of(null))
      assertEquals(GroqWhisperModel.TURBO, com.example.data.AssistantPreferences().groqWhisperModel)
      assertFalse(com.example.data.AssistantPreferences().groqLanguageAuto)
    } finally { file.delete() }
  }

  @Test fun onlyTheTextReachesTheCallerAndTheMetadataTheDiagnostics() {
    TranscriptionDiagnostics.reset()
    run {
      val answer = outcome(verbose("Poné una alarma", "$sound,${segment(0.92, -1.4, 1.1, 2.0, 2.4)}"))
      assertEquals("Poné una alarma", answer.getOrThrow())
      val stats = TranscriptionDiagnostics.snapshot()
      assertEquals(1L, stats.requests)
      assertEquals(1L, stats.acceptedWithDoubt)
      assertEquals(GroqWhisperModel.TURBO, stats.lastModel)
      val quality = stats.lastQuality!!
      assertEquals(2, quality.segments)
      assertEquals(2.4, quality.audioSeconds!!, 0.0)
      assertEquals(-1.4, quality.minAvgLogprob!!, 0.0)
      assertEquals(0.92, quality.maxNoSpeechProb!!, 0.0)
      assertEquals("spanish", quality.language)
      outcome(FakeHttp.json(500, "x"))
      assertEquals(1L, TranscriptionDiagnostics.snapshot().errors)
      assertEquals("HTTP 500", TranscriptionDiagnostics.snapshot().lastError)
    }
  }

  @Test fun errorsNeverExposeProviderBodyOrKeyAndAreNeverRetried() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      for ((code, needsKey) in listOf(401 to true, 403 to true, 429 to false, 500 to false, 503 to false)) {
        val http = FakeHttp.json(code, "personal-key secret-provider-body")
        try { GroqTranscriber({ "personal-key" }, http).transcribe(file); fail("Must fail") }
        catch (e: TranscriptionException) {
          assertFalse(e.message.orEmpty().contains("personal-key"))
          assertFalse(e.message.orEmpty().contains("secret-provider-body"))
          assertEquals(needsKey, e.needsKey)
          assertEquals(1, http.exchanges.size)
          if (code == 429) assertTrue(e.message!!.contains("cuota"))
        }
      }
      assertEquals("audio", file.readText())
    } finally { file.delete() }
  }
  @Test fun malformedOrOversizedResponsesKeepTheAudio() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      for (body in listOf("not-json", "{\"text\":\"" + "x".repeat(300 * 1024) + "\"}")) {
        try { GroqTranscriber({ "personal-key" }, FakeHttp.json(200, body)).transcribe(file); fail("Must fail") }
        catch (e: TranscriptionException) { assertTrue(e.message!!.contains("el audio se conserva")) }
      }
      assertEquals("audio", file.readText())
    } finally { file.delete() }
  }
  @Test fun cancellationDuringUploadCancelsTheCallAndKeepsTheAudio() = runBlocking {
    TranscriptionDiagnostics.reset()
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      val entered = java.util.concurrent.CountDownLatch(1)
      val http = FakeHttp { entered.countDown(); it.awaitCancel() }
      val job = async(Dispatchers.Default) { GroqTranscriber({ "personal-key" }, http).transcribe(file) }
      assertTrue(entered.await(3, java.util.concurrent.TimeUnit.SECONDS))
      job.cancelAndJoin()
      assertTrue(job.isCancelled)
      assertTrue(http.last.isCanceled)
      assertEquals(1, http.exchanges.size)
      assertEquals("audio", file.readText())
      // A cancellation (the person kept talking, closed the panel) is not a Groq error.
      assertEquals(0L, TranscriptionDiagnostics.snapshot().errors)
      assertEquals(0L, TranscriptionDiagnostics.snapshot().requests)
    } finally { file.delete() }
  }
  @Test fun emptyRecognitionDoesNotBecomeAGeneralQuery() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      try { GroqTranscriber({ "personal-key" }, FakeHttp.json(200, "{\"text\":\"\"}")).transcribe(file); fail("Must fail") }
      catch (e: TranscriptionException) { assertEquals("audio", file.readText()) }
    } finally { file.delete() }
  }
  @Test fun oversizedInputDoesNotUpload() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a")
    try {
      java.io.RandomAccessFile(file, "rw").use { it.setLength(24L * 1024 * 1024 + 1) }
      try { GroqTranscriber({ "personal-key" }, FakeHttp { error("Must not connect") }).transcribe(file); fail("Must fail") }
      catch (e: TranscriptionException) { assertFalse(e.needsKey) }
    } finally { file.delete() }
  }
  @Test fun missingKeyDoesNotUpload() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      try { GroqTranscriber({ null }, FakeHttp { error("Must not connect") }).transcribe(file); fail("Must fail") }
      catch (e: TranscriptionException) { assertTrue(e.needsKey) }
    } finally { file.delete() }
  }

  // verbose_json confidence (TranscriptionConfidence): rejected only when every segment is doubtful.
  private fun segment(noSpeech: Double, logprob: Double, compression: Double, start: Double = 0.0, end: Double = 2.0) =
    """{"id":0,"seek":0,"start":$start,"end":$end,"text":" hola","tokens":[50364,2425],"temperature":0,""" +
      """"avg_logprob":$logprob,"compression_ratio":$compression,"no_speech_prob":$noSpeech}"""
  private fun verbose(text: String, segments: String?) = FakeHttp.json(200,
    """{"task":"transcribe","language":"spanish","duration":2.4,"text":"$text"""" +
      (segments?.let { ""","segments":[$it]""" } ?: "") + "}")
  private val sound = segment(0.01, -0.2, 1.3)
  private val silence = segment(0.92, -1.4, 1.1)
  private val loop = segment(0.05, -0.3, 3.1)

  private fun outcome(http: FakeHttp): Result<String> = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try { runCatching { GroqTranscriber({ "personal-key" }, http).transcribe(file) } } finally { file.delete() }
  }

  private fun assertDoubtful(result: Result<String>) {
    val error = result.exceptionOrNull() as? TranscriptionException ?: return fail("Must be rejected: $result")
    assertTrue(error.doubtful)
    assertFalse(error.needsKey)
    assertEquals("No te entendí bien. Probá de nuevo o descartá el audio.", error.message)
    assertEquals("The provider answered: not a provider failure", com.example.phone.HealthCode.VERIFIED, error.healthCode)
  }

  @Test fun aSoundSegmentIsAccepted() =
    assertEquals("Poné una alarma", outcome(verbose("Poné una alarma", sound)).getOrThrow())

  @Test fun onlyDoubtfulSilenceIsRejected() {
    assertDoubtful(outcome(verbose("Gracias por ver el video", silence)))
    assertDoubtful(outcome(verbose("Subtítulos realizados por la comunidad", "$silence,${segment(0.75, -1.2, 0.9, 2.0, 4.0)}")))
  }

  @Test fun aHighCompressionRatioEverywhereIsRejected() =
    assertDoubtful(outcome(verbose("sí sí sí sí sí sí sí sí", "$loop,${segment(0.2, -0.4, 2.9, 2.0, 4.0)}")))

  @Test fun oneSoundSegmentAcceptsAMixture() =
    assertEquals("Llamá a Ana", outcome(verbose("Llamá a Ana", "$silence,$sound,$loop")).getOrThrow())

  @Test fun noSegmentsMeansAcceptedAsBefore() {
    assertEquals("Abrí Café", outcome(verbose("Abrí Café", null)).getOrThrow())
    assertEquals("Abrí Café", outcome(verbose("Abrí Café", "")).getOrThrow())
    assertEquals("Abrí Café", outcome(ok("Abrí Café")).getOrThrow())
  }

  @Test fun segmentsWithoutTheFieldsAreAccepted() {
    assertEquals("Abrí Café", outcome(verbose("Abrí Café", """{"id":0,"text":" Abrí Café"}""")).getOrThrow())
    // Only one of the two silence fields is not enough; non-numbers count as missing.
    assertEquals("Abrí Café", outcome(verbose("Abrí Café", """{"no_speech_prob":0.99}""")).getOrThrow())
    assertEquals("Abrí Café", outcome(verbose("Abrí Café", """{"avg_logprob":-3.0,"compression_ratio":"alto"}""")).getOrThrow())
    assertEquals("Abrí Café", outcome(verbose("Abrí Café", """null,7,"x"""")).getOrThrow())
  }

  @Test fun thresholdsAreStrict() {
    // At exactly the thresholds a segment is not doubtful (Whisper uses strict comparisons too).
    assertEquals("Hola", outcome(verbose("Hola", segment(0.6, -1.5, 1.0))).getOrThrow())
    assertEquals("Hola", outcome(verbose("Hola", segment(0.9, -1.0, 1.0))).getOrThrow())
    assertEquals("Hola", outcome(verbose("Hola", segment(0.0, 0.0, 2.4))).getOrThrow())
  }

  @Test fun aLongVerboseResponseFitsTheResponseBound() {
    // 120 segments (an hour of 30 s windows, far beyond a panel recording) with tokens stay below 256 KB.
    val many = (0 until 120).joinToString(",") { segment(0.01, -0.2, 1.3, it * 30.0, it * 30.0 + 30) }
    val body = """{"text":"${"palabra ".repeat(800)}","segments":[$many]}"""
    assertTrue(body.toByteArray().size < 256 * 1024)
    assertTrue(outcome(FakeHttp.json(200, body)).isSuccess)
  }

  /** Transcription fallback: the kind of each failure travels with it, so nothing parses messages. */
  @Test fun failuresCarryTheirKindAndTheQuotaWait() = runBlocking {
    val file = File.createTempFile("test-audio", ".m4a").apply { writeText("audio") }
    try {
      val quota = FakeHttp { FakeHttp.Reply(429, "{}", mapOf("Retry-After" to "30")) }
      val error = runCatching { GroqTranscriber({ "k" }, quota).transcribe(file) }.exceptionOrNull() as TranscriptionException
      assertEquals(ProviderHttp.FailureKind.QUOTA, error.failureKind)
      assertEquals(30_000L, error.retryAfterMillis)
      assertEquals("Groq alcanzó su cuota o límite de pedidos. Esperá antes de reintentar.", error.message)
      val auth = runCatching { GroqTranscriber({ "k" }, FakeHttp.json(401, "{}")).transcribe(file) }.exceptionOrNull() as TranscriptionException
      assertEquals(ProviderHttp.FailureKind.AUTH, auth.failureKind)
      assertNull(auth.retryAfterMillis)
      val missing = runCatching { GroqTranscriber({ null }).transcribe(file) }.exceptionOrNull() as TranscriptionException
      assertEquals(ProviderHttp.FailureKind.AUTH, missing.failureKind)
      val blank = runCatching { GroqTranscriber({ "k" }, ok("  ")).transcribe(file) }.exceptionOrNull() as TranscriptionException
      // 2026-12 audit: an empty text is no speech (doubtful, not a failure); a missing text is a failed answer.
      assertTrue(blank.doubtful)
      assertNull(blank.failureKind)
      assertFalse(TranscriptionFallbackPolicy.eligible(blank))
      val noText = runCatching { GroqTranscriber({ "k" }, FakeHttp.json(200, "{}")).transcribe(file) }.exceptionOrNull() as TranscriptionException
      assertEquals(ProviderHttp.FailureKind.INVALID_RESPONSE, noText.failureKind)
      assertTrue(TranscriptionFallbackPolicy.eligible(noText))
      val empty = File.createTempFile("empty-audio", ".m4a")
      try {
        val rejected = runCatching { GroqTranscriber({ "k" }).transcribe(empty) }.exceptionOrNull() as TranscriptionException
        assertTrue(rejected.audioRejected)
        assertFalse(TranscriptionFallbackPolicy.eligible(rejected))
      } finally { empty.delete() }
    } finally { file.delete() }
  }
}
