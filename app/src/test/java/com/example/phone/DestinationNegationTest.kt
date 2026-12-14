package com.example.phone

import org.junit.Assert.*
import org.junit.Test

/**
 * Destination negations (docs/ENRUTAMIENTO-SEMANTICO.md, «Negaciones de destino»): a «no» forbids the destination it
 * precedes and never turns into choosing it. Spoken forms without punctuation, rioplatense clitics and recognizer
 * spellings included.
 */
class DestinationNegationTest {
  private fun reply(text: String) = DestinationCues.reply(text, "Dot")

  @Test fun theRequestsTableOfNegations() {
    for ((text, expected) in listOf(
      "Al Dot" to DestinationCues.Reply.DOT,
      "No al Dot" to DestinationCues.Reply.NOT_DOT,
      "No, mejor al Dot" to DestinationCues.Reply.DOT,
      "No a ChatGPT, al Dot" to DestinationCues.Reply.DOT,
      "No se lo mandes al Dot" to DestinationCues.Reply.NOT_DOT,
      "No lo mandes" to DestinationCues.Reply.CANCEL,
      "Mejor no" to DestinationCues.Reply.CANCEL,
      "No, a ChatGPT" to DestinationCues.Reply.CHATGPT,
      "Nunca se lo mandes al Dot" to DestinationCues.Reply.NOT_DOT,
    )) assertEquals(text, expected, reply(text))
  }

  @Test fun spokenFormsWithoutPunctuationStayOnTheSafeSide() {
    for ((text, expected) in listOf(
      "no mejor al dot" to DestinationCues.Reply.DOT,
      "no a chat gpt al dot" to DestinationCues.Reply.DOT,
      "no al dot a chatgpt" to DestinationCues.Reply.CHATGPT,
      // Without a comma «no a ChatGPT» is read as forbidding it: nothing is sent there.
      "no a chatgpt" to DestinationCues.Reply.NOT_CHATGPT,
      "ni se te ocurra mandarlo al dot" to DestinationCues.Reply.NOT_DOT,
      "tampoco al dot" to DestinationCues.Reply.NOT_DOT,
      "ni a chatgpt ni al dot" to DestinationCues.Reply.CANCEL,
      "mandáselo al chat yipiti" to DestinationCues.Reply.CHATGPT,
      "pasaselo al dot mejor" to DestinationCues.Reply.DOT,
      "eso era para chatgpt" to DestinationCues.Reply.CHATGPT,
    )) assertEquals(text, expected, reply(text))
  }

  @Test fun theConfiguredAgentNameIsNegatedToo() {
    assertEquals(DestinationCues.Reply.NOT_DOT, DestinationCues.reply("No a Robotito", "Robotito"))
    assertEquals(DestinationCues.Reply.DOT, DestinationCues.reply("No, mejor a Robotito", "Robotito"))
  }

  @Test fun aTurnThatSaysSomethingElseIsNotADestinationAnswer() {
    for (text in listOf("no sé qué es ChatGPT", "no le mandes nada a Juan", "preguntale a ChatGPT qué es RAG",
      "no encuentro el dot de la i", "no"))
      assertNotEquals(text, DestinationCues.Reply.DOT, reply(text))
    assertNull(reply("no sé qué es ChatGPT"))
    assertNull(reply("preguntale a ChatGPT qué es RAG"))
  }

  @Test fun anExplicitAddressIsNeverReadFromANegatedDestination() {
    assertNull(DestinationCues.explicit("No le preguntes a ChatGPT qué es RAG", "Dot"))
    // The body would be «no al Dot»: an answer about destinations, not a request.
    assertNull(DestinationCues.explicit("Mandáselo a ChatGPT, no al Dot", "Dot"))
    assertEquals(DestinationCues.Explicit(Destination.DOT, "revisá los PR"),
      DestinationCues.explicit("Al Dot: revisá los PR", "Dot"))
  }

  @Test fun localNegationsKeepTheirMeaning() {
    // The general treatment of negations is unchanged: prohibitions, retractions and rectifications.
    assertEquals(RejectionReason.PROHIBITED, RequestSafetyPolicy.refusal("No abras WhatsApp")?.reason)
    assertEquals(RejectionReason.CANCELLED, RequestSafetyPolicy.refusal("Prendé la linterna, no")?.reason)
    assertEquals("prendé la linterna", RequestSafetyPolicy.rectification("No, prendé la linterna")?.order)
    assertEquals(RejectionReason.PROHIBITED, RequestSafetyPolicy.refusal("nunca se lo mandes al Dot")?.reason)
  }
}
