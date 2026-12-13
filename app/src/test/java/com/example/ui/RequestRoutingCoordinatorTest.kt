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
    assertEquals(RequestRoutingCoordinator.Next.Search("historia"), router.next(search, weather, unexpectedContext))
    assertEquals(RequestRoutingCoordinator.Next.Weather(weather), router.next(withoutSearch, weather, unexpectedContext))
    val image = ContextPanel.Request.ImageNeedsReference
    assertEquals(RequestRoutingCoordinator.Next.Context(image), router.next(withoutSearch, null) { _, _ -> image })
    assertEquals(RequestRoutingCoordinator.Next.Interpret, router.next(withoutSearch, null) { _, _ -> null })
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
}
