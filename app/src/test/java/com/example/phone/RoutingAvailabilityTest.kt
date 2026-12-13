package com.example.phone

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class RoutingAvailabilityTest {
  private val parser = PhoneCommandParser()
  private fun coordinator(classifier: DecisionClassifier) = GeminiCoordinator(
    HybridPhoneRouter({ true }, classifier), StructuredCommandExtractor { error("No extraction needed") })

  @Test fun abrirSpotifyDoesNotWaitForAnUnresponsiveClassifier() = runTest {
    val result = coordinator(DecisionClassifier { awaitCancellation() })
      .interpret(InterpretationRequest("abrir spotify"), parser.parse("abrir spotify"))
    assertEquals(InterpretationResult.Direct(PhoneCommand.OpenApp("spotify")), result)
    assertEquals(0, currentTime)
  }

  @Test fun prenderLinternaDoesNotDependOnModelConfidence() = runTest {
    val result = coordinator(DecisionClassifier { SemanticDecision("torch_on", .62, .62, .87, .87) })
      .interpret(InterpretationRequest("prender linterna"), parser.parse("prender linterna"))
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true)), result)
  }

  @Test fun explicitInstinctQueryDoesNotWaitForGoogle() = runTest {
    val text = "Instinct explicame si mañana llueve"
    assertEquals(InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.EXPLICIT),
      coordinator(DecisionClassifier { awaitCancellation() }).interpret(InterpretationRequest(text), parser.parse(text)))
    assertEquals(0, currentTime)
  }

  @Test fun technicalFailuresKeepUnhandledRequestsForTheDestinationChoice() = runTest {
    for (kind in listOf(GeminiFailureKind.AUTH, GeminiFailureKind.QUOTA, GeminiFailureKind.NETWORK,
      GeminiFailureKind.SERVER, GeminiFailureKind.INVALID_RESPONSE)) {
      val text = "ayudame a estudiar"
      val result = coordinator(DecisionClassifier { throw DecisionException("provider failure", kind) })
        .interpret(InterpretationRequest(text), parser.parse(text)) as InterpretationResult.External
      assertTrue(result.needsConfirmation)
      assertNull(result.destination)
      assertEquals(ExternalReason.TECHNICAL_FAILURE, result.reason)
      assertEquals(kind, result.failure?.kind)
    }
  }

  @Test fun classifierTimeoutKeepsAnUnhandledRequestForTheDestinationChoice() = runTest {
    val result = coordinator(DecisionClassifier { awaitCancellation() })
      .interpret(InterpretationRequest("ayudame a estudiar"), PhoneRoute.Instinct) as InterpretationResult.External
    assertTrue(result.needsConfirmation)
    assertNull(result.destination)
    assertEquals(GeminiFailureKind.TIMEOUT, result.failure?.kind)
    assertTrue(currentTime <= 4000)
  }

  @Test fun uncertaintyDoesNotExecuteAGuessOrBlockTheInstinctRoute() = runTest {
    val result = coordinator(DecisionClassifier { SemanticDecision("torch_on", .62, .62, .99, .99) })
      .interpret(InterpretationRequest("necesito ayuda con esto"), PhoneRoute.Instinct)
    assertEquals(InterpretationResult.External.undecided(ExternalReason.LOW_CONFIDENCE), result)
  }

  @Test fun anUnmatchedGreetingIsKeptForTheDestinationChoice() = runTest {
    assertEquals(InterpretationResult.External(null, DeliveryMode.CHOOSE, DestinationBasis.DECISIONS, .99, ExternalReason.AMBIGUOUS),
      coordinator(DecisionClassifier {
      SemanticDecision("unsupported", .99, .99, .99, .99)
    }).interpret(InterpretationRequest("hola, buen día"), PhoneRoute.Instinct))
  }

  @Test fun anUnknownClassifierChoiceIsKeptForTheDestinationChoice() = runTest {
    val result = coordinator(DecisionClassifier { SemanticDecision("unknown", .99, .99, .99, .99) })
      .interpret(InterpretationRequest("ayudame con esto"), PhoneRoute.Instinct)
    assertTrue((result as InterpretationResult.External).needsConfirmation)
    assertNull(result.destination)
    assertEquals(GeminiFailureKind.INVALID_RESPONSE, result.failure?.kind)
  }

  @Test fun failedParameterExtractionKeepsAnUnrecognizedRequestForTheDestinationChoice() = runTest {
    val router = HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("timer", .99, .99, .99, .99) })
    val extractor = object : StructuredCommandExtractor {
      override suspend fun extract(text: String): List<PhoneCommand> = error("Typed result expected")
      override suspend fun interpret(request: InterpretationRequest) =
        InterpretationResult.Failure(GeminiFailureKind.INVALID_RESPONSE, "No pude extraer los datos.")
    }
    val result = GeminiCoordinator(router, extractor)
      .interpret(InterpretationRequest("ayudame con esto"), PhoneRoute.Instinct)
    assertTrue((result as InterpretationResult.External).needsConfirmation)
    assertNull(result.destination)
    assertEquals(GeminiFailureKind.INVALID_RESPONSE, result.failure?.kind)
  }

  @Test fun incompleteLocalCommandAsksForItsFieldWithoutWaitingForGoogle() = runTest {
    val result = coordinator(DecisionClassifier { awaitCancellation() })
      .interpret(InterpretationRequest("poné una alarma"), parser.parse("poné una alarma"))
    assertTrue(result is InterpretationResult.Clarification)
    assertEquals(0, currentTime)
  }

  @Test fun dateBearingAlarmClarificationKeepsTheSourceDateGuardWithoutGoogle() = runTest {
    val text = "alarma mañana a las siete"
    val result = coordinator(DecisionClassifier { awaitCancellation() })
      .interpret(InterpretationRequest(text), parser.parse(text)) as InterpretationResult.Clarification
    assertEquals("intent:alarm", result.context)
    assertEquals(0, currentTime)
    // A complete time alone must not replace tomorrow with the next occurrence today.
    val now = java.util.Calendar.getInstance()
    val tomorrow = (now.clone() as java.util.Calendar).apply { add(java.util.Calendar.DATE, 1) }
    val reply = LocalIntentRegistry.default.reply("alarm", "19:00", text to now)
    assertEquals(PhoneRoute.Local(PhoneCommand.Alarm(19, 0, date = CalendarSelection.iso(tomorrow))), reply)
    val previousDay = (now.clone() as java.util.Calendar).apply { add(java.util.Calendar.DATE, -1) }
    assertTrue(LocalIntentRegistry.default.reply("alarm", "19:00", text to previousDay) is PhoneRoute.Clarify)
  }

  @Test fun pendingDraftAndExplicitRestrictionsRemainLocalOnFailure() = runTest {
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("No classification for a draft") }),
      StructuredCommandExtractor { throw DecisionException("offline") })
    val draft = DraftPlan.fromCommands(listOf(PhoneCommand.Timer(600)))
    assertEquals(draft, (c.interpret(InterpretationRequest("cambiá ese dato", draft), PhoneRoute.Instinct) as InterpretationResult.Incomplete).draft)
    for (text in listOf("no prender linterna", "prender linterna cuando llegue", "llevame a Retiro sin peajes"))
      assertTrue(text, c.interpret(InterpretationRequest(text), parser.parse(text)) is InterpretationResult.Rejected)
  }
}
