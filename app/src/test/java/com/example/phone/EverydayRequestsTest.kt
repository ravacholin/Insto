package com.example.phone

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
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

  // 5. «Menos cuarto» and alarms in a while.

  @Test fun theMinutesBeforeTheHourAreUnderstood() = runTest {
    direct(
      "despertame a las 8 menos cuarto de la mañana" to PhoneCommand.Alarm(7, 45),
      "poné una alarma a la 1 menos cuarto de la tarde" to PhoneCommand.Alarm(12, 45),
      "poné una alarma a las 12 menos cuarto de la noche" to PhoneCommand.Alarm(23, 45),
      "despertame a la una menos cuarto de la mañana" to PhoneCommand.Alarm(0, 45),
      "Despertame a las ocho menos diez de la manana." to PhoneCommand.Alarm(7, 50),
      "despertame a las 9 menos veinticinco de la noche" to PhoneCommand.Alarm(20, 35),
      "despertame a las 8 menos 5 am" to PhoneCommand.Alarm(7, 55),
      "despertame a las 13 menos cuarto" to PhoneCommand.Alarm(12, 45),
      "despertame a las 8 y cuarto de la mañana" to PhoneCommand.Alarm(8, 15),
    )
    // 1.93.0: «despertame» from 4 to 11 is the morning; an alarm still asks.
    direct("despertame a las 8 menos cuarto" to PhoneCommand.Alarm(7, 45))
    val asks = run("alarma a las 8 menos cuarto")
    assertEquals("alarm", (asks.result as InterpretationResult.Clarification).context)
    assertEquals(0, asks.calls)
    val parser = PhoneCommandParser { clock.clone() as Calendar }
    assertEquals(PhoneRoute.Local(PhoneCommand.Alarm(7, 45)), parser.replyToAlarm("despertame a las 8 menos cuarto", "de la mañana"))
    assertEquals(PhoneRoute.Local(PhoneCommand.Alarm(19, 50)), parser.replyToAlarm("despertame a las 8 menos diez", "de la tarde"))
    assertEquals(PhoneRoute.Local(PhoneCommand.Alarm(0, 45)), parser.replyToAlarm("despertame a la 1 menos cuarto", "de la mañana"))
  }

  @Test fun theOtherReadersOfAClockKeepTheMinutes() {
    assertEquals(ClockTime.Exact(7, 45), ClockTime.parse("8 menos cuarto de la manana"))
    assertEquals("de la noche", ClockTime.periodOf("12 menos cuarto de la noche"))
    assertEquals("8 menos diez de la tarde", ClockTime.replacePeriod("8 menos diez de la manana", "de la tarde"))
    assertEquals("8 y media de la tarde", ClockTime.replacePeriod("8 y media", "de la tarde"))
    for (text in listOf("8 menos los sabados", "8 menos", "8 menos 0", "8 menos 70")) assertEquals(text, ClockTime.Invalid, ClockTime.parse(text))
    val event = (PhoneCommandParser { clock.clone() as Calendar }
      .parse("agendá dentista mañana a las 5 menos cuarto de la tarde") as PhoneRoute.Local).command as PhoneCommand.CalendarEvent
    assertEquals(at(16, 45, 0).apply { add(Calendar.DATE, 1) }.timeInMillis, event.beginMillis)
  }

  @Test fun anAlarmInAWhileRingsAtTheComputedMinute() = runTest {
    direct(
      "despertame en 20 minutos" to PhoneCommand.Alarm(10, 21),
      "Despertame en una hora y media." to PhoneCommand.Alarm(11, 31),
      "poné una alarma para dentro de 8 horas" to PhoneCommand.Alarm(18, 1),
      "despertame dentro de media hora" to PhoneCommand.Alarm(10, 31),
      "poné una alarma en 14 horas" to PhoneCommand.Alarm(0, 1, date = "2026-12-23"),
      "poné una alarma en 24 horas" to PhoneCommand.Alarm(10, 0, date = "2026-12-23"),
    )
    clock = at(10, 0, 0)
    direct("despertame en 20 minutos" to PhoneCommand.Alarm(10, 20))
    clock = at(23, 50, 0)
    direct("despertame en 20 minutos" to PhoneCommand.Alarm(0, 10, date = "2026-12-23"))
    val far = run("despertame en 30 horas")
    assertEquals(RelativeAlarm.TOO_FAR, (far.result as InterpretationResult.Rejected).message)
    assertEquals(0, far.calls)
    assertTrue(run("despertame mañana en 20 minutos").result is InterpretationResult.Rejected)
  }

  // 4. «Subí el volumen 10» changes it by ten points.

  @Test fun anAmountRaisesOrLowersTheVolume() = runTest {
    val up = PhoneCommand.Volume(VolumeOp.UP, points = 10)
    direct(
      "subí el volumen 10" to up, "subi el volumen 10" to up, "¡Subí el volumen en 10!" to up, "subí el volumen en diez" to up,
      "subí el volumen 10 por ciento" to up, "subí el volumen 10%" to up, "subí el volumen 10 puntos" to up,
      "bajá el volumen 10" to PhoneCommand.Volume(VolumeOp.DOWN, points = 10),
      "bajá el volumen en veinte" to PhoneCommand.Volume(VolumeOp.DOWN, points = 20),
      // A level is a level, as before.
      "subí el volumen al 10" to PhoneCommand.Volume(VolumeOp.SET, 10),
      "bajá el volumen a 10" to PhoneCommand.Volume(VolumeOp.SET, 10),
      "poné el volumen al 30" to PhoneCommand.Volume(VolumeOp.SET, 30),
      "subí el volumen al máximo" to PhoneCommand.Volume(VolumeOp.SET, 100),
      "bajá el volumen a la mitad" to PhoneCommand.Volume(VolumeOp.SET, 50),
      "subí el volumen" to PhoneCommand.Volume(VolumeOp.UP),
    )
    assertTrue(run("subí el volumen 0").result is InterpretationResult.Clarification)
    assertTrue(run("subí el volumen 10 durante una hora").result is InterpretationResult.Clarification)
    direct("subí el volumen al 10 durante una hora" to PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 3600, 10))
  }

  @Test fun theRelativeLevelIsBoundedAndChecked() {
    // Android's fifteen steps: ten points are a step and a half, rounded; never none.
    assertEquals(9, ActionOutcomeRules.relativeVolumeIndex(7, 15, 10, up = true))
    assertEquals(5, ActionOutcomeRules.relativeVolumeIndex(7, 15, 10, up = false))
    assertEquals(8, ActionOutcomeRules.relativeVolumeIndex(7, 15, 1, up = true))
    assertEquals(15, ActionOutcomeRules.relativeVolumeIndex(14, 15, 50, up = true))
    assertEquals(0, ActionOutcomeRules.relativeVolumeIndex(1, 15, 100, up = false))
    val command = PhoneCommand.Volume(VolumeOp.UP, points = 10)
    fun judge(before: Int, after: Int) = ActionOutcomeRules.judge(command, DeviceReading(volume = before, volumeMax = 15),
      DeviceReading(volume = after, volumeMax = 15), PhoneActionResult("ok"))
    assertEquals(OutcomeVerdict.VERIFIED, judge(7, 9).verdict)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, judge(7, 8).verdict)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, judge(7, 7).verdict)
    assertEquals(ExecutionAttribution.ALREADY, judge(15, 15).attribution)
  }

  @Test fun theVolumeRecordsAlreadySavedAreStillRead() {
    for (old in listOf("""{"type":"volume","operation":"UP","percent":0}""" to PhoneCommand.Volume(VolumeOp.UP),
        """{"type":"volume","operation":"DOWN"}""" to PhoneCommand.Volume(VolumeOp.DOWN),
        """{"type":"volume","operation":"SET","percent":30}""" to PhoneCommand.Volume(VolumeOp.SET, 30)))
      assertEquals(old.second, PhoneCommandCodec.decode(JSONObject(old.first)))
    val command = PhoneCommand.Volume(VolumeOp.DOWN, points = 10)
    assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    assertTrue(!PhoneCommandCodec.encode(PhoneCommand.Volume(VolumeOp.UP)).has("points"))
    assertEquals("Volumen multimedia: bajar 10 puntos", PhoneCommandCodec.summary(command))
    for (bad in listOf("""{"type":"volume","operation":"UP","points":0}""", """{"type":"volume","operation":"UP","points":101}""",
        """{"type":"volume","operation":"SET","percent":30,"points":10}"""))
      assertTrue(bad, runCatching { PhoneCommandCodec.decode(JSONObject(bad)) }.isFailure)
  }

  // 6. A clear level or step is not asked again.

  @Test fun aClearVolumeOrBrightnessIsNotAskedAgain() = runTest {
    fun brightness(percent: Int) = PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = percent)
    direct(
      "poné el volumen en 30" to PhoneCommand.Volume(VolumeOp.SET, 30),
      "pone el volumen en treinta por ciento" to PhoneCommand.Volume(VolumeOp.SET, 30),
      "subí el volumen un poco" to PhoneCommand.Volume(VolumeOp.UP),
      "subí un poco el volumen" to PhoneCommand.Volume(VolumeOp.UP),
      "¿Podés subir el volumen un toque?" to PhoneCommand.Volume(VolumeOp.UP),
      "subí un toque el volumen" to PhoneCommand.Volume(VolumeOp.UP),
      "bajá el volumen un toque" to PhoneCommand.Volume(VolumeOp.DOWN),
      "baja un toque el volumen" to PhoneCommand.Volume(VolumeOp.DOWN),
      "poné el brillo en 50" to brightness(50),
      "poné el brillo en cincuenta por ciento" to brightness(50),
      "poné el brillo al 40" to brightness(40),
      "subí el brillo al máximo" to brightness(100),
      "bajá el brillo al mínimo" to brightness(0),
      "bajá el brillo a la mitad" to brightness(50),
      "poné el volumen en 30 durante una hora" to PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 3600, 30),
      "poné el volumen al 30 por una hora" to PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 3600, 30),
    )
    for (text in listOf("subí el brillo en 50", "poné el volumen en 130", "poné el brillo al 30 durante una hora"))
      assertTrue(text, run(text).result is InterpretationResult.Clarification)
  }

  // 7. More requests resolved on the phone.

  @Test fun moreRequestsAreResolvedWithoutAskingDecisions() = runTest {
    direct(
      "subí el brillo" to RelativeBrightness.command(up = true),
      "Bajá el brillo de la pantalla." to RelativeBrightness.command(up = false),
      "sacá el silencio" to PhoneCommand.Platform(PlatformAction.SILENT_OFF),
      "sacale el silencio" to PhoneCommand.Platform(PlatformAction.SILENT_OFF),
      "saca el modo silencio" to PhoneCommand.Platform(PlatformAction.SILENT_OFF),
      "poné el celu en vibrador" to PhoneCommand.Platform(PlatformAction.VIBRATE_ON),
      "¿Cuánta batería me queda?" to PhoneCommand.Platform(PlatformAction.BATTERY),
      "como estoy de bateria" to PhoneCommand.Platform(PlatformAction.BATTERY),
      "pasá de canción" to PhoneCommand.Media(MediaOp.NEXT),
      "cambiá de tema" to PhoneCommand.Media(MediaOp.NEXT),
      "avisame en 10 minutos" to PhoneCommand.Timer(600),
      "Avisame en 10 minutos que saque la pizza" to PhoneCommand.Timer(600, "saque la pizza"),
      "recordame en 10 minutos sacar la pizza" to PhoneCommand.Timer(600, "sacar la pizza"),
      "haceme acordar en diez minutos de sacar la pizza de Ángela." to PhoneCommand.Timer(600, "sacar la pizza de Ángela"),
      "recordame dentro de media hora que llame a Ana" to PhoneCommand.Timer(1800, "llame a Ana"),
    )
  }

  @Test fun whatIsNotAPlainNoticeStaysAsItWas() = runTest {
    decided("avisame en 30 horas", "recordame a las 18 sacar la pizza", "recordame mañana sacar la pizza",
      "si llego tarde avisame en 10 minutos", "no me avises en 10 minutos", "avisame en 10 minutos si llueve",
      "avisame en una hora qué pasó con Boca", "avisame en una hora cómo salió Boca", "cómo subo el brillo")
    assertEquals(RejectionReason.PROHIBITED, (run("no subas el brillo").result as InterpretationResult.Rejected).reason)
    assertEquals(RejectionReason.BLOCKING_CONDITION, (run("si llueve subí el brillo").result as InterpretationResult.Rejected).reason)
    assertTrue(run("me dijo \"subí el brillo\"").result !is InterpretationResult.Direct)
  }

  @Test fun theRelativeBrightnessStartsFromTheCurrentOne() {
    for (percent in 20..100) {
      val read = BrightnessCurve.percent(BrightnessCurve.setting(percent))
      assertTrue("$percent -> $read", kotlin.math.abs(read - percent) <= 2)
    }
    assertEquals(0, BrightnessCurve.percent(0))
    assertEquals(70, RelativeBrightness.target(BrightnessCurve.setting(50), 20))
    assertEquals(100, RelativeBrightness.target(255, 20))
    assertEquals(1, RelativeBrightness.target(0, -20))
    // An unread or impossible value is not guessed.
    for (setting in listOf(null, -1, 256, 4095)) assertEquals(null, RelativeBrightness.target(setting, 20))
    val command = RelativeBrightness.command(up = false)
    assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    assertEquals("Bajar el brillo 20 puntos", PhoneCommandCodec.summary(command))
    assertEquals(PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 40),
      PhoneCommandCodec.decode(JSONObject("""{"type":"platform","action":"BRIGHTNESS","percent":40}""")))
    for (bad in listOf("""{"type":"platform","action":"BRIGHTNESS"}""", """{"type":"platform","action":"BRIGHTNESS","argument":"20"}""",
        """{"type":"platform","action":"BRIGHTNESS","argument":"+20","percent":40}"""))
      assertTrue(bad, runCatching { PhoneCommandCodec.decode(JSONObject(bad)) }.isFailure)
  }

  // What the person taught wins over every new local reading.

  @Test fun whatThePersonTaughtStillWins() = runTest {
    val taught = PhoneCommand.Torch(true)
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("No model is asked") }),
      StructuredCommandExtractor { error("No model is asked") }, lookupCorrection = { LearnedCorrection.Internal(taught) })
    for (text in listOf("cuánto falta para que suene el timer", "qué es lo próximo que tengo en la agenda", "llamá a mamá por WhatsApp",
        "subí el volumen 10", "despertame en 20 minutos", "poné el brillo en 50", "avisame en 10 minutos", "pasá de canción")) {
      val local = PhoneCommandParser { at(10, 0, 0) }.parse(text)
      val result = coordinator.interpret(InterpretationRequest(text, now = at(10, 0, 0)), local)
      assertEquals(text, taught, (result as? InterpretationResult.Direct)?.command)
    }
  }
}
