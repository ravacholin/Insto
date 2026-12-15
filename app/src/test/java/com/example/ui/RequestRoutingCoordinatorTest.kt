package com.example.ui

import com.example.phone.AppOption
import com.example.phone.AssistantRouting
import com.example.phone.ContactOption
import com.example.phone.CorrectableAction
import com.example.phone.LocalPreinterpretation
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.RejectionReason
import com.example.phone.VolumeOp
import com.example.phone.WorkflowSnapshot
import com.example.phone.WorkflowStep
import com.example.ui.RequestRoutingCoordinator.Options
import com.example.ui.RequestRoutingCoordinator.Pending
import com.example.ui.RequestRoutingCoordinator.Rectification
import com.example.ui.RequestRoutingCoordinator.Review
import com.example.ui.RequestRoutingCoordinator.Selection
import com.example.ui.RequestRoutingCoordinator.Turn
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RequestRoutingCoordinatorTest {
  private val parser = PhoneCommandParser()
  private val prepared = PhoneRoute.Local(PhoneCommand.Torch(true))
  private val preinterpretation = LocalPreinterpretation({ prepared }, validity = { Unit }, count = {})
  private val pending = Pending(null, false, false, null, Options(emptyList(), emptyList(), emptyList()))
  private val weather = AssistantRouting.WeatherQuery.RAIN.command
  private val router = RequestRoutingCoordinator(parser, preinterpretation, { text ->
    weather.takeIf { text == "paraguas" }
  }, CorrectableAction())

  @Test fun cancellationsAndProhibitionsWinBeforeRectificationOrDelegation() {
    val withAction = pending.copy(confirmation = PhoneCommand.Torch(true))
    assertEquals(Review.Cancel, router.review(Turn("No lo hagas"), withAction))
    assertTrue(router.review(Turn("No lo hagas"), pending) is Review.Retain)
    val prohibition = router.review(Turn("No actives No molestar"), pending) as Review.Refused
    assertEquals(RejectionReason.PROHIBITED, prohibition.refusal.reason)
    assertFalse(router.allowsAgentOffer("No actives No molestar", RejectionReason.NOT_UNDERSTOOD,
      "Sin resultado", false, pending, false))
    assertNull(router.review(Turn("Activá No molestar"), pending))
  }

  @Test fun anaphoricRectificationUsesOnlyThePendingActionAndStopsDuringAConfirmedWorkflow() {
    val turn = Turn("No, mejor ponelo al 30")
    val volume = PhoneCommand.Volume(VolumeOp.SET, 50)
    assertTrue(router.rectification(turn, pending) { emptyList() } is Rectification.Retain)
    val withAction = pending.copy(confirmation = volume)
    assertEquals(Rectification.Reroute("poné el volumen al 30 %", cancelPending = true, keepVoice = false),
      router.rectification(turn, withAction) { listOf(volume) })
    val workflow = WorkflowSnapshot(steps = listOf(WorkflowStep(volume)), confirmed = true)
    assertTrue(router.rectification(turn, pending.copy(workflow = workflow)) {
      error("A confirmed workflow must be continued or cancelled before the reference can be read")
    } is Rectification.Retain)
  }

  @Test fun numericChoicesKeepTheirPriorityAndFreshQuestionsDoNotPickAnOption() {
    val ana = ContactOption("Ana", "+5491155555555")
    val app = AppOption("Mapas", "example.maps")
    val withChoices = pending.copy(options = Options(listOf(ana), listOf(RepeatOption("1", "Una acción")), listOf(app)))
    assertEquals(Selection.Contact(ana), router.select(router.classify(Turn("uno"), PhoneRoute.Instinct), withChoices))
    assertTrue(router.select(router.classify(Turn("opción cuatro"), PhoneRoute.Instinct), withChoices) is Selection.Retain)
    assertNull(router.select(router.classify(Turn("¿Cómo llego al museo?"), PhoneRoute.Instinct), withChoices))
  }

  @Test fun explicitSearchAndWeatherSkipContextBeforeInterpretation() = runTest {
    val search = RequestRoutingCoordinator.Candidate(Turn("buscá en ChatGPT"), PhoneRoute.Instinct, "historia", true)
    val withoutSearch = search.copy(search = null)
    val unexpectedContext: suspend (String, Boolean) -> ContextPanel.Request? = { _, _ ->
      error("An explicit destination must not consume a pending context choice")
    }
    assertEquals(RequestRoutingCoordinator.Next.Search("historia"), router.next(search, weather, context = unexpectedContext))
    assertEquals(RequestRoutingCoordinator.Next.Weather(weather), router.next(withoutSearch, weather, context = unexpectedContext))
    val image = ContextPanel.Request.ImageNeedsReference
    assertEquals(RequestRoutingCoordinator.Next.Context(image), router.next(withoutSearch, null) { _, _ -> image })
    assertEquals(RequestRoutingCoordinator.Next.Interpret, router.next(withoutSearch, null) { _, _ -> null })
  }

  /** Fase 3: the selector's «Insto» decides here, not in the ViewModel: a web search would open ChatGPT. */
  @Test fun aSearchChosenForInstoLeavesInsteadOfOpeningChatGpt() = runTest {
    val search = RequestRoutingCoordinator.Candidate(Turn("buscá en ChatGPT"), PhoneRoute.Instinct, "historia", true)
    val unexpectedContext: suspend (String, Boolean) -> ContextPanel.Request? = { _, _ -> error("not reached") }
    val leaves = router.next(search, weather, com.example.phone.ChosenDestination.INSTO, unexpectedContext)
      as RequestRoutingCoordinator.Next.Leaves
    assertEquals(com.example.phone.Destination.CHATGPT, leaves.result.destination)
    assertEquals(com.example.phone.DestinationBasis.LOCAL_RULE, leaves.result.basis)
    for (chosen in listOf(com.example.phone.ChosenDestination.AUTO, com.example.phone.ChosenDestination.CHATGPT))
      assertEquals(RequestRoutingCoordinator.Next.Search("historia"), router.next(search, weather, chosen, unexpectedContext))
    // Without a search, Insto changes nothing: the weather and the interpretation stay on the phone.
    val withoutSearch = search.copy(search = null)
    assertEquals(RequestRoutingCoordinator.Next.Weather(weather),
      router.next(withoutSearch, weather, com.example.phone.ChosenDestination.INSTO, unexpectedContext))
  }

  @Test fun theWeatherAliasWinsAndOnlyMatchingVoiceConsumesPreparedSpeech() = runTest {
    preinterpretation.prepare("paraguas")
    assertEquals(PhoneRoute.Local(weather), router.readLocal(Turn("paraguas"), voice = true).route)
    assertEquals(prepared, preinterpretation.take("paraguas"))

    val speech = "necesito ayuda con esto"
    preinterpretation.prepare(speech)
    assertEquals(parser.parse(speech), router.readLocal(Turn(speech), voice = false).route)
    assertEquals(prepared, router.readLocal(Turn(speech), voice = true).route)
    assertEquals(parser.parse(speech), router.readLocal(Turn(speech), voice = true).route)
  }

  @Test fun shortRepliesUseTheSharedLexiconWithAPendingConfirmation() {
    val withConfirmation = pending.copy(confirmation = PhoneCommand.Torch(true))
    val yes = Turn("Sí, dale")
    assertNull(router.review(yes, withConfirmation))
    assertNull(router.rectification(yes, withConfirmation) { listOf(PhoneCommand.Torch(true)) })
    assertEquals(true, yes.actionReply())
    assertEquals(true, Turn("dale sí").queryReply())
    assertEquals(true, Turn("sí, guardalo").reminderReply())
    assertNull("guardar is only for reminders", Turn("guardalo").actionReply())
    assertEquals(Review.Cancel, router.review(Turn("No, dejalo"), withConfirmation))
    assertEquals(false, Turn("no, dejalo").actionReply())
    // Without anything pending a «no» cancels nothing.
    assertFalse(Turn("no, dejalo").cancelsWorkflow(pending))
    assertTrue("an explicit «cancelar» still ends whatever waits", Turn("Cancelar").cancelsWorkflow(pending))
    // New content is neither: it goes on as a correction or a new request.
    assertNull(Turn("sí, pero a las 9").actionReply())
    assertFalse(Turn("no, a las 9").cancelsWorkflow(withConfirmation))
    // A fresh request is not «Confirmá el pedido o decí cancelar».
    assertNull(router.select(router.classify(Turn("mandale un mensaje a Juan que llego tarde"), PhoneRoute.Instinct), withConfirmation))
  }

  @Test fun listoContinuesAConfirmedPlanAndNeverConfirmsOne() {
    val volume = PhoneCommand.Volume(VolumeOp.SET, 50)
    val draft = WorkflowSnapshot(steps = listOf(WorkflowStep(volume)), confirmed = false)
    val running = draft.copy(confirmed = true)
    assertEquals(RequestRoutingCoordinator.WorkflowReply.CONFIRM, Turn("sí, dale").workflowReply(draft))
    assertEquals(RequestRoutingCoordinator.WorkflowReply.CONFIRM, Turn("ejecutar").workflowReply(draft))
    assertNull(Turn("listo").workflowReply(draft))
    assertEquals(RequestRoutingCoordinator.WorkflowReply.CONTINUE, Turn("listo").workflowReply(running))
    assertTrue(Turn("no, gracias").cancelsWorkflow(pending.copy(workflow = running)))
  }

  @Test fun freshRequestsLeaveOpenOptionsButNumbersStillChoose() {
    val ana = ContactOption("Ana", "+5491155555555")
    val second = ContactOption("Ana María", "+5491166666666")
    val app = AppOption("Mapas", "example.maps")
    val withContacts = pending.copy(options = Options(listOf(ana, second), emptyList(), emptyList()))
    val withApps = pending.copy(options = Options(emptyList(), listOf(RepeatOption("1", "Una acción")), listOf(app)))
    for (text in listOf("mandale un mensaje a Juan que llego tarde", "Avisale a Laura que llego", "decile a Juan que sí",
      "respondele a mamá", "recordame comprar pan", "anotá pan", "sacá la alarma", "prendé la linterna", "apagala",
      "subí el volumen", "pará la música", "¿cuánto falta?", "cuándo juega Boca", "quién canta esto", "dictame",
      "Dot, ¿qué hay hoy?")) {
      val candidate = router.classify(Turn(text), PhoneRoute.Instinct)
      assertTrue(text, candidate.fresh)
      assertNull(text, router.select(candidate, withContacts))
      assertNull(text, router.select(candidate, withApps))
    }
    assertEquals(Selection.Contact(second), router.select(router.classify(Turn("2"), PhoneRoute.Instinct), withContacts))
    assertEquals(Selection.Contact(second), router.select(router.classify(Turn("el segundo"), PhoneRoute.Instinct), withContacts))
    assertFalse(router.classify(Turn("el segundo"), PhoneRoute.Instinct).fresh)
    assertFalse("«para el martes» answers, it does not stop", router.classify(Turn("para el martes"), PhoneRoute.Instinct).fresh)
  }

  @Test fun theAgentsConfiguredNameStartsAFreshRequest() {
    try {
      com.example.phone.AgentIdentity.set("Lola")
      assertTrue(router.classify(Turn("Lola, armame la semana"), PhoneRoute.Instinct).fresh)
      assertFalse(router.classify(Turn("Lolita"), PhoneRoute.Instinct).fresh)
      com.example.phone.AgentIdentity.set(null)
      assertFalse(router.classify(Turn("Instinct armame la semana"), PhoneRoute.Instinct).fresh)
    } finally {
      com.example.phone.AgentIdentity.set(null)
    }
  }

  @Test fun aLeadingTimeOfDayCorrectsButAPlaceDoesNot() {
    assertTrue(Turn("a la noche").isCorrection())
    assertTrue(Turn("a las 9").isCorrection())
    assertTrue(Turn("a las nueve y media").isCorrection())
    assertTrue(Turn("mejor a la tarde").isCorrection())
    assertFalse(Turn("a la casa de mamá cómo llego").isCorrection())
    assertFalse(Turn("a lo de Juan").isCorrection())
  }

  @Test fun everyTurnEndsTheLastCorrectableActionUnlessItCorrectedIt() = runTest {
    val correctable = CorrectableAction({ 1_000L })
    val router = RequestRoutingCoordinator(parser, preinterpretation, { text -> weather.takeIf { text == "paraguas" } }, correctable)
    val alarm = PhoneCommand.Alarm(7, 0)
    correctable.remember(alarm, "panel-1")
    // The next turn ends early (the weather alias): it is not a correction, so the alarm is no longer correctable.
    router.closingTurn { scope ->
      assertEquals(PhoneRoute.Local(weather), router.readLocal(Turn("paraguas"), voice = false).route)
      assertFalse(scope.corrected)
    }
    assertNull(router.correction(Turn("mejor a las 9"), pending))

    // A correction keeps it; and it is pure: reading it changes nothing.
    correctable.remember(alarm, "panel-2")
    val correction = router.correction(Turn("mejor a las 9"), pending)
    assertEquals("panel-2", correction?.historyId)
    assertEquals(correction, router.correction(Turn("mejor a las 9"), pending))
    router.closingTurn { scope -> scope.corrected = true }
    assertTrue(correctable.current() != null)

    // An action that ran during a turn is the new correctable one, whatever the turn's exit.
    val timer = PhoneCommand.Timer(600)
    router.closingTurn { correctable.remember(timer, "panel-3") }
    assertEquals(timer, correctable.current()?.command)

    // An exception also closes the turn.
    runCatching { router.closingTurn<Unit> { error("early exit") } }
    assertNull(correctable.current())
  }

  @Test fun withAnOpenDraftATimeOfDayEditsItAndANewQuestionDoesNot() {
    val continuation = RequestContinuation(parser,
      com.example.phone.HybridPhoneRouter({ false }, com.example.phone.DecisionClassifier { error("no model") }), { emptyList() })
    continuation.draft = com.example.phone.DraftPlan(listOf(com.example.phone.CommandDraft("s1",
      org.json.JSONObject().put("type", "timer").put("label", "Fideos"))))
    fun edits(text: String): Boolean {
      val turn = Turn(text)
      return continuation.editsDraft(router.classify(turn, parser.parse(text)))
    }
    assertTrue(edits("a la noche"))
    assertTrue(edits("a las 9"))
    assertFalse(edits("a la casa de mamá cómo llego"))
  }
}
