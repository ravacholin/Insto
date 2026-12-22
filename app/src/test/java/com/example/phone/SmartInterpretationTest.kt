package com.example.phone

import com.example.ai.AiFunction
import com.example.ai.AiModelConfig
import com.example.ai.AiModelPlanner
import com.example.ai.AiProfile
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Etapa 3 (docs/INTERPRETACION-HIBRIDA.md): perfil Inteligente y revisión de planes. */
class SmartInterpretationTest {
  @Before fun setUp() = ReconciliationLog.clear()
  @After fun tearDown() = ReconciliationLog.clear()

  @Test fun inteligenteEsUnPerfilDelCentroQueSeGuardaYUsaLosModelosRecomendados() {
    val smart = AiModelConfig(AiProfile.SMART, explicit = true)
    assertEquals(AiProfile.SMART, AiModelConfig.decode(smart.encode()).profile)
    assertTrue(AiModelConfig.valid(smart.encode()))
    for (function in AiFunction.entries)
      assertEquals(AiModelPlanner.plan(function, AiModelConfig(AiProfile.AUTO)).models(), AiModelPlanner.plan(function, smart).models())
    // Solo local sigue sin modelos remotos y sin preguntas especializadas; Rápido, sin segundas opiniones.
    assertTrue(AiModelPlanner.all(AiModelConfig(AiProfile.LOCAL_ONLY)).none { it.remote })
    assertEquals(listOf(1, 2, 0, 0, 1), AiProfile.entries.map { it.semanticBudget })
    assertEquals(listOf(AiProfile.SMART), AiProfile.entries.filter { it.reviewsPlans })
  }

  @Test fun unPlanNoPrometeLoQueNingunPasoPuedeProgramarNiSeDeshaceASiMismo() {
    val wifiAndTorch = listOf(PhoneCommand.Settings("wifi"), PhoneCommand.Torch(true))
    assertEquals(PlanReview.DEFERRED, PlanReview.problem("apagá el wifi y prendé la linterna en diez minutos", wifiAndTorch))
    assertEquals(PlanReview.DEFERRED, PlanReview.problem("Abrí Spotify y prendé la linterna mañana", wifiAndTorch))
    assertNull(PlanReview.problem("apagá el wifi y prendé la linterna", wifiAndTorch))
    assertNull(PlanReview.problem("poné un temporizador de diez minutos y prendé la linterna",
      listOf(PhoneCommand.Timer(600), PhoneCommand.Torch(true))))
    assertNull(PlanReview.problem("mandá «nos vemos mañana» y prendé la linterna", wifiAndTorch))
    assertNull(PlanReview.problem("prendé la linterna en diez minutos", listOf(PhoneCommand.Torch(true))))
    assertEquals(PlanReview.UNDONE, PlanReview.problem("prendé y apagá la linterna",
      listOf(PhoneCommand.Torch(true), PhoneCommand.Torch(false))))
  }

  private fun providers(ask: suspend (DecisionQuestionSet, String) -> DecisionAnswers): Pair<InterpretationProviders, DecisionsCircuitBreaker> {
    val breaker = DecisionsCircuitBreaker()
    val router = HybridPhoneRouter({ true }, object : DecisionClassifier {
      override suspend fun classify(text: String): SemanticDecision = error("No classification")
      override suspend fun ask(set: DecisionQuestionSet, input: String) = ask(set, input)
    })
    return InterpretationProviders(router, StructuredCommandExtractor { error("No extraction") }, null, null, breaker) to breaker
  }

  private fun faithful(set: DecisionQuestionSet, yes: Double) = DecisionAnswers(set.id, set.version, emptyMap(), mapOf("faithful" to yes))

  @Test fun inteligenteRevisaElPlanSoloConPresupuestoYSoloUnNoClaroLoDetiene() = runTest {
    val plan = InterpretationResult.Plan(listOf(PhoneCommand.Settings("wifi"), PhoneCommand.Torch(true)))
    val request = InterpretationRequest("apagá el wifi y prendé la linterna")
    var asked = 0
    var inputs = ""
    val (clear, breaker) = providers { set, input -> asked++; inputs = input; assertEquals("plan-review-1", set.version); faithful(set, .01) }
    val review = PlanReview(clear, breaker)
    assertEquals(InterpretationResult.Clarification(PlanReview.UNFAITHFUL, "plan", "plan"),
      withContext(RecoveryBudget(2)) { review.review(request, plan, semantic = true) })
    assertTrue(inputs.contains("pasos") && !inputs.contains("com."))
    // Sin presupuesto, sin el perfil o con un solo paso: no se pregunta.
    assertEquals(plan, withContext(RecoveryBudget(0)) { review.review(request, plan, semantic = true) })
    assertEquals(plan, withContext(RecoveryBudget(2)) { review.review(request, plan, semantic = false) })
    val single = InterpretationResult.Plan(listOf(PhoneCommand.Torch(true)))
    assertEquals(single, withContext(RecoveryBudget(2)) { review.review(request, single, semantic = true) })
    assertEquals(1, asked)
    // Una duda o una falla dejan el plan para la confirmación de la persona.
    val (doubt, doubtBreaker) = providers { set, _ -> faithful(set, .4) }
    assertEquals(plan, withContext(RecoveryBudget(2)) { PlanReview(doubt, doubtBreaker).review(request, plan, semantic = true) })
    val (broken, brokenBreaker) = providers { _, _ -> throw DecisionException("caído", GeminiFailureKind.SERVER) }
    assertEquals(plan, withContext(RecoveryBudget(2)) { PlanReview(broken, brokenBreaker).review(request, plan, semantic = true) })
  }
}
