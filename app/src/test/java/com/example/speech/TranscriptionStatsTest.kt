package com.example.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TranscriptionStatsTest {
  @Test fun withoutRequestsSaysSo() {
    assertEquals("Todavía no hubo transcripciones con Groq desde que se abrió Insto.",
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
    assertTrue(text, text.contains("Pedidos a Groq: 3 · errores: 1 · vacíos: 1"))
    assertTrue(text, text.contains("Large V3: 3 pedidos · latencia media 500 ms"))
    assertTrue(text, text.contains("Último: Large V3 · 420 ms · vocabulario 180 caracteres (≈72 de 224 tokens)"))
    assertTrue(text, text.contains("audio 1.8 s · avg_logprob mín. -0.23"))
    assertTrue(text, text.contains("no probabilidades"))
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
}
