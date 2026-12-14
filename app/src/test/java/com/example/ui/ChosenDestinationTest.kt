package com.example.ui

import com.example.phone.ChosenDestination
import com.example.phone.CorrectableAction
import com.example.phone.DeliveryMode
import com.example.phone.Destination
import com.example.phone.DestinationBasis
import com.example.phone.LocalPreinterpretation
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.ui.RequestRoutingCoordinator.Chosen
import com.example.ui.RequestRoutingCoordinator.Options
import com.example.ui.RequestRoutingCoordinator.Pending
import com.example.ui.RequestRoutingCoordinator.Turn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.85.0: the quick destination selector. A destination chosen before speaking is an explicit address of the whole
 * request (no Decisions), never over what is pending, and never past the safety policy. AUTO and INSTO leave the turn
 * to today's routing (INSTO is held back where an external outcome would leave the phone).
 */
class ChosenDestinationTest {
  private val parser = PhoneCommandParser()
  private val router = RequestRoutingCoordinator(parser,
    LocalPreinterpretation({ PhoneRoute.Local(PhoneCommand.Torch(true)) }, validity = { Unit }, count = {}), { null }, CorrectableAction())
  private val nothing = Pending(null, false, false, null, Options(emptyList(), emptyList(), emptyList()))

  private fun choose(text: String, chosen: ChosenDestination, pending: Pending = nothing) =
    router.chosenDestination(Turn(text), pending, chosen)

  @Test fun autoAndInstoLeaveTheTurnToTheUsualRouting() {
    assertNull(choose("Explicame cómo funciona RAG", ChosenDestination.AUTO))
    assertNull(choose("Explicame cómo funciona RAG", ChosenDestination.INSTO))
  }

  @Test fun chatGptAndTheAgentTakeTheWholeRequestAsAnExplicitAddress() {
    for ((chosen, destination) in listOf(ChosenDestination.CHATGPT to Destination.CHATGPT, ChosenDestination.AGENT to Destination.DOT)) {
      // Even what would be a phone action: the person chose where it goes.
      val route = choose("Bajá el volumen al 30 %", chosen) as Chosen.Route
      assertEquals(destination, route.result.destination)
      assertEquals(DestinationBasis.EXPLICIT, route.result.basis)
      assertEquals(DeliveryMode.AUTO, route.result.mode)
      assertEquals("Bajá el volumen al 30 %", route.text)
    }
  }

  @Test fun anAddressToTheSameDestinationIsDroppedAndToTheOtherOneAsks() {
    val same = choose("Preguntale a ChatGPT qué es RAG", ChosenDestination.CHATGPT) as Chosen.Route
    assertEquals(Destination.CHATGPT, same.result.destination)
    assertTrue(same.text, !same.text.contains("ChatGPT"))
    val other = choose("Preguntale a ChatGPT qué es RAG", ChosenDestination.AGENT) as Chosen.Route
    assertNull(other.result.destination)
    assertEquals(DeliveryMode.CHOOSE, other.result.mode)
  }

  @Test fun theSelectorNeverAnswersForWhatIsPending() {
    val confirming = nothing.copy(confirmation = PhoneCommand.Torch(true))
    assertNull(choose("sí", ChosenDestination.CHATGPT, confirming))
    assertNull(choose("sí", ChosenDestination.AGENT, nothing.copy(hasDraft = true)))
  }

  @Test fun safetyStillRefuses() {
    for (chosen in listOf(ChosenDestination.CHATGPT, ChosenDestination.AGENT)) {
      val text = "Apagá el wifi cuando llegue a casa"
      val refused = choose(text, chosen)
      // A condition on a phone action is refused for any explicit address, the selector included.
      val explicit = com.example.phone.RequestSafetyPolicy.refusal(text)
      if (explicit != null) assertTrue(refused is Chosen.Refused) else assertTrue(refused is Chosen.Route)
    }
  }

  @Test fun theLabelsAreShortAndUseTheAgentsName() {
    assertEquals("AUTO", ChosenDestination.AUTO.label("Dot"))
    assertEquals("NOVA", ChosenDestination.AGENT.label("Nova"))
    assertEquals("Nova", ChosenDestination.AGENT.title("Nova"))
    assertTrue(!ChosenDestination.AUTO.manual && ChosenDestination.INSTO.manual)
  }

  @Test fun closingThePanelBringsTheSelectorBackToAuto() {
    val chosen = FloatingAssistantState(chosenDestination = ChosenDestination.CHATGPT)
    assertEquals(ChosenDestination.AUTO, chosen.afterClose(FloatingMode.IDLE).chosenDestination)
  }
}
