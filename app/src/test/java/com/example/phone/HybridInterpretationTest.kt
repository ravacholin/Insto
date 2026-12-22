package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Before
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Etapa 1 (docs/INTERPRETACION-HIBRIDA.md): rechazos por la forma revisados por Decisions; evidencia y reconciliación.
 * «Si podés» y las demás fórmulas de la lista ya no llegan a la revisión ([CourtesyFormulasTest]): acá, «si tenés ganas».
 */
class HybridInterpretationTest {
  @Before fun setUp() = ReconciliationLog.clear()
  @After fun tearDown() = ReconciliationLog.clear()

  private class Calls { var n = 0 }

  /** What the specialized review answers: the intent named, P(pending condition), P(explicit now). */
  private data class Review(val intent: String, val p: Double = .99, val pending: Double = .01, val explicit: Double = .99)

  private fun answers(review: Review): DecisionAnswers {
    val intents = DecisionQuestionSets.refusalReview.questions.getValue("intent") as DecisionQuestionSet.Question.Choice
    val rest = (1 - review.p) / (intents.criteria.size - 1)
    return DecisionAnswers("refusal-review", "refusal-review-1",
      mapOf("intent" to (linkedMapOf(review.intent to review.p) + intents.criteria.keys.filter { it != review.intent }.associateWith { rest })),
      mapOf("pending_condition" to review.pending, "explicit_now" to review.explicit))
  }

  private fun coordinator(
    calls: Calls = Calls(),
    enabled: Boolean = true,
    online: Boolean = true,
    review: suspend () -> Review,
  ) = GeminiCoordinator(HybridPhoneRouter({ enabled }, object : DecisionClassifier {
    override suspend fun classify(text: String): SemanticDecision = error("The review never classifies")
    override suspend fun ask(set: DecisionQuestionSet, input: String): DecisionAnswers {
      calls.n++
      assertEquals(DecisionQuestionSets.refusalReview, set)
      return answers(review())
    }
  }), StructuredCommandExtractor { error("No extraction expected") }, online = { online })

  private fun sure(choice: String) = SemanticDecision(choice, .99, .99, .99, .99)

  @Test fun elNucleoDeLaOrdenSeLeeSinLaCondicion() {
    val cases = mapOf(
      "si podés, prendé la linterna" to "prendé la linterna",
      "prendé la linterna si podés" to "prendé la linterna",
      "si no es molestia, poné una alarma a las 7" to "poné una alarma a las 7",
      "che, si podés pausá la música" to "pausá la música",
      "cuando puedas, apagá el wifi" to "apagá el wifi",
      "si te parece, abrí Spotify" to "abrí Spotify",
      // Structure only: whether the condition is real is decided semantically, never here.
      "si llueve, prendé la linterna" to "prendé la linterna",
    )
    for ((text, core) in cases) assertEquals(text, core, RequestSafetyPolicy.orderWithoutCondition(text))
    assertNull(RequestSafetyPolicy.orderWithoutCondition("prendé la linterna"))
  }

  @Test fun losRechazosRealesNoSonRevisables() {
    assertEquals(RefusalNature.PROHIBITION, RequestSafetyPolicy.refusal("no prendas la linterna")?.nature)
    assertEquals(RefusalNature.DELIVERY_PROHIBITION, RequestSafetyPolicy.refusal("no le preguntes a ChatGPT qué es RAG")?.nature)
    assertEquals(RefusalNature.UNSUPPORTED_RESTRICTION, RequestSafetyPolicy.refusal("ruta a casa sin peajes")?.nature)
    assertEquals(RefusalNature.CONDITION, RequestSafetyPolicy.refusal("si tenés ganas, prendé la linterna")?.nature)
    val condition = RequestSafetyPolicy.refusal("si tenés ganas, prendé la linterna")!!
    val c = coordinator { Review("torch_on") }
    assertFalse(c.reviewsRefusal(RequestSafetyPolicy.refusal("no prendas la linterna")!!))
    assertTrue(c.reviewsRefusal(condition))
    assertFalse(coordinator(online = false) { Review("torch_on") }.reviewsRefusal(condition))
    assertFalse(coordinator(enabled = false) { Review("torch_on") }.reviewsRefusal(condition))
  }

  @Test fun unaCortesiaQueDecisionsLeeComoPedidoSeConfirmaAntesDeEjecutar() = runTest {
    val calls = Calls()
    for ((text, command) in listOf(
      "si tenés ganas, prendé la linterna" to PhoneCommand.Torch(true),
      "cuando tengas ganas, prendé la linterna" to PhoneCommand.Torch(true),
      "prendé la linterna si tenés ganas" to PhoneCommand.Torch(true),
    )) {
      val result = coordinator(calls) { Review("torch_on") }.interpret(InterpretationRequest(text), PhoneRoute.Instinct)
      assertEquals(text, InterpretationResult.Plan(listOf(command), reviewed = true), result)
    }
    assertEquals(3, calls.n)
    assertTrue(ReconciliationLog.snapshot().any { it.outcome == ResolutionOutcome.ADOPT_SEMANTIC_CONFIRMED })
  }

  @Test fun unaCondicionRealSigueRetenidaConElMismoMensaje() = runTest {
    for (text in listOf("si llueve, prendé la linterna", "prendé la linterna cuando llegue", "en caso de que llueva prendé la linterna")) {
      val expected = RequestSafetyPolicy.refusal(text)!!.asResult()
      // A pending condition, a doubt about it, a request that is not explicit, too little certainty, or no action.
      for (review in listOf(Review("torch_on", pending = .9), Review("torch_on", pending = .2), Review("torch_on", explicit = .6),
        Review("torch_on", p = .9), Review(DecisionQuestionSets.OTHER))) {
        assertEquals("$text $review", expected, coordinator { review }.interpret(InterpretationRequest(text), PhoneRoute.Instinct))
      }
    }
    assertTrue(ReconciliationLog.snapshot().toString(), ReconciliationLog.snapshot().any { it.outcome == ResolutionOutcome.CONFIRM_REFUSAL })
  }

  @Test fun laClasificacionMultidimensionalSigueSinRelajarCondiciones() {
    // The classification's own dimensions still turn a conditioned phone action into «unsupported».
    val dimensions = DecisionDimensions(mapOf(DecisionsDimensions.INSTO to .97, DecisionsDimensions.CHATGPT to .03),
      mapOf("torch_on" to .98, DecisionsDimensions.OTHER to .02), request = .9, prohibition = .01, condition = .93,
      compound = .02, needsContext = .01)
    assertEquals(ExternalChoices.UNSUPPORTED, MultidimensionalPolicy.combine(dimensions, contextual = false).decision.choice)
  }

  @Test fun unClasificadorSinPreguntasEspecializadasDejaElRechazo() = runTest {
    // Test doubles and older clients only classify: the refusal stands and the circuit is not touched.
    val text = "si tenés ganas, prendé la linterna"
    val breaker = DecisionsCircuitBreaker()
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { sure("torch_on") }),
      StructuredCommandExtractor { error("No extraction expected") }, breaker = breaker)
    repeat(5) { assertEquals(RequestSafetyPolicy.refusal(text)!!.asResult(), c.interpret(InterpretationRequest(text), PhoneRoute.Instinct)) }
    assertFalse(breaker.openRecently())
  }

  @Test fun unaFallaTecnicaNuncaRelajaElRechazo() = runTest {
    val text = "si tenés ganas, prendé la linterna"
    for (failure in listOf<suspend () -> Review>({ throw DecisionException("caído", GeminiFailureKind.SERVER) },
      { throw IllegalStateException("respuesta rota") })) {
      val calls = Calls()
      val result = coordinator(calls, review = failure).interpret(InterpretationRequest(text), PhoneRoute.Instinct)
      assertEquals(RequestSafetyPolicy.refusal(text)!!.asResult(), result)
      assertEquals(1, calls.n)
    }
  }

  @Test fun sinConexionOSinDecisionsNoSeConsultaNada() = runTest {
    val text = "si tenés ganas, prendé la linterna"
    for ((enabled, online) in listOf(false to true, true to false)) {
      val calls = Calls()
      val result = coordinator(calls, enabled, online) { Review("torch_on") }.interpret(InterpretationRequest(text), PhoneRoute.Instinct)
      assertEquals(RejectionReason.BLOCKING_CONDITION, (result as InterpretationResult.Rejected).reason)
      assertEquals(0, calls.n)
    }
  }

  @Test fun unaProhibicionNuncaLlegaADecisions() = runTest {
    val calls = Calls()
    val result = coordinator(calls) { Review("torch_on") }.interpret(InterpretationRequest("no prendas la linterna"), PhoneRoute.Instinct)
    assertEquals(RejectionReason.PROHIBITED, (result as InterpretationResult.Rejected).reason)
    assertEquals(0, calls.n)
  }

  @Test fun unaIntencionDistintaDeLaOrdenLeidaNoEjecutaNada() = runTest {
    val text = "si tenés ganas, prendé la linterna"
    val result = coordinator { Review("torch_off") }.interpret(InterpretationRequest(text), PhoneRoute.Instinct)
    assertEquals(RequestSafetyPolicy.refusal(text)!!.asResult(), result)
    assertTrue(ReconciliationLog.snapshot().any { it.discrepancy == DiscrepancyKind.INTENT_MISMATCH })
  }

  @Test fun unDatoFaltantePideAclaracionSinLaCondicion() = runTest {
    val result = coordinator { Review("alarm") }.interpret(InterpretationRequest("si tenés ganas, poné una alarma"), PhoneRoute.Instinct)
    result as InterpretationResult.Clarification
    assertEquals("poné una alarma", result.source)
  }

  @Test fun unaHipotesisQueEsConsultaVaAChatGptConConfirmacionYNuncaComoOrden() = runTest {
    val text = "suponete que apago el wifi se corta la descarga"
    assertEquals(RefusalNature.HYPOTHESIS_OR_QUOTE, RequestSafetyPolicy.refusal(text)?.nature)
    val asked = coordinator { Review(ExternalChoices.GENERAL_QUERY, pending = .5) }.interpret(InterpretationRequest(text), PhoneRoute.Instinct)
    asked as InterpretationResult.External
    assertEquals(Destination.CHATGPT, asked.destination)
    assertTrue(asked.needsConfirmation)
    val ordered = coordinator { Review("settings") }.interpret(InterpretationRequest(text), PhoneRoute.Instinct)
    assertEquals(RejectionReason.UNSAFE_OR_HYPOTHETICAL, (ordered as InterpretationResult.Rejected).reason)
  }

  @Test fun laPoliticaNoRevisaLoEnseñadoNiLasRestricciones() {
    val sure = InterpretationCandidate(EvidenceKind.SEMANTIC, choice = "torch_on", confidence = .99, affirmative = true)
    for (nature in RefusalNature.entries.filter { !it.reviewable })
      assertEquals(ResolutionOutcome.KEEP_LOCAL, ReconciliationPolicy.reviewRefusal(
        InterpretationCandidate(nature.evidence, refusal = nature), sure).outcome)
    val condition = InterpretationCandidate(EvidenceKind.PARSER_INFERENCE, command = PhoneCommand.Torch(true), refusal = RefusalNature.CONDITION)
    assertEquals(ResolutionOutcome.ADOPT_SEMANTIC_CONFIRMED, ReconciliationPolicy.reviewRefusal(condition, sure).outcome)
    assertEquals(ResolutionOutcome.UNRESOLVED, ReconciliationPolicy.reviewRefusal(condition, sure.copy(confidence = .9)).outcome)
    assertEquals(ResolutionOutcome.UNRESOLVED, ReconciliationPolicy.reviewRefusal(condition, sure.copy(affirmative = false)).outcome)
    assertEquals(ResolutionOutcome.UNRESOLVED, ReconciliationPolicy.reviewRefusal(condition, null).outcome)
    assertEquals(ResolutionOutcome.CONFIRM_REFUSAL, ReconciliationPolicy.reviewRefusal(condition,
      sure.copy(refusal = RefusalNature.CONDITION)).outcome)
    // Taught by the person: never revised, whatever its form.
    assertEquals(ResolutionOutcome.KEEP_LOCAL, ReconciliationPolicy.reviewRefusal(condition.copy(origin = EvidenceKind.USER_TAUGHT), sure).outcome)
  }

  @Test fun elConjuntoDePreguntasCumpleElContratoEstricto() {
    val set = DecisionQuestionSets.refusalReview
    val request = set.request("si tenés ganas, prendé la linterna")
    assertEquals(setOf("intent", "pending_condition", "explicit_now"), request.getJSONObject("questions").keys().asSequence().toSet())
    val parsed = set.parse(org.json.JSONObject().put("answers", org.json.JSONObject()
      .put("intent", org.json.JSONObject().put("type", "choice").put("choice", "torch_on").put("confidence", .98)
        .put("probabilities", org.json.JSONObject((set.questions.getValue("intent") as DecisionQuestionSet.Question.Choice)
          .criteria.keys.associateWith { if (it == "torch_on") .98 else .02 / 80 }.let { m ->
            val others = m.size - 1; m.mapValues { (k, _) -> if (k == "torch_on") .98 else .02 / others } })))
      .put("pending_condition", org.json.JSONObject().put("type", "noul").put("noul", .01).put("confidence", .99))
      .put("explicit_now", org.json.JSONObject().put("type", "noul").put("noul", .97).put("confidence", .97))))
    assertEquals("torch_on", parsed.choice("intent"))
    assertEquals(.97, parsed.yes("explicit_now"), 1e-9)
    // A missing answer invalidates the whole response.
    assertTrue(runCatching { set.parse(org.json.JSONObject().put("answers", org.json.JSONObject())) }.isFailure)
  }

  @Test fun unaCorreccionEnseñadaGanaSinRevision() = runTest {
    val calls = Calls()
    val text = "si tenés ganas, prendé la linterna"
    val c = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { calls.n++; sure("torch_off") }),
      StructuredCommandExtractor { error("No extraction expected") },
      lookupCorrection = { LearnedCorrection.Internal(PhoneCommand.Torch(true)) })
    assertEquals(InterpretationResult.Direct(PhoneCommand.Torch(true), learned = true),
      c.interpret(InterpretationRequest(text), PhoneRoute.Instinct))
    assertEquals(0, calls.n)
  }
}
