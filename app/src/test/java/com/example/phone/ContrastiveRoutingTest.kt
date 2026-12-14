package com.example.phone

import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * The contrastive examples of docs/ENRUTAMIENTO-SEMANTICO.md: what the phone resolves, recognizes or leaves to one
 * Decisions call, and what the Decisions request says about the boundaries.
 */
class ContrastiveRoutingTest {
  private val parser = PhoneCommandParser()

  @Test fun thePhoneKeepsWhatItResolves() {
    for (text in listOf("¿Qué tengo mañana en mi calendario?", "¿Cuánto falta para que termine el temporizador?"))
      assertNotEquals(text, PhoneRoute.Instinct, parser.parse(text))
    // «Avisame en diez minutos» is the phone's own reminder: never an external destination.
    assertTrue(RequestSafetyPolicy.isIndirectPhoneRequest("Avisame en diez minutos"))
    assertNull(DestinationCues.recognized("Avisame en diez minutos"))
    // «Mandale un WhatsApp a Juan» lacks its message: Decisions picks the phone's WhatsApp, never a destination here.
    assertNull(DestinationCues.recognized("Mandale un WhatsApp a Juan"))
    assertNull(DestinationCues.explicit("Mandale un WhatsApp a Juan", "Dot"))
  }

  @Test fun unequivocalContrastsAreRecognizedWithoutAProvider() {
    for ((text, expected) in listOf(
      "Qué es RAG" to Destination.CHATGPT,
      "Explicame cómo funciona Kotlin" to Destination.CHATGPT,
      "Escribime un correo" to Destination.CHATGPT,
      "Revisá los últimos PR de Insto" to Destination.DOT,
      "¿Cuándo vence mi próxima factura?" to Destination.DOT,
      "Mandá este correo" to Destination.DOT,
      "Buscame un turno con el dentista" to Destination.DOT,
      "Avisame cuando anuncien una muestra nueva" to Destination.DOT,
      "Investigá las últimas modificaciones de mi repositorio" to Destination.DOT,
    )) assertEquals(text, expected, DestinationCues.recognized(text))
    // Left to Decisions: public facts that are not phrased as an unequivocal general request.
    assertNull(DestinationCues.recognized("Cuándo juega Boca"))
  }

  @Test fun theDecisionsRequestStatesTheBoundariesWithContrastingExamples() {
    val instructions = GeminiDecisionsClient.buildRequest("x").getJSONObject("questions").getJSONObject("action")
      .getString("instructions")
    for (example in listOf("cuándo juega Boca", "cuándo vence mi próxima factura", "escribime un correo", "mandá este correo",
      "mandale un WhatsApp a Juan", "avisame cuando anuncien una muestra"))
      assertTrue(example, instructions.contains(example))
    assertTrue(ExternalChoices.descriptions.values.all { it.length <= 150 })
  }

  @Test fun aClearlyExternalRequestStartsNoSpeculativeExtraction() = runTest {
    var started = false
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      SemanticDecision(ExternalChoices.GENERAL_QUERY, .99, .99, .99, .99)
    }), StructuredCommandExtractor { error("No extraction expected") },
      fallback = StructuredCommandExtractor { started = true; awaitCancellation() }, speculation = FallbackSpeculation.ALWAYS)
    val text = "¿Cuándo juega Boca?"
    val result = coordinator.interpret(InterpretationRequest(text), parser.parse(text))
    assertEquals(Destination.CHATGPT, (result as InterpretationResult.External).destination)
    assertFalse("the fallback's extraction is not started ahead of need", started)
  }
}
