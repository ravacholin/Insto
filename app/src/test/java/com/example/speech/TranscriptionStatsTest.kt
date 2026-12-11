package com.example.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionStatsTest {
  @Test fun withoutRequestsSaysSo() {
    assertEquals("Todavía no hubo transcripciones desde que se abrió Insto.",
      TranscriptionStats.describe(TranscriptionDiagnostics.Snapshot()))
  }

  @Test fun showsCountsLatencyPromptAndTheLastQuality() {
    val text = TranscriptionStats.describe(TranscriptionDiagnostics.Snapshot(
      requests = 3, errors = 1, empty = 1,
      byModel = mapOf(GroqWhisperModel.LARGE_V3 to TranscriptionDiagnostics.ModelStats(3, 2, 1_000)),
      lastModel = GroqWhisperModel.LARGE_V3, lastMillis = 420, lastPromptChars = 180, lastPromptTokens = 72,
      lastQuality = TranscriptionDiagnostics.Quality(segments = 1, audioSeconds = 1.84, minAvgLogprob = -0.234,
        maxNoSpeechProb = 0.01, maxCompressionRatio = 0.9, maxTemperature = 0.0),
    ))
    assertTrue(text, text.contains("Pedidos a Groq: 3 · respuestas recibidas: 2 · errores: 1"))
    assertTrue(text, text.contains("Rechazadas: 1 (vacías: 1 · dudosas: 0)"))
    assertTrue(text, text.contains("anticipadas descartadas: 0"))
    assertTrue(text, text.contains("Textos usados: Groq Large V3 Turbo 0 · Groq Large V3 0 · Vosk (en el teléfono) 0"))
    assertTrue(text, text.contains("Large V3: 3 pedidos · latencia media 500 ms"))
    assertTrue(text, text.contains("Último pedido a Groq: Large V3 · 420 ms · vocabulario 180 caracteres (≈72 de 224 tokens)"))
    assertTrue(text, text.contains("audio 1.8 s · avg_logprob mín. -0.23"))
    assertTrue(text, text.contains("no probabilidades"))
  }

  @Test fun liveShowsItsSessionsFailuresLatenciesAndTheComparison() {
    val text = TranscriptionStats.describe(TranscriptionDiagnostics.Snapshot(
      live = TranscriptionDiagnostics.LiveStats(sessions = 5, finals = 3, empty = 1, disconnects = 1, quotas = 0,
        connects = 4, connectTotalMillis = 1_200, partials = 3, firstPartialTotalMillis = 900, speechToFinalCount = 4,
        speechToFinalTotalMillis = 2_000),
      providers = mapOf(
        TranscriptionSource.GEMINI_LIVE to TranscriptionDiagnostics.ProviderStats(answered = 3, totalMillis = 1_500),
        TranscriptionSource.GEMINI to TranscriptionDiagnostics.ProviderStats(answered = 1, totalMillis = 1_400),
        TranscriptionSource.GROQ to TranscriptionDiagnostics.ProviderStats(answered = 1, totalMillis = 900)),
    ))
    assertTrue(text, text.contains("Gemini Live: 5 sesiones · 3 textos definitivos · 1 vacíos · 1 pasaron a la cadena"))
    assertTrue(text, text.contains("éxito 80 %"))
    assertTrue(text, text.contains("conexión 300 ms · primer parcial 300 ms · fin del habla a texto definitivo 500 ms"))
    assertTrue(text, text.contains("Espera media hasta el texto: Gemini Transcribe Live 1 500 ms · Gemini Transcribe 1 1400 ms · Groq Whisper 900 ms"))
  }

  @Test fun qualityReadsTheDurationOrFallsBackToTheLastSegment() {
    val segments = listOf(TranscriptionConfidence.Segment(0.0, 1.5, 0.1, -0.3, 1.2, 0.0),
      TranscriptionConfidence.Segment(1.5, 3.0, 0.2, -0.6, 1.4, 0.2))
    val quality = TranscriptionDiagnostics.Quality.of(org.json.JSONObject("{}"), segments)
    assertEquals(3.0, quality.audioSeconds!!, 0.0)
    assertEquals(0.2, quality.maxTemperature!!, 0.0)
    assertEquals(-0.6, quality.minAvgLogprob!!, 0.0)
    assertEquals(false, quality.someDoubtful)
  }

  @org.junit.After fun clear() {
    TranscriptionDiagnostics.reset()
    com.example.phone.LocalCounters.drain()
  }

  @Test fun theTextUsedSaysWhichRecognizerWroteIt() {
    TranscriptionDiagnostics.reset()
    val turbo = java.io.File("/tmp/a.m4a")
    val v3 = java.io.File("/tmp/b.m4a")
    TranscriptionDiagnostics.accepted(turbo, GroqWhisperModel.TURBO)
    TranscriptionDiagnostics.accepted(v3, GroqWhisperModel.LARGE_V3)
    TranscriptionDiagnostics.used(v3, local = false)
    TranscriptionDiagnostics.used(turbo, local = false)
    TranscriptionDiagnostics.used(java.io.File("/tmp/c.m4a"), local = true)
    // A file Groq never accepted is not guessed.
    TranscriptionDiagnostics.used(java.io.File("/tmp/d.m4a"), local = false)
    TranscriptionDiagnostics.speculationDiscarded()
    val stats = TranscriptionDiagnostics.snapshot()
    assertEquals(mapOf(TranscriptionDiagnostics.Source.GROQ_LARGE_V3 to 1L, TranscriptionDiagnostics.Source.GROQ_TURBO to 1L,
      TranscriptionDiagnostics.Source.VOSK to 1L), stats.used)
    assertEquals(TranscriptionDiagnostics.Source.VOSK, stats.lastUsed)
    assertEquals(1L, stats.speculationsDiscarded)
    assertTrue(TranscriptionStats.describe(stats).contains("Último texto usado: Vosk (en el teléfono)"))
  }

  @Test fun aFailingDiagnosticNeverEscapes() {
    TranscriptionDiagnostics.safely { throw IllegalStateException("boom") }
  }

  @Test fun theChainShowsEachProvidersSuccessLatencyAndTheLastFallback() {
    TranscriptionDiagnostics.reset()
    try {
      val geminiFailed = TranscriptionException("x", false, com.example.phone.HealthCode.RESPONSE,
        com.example.phone.ProviderHttp.FailureKind.QUOTA)
      TranscriptionDiagnostics.chain(TranscriptionSource.GEMINI, 900, emptyList())
      TranscriptionDiagnostics.chain(TranscriptionSource.GROQ, 1_500, listOf(RemoteAttempt(TranscriptionSource.GEMINI, 300, geminiFailed)))
      val stats = TranscriptionDiagnostics.snapshot()
      assertEquals(50L, stats.providers.getValue(TranscriptionSource.GEMINI).successPercent)
      assertEquals(100L, stats.providers.getValue(TranscriptionSource.GROQ).successPercent)
      val text = TranscriptionStats.describe(stats)
      assertTrue(text, text.contains("Gemini Transcribe 1: 1 textos · 1 fallas · 0 salteados · éxito 50 % · latencia media 900 ms"))
      assertTrue(text, text.contains("Último proveedor usado: Groq Whisper (1500 ms) · motivo del respaldo: Gemini Transcribe 1: quota"))
    } finally {
      TranscriptionDiagnostics.reset()
      com.example.phone.LocalCounters.drain()
    }
  }
}
