package com.example.phone

import java.io.File
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/**
 * Pieces of the transcription fallback outside speech/: the `Retry-After` reading, the network guard of the
 * interpretation and the renamed health check.
 */
class LocalTranscriptionSupportTest {
  @get:Rule val folder = TemporaryFolder()

  @Test fun retryAfterIsReadOnlyOnQuotaOrOverloadAndIsBounded() {
    assertEquals(120_000L, ProviderHttp.retryAfterMillis(429, "120"))
    assertEquals(5_000L, ProviderHttp.retryAfterMillis(503, " 5 "))
    assertNull("Not a quota signal elsewhere", ProviderHttp.retryAfterMillis(500, "120"))
    assertNull(ProviderHttp.retryAfterMillis(429, null))
    assertNull(ProviderHttp.retryAfterMillis(429, "pronto"))
    assertNull(ProviderHttp.retryAfterMillis(429, "0"))
    assertEquals(ProviderHttp.MAX_RETRY_AFTER_MILLIS, ProviderHttp.retryAfterMillis(429, "86400"))
    val now = 1_700_000_000_000L // 14 Nov 2023 22:13:20 GMT
    assertEquals(40_000L, ProviderHttp.retryAfterMillis(429, "Tue, 14 Nov 2023 22:14:00 GMT", now))
    assertNull("A date already past", ProviderHttp.retryAfterMillis(429, "Tue, 14 Nov 2023 22:00:00 GMT", now))
  }

  private var decisions = 0
  private var extractions = 0
  private fun coordinator(online: Boolean) = GeminiCoordinator(
    HybridPhoneRouter({ true }, DecisionClassifier { decisions++; SemanticDecision("general_query", .99, .99, .99, .99) }),
    StructuredCommandExtractor { extractions++; emptyList() },
    fallback = StructuredCommandExtractor { extractions++; emptyList() },
    online = { online },
  )

  @Test fun withoutInternetNothingRemoteIsCalledAndLocalCommandsStillResolve() = runTest {
    val offline = coordinator(online = false)
    val stopwatch = InterpretationRequest("iniciá el cronómetro")
    val local = PhoneCommandParser().parse(stopwatch.text)
    assertTrue(offline.interpret(stopwatch, local) is InterpretationResult.Direct)
    val query = InterpretationRequest("contame algo de historia argentina")
    assertTrue("The caller says it needs Internet", offline.interpret(query, PhoneRoute.Instinct) is InterpretationResult.External)
    val unclear = InterpretationRequest("acordate de la reunión")
    assertTrue(offline.interpret(unclear, PhoneRoute.Unsupported("No disponible", recoverable = true)).let {
      it is InterpretationResult.Rejected && it.message == GeminiCoordinator.OFFLINE_MESSAGE
    })
    assertEquals(0, decisions)
    assertEquals(0, extractions)
  }

  @Test fun withInternetTheSameRequestStillReachesDecisions() = runTest {
    coordinator(online = true).interpret(InterpretationRequest("ponete en modo concentración"), PhoneRoute.Instinct)
    assertEquals(1, decisions)
  }

  @Test fun theOldLocalDiagnosticEvidenceIsReadUnderTheNewId() {
    val file = File(folder.root, "health.json")
    val store = HealthStore(file)
    store.save(HealthSnapshot(mapOf("voice.vosk_diagnostics" to HealthDiagnostic("voice.vosk_diagnostics",
      HealthObservation(HealthCode.VERIFIED, HealthEvidence.EXECUTION), checkedAt = 1, expiresAt = 2, successes = 7)),
      listOf(HealthIncident("voice.vosk_diagnostics", HealthCode.NO_RESULT, at = 3, stage = HealthStage.TRANSCRIPTION))))
    val loaded = store.load(setOf(AndroidHealthChecks.LOCAL_TRANSCRIPTION))
    assertEquals(7L, loaded.diagnostics.getValue(AndroidHealthChecks.LOCAL_TRANSCRIPTION).successes)
    assertEquals(AndroidHealthChecks.LOCAL_TRANSCRIPTION, loaded.incidents.single().id)
  }
}
