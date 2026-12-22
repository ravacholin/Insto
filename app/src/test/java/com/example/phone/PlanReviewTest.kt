package com.example.phone

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** La revisión de planes (docs/INTERPRETACION-HIBRIDA.md, «Planes»): determinista, siempre activa y sin consultas. */
class PlanReviewTest {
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

  @Test fun unPlanDelTelefonoQueSeDeshacePreguntaSinConsultarANadie() = runTest {
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("Un plan no se consulta") }),
      StructuredCommandExtractor { error("Un plan no se consulta") })
    suspend fun read(text: String) = coordinator.interpret(InterpretationRequest(text), PhoneCommandParser().parse(text))
    assertEquals(InterpretationResult.Clarification(PlanReview.UNDONE, "plan", "plan"),
      read("Prendé la linterna y después apagá la linterna"))
    assertEquals(InterpretationResult.Plan(listOf(PhoneCommand.Torch(true), PhoneCommand.Media(MediaOp.PAUSE))),
      read("Prendé la linterna y después pausá la música"))
  }
}
