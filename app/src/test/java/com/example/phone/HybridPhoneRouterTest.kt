package com.example.phone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class HybridPhoneRouterTest {
  private val parser = PhoneCommandParser()
  private val router = router("general_query")
  private fun router(choice: String, score: Double = .99, safe: Double = .99) =
    HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision(choice, score, score, safe, .99) })

  /** What the coordinator does with a request the phone does not read and this classification. */
  private suspend fun interpret(router: HybridPhoneRouter) = GeminiCoordinator(router,
    StructuredCommandExtractor { error("No extraction expected") }).interpret(InterpretationRequest("pedido original"), PhoneRoute.Instinct)

  private fun runs(result: InterpretationResult) = result is InterpretationResult.Direct || result is InterpretationResult.Plan

  @Test fun semanticChoiceResolvesARegisteredAction() {
    assertEquals(PhoneRoute.Local(PhoneCommand.Torch(true)), router.resolve("torch_on", "iluminá con la linterna"))
    assertEquals(PhoneRoute.Local(PhoneCommand.Media(MediaOp.NEXT)), router.resolve("media_next", "pasá al tema que sigue"))
  }
  @Test fun lowConfidenceUnsafeAndNoMatchNeverExecute() = runBlocking {
    for (hybrid in listOf(router("torch_on", .94), router("torch_on", safe = .01), router("unsupported"), router("general_query")))
      interpret(hybrid).let { assertFalse(it.toString(), runs(it)) }
  }
  @Test fun invalidProviderScoresAndInventedIdsNeverExecute() = runBlocking {
    for (hybrid in listOf(router("torch_on", Double.NaN), router("arbitrary_intent")))
      interpret(hybrid).let { assertFalse(it.toString(), runs(it)) }
  }
  @Test fun networkErrorsNeverExecute() = runBlocking {
    val result = interpret(HybridPhoneRouter({ true }, DecisionClassifier { throw DecisionException("Error de conexión") }))
    assertFalse(result.toString(), runs(result))
    assertNotNull("a technical failure, not an unknown request", result.failureCause())
  }
  @Test fun selectedIntentCannotExecuteAnotherParserAction() {
    assertTrue(parser.parse("bajá el volumen") is PhoneRoute.Local)
    assertTrue(router.resolve("alarm", "bajá el volumen") is PhoneRoute.Clarify)
  }
  @Test fun recognizedParametersAreValidatedWithoutGenerativeExtraction() {
    assertEquals(PhoneRoute.Local(PhoneCommand.Timer(600)), router.resolve("timer", "temporizador de diez minutos"))
    assertTrue(router.resolve("navigate", "guiame al lugar") is PhoneRoute.Clarify)
    assertTrue(router.resolve("alarm", "despertame mañana a las ocho") is PhoneRoute.Clarify)
  }
  @Test fun explicitPlatformSearchesAreRecoveredOnThePhone() {
    for ((text, type) in listOf("buscar rebord en YouTube" to "youtube", "buscar rebord en spotify" to "spotify")) {
      val encoded = PhoneCommandCodec.encode(checkNotNull(router.recoverSearch(text)).command)
      assertEquals(type, encoded.getString("type"))
      assertEquals("rebord", encoded.getString("query"))
    }
  }
  @Test fun searchRecoveryDoesNotExecuteNegationsQueriesConditionsOrOtherActions() {
    for (text in listOf("no buscar rebord en YouTube", "cómo buscar rebord en spotify", "si tengo wifi buscar rebord en YouTube", "buscar rebord en YouTube y apagá la linterna", "Instinct buscar rebord en YouTube", "buscá rebord si hay wifi en YouTube", "prendé la linterna"))
      assertNull(text, router.recoverSearch(text))
  }
  @Test fun recognizedSearchStillNeedsAQueryAndKeepsItsPlatform() {
    assertTrue(router.resolve("spotify", "buscar en spotify") is PhoneRoute.Clarify)
    val reply = router.reply("intent:spotify", "rebord")
    assertTrue(reply is PhoneRoute.Local)
    assertEquals("spotify", PhoneCommandCodec.encode((reply as PhoneRoute.Local).command).getString("type"))
    assertFalse(router.resolve("youtube", "buscar rebord en spotify") is PhoneRoute.Local)
  }
}
