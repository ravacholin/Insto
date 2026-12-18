package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Where an exact association the person saved sits in the routing ladder (docs/APRENDIZAJE.md «Precedencia»): first,
 * for its exact words whatever their form (questions, negations, conditions, several steps, an address), before the
 * safety heuristics, the local reading, learned patterns, local rules and Gemini Decisions. Never over a draft or
 * shared text. Applying one never calls a provider.
 */
class CorrectionPrecedenceTest {
  private val parser = PhoneCommandParser()
  private val torch = PhoneCommand.Torch(true)

  private class Oracle(val choice: String) {
    var calls = 0
    fun coordinator(enabled: Boolean = true, online: Boolean = true, correction: LearnedCorrection?,
      destination: Destination? = null) =
      GeminiCoordinator(HybridPhoneRouter({ enabled }, DecisionClassifier {
        calls++; SemanticDecision(choice, .99, .99, .99, .99, 0.0)
      }), StructuredCommandExtractor { error("No extraction expected") }, online = { online },
        lookupDestination = { destination }, lookupCorrection = { correction })
  }

  private suspend fun route(text: String, correction: LearnedCorrection?, oracle: Oracle = Oracle("general_query"),
    request: InterpretationRequest = InterpretationRequest(text), enabled: Boolean = true, online: Boolean = true,
    destination: Destination? = null) =
    oracle.coordinator(enabled, online, correction, destination).interpret(request, parser.parse(text))

  @Before fun reset() { LocalCounters.drain() }
  @After fun clear() { LocalCounters.drain() }

  @Test fun aCorrectionBeatsTheLocalReadingTheLocalRulesAndDecisions() = runTest {
    // The phone read it as music: the person said it goes to the agent.
    val oracle = Oracle("general_query")
    assertEquals(InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.LEARNED),
      route("Poné música de Billordo", LearnedCorrection.External(Destination.DOT), oracle))
    // A local rule sent it to the agent: the person said ChatGPT.
    assertEquals(InterpretationResult.External.recognized(Destination.CHATGPT, DestinationBasis.LEARNED),
      route("Revisá los últimos PR de Insto", LearnedCorrection.External(Destination.CHATGPT), oracle))
    // Decisions would have classified it: the person said it is a phone action.
    val direct = route("Necesito un poco de luz acá", LearnedCorrection.Internal(torch), oracle)
    assertEquals(InterpretationResult.Direct(torch, learned = true), direct)
    // A learned destination (not a correction) still loses against the local reading.
    assertTrue(route("Poné música de Billordo", null, oracle, destination = Destination.CHATGPT) is InterpretationResult.Direct)
    assertEquals("no provider call for a correction", 0, oracle.calls)
    assertEquals(3L, LocalCounters.peek()[LocalCounters.Key.LEARNING_APPLIED])
  }

  @Test fun thePanelsOwnCapabilitiesStepAsideOnlyForACorrectionTheCoordinatorWouldApply() = runTest {
    val oracle = Oracle("general_query")
    val chatGpt = oracle.coordinator(correction = LearnedCorrection.External(Destination.CHATGPT))
    // A holiday question the panel answers before the coordinator: with a correction it is the coordinator's.
    assertTrue(chatGpt.hasCorrection(InterpretationRequest("¿Cuánto falta para el feriado?")))
    // Taught words with an address or several steps are the person's own: the panel steps aside for them too.
    assertTrue(chatGpt.hasCorrection(InterpretationRequest("Preguntale a ChatGPT cuánto falta para el feriado")))
    assertTrue(chatGpt.hasCorrection(InterpretationRequest("Prendé la linterna y después poné música")))
    // Shared text: the association would not apply, nothing steps aside.
    assertFalse(chatGpt.hasCorrection(InterpretationRequest("Cuánto falta",
      sourceContext = com.example.context.SharedTextContext("Texto compartido", com.example.context.SharedTextContext.Source.SHARED))))
    assertFalse(oracle.coordinator(correction = null).hasCorrection(InterpretationRequest("¿Cuánto falta para el feriado?")))
    assertEquals("asking never calls a provider nor counts an application", 0, oracle.calls)
    assertNull(LocalCounters.peek()[LocalCounters.Key.LEARNING_APPLIED])
  }

  @Test fun aTurnLooksTheCorrectionUpOnceAndTheInterpretationAppliesThatSameAnswer() = runTest {
    var lookups = 0
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("No provider for a correction") }),
      StructuredCommandExtractor { error("No extraction expected") }, online = { true },
      lookupCorrection = { lookups++; LearnedCorrection.Internal(torch) })
    val text = "Necesito un poco de luz acá"
    val resolved = coordinator.correctionFor(InterpretationRequest(text))
    assertEquals(1, lookups)
    val result = coordinator.interpret(InterpretationRequest(text, resolvedCorrection = resolved), parser.parse(text))
    assertEquals(InterpretationResult.Direct(torch, learned = true), result)
    assertEquals("the interpretation reuses the turn's lookup", 1, lookups)
    // A lookup that found nothing is an answer too: no second lookup, and no correction applied.
    val none = ResolvedCorrection(text, null)
    assertFalse(coordinator.interpret(InterpretationRequest(text, resolvedCorrection = none), parser.parse(text)) ==
      InterpretationResult.Direct(torch, learned = true))
    assertEquals(1, lookups)
    // Made for other words, it is not this request's answer: the request looks up its own.
    coordinator.interpret(InterpretationRequest("Prendé algo de luz", resolvedCorrection = none), parser.parse("Prendé algo de luz"))
    assertEquals(2, lookups)
  }

  @Test fun aTaughtAssociationAnswersItsWordsWhateverTheirForm() = runTest {
    for (text in listOf("No prendas la linterna", "Si llego tarde, prendé la linterna", "Suponete que prendo la linterna",
      "Prendé la linterna y preguntale a ChatGPT qué es la luz", "¿Y si escuchamos música?", "Quiero luz sin abrir YouTube",
      "Preguntale a ChatGPT qué es la luz", "Dot, revisá los PR de Insto", "Prendé la linterna y después poné música")) {
      assertEquals(text, InterpretationResult.Direct(torch, learned = true), route(text, LearnedCorrection.Internal(torch)))
    }
  }

  @Test fun withoutAnAssociationTheSameWordsKeepTheirUsualReading() = runTest {
    for (text in listOf("No prendas la linterna", "Si llego tarde, prendé la linterna", "Suponete que prendo la linterna")) {
      val result = route(text, null)
      assertTrue("$text: $result", result is InterpretationResult.Rejected)
    }
    for (text in listOf("Preguntale a ChatGPT qué es la luz", "Dot, revisá los PR de Insto")) {
      val result = route(text, null)
      assertFalse(text, result is InterpretationResult.External && result.basis == DestinationBasis.LEARNED)
    }
  }

  @Test fun sharedTextIsNeverCorrected() = runTest {
    val shared = InterpretationRequest("Necesito un poco de luz acá", sourceContext = com.example.context.SharedTextContext("un texto compartido", com.example.context.SharedTextContext.Source.SHARED))
    assertNotEquals(InterpretationResult.Direct(torch, learned = true), route(shared.text, LearnedCorrection.Internal(torch),
      request = shared))
  }

  @Test fun itWorksWithDecisionsOffAndOffline() = runTest {
    val oracle = Oracle("general_query")
    assertEquals(InterpretationResult.Direct(torch, learned = true),
      route("Necesito un poco de luz acá", LearnedCorrection.Internal(torch), oracle, enabled = false))
    assertEquals(InterpretationResult.External.recognized(Destination.CHATGPT, DestinationBasis.LEARNED),
      route("Ayudame con lo del viaje", LearnedCorrection.External(Destination.CHATGPT), oracle, online = false))
    assertEquals(0, oracle.calls)
    assertNull("no provider was avoided when there was none", LocalCounters.peek()[LocalCounters.Key.LEARNING_AI_AVOIDED])
  }
}
