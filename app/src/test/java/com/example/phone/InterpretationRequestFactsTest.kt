package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/**
 * The lexical reading an [InterpretationRequest] shares with every stage of its interpretation: the same answers the
 * functions it caches give, a [InterpretationRequest.copy] with another text reads its own text, and the cached values
 * never take part in the data class's equality.
 */
class InterpretationRequestFactsTest {
  private val texts = listOf(
    "Che, apagá el bluetooth",
    "prendé la linterna y después bajá el volumen",
    "Por favor, poné una alarma a las 7",
    "¿cómo se prende la linterna?",
    "avisame en 10 minutos",
    "escribime un cuento sobre gatos",
    "bajá el volumen; abrí WhatsApp",
    "Apagá la linterna, digo, prendela",
    "mandale \"hola y chau\" a Juan",
    "",
  )

  @Test fun factsMatchTheFunctionsTheyCache() {
    for (text in texts) {
      val request = InterpretationRequest(text)
      val normalized = PhoneCommandParser.normalize(text)
      assertEquals(text, normalized, request.normalized)
      assertEquals(text, ConversationSession.splitSteps(text), request.steps)
      assertEquals(text, RequestSafetyPolicy.isGeneralRequest(text), request.generalRequest)
      assertEquals(text, RequestSafetyPolicy.isIndirectPhoneRequest(text), request.indirectPhoneRequest)
      assertEquals(text, RequestSafetyPolicy.hasJoinedActions(normalized), request.joinedActions)
    }
  }

  @Test fun aCopyWithAnotherTextReadsItsOwnText() {
    val first = InterpretationRequest("prendé la linterna y después bajá el volumen", requestId = "r")
    assertEquals(2, first.steps.size)
    val second = first.copy(text = "¿cómo se prende la linterna?")
    assertEquals(1, second.steps.size)
    assertEquals(PhoneCommandParser.normalize(second.text), second.normalized)
    assertEquals(RequestSafetyPolicy.isGeneralRequest(second.text), second.generalRequest)
  }

  @Test fun cachedFactsStayOutOfEquality() {
    val now = java.util.Calendar.getInstance()
    val read = InterpretationRequest("bajá el volumen", now = now, requestId = "same")
    read.steps; read.normalized; read.generalRequest
    val unread = InterpretationRequest("bajá el volumen", now = now, requestId = "same")
    assertEquals(read, unread)
    assertEquals(read.hashCode(), unread.hashCode())
    assertNotEquals(read, unread.copy(text = "subí el volumen"))
  }
}
