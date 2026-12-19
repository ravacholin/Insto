package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Grammar is not intent (docs/ENRUTAMIENTO-SEMANTICO.md, «Intención y lenguaje»): a «cuando», a «si», a negation, a
 * quote, a missing accent or question mark never refuse a request by themselves. Only a phone action held by a
 * condition is kept from running. Decisions is an oracle that answers the destination each text deserves, so every
 * case also checks that the phone does not refuse before asking it.
 */
class IntentVersusLanguageTest {
  private val parser = PhoneCommandParser()

  private class Oracle(val choice: String) {
    var calls = 0
    fun coordinator() = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      calls++; SemanticDecision(choice, .99, .99, .99, .99)
    }), StructuredCommandExtractor { error("No extraction expected") })
  }

  private suspend fun route(text: String, choice: String): InterpretationResult =
    Oracle(choice).coordinator().interpret(InterpretationRequest(text), parser.parse(text))

  /** Questions: they reach ChatGPT (or a native answer on the phone), never a refusal. */
  private val questions = listOf(
    "cuando juega Boca", "cuándo juega Boca", "Cuando juega boca?", "cuando juega voca",
    "cuando abre el museo", "cuándo abre el Museo de Bellas Artes", "cuando cierra la farmacia de la esquina",
    "cuando sale el próximo tren", "cuando sale el proximo tren a Tigre", "cuando empieza el mundial",
    "qué pasa si llueve mañana", "que pasa si llueve manana", "qué pasaría si no pago la luz",
    "por qué no funciona Spotify", "por que no funciona spotify", "porque no anda el wifi del bar",
    "escribime un cuento que empiece con «cuando llegó a casa»",
    "escribime un cuento que empiece con \"cuando llegó a casa\"",
    "suponete que gano la lotería, qué hago con la plata", "imaginate un mundo sin internet",
    "si llueve, ¿conviene salir en bici?", "decime si conviene comprar dólares",
    "como se dice cuando en ingles", "che, cuando es el feriado de diciembre",
    "\"Cuando llegue el invierno\" de quién es",
    // Indirect, without accents or question marks, as a recognizer writes them.
    "me podes decir cuando juega river", "sabes cuando sale el tren a la plata", "a que hora abre el museo",
    "cuando es el proximo feriado", "si mañana hace frío qué me pongo", "y si llueve que hacemos",
  )

  /** Tasks for the Dot: a watch, an errand, a record outside the phone. */
  private val tasks = listOf(
    "cuando vence mi próxima factura", "cuando vence mi proxima factura de luz", "cuándo llega mi pedido de Mercado Libre",
    "averiguá si hay entradas disponibles", "averigua si hay entradas para Coldplay", "fijate si hay entradas disponibles",
    "avisame cuando anuncien una muestra", "avisame cuando anuncien una muestra nueva en el Malba",
    "cuando salga la nueva temporada avisame", "si baja el dólar avisame",
    "cuando llegue a casa revisá mis correos",
  )

  /** Statements and problems: not prohibitions, not refusals. */
  private val statements = listOf(
    "no encuentro la aplicación del SMN", "no encuentro la aplicacion del smn", "no me anda el bluetooth del auto",
  )

  /** Phone actions held by a condition: never run now, never delegated as if unconditional. */
  private val heldActions = listOf(
    "apagá el wifi cuando llegue a casa", "cuando llegue a casa apagá el wifi", "si llueve pausá la música",
    "cuando termine el partido, apagá la música", "si suena el timbre bajá el volumen", "prendé la linterna si está oscuro",
  )

  private fun accepted(result: InterpretationResult) = result !is InterpretationResult.Rejected

  @Test fun questionsAndTasksAreNeverRefusedForTheirGrammar() = runTest {
    val wrong = mutableListOf<String>()
    for (text in questions) {
      val result = route(text, "general_query")
      if (!accepted(result) || result is InterpretationResult.External && result.destination == Destination.DOT)
        wrong += "$text -> $result"
    }
    for (text in tasks) {
      val result = route(text, "delegated_task")
      if (result !is InterpretationResult.External || result.destination == Destination.CHATGPT) wrong += "$text -> $result"
    }
    for (text in statements) {
      val result = route(text, "general_query")
      if (!accepted(result) || result is InterpretationResult.Plan) wrong += "$text -> $result"
    }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }

  @Test fun aPhoneActionHeldByAConditionNeverRunsNowNorLeaves() = runTest {
    val wrong = mutableListOf<String>()
    for (text in heldActions) for (choice in listOf("general_query", "delegated_task", "unsupported")) {
      val result = route(text, choice)
      if (result is InterpretationResult.Direct || result is InterpretationResult.Plan || result is InterpretationResult.External)
        wrong += "$text ($choice) -> $result"
    }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }

  /** The execution condition holds phone actions only; questions, tasks and timed notices hold nothing. */
  @Test fun theExecutionConditionIsSeparateFromTheDestination() {
    for (text in listOf("si fuera de noche, prendería la linterna", "seguí contando el tiempo si no llegué",
      "pará lo que estoy escuchando si entra una llamada") + heldActions)
      assertTrue(text, RequestSafetyPolicy.executionCondition(text)?.reason == RejectionReason.BLOCKING_CONDITION)
    for (text in listOf("cuando juega Boca?", "avisame cuando anuncien una muestra", "averiguá si hay entradas disponibles",
      "avisame cuando pasen diez minutos", "recordame cuando sean las cinco", "Bajá el volumen"))
      assertTrue(text, RequestSafetyPolicy.executionCondition(text) == null)
  }

  @Test fun aHeldActionSaysWhatIsMissingConcretely() {
    for (text in heldActions) {
      val refusal = RequestSafetyPolicy.refusal(text)
      assertTrue(text, refusal?.reason == RejectionReason.BLOCKING_CONDITION)
      assertTrue(text, refusal!!.message.contains("condición") && refusal.message.contains("No se ejecutó nada"))
    }
  }
}
