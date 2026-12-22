package com.example.phone

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.90.0: everyday requests that ended in a forced reading or in an unnecessary question, with the exact result and
 * the number of Decisions calls, next to the ones that must stay as they were. The same harness as
 * [RioplatenseCorpusTest]: the local grammar plus a coordinator whose Decisions answers «unsupported».
 */
class EverydayRequestsTest {
  /** Tuesday 22/12/2026, 10:00:30 in Buenos Aires. */
  private var clock: Calendar = at(10, 0, 30)

  private fun at(hour: Int, minute: Int, second: Int): Calendar =
    Calendar.getInstance(TimeZone.getTimeZone("America/Argentina/Buenos_Aires"), Locale.ROOT).apply {
      clear(); set(2026, Calendar.DECEMBER, 22, hour, minute, second)
    }

  private class Run(val result: InterpretationResult, val calls: Int)

  private suspend fun run(text: String): Run {
    var calls = 0
    val now = { clock.clone() as Calendar }
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier {
      calls++; SemanticDecision("unsupported", .99, .99, .99, .99, 0.0)
    }), StructuredCommandExtractor { emptyList() })
    return Run(coordinator.interpret(InterpretationRequest(text, now = now()), PhoneCommandParser(now).parse(text)), calls)
  }

  private suspend fun direct(vararg cases: Pair<String, PhoneCommand>) {
    for ((text, expected) in cases) run(text).let {
      assertEquals(text, InterpretationResult.Direct(expected), it.result)
      assertEquals(text, 0, it.calls)
    }
  }

  /** Decisions is asked once and nothing runs or leaves by a local rule. */
  private suspend fun decided(vararg texts: String) {
    for (text in texts) run(text).let {
      assertEquals("$text -> ${it.result}", 1, it.calls)
      assertTrue("$text -> ${it.result}", it.result !is InterpretationResult.Direct && it.result !is InterpretationResult.Plan)
      assertTrue("$text -> ${it.result}", (it.result as? InterpretationResult.External)?.basis != DestinationBasis.LOCAL_RULE)
    }
  }

  @After fun restore() { RouteDefaults.places = { emptyMap() } }

  // 1. «Cuánto falta para…» is not always a trip.

  @Test fun whatIsLeftForSomethingElseIsNotARoute() = runTest {
    RouteDefaults.places = { mapOf("trabajo" to "Expanish, Avenida de Mayo 927") }
    decided("cuánto falta para que suene la alarma", "cuánto falta para navidad", "¿Cuánto falta para las vacaciones?",
      "cuanto falta para mi cumpleaños", "cuánto falta para la próxima clase", "cuánto falta para el feriado",
      "cuánto me falta para terminar el libro", "cuánto falta para el 25 de diciembre", "cuánto falta para mayo",
      "cuánto falta para el mundial 2030", "cuánto falta para las 8 y media", "cuánto falta para el sábado y domingo",
      "cuánto falta para lo del viernes", "cuánto falta para juntar 500 pesos", "cuánto falta para juntar 500")
  }

  @Test fun whatIsLeftOnATimerAsksTheTimer() = runTest {
    direct(
      "cuánto falta para que suene el timer" to PhoneCommand.TimerControl(TimerOp.STATUS),
      "¿Cuánto falta para que termine el temporizador?" to PhoneCommand.TimerControl(TimerOp.STATUS),
      "cuanto tiempo falta para que suene el timer de la pasta" to PhoneCommand.TimerControl(TimerOp.STATUS, "la pasta"),
      "cuánto le falta al timer" to PhoneCommand.TimerControl(TimerOp.STATUS),
    )
  }

  @Test fun aRealTripStaysARoute() = runTest {
    RouteDefaults.places = { mapOf("trabajo" to "Expanish, Viamonte 927") }
    direct(
      "cuánto falta para llegar a casa" to PhoneCommand.Route("casa"),
      "¿Cuánto me falta para llegar a Retiro?" to PhoneCommand.Route("retiro"),
      "cuánto falta para casa" to PhoneCommand.Route("casa"),
      "cuánto falta para el trabajo" to PhoneCommand.Route("el trabajo"),
      "cuánto falta para lo de Juan" to PhoneCommand.Route("lo de juan"),
      "cuánto falta para Expanish" to PhoneCommand.Route("expanish"),
      "cuánto falta para Viamonte 927" to PhoneCommand.Route("viamonte 927"),
      "cuánto falta para 25 de Mayo 500" to PhoneCommand.Route("25 de mayo 500"),
      "cuánto falta para Corrientes y Callao" to PhoneCommand.Route("corrientes y callao"),
      "cuánto falta en colectivo a casa" to PhoneCommand.Route("casa", TravelMode.TRANSIT),
      // These ask for a trip whatever follows.
      "cuánto tardo a Expanish" to PhoneCommand.Route("expanish"),
      "cuánto demoro a Retiro" to PhoneCommand.Route("retiro"),
      "a qué hora llego al trabajo" to PhoneCommand.Route("trabajo"),
      "avisale a Laura cuánto me falta para llegar" to PhoneCommand.Arrival("laura"),
    )
  }

  // 2. What the phone holds of the person never leaves by a local rule.

  private val nextEvent = CalendarSelection(next = true).command(PlatformAction.CALENDAR_QUERY)

  @Test fun theNextThingInTheAgendaIsReadOnThePhone() = runTest {
    direct(
      "qué es lo próximo que tengo en la agenda" to nextEvent,
      "¿Qué es lo próximo que tengo en la agenda?" to nextEvent,
      "que es lo que sigue en mi agenda" to nextEvent,
      "¿qué sigue en mi agenda?" to nextEvent,
      "cuál es lo próximo en mi calendario" to nextEvent,
    )
  }

  @Test fun aQuestionAboutOnesOwnDataIsLeftToDecisions() = runTest {
    decided("qué es este mensaje que me llegó", "¿Qué es la notificación que tengo?", "contame qué alarmas tengo",
      "explicame mis notificaciones", "contame mis mensajes", "contame los mensajes nuevos",
      "qué es lo último que me escribió Ana", "qué es lo próximo que tengo", "explicame quién es este contacto")
  }

  @Test fun aGeneralQuestionStillGoesToChatGptWithoutAsking() = runTest {
    for (text in listOf("qué es el subjuntivo", "¿Qué es el subjuntivo?", "explicame cómo cambio el brillo",
        "qué es la agenda 2030", "¿qué es la agenda 2030?", "qué es una alarma", "qué es un contacto",
        "explicame cómo funcionan las notificaciones")) run(text).let {
      assertEquals(text, InterpretationResult.External.recognized(Destination.CHATGPT, DestinationBasis.LOCAL_RULE), it.result)
      assertEquals(text, 0, it.calls)
    }
  }

  // 3. A WhatsApp call is not a phone call to «mamá por WhatsApp».

  @Test fun aWhatsAppCallIsNeverDialled() = runTest {
    for (text in listOf("llamá a mamá por WhatsApp", "llama a mama por whatsapp", "¿Podés llamar a mamá por WhatsApp?",
        "llamá a Juan Pérez por wasap", "llamá por WhatsApp a mamá", "hacé una videollamada por WhatsApp a mamá",
        "haceme una llamada de WhatsApp a mamá")) {
      val run = run(text)
      val rejected = run.result as? InterpretationResult.Rejected
      assertTrue("$text -> ${run.result}", rejected != null && "llamadas de WhatsApp" in rejected.message && "«llamá a mamá»" in rejected.message)
      assertEquals(text, 0, run.calls)
    }
    direct("llamá a mamá" to PhoneCommand.Dial("mamá"), "llamá al soporte de WhatsApp" to PhoneCommand.Dial("soporte de WhatsApp"))
    assertEquals(RejectionReason.PROHIBITED, (run("no llames a mamá por WhatsApp").result as InterpretationResult.Rejected).reason)
  }

  // 8. The open-question filter reads whole words, not the beginning of others.

  @Test fun anOpenQuestionIsRecognizedWithoutAskingDecisions() = runTest {
    for (text in listOf("¿Quién es el mejor director argentino?", "¿cuál es la mejor masa madre?",
        "¿cómo se dice mesa en japonés?", "¿Quién fundó Apple?", "¿Cuál es la capital de Estados Unidos?")) run(text).let {
      assertEquals(text, InterpretationResult.External.recognized(Destination.CHATGPT, DestinationBasis.LOCAL_RULE), it.result)
      assertEquals(text, 0, it.calls)
    }
  }

  @Test fun aQuestionThePhoneMayAnswerIsNotOpen() = runTest {
    for (text in listOf("¿Qué tengo mañana?", "¿cuál es mi próxima reunión?", "¿Cuáles son mis mensajes?", "¿Qué alarmas hay?",
        "¿Cuál es la red del bar?", "¿Qué día es el feriado?", "¿Cuáles son las notificaciones nuevas?",
        "¿Cómo me llamo?", "¿Qué redes hay?", "¿Qué pasó anoche?", "¿Cuántas horas faltan?"))
      assertTrue(text, !OpenQuestionFilter.matches(text) && DestinationCues.recognized(text) != Destination.CHATGPT)
    direct("¿Qué tengo mañana?" to CalendarSelection(from = "2026-12-23").command(PlatformAction.CALENDAR_QUERY))
    decided("¿cuál es mi próxima reunión?")
  }
}
