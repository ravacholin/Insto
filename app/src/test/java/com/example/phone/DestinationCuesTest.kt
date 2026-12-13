package com.example.phone

import org.junit.Assert.*
import org.junit.Test

/** Explicit destinations, spoken answers to the destination card and future tasks, in rioplatense Spanish. */
class DestinationCuesTest {
  private fun explicit(text: String, agent: String = "Dot") = DestinationCues.explicit(text, agent)

  @Test fun anExplicitAddressAtTheHeadOrTheTailNamesTheDestinationAndKeepsTheBody() {
    for ((text, expected) in listOf(
      "Preguntale a ChatGPT qué es RAG" to DestinationCues.Explicit(Destination.CHATGPT, "qué es RAG"),
      "ChatGPT: explicame el voseo" to DestinationCues.Explicit(Destination.CHATGPT, "explicame el voseo"),
      "Preguntale al chat gpt cuánto mide el Obelisco" to DestinationCues.Explicit(Destination.CHATGPT, "cuánto mide el Obelisco"),
      "Mandáselo al Dot: revisá mis correos" to DestinationCues.Explicit(Destination.DOT, "revisá mis correos"),
      "Al Dot, buscame un turno con el dentista" to DestinationCues.Explicit(Destination.DOT, "buscame un turno con el dentista"),
      "Revisá mis correos, mandáselo al Dot" to DestinationCues.Explicit(Destination.DOT, "Revisá mis correos"),
      "Qué es RAG, preguntale a ChatGPT" to DestinationCues.Explicit(Destination.CHATGPT, "Qué es RAG"),
    )) assertEquals(text, expected, explicit(text))
  }

  @Test fun theConfiguredAgentNameAlsoAddressesTheDot() {
    assertEquals(DestinationCues.Explicit(Destination.DOT, "fijate los PR"), explicit("Pedile a Robotito: fijate los PR", "Robotito"))
    // The legacy name is handled by the coordinator's own «Instinct …» address, not as a configured name.
    assertNull(explicit("Instinct: fijate los PR", "Instinct"))
  }

  @Test fun aMentionIsNotAnAddress() {
    for (text in listOf("¿Qué es ChatGPT?", "Chat de la escuela", "explicame cómo funciona ChatGPT", "el dot de la i",
      "ChatGPT", "No le preguntes a ChatGPT qué es RAG")) assertNull(text, explicit(text))
  }

  @Test fun spokenAnswersToTheDestinationCard() {
    for ((text, reply) in listOf(
      "Mandáselo al Dot" to DestinationCues.Reply.DOT,
      "al dot" to DestinationCues.Reply.DOT,
      "Preguntale a ChatGPT" to DestinationCues.Reply.CHATGPT,
      "dale, a chat gpt" to DestinationCues.Reply.CHATGPT,
      "Es una orden del teléfono" to DestinationCues.Reply.PHONE,
      "No, dejalo" to DestinationCues.Reply.CANCEL,
      "cancelar" to DestinationCues.Reply.CANCEL,
      "Mejor te explico" to DestinationCues.Reply.EDIT,
    )) assertEquals(text, reply, DestinationCues.reply(text, "Dot"))
    for (text in listOf("revisá mis correos", "mandale un mensaje a Juan", "preguntale a ChatGPT qué es RAG", "sí"))
      assertNull(text, DestinationCues.reply(text, "Dot"))
  }

  @Test fun aFutureTaskWatchesAnEventButNeverDelaysAPhoneAction() {
    for (text in listOf("Avisame cuando salga una nueva versión de Gemini", "avisame si bajan los pasajes a Córdoba",
      "Avisame cuando anuncien una muestra nueva", "Si mañana llueve, avisame", "cuando publiquen las notas, avisame"))
      assertTrue(text, DestinationCues.futureTask(text))
    for (text in listOf("avisame en diez minutos", "avisame cuando sean las ocho", "avisame cuando llegue a casa",
      "avisame cuando salga y prendé la linterna", "si llueve pausá la música"))
      assertFalse(text, DestinationCues.futureTask(text))
  }

  @Test fun anIndirectQuestionIsNotACondition() {
    for (text in listOf("¿Podés averiguar si tengo facturas impagas?", "a ver si me conseguís mesa para el sábado",
      "fijate si salió el nuevo disco de Fito"))
      assertTrue(text, DestinationCues.indirectQuestion(text))
    assertFalse(DestinationCues.indirectQuestion("fijate si hay wifi y prendé la linterna"))
    assertFalse(DestinationCues.indirectQuestion("si hay wifi buscá rebord en YouTube"))
  }

  @Test fun aForbiddenDeliveryNamesItsDestination() {
    for (text in listOf("No le preguntes a ChatGPT qué es RAG", "nunca se lo mandes al Dot", "no le pidas nada al chat gpt"))
      assertTrue(text, DestinationCues.forbidsDelivery(text, "Dot"))
    for (text in listOf("No le mandes nada a Juan", "No sé qué es ChatGPT", "preguntale a ChatGPT si no conviene"))
      assertFalse(text, DestinationCues.forbidsDelivery(text, "Dot"))
  }

  @Test fun recognitionLeavesPhoneRequestsAndOpenCasesToTheirOwnStages() {
    for (text in listOf("bajá el volumen", "prendé la linterna", "Lo del viernes", "hola", "Buscá una receta de okonomiyaki"))
      assertNull(text, DestinationCues.recognized(text))
  }
}
