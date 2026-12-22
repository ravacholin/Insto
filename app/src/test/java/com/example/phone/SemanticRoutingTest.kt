package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/**
 * Universal semantic routing (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): the request's examples in rioplatense Spanish,
 * the precedence that keeps the phone first, and the guarantee that only Gemini Decisions classifies, and only once.
 */
class SemanticRoutingTest {
  private val parser = PhoneCommandParser()

  /** Decisions answers [choice] and counts its calls; extraction is never expected for these cases. */
  private class Oracle(val choice: String, val probability: Double = .99, val unconditional: Double = .99,
    val runnerUp: Double = 0.0) {
    var calls = 0
    fun coordinator(lookup: suspend (InterpretationRequest) -> Destination? = { null }) =
      GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
        calls++; SemanticDecision(choice, probability, probability, unconditional, .99, runnerUp)
      }), StructuredCommandExtractor { error("No extraction expected") }, lookupDestination = lookup)
  }

  private suspend fun route(text: String, oracle: Oracle, lookup: suspend (InterpretationRequest) -> Destination? = { null }) =
    oracle.coordinator(lookup).interpret(InterpretationRequest(text), parser.parse(text))

  private fun decided(destination: Destination?, mode: DeliveryMode = DeliveryMode.AUTO, reason: ExternalReason =
    if (destination == null) ExternalReason.AMBIGUOUS else ExternalReason.CLASSIFIED) =
    InterpretationResult.External(destination, mode, DestinationBasis.DECISIONS, .99, reason)

  @Test fun knownLocalCommandsStayOnThePhoneWithoutCallingGemini() = runTest {
    for (text in listOf("Bajá el volumen al 40 %", "Poné música de Billordo", "¿Qué temperatura hace?", "¿Qué tengo mañana?")) {
      val oracle = Oracle("general_query")
      val result = route(text, oracle)
      assertTrue("$text -> $result", result is InterpretationResult.Direct)
      assertEquals(text, 0, oracle.calls)
    }
  }

  @Test fun anIncompleteLocalActionAsksForItsFieldAndNeverLeaves() = runTest {
    val oracle = Oracle("general_query")
    val result = route("Poné una alarma para mañana", oracle)
    assertTrue(result.toString(), result is InterpretationResult.Clarification)
    assertEquals("intent:alarm", (result as InterpretationResult.Clarification).context)
    assertEquals(0, oracle.calls)
  }

  @Test fun unequivocalQuestionsAndTasksAreRecognizedOnThePhone() = runTest {
    val chatGpt = listOf("¿Qué es RAG?", "Explicame cómo funciona el subjuntivo", "Escribime un poema sobre Buenos Aires",
      "que significa ojalá?", "recomendame una peli de terror", "contame una historia")
    val dot = listOf("Revisá los últimos PR de Insto", "Revisá mis correos pendientes",
      "Avisame cuando salga una nueva versión de Gemini", "Buscame un turno con el dentista",
      "Avisame cuando anuncien una muestra nueva", "fijate mis mails")
    for ((destination, texts) in listOf(Destination.CHATGPT to chatGpt, Destination.DOT to dot)) for (text in texts) {
      val oracle = Oracle("unsupported")
      assertEquals(text, InterpretationResult.External.recognized(destination, DestinationBasis.LOCAL_RULE), route(text, oracle))
      assertEquals(text, 0, oracle.calls)
    }
  }

  @Test fun everythingElseIsClassifiedByOneDecisionsCall() = runTest {
    for ((text, choice, destination) in listOf(
      Triple("Buscá una receta de okonomiyaki", "general_query", Destination.CHATGPT),
      Triple("averiguame cuánto sale el dólar hoy", "general_query", Destination.CHATGPT),
      Triple("che, qué onda con la final de anoche", "general_query", Destination.CHATGPT),
      Triple("¿Podés averiguar si tengo facturas impagas?", "delegated_task", Destination.DOT),
      Triple("a ver si me conseguís mesa para el sábado", "delegated_task", Destination.DOT),
      Triple("Si mañana llueve, avisame", "delegated_task", Destination.DOT),
    )) {
      val oracle = Oracle(choice)
      assertEquals(text, decided(destination), route(text, oracle))
      assertEquals(text, 1, oracle.calls)
    }
  }

  @Test fun aContextlessReferenceAsksWhereItGoes() = runTest {
    val oracle = Oracle("ambiguous")
    assertEquals(decided(null, DeliveryMode.CHOOSE), route("Lo del viernes", oracle))
    assertEquals(1, oracle.calls)
  }

  @Test fun prohibitionsAreSettledOnThePhoneAndNeverDelivered() = runTest {
    for (text in listOf("No le mandes nada a Juan", "No le preguntes a ChatGPT qué es RAG", "nunca se lo mandes al Dot",
      "no le consultes al dot lo de mis correos")) {
      val oracle = Oracle("general_query")
      val result = route(text, oracle)
      assertEquals(text, RejectionReason.PROHIBITED, (result as InterpretationResult.Rejected).reason)
      assertEquals(text, 0, oracle.calls)
    }
  }

  @Test fun aMixedRequestIsNeitherPartiallyExecutedNorDelegatedWhole() = runTest {
    for (text in listOf("Bajá el volumen y revisá mis correos", "Poné música, y después explicame qué es RAG",
      "prendé la linterna y preguntale a ChatGPT qué es RAG")) {
      val oracle = Oracle("delegated_task")
      val result = route(text, oracle)
      assertEquals(text, InterpretationResult.Rejected(GeminiCoordinator.MIXED_MESSAGE, RejectionReason.MIXED), result)
      assertEquals(text, 0, oracle.calls)
    }
  }

  @Test fun aConditionOnAPhoneActionIsStillRefused() = runTest {
    for (text in listOf("fijate si hay wifi y prendé la linterna", "si llueve pausá la música", "avisame en diez minutos si llueve")) {
      val oracle = Oracle("delegated_task")
      val result = route(text, oracle)
      assertTrue("$text -> $result", result !is InterpretationResult.External && result !is InterpretationResult.Direct)
    }
  }

  @Test fun aLearnedDestinationAnswersWithoutGeminiButNeverOverridesSafety() = runTest {
    val oracle = Oracle("general_query")
    val lookup: suspend (InterpretationRequest) -> Destination? = { Destination.DOT }
    assertEquals(InterpretationResult.External.recognized(Destination.DOT, DestinationBasis.LEARNED),
      route("lo de siempre con los proveedores", oracle, lookup))
    assertEquals(0, oracle.calls)
    // A phone order and a prohibition come first, whatever was learned.
    assertTrue(route("Bajá el volumen al 40 %", oracle, lookup) is InterpretationResult.Direct)
    assertTrue(route("No le mandes nada a Juan", oracle, lookup) is InterpretationResult.Rejected)
    assertEquals(0, oracle.calls)
  }

  @Test fun aDestinationDecisionsChoseIsDeliveredWithoutConfirming() = runTest {
    val text = "Buscá una receta de okonomiyaki"
    // The owner asked not to confirm a destination Decisions already chose: from the line where a phone action would
    // be verified (.85) up, it goes unasked, whatever the condition probability.
    for (oracle in listOf(Oracle("general_query", .97), Oracle("general_query", .9), Oracle("general_query", .85),
      Oracle("general_query", .99, runnerUp = .6), Oracle("general_query", .99, unconditional = .5))) {
      val result = route(text, oracle) as InterpretationResult.External
      assertEquals(Destination.CHATGPT, result.destination)
      assertEquals(DeliveryMode.AUTO, result.mode)
      assertEquals(ExternalReason.CLASSIFIED, result.reason)
    }
    // Below it Decisions is unsure: the destination is suggested and confirmed with one touch, never dropped.
    val unsure = route(text, Oracle("general_query", .8)) as InterpretationResult.External
    assertEquals(Destination.CHATGPT, unsure.destination)
    assertEquals(DeliveryMode.CONFIRM, unsure.mode)
    assertEquals(ExternalReason.LOW_CONFIDENCE, unsure.reason)
  }

  @Test fun aTechnicalFailureNeverDeliversAndAPhoneRequestIsNeverOffered() = runTest {
    val failing = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      throw DecisionException("caído", GeminiFailureKind.SERVER)
    }), StructuredCommandExtractor { error("No extraction") })
    val query = failing.interpret(InterpretationRequest("¿Dónde se juega la final?"), PhoneRoute.Instinct)
      as InterpretationResult.External
    assertNull(query.destination)
    assertEquals(DeliveryMode.CHOOSE, query.mode)
    assertEquals(GeminiFailureKind.SERVER, query.failure?.kind)
    // A failed or uncertain phone request is kept as a failure, never turned into an external one.
    assertTrue(failing.interpret(InterpretationRequest("dejalo en silencio un rato"), PhoneRoute.Instinct) is InterpretationResult.Failure)
  }

  @Test fun theLegacyAgentChoiceIsNoLongerAValidDecisionsAnswer() = runTest {
    val result = route("Buscá una receta de okonomiyaki", Oracle("instinct"))
    assertTrue(result.toString(), result is InterpretationResult.Failure)
    assertFalse(LocalIntentRegistry.default.choices.containsKey(ExternalChoices.LEGACY_INSTINCT))
    assertTrue(ExternalChoices.ids.all { it in LocalIntentRegistry.default.choices })
  }

  /** The request's examples as a reproducible summary (docs/metrics/external-routing.md); no provider is real. */
  @Test fun corpusSummaryCountsWhereEachRequestWasDecided() = runTest {
    val corpus = listOf(
      "Bajá el volumen al 40 %" to "volume_set", "Poné música de Billordo" to "spotify", "¿Qué temperatura hace?" to "weather",
      "¿Qué tengo mañana?" to "calendar", "¿Qué es RAG?" to "general_query", "Explicame cómo funciona el subjuntivo" to "general_query",
      "Buscá una receta de okonomiyaki" to "general_query", "Escribime un poema sobre Buenos Aires" to "general_query",
      "Revisá los últimos PR de Insto" to "delegated_task", "Revisá mis correos pendientes" to "delegated_task",
      "¿Podés averiguar si tengo facturas impagas?" to "delegated_task", "Avisame cuando salga una nueva versión de Gemini" to "delegated_task",
      "Buscame un turno con el dentista" to "delegated_task", "Poné una alarma para mañana" to "alarm", "Lo del viernes" to "ambiguous",
      "No le mandes nada a Juan" to "general_query", "Bajá el volumen y revisá mis correos" to "delegated_task",
    )
    val counts = sortedMapOf<String, Int>()
    var calls = 0
    for ((text, choice) in corpus) {
      val oracle = Oracle(choice)
      val key = when (val result = route(text, oracle)) {
        is InterpretationResult.External -> "external_${result.basis.name.lowercase()}_${result.mode.name.lowercase()}"
        else -> result.javaClass.simpleName.lowercase()
      }
      counts[key] = (counts[key] ?: 0) + 1
      calls += oracle.calls
    }
    println("EXTERNAL_ROUTING requests=${corpus.size} decisions_calls=$calls " + counts.entries.joinToString(" ") { "${it.key}=${it.value}" })
    assertEquals(3, calls)
    assertEquals(corpus.size, counts.values.sum())
  }
}
