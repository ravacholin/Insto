package com.example.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * «cuando», «cuándo» and «si», typed or transcribed without accents (docs/ENRUTAMIENTO-SEMANTICO.md, «Interrogativas
 * indirectas y condiciones»): an indirect question, a watch over an external event, a message's or a generated
 * text's content and a hypothesis are told apart from a condition that would delay a phone action.
 */
class IndirectQuestionsAndConditionsTest {
  private fun refused(text: String) = RequestSafetyPolicy.refusal(text)?.reason

  @Test fun indirectQuestionsWithAndWithoutAccentsAreNotConditions() {
    for (text in listOf("Averiguá cuándo juega Boca", "Averigua cuando juega Boca", "averigua cuando juega boca",
      "Consultá cuándo es mi próximo turno médico", "consulta cuando es mi proximo turno medico",
      "Fijate si tengo facturas impagas", "fijate si tengo facturas impagas"))
      assertNull(text, refused(text))
  }

  @Test fun aWatchOverAnExternalEventIsATaskForNow() {
    assertNull(refused("Avisame cuando publiquen una versión nueva"))
    assertTrue(DestinationCues.futureTask("avisame cuando publiquen una version nueva"))
  }

  @Test fun aConditionOnAPhoneActionStillBlocks() {
    for (text in listOf("Apagá el wifi cuando llegue a casa", "apaga el wifi cuando llegue a casa",
      "si llueve pausá la música", "Mandale a Ana que llegué cuando salga del trabajo",
      "Escribí un mail a Juan cuando llegue"))
      assertEquals(text, RejectionReason.BLOCKING_CONDITION, refused(text))
  }

  @Test fun aMessagesOrAGeneratedTextsContentCarriesItsOwnCondition() {
    for (text in listOf("Decile a Ana que me avise cuando llegue", "decile a ana que me avise cuando llegue",
      "Escribí un cuento que empiece con «cuando llegó a casa»", "escribi un cuento que empiece con cuando llego a casa",
      "Escribime un poema sobre lo que pasa si nadie mira"))
      assertNull(text, refused(text))
  }

  @Test fun anExplanationAboutAConditionIsAQuestion() {
    assertNull(refused("Explicame qué pasa si apago el wifi"))
    assertNull(refused("explicame que pasa si apago el wifi"))
  }

  @Test fun hypothesesAndQuotesNeverBecomeOrders() {
    assertEquals(RejectionReason.UNSAFE_OR_HYPOTHETICAL, refused("Supongamos que apago el wifi"))
    assertEquals(RejectionReason.UNSAFE_OR_HYPOTHETICAL, refused("«Apagá el wifi», dijo Juan"))
  }

  @Test fun anInterrogativeExceptionNeverLetsAProhibitionThrough() {
    assertEquals(RejectionReason.PROHIBITED, refused("No le preguntes a ChatGPT cuándo juega Boca"))
    assertEquals(RejectionReason.PROHIBITED, refused("Averiguá cuándo juega Boca, no se lo mandes al Dot"))
  }
}
