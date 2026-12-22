package com.example.phone

import com.example.lab.LabDecision
import com.example.lab.RoutingLab
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Si podés, prendé la linterna»: the closed list of courtesy formulas, read on the phone without any provider. */
class CourtesyFormulasTest {
  private val now: Calendar = Calendar.getInstance(TimeZone.getTimeZone("America/Argentina/Buenos_Aires")).apply { set(2026, 11, 22, 15, 0, 0) }
  private val parser = PhoneCommandParser { now }

  /** The real interpretation, without Internet, with providers that fail the test when asked. */
  private suspend fun offline(text: String): InterpretationResult =
    GeminiCoordinator(HybridPhoneRouter({ true }, object : DecisionClassifier {
      override suspend fun classify(text: String): SemanticDecision = error("No provider: $text")
      override suspend fun ask(set: DecisionQuestionSet, input: String): DecisionAnswers = error("No provider: $input")
    }), StructuredCommandExtractor { error("No provider") }, online = { false })
      .interpret(InterpretationRequest(text, now = now), parser.parse(text))

  @Test fun `los cuatro ejemplos se resuelven sin red ni IA`() = runTest {
    val alarm = parser.parse("poné una alarma a las 7")
    for ((text, order) in mapOf(
      "si podés prendé la linterna" to "prendé la linterna",
      "cuando puedas apagá el wifi" to "apagá el wifi",
      "prendé la linterna si podés" to "prendé la linterna",
      "che, si no es molestia, poné una alarma a las 7" to "poné una alarma a las 7",
    )) {
      assertEquals(text, order, CourtesyFormulas.strip(text))
      assertNull(text, RequestSafetyPolicy.refusal(text))
      assertNull(text, RequestSafetyPolicy.executionCondition(text))
      assertEquals(text, offline(order), offline(text))
      assertTrue(text, offline(text) is InterpretationResult.Direct || alarm !is PhoneRoute.Local)
    }
  }

  @Test fun `todas las formulas y sus variantes, al principio y al final`() {
    val formulas = listOf("si podés", "si podes", "si puedes", "si puede", "si puede ser", "si es posible", "si no es molestia",
      "si no es una molestia", "si no te molesta", "si no le molesta", "si te parece", "si le parece", "si querés", "si queres", "si quieres",
      "si quiere", "cuando puedas", "cuando pueda", "cuando quieras", "cuando quiera", "cuando tengas un minuto", "cuando tenga un minuto")
    for (f in formulas) for (text in listOf("$f prendé la linterna", "${f.replaceFirstChar { it.uppercase() }}, prendé la linterna.",
      "dale, $f, prendé la linterna", "por favor $f prendé la linterna", "$f, por favor, prendé la linterna", "prendé la linterna $f",
      "prendé la linterna, $f.", "prendé la linterna $f, por favor")) {
      assertEquals(text, PhoneRoute.Local(PhoneCommand.Torch(true)), parser.parse(text))
      assertNull(text, RequestSafetyPolicy.refusal(text))
    }
  }

  @Test fun `una condicion de verdad sigue retenida`() = runTest {
    for (text in listOf("si llueve prendé la linterna", "cuando llegue a casa apagá el wifi", "si podés y llueve prendé la linterna",
      "cuando puedas llegar a casa apagá el wifi", "si podés no prendas la linterna",
      // The formula goes, the condition stays.
      "si podés, prendé la linterna cuando llegue a casa", "si llueve prendé la linterna si podés")) {
      assertNotNull(text, RequestSafetyPolicy.refusal(text))
      assertTrue("$text → ${offline(text)}", offline(text) is InterpretationResult.Rejected)
    }
  }

  @Test fun `solo una clausula completa junto a una orden`() {
    for (text in listOf("si podés", "cuando puedas", "si podés explicame qué es RAG", "si querés poner música decime",
      "poné la canción cuando quieras", "si podés que prendas la linterna", "¿qué hago si podés venir?", "si puedo prendé la linterna",
      "si te parece bien, prendé la linterna", "si podés preguntale a ChatGPT qué es RAG", "si podés prender la linterna avisame",
      "«si podés prendé la linterna»", "si querés un timer de diez minutos"))
      assertNull(text, CourtesyFormulas.strip(text))
  }

  @Test fun `el texto de un mensaje, una nota o un recordatorio queda literal`() = runTest {
    for (text in listOf("mandale a Ana: si podés, traé pan", "mandale a Ana que venga si puede", "anotá comprar pan si podés",
      "decile a Juan que me llame cuando pueda", "recordame llamar a Ana cuando pueda", "buscá la canción si querés en YouTube"))
      assertNull(text, CourtesyFormulas.strip(text))
    val text = "mandale a Ana: si podés, traé pan"
    // What follows the colon is the message: neither a condition nor a courtesy, for whoever reads the order.
    assertNull(RequestSafetyPolicy.refusal(text))
    assertEquals("Read like the same message without those words", offline("mandale a Ana: traé pan"), offline(text))
    val command = PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "si podés, traé pan")
    val sent = InterpretationResult.Direct(command)
    assertEquals(sent, InterpretationRules.heldByCondition(InterpretationRequest(text, now = now), sent))
    assertEquals(SemanticCommandGuard.Verdict.Accepted, SemanticCommandGuard.check(text, listOf(command), now))
    val whatsapp = (parser.parse("mandale un whatsapp a Ana: si podés, traé pan") as PhoneRoute.Local).command as PhoneCommand.Platform
    assertTrue("$whatsapp", whatsapp.content!!.endsWith("si podés, traé pan"))
    // The formula before the order goes; the message does not change.
    assertEquals(text, CourtesyFormulas.strip("si podés, $text"))
    assertNotNull("The order itself still waits", RequestSafetyPolicy.refusal("cuando llegue a casa mandale a Ana: traé pan"))
  }

  @Test fun `se confirma lo que ya se confirmaba y se ejecuta lo que ya se ejecutaba`() = runTest {
    for (order in listOf("prendé la linterna", "llamá a mamá", "poné el volumen al 30 %", "poné una alarma",
      "prendé la linterna y poné un timer de cinco minutos", "mandale a Ana que llego tarde", "abrí Spotify"))
      for (text in listOf("si podés $order", "cuando tengas un minuto, $order")) assertEquals(text, offline(order), offline(text))
  }

  @Test fun `el laboratorio responde como el panel`() = runTest {
    val lab = RoutingLab(now = { now })
    val plain = lab.analyze("prendé la linterna")
    val courteous = lab.analyze("si podés prendé la linterna")
    assertEquals(LabDecision.LOCAL, courteous.decision)
    assertEquals(plain.commands, courteous.commands)
    assertEquals("si podés prendé la linterna", courteous.text)
    assertEquals(0, courteous.externalCalls)
    assertEquals(LabDecision.REJECTED, lab.analyze("si llueve prendé la linterna").decision)
  }

  @Test fun `la guarda semantica no toma la formula por un dato`() {
    assertEquals(SemanticCommandGuard.Verdict.Accepted,
      SemanticCommandGuard.check("cuando tengas un minuto, prendé la linterna", listOf(PhoneCommand.Torch(true)), now))
  }
}
