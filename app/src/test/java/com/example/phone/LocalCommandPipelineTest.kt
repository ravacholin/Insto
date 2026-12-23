package com.example.phone

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 1.92.0: what a request ends up doing, through the grammar and every check after it ([PhoneCommandParser], then
 * [GeminiCoordinator] with its safety policy and [SemanticCommandGuard]). A parser test alone passed while the final
 * check refused the request. Fixed clock, fake providers, the exact final action and no call to a provider.
 */
class LocalCommandPipelineTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private var clock = at(2026, 12, 22, 10, 0)
  private val december22 = at(2026, 12, 22, 10, 0)
  private val december31 = at(2026, 12, 31, 10, 0)
  private val january1 = at(2027, 1, 1, 10, 0)

  private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int): Calendar =
    Calendar.getInstance(zone, Locale.ROOT).apply { clear(); set(year, month - 1, day, hour, minute) }

  @Before fun setUp() { SceneParser.entries = listOf(SceneParser.Entry("Clase", setOf("clase"))) }
  @After fun restore() { SceneParser.entries = emptyList() }

  private suspend fun run(text: String): InterpretationResult {
    var calls = 0
    val now = { clock.clone() as Calendar }
    val coordinator = GeminiCoordinator(
      HybridPhoneRouter({ true }, DecisionClassifier { calls++; SemanticDecision("unsupported", .99, .99, .99, .99, 0.0) }),
      StructuredCommandExtractor { calls++; emptyList() },
      verifier = { _, _ -> calls++; VerificationResult.Denied },
      fallback = StructuredCommandExtractor { calls++; emptyList() })
    val result = coordinator.interpret(InterpretationRequest(text, now = now()), PhoneCommandParser(now).parse(text))
    assertEquals("$text: provider calls ($result)", 0, calls)
    return result
  }

  /** Every case is read before failing, so one run shows all the requests that ended wrong. */
  private suspend fun direct(vararg cases: Pair<String, PhoneCommand>) {
    val wrong = cases.mapNotNull { (text, expected) ->
      run(text).takeIf { it != InterpretationResult.Direct(expected) }?.let { "$text -> $it" }
    }
    assertTrue(wrong.joinToString("\n"), wrong.isEmpty())
  }

  private suspend fun held(reason: RejectionReason, vararg texts: String) {
    for (text in texts) run(text).let { assertEquals("$text -> $it", reason, (it as? InterpretationResult.Rejected)?.reason) }
  }

  private fun event(title: String, begin: Calendar, minutes: Int = 60) =
    PhoneCommand.CalendarEvent(title, begin.timeInMillis, begin.timeInMillis + minutes * 60_000L)
  private fun query(from: String, until: String? = null, at: String? = null) =
    CalendarSelection(from = from, until = until, at = at).command(PlatformAction.CALENDAR_QUERY)
  private fun delete(from: String, at: String? = null) =
    CalendarSelection(title = "reunion", from = from, at = at).command(PlatformAction.CALENDAR_DELETE)
  private fun move(from: String, newDate: String, newTime: String? = null) =
    CalendarSelection(title = "reunion", from = from, newDate = newDate, newTime = newTime).command(PlatformAction.CALENDAR_UPDATE)
  private fun message(text: String, to: String = "Juan") =
    PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, to, content = text)
  private fun until(kind: ModeKind, end: Calendar, percent: Int = 0) = PhoneCommand.TemporaryMode(kind,
    ((end.timeInMillis - clock.timeInMillis) / 1000).toInt(), percent, deadlineMillis = end.timeInMillis)

  // ---- 1. Dates without a year ------------------------------------------------------------------------------

  @Test fun aDateAlreadyPastIsNextYears() = runTest {
    for (day in listOf(december22, december31)) {
      clock = day
      direct(
        "agendá dentista el 15 de enero a las 17:30" to event("dentista", at(2027, 1, 15, 17, 30)),
        "agendá dentista el 15/1 a las 17:30 durante dos horas" to event("dentista", at(2027, 1, 15, 17, 30), 120),
        "qué tengo el 5 de enero" to query("2027-01-05"),
        "qué tengo el 5/1 a las 10:00" to query("2027-01-05", at = "10:00"),
        "cancelá la reunión del 15 de enero" to delete("2027-01-15"),
        "cancelá la reunión del 15/1 a las 10:00" to delete("2027-01-15", "10:00"),
        "pasá la reunión del 31 de diciembre al 5 de enero" to move("2026-12-31", "2027-01-05"),
        "pasá la reunión del 31/12 para el 5/1 a las 18:00" to move("2026-12-31", "2027-01-05", "18:00"),
        "qué tengo el 21 de diciembre" to query("2027-12-21"),
      )
    }
  }

  @Test fun onNewYearsDayJanuaryIsThisYear() = runTest {
    clock = january1
    direct(
      "agendá dentista el 15 de enero a las 17:30" to event("dentista", at(2027, 1, 15, 17, 30)),
      "qué tengo el 5/1" to query("2027-01-05"),
      "cancelá la reunión del 15 de enero" to delete("2027-01-15"),
      "pasá la reunión del 4 de enero al 5 de enero" to move("2027-01-04", "2027-01-05"),
      "qué tengo el 31 de diciembre" to query("2027-12-31"),
    )
  }

  @Test fun todayIsStillToday() = runTest {
    for ((day, words, iso) in listOf(Triple(december22, "22 de diciembre", "2026-12-22"),
      Triple(december31, "31/12", "2026-12-31"), Triple(january1, "1 de enero", "2027-01-01"))) {
      clock = day
      direct("qué tengo el $words" to query(iso))
    }
    clock = december22
    assertTrue(run("agendá dentista el 22 de diciembre a las 9:00") is InterpretationResult.Rejected)
  }

  @Test fun aWrittenYearIsKept() = runTest {
    direct(
      "qué tengo el 5 de enero de 2026" to query("2026-01-05"),
      "qué tengo el 5/1/2026" to query("2026-01-05"),
      "agendá dentista el 15/1/2028 a las 17:30" to event("dentista", at(2028, 1, 15, 17, 30)),
      "cancelá la reunión del 15 de enero de 2028" to delete("2028-01-15"),
    )
    assertTrue(run("agendá dentista el 15 de enero de 2026 a las 17:30") is InterpretationResult.Rejected)
  }

  @Test fun anIntervalCanCrossTheYear() = runTest {
    for (day in listOf(december22, december31, january1)) {
      clock = day
      direct(
        "mostrame mi agenda desde el 20 de diciembre hasta el 5 de enero" to query("2026-12-20", "2027-01-06"),
        "mostrame mi agenda entre el 31/12 y el 5/1" to query("2026-12-31", "2027-01-06"),
        "mostrame mi agenda desde hoy hasta el 5 de enero" to query(CalendarSelection.iso(day), "2027-01-06"),
        "qué tengo entre el 5 de enero y el 10 de enero" to query("2027-01-05", "2027-01-11"),
        "qué tengo entre el 28/12/2027 y el 5/1" to query("2027-12-28", "2028-01-06"),
        "qué tengo entre el 28/12 y el 5/1/2028" to query("2027-12-28", "2028-01-06"),
      )
    }
    clock = december22
    direct("qué tengo entre el 1 de diciembre y hoy" to query("2026-12-01", "2026-12-23"),
      "qué tengo entre el 1/12 y el 30/12" to query("2026-12-01", "2026-12-31"))
    // Written backwards: asked again, never read as eleven months.
    assertTrue(run("qué tengo entre el 10 de enero y el 5 de enero") is InterpretationResult.Clarification)
  }

  /** The other readers of a date without a year already chose the next one: they stay as they were. */
  @Test fun theOtherReadersOfADateAlreadyCrossTheYear() {
    for (day in listOf(december22, december31, january1)) {
      assertEquals(at(2027, 1, 6, 0, 0).timeInMillis, InstinctTriggers.untilDate(5, 1, day))
      val read = com.example.context.ContextDates.date("turno 15/1", day.timeInMillis, zone)!!
      assertEquals(Triple(2027, 1, 15), Triple(read.year, read.month, read.day))
    }
  }

  @Test fun theAnswerNamesAYearThatIsNotThisOne() {
    fun years(selection: CalendarSelection) = selection.otherYear(december22)
    assertEquals("05/01/2027", years(CalendarSelection(from = "2027-01-05")))
    assertEquals("28/12/2026 al 05/01/2027", years(CalendarSelection(from = "2026-12-28", until = "2027-01-06")))
    assertEquals(null, years(CalendarSelection(from = "2026-12-28")))
    assertEquals(null, years(CalendarSelection(from = "2026-12-28", until = "2027-01-01")))
    assertEquals(null, years(CalendarSelection(next = true)))
    val before = event("dentista", at(2026, 12, 23, 9, 0))
    assertEquals("Evento cambiado: mié 23/12 9:00 → vie 15/1/2027 9:00", ActionCorrectionParser { december22 }
      .parse("no, mejor el 15 de enero", before, 0, zone)?.summary)
  }

  // ---- 2. Durations -----------------------------------------------------------------------------------------

  @Test fun aDurationOnATimerASceneOrThePlaybackIsRepresented() = runTest {
    direct(
      "sumale 5 minutos al timer" to PhoneCommand.TimerControl(TimerOp.ADD, seconds = 300),
      "sumale una hora y cuarto al temporizador" to PhoneCommand.TimerControl(TimerOp.ADD, seconds = 4500),
      "agregá dos minutos al timer de la pasta" to PhoneCommand.TimerControl(TimerOp.ADD, "la pasta", seconds = 120),
      "adelantá 30 segundos" to PhoneCommand.Media(MediaOp.SEEK_FORWARD, seconds = 30),
      "adelantá la canción un minuto y medio" to PhoneCommand.Media(MediaOp.SEEK_FORWARD, seconds = 90),
      "retrocedé 15 segundos" to PhoneCommand.Media(MediaOp.SEEK_BACK, seconds = 15),
      // The same check, the same cause: a timer named by its length, and a scene for a while.
      "cancelá el timer de diez minutos" to PhoneCommand.TimerControl(TimerOp.CANCEL, "10 minutos"),
      "cuánto le falta al timer de 10 minutos" to PhoneCommand.TimerControl(TimerOp.STATUS, "10 minutos"),
      "sumale 5 minutos al timer de 10 minutos" to PhoneCommand.TimerControl(TimerOp.ADD, "10 minutos", seconds = 300),
      "modo clase por 45 minutos" to PhoneCommand.Scene("Clase", seconds = 2700),
    )
  }

  @Test fun aDifferentDurationIsStillRefused() {
    fun refused(text: String, command: PhoneCommand) = assertTrue("$text -> $command",
      SemanticCommandGuard.check(text, listOf(command), december22) is SemanticCommandGuard.Verdict.Rejected)
    refused("sumale 5 minutos al timer", PhoneCommand.TimerControl(TimerOp.ADD, seconds = 600))
    refused("sumale 5 minutos al timer", PhoneCommand.TimerControl(TimerOp.ADD))
    refused("cancelá el timer de 10 minutos", PhoneCommand.TimerControl(TimerOp.CANCEL))
    refused("cancelá el timer de 10 minutos", PhoneCommand.TimerControl(TimerOp.CANCEL, "15 minutos"))
    refused("sumale 5 minutos al timer de 10 minutos", PhoneCommand.TimerControl(TimerOp.ADD, "10 minutos", seconds = 600))
    refused("adelantá 30 segundos", PhoneCommand.Media(MediaOp.SEEK_FORWARD, seconds = 15))
    refused("adelantá 30 segundos", PhoneCommand.Media(MediaOp.NEXT))
    refused("modo clase por 45 minutos", PhoneCommand.Scene("Clase"))
  }

  // ---- 3. The text of a message is not a condition ----------------------------------------------------------

  @Test fun theWordsOfAMessageAreSentWhole() = runTest {
    direct(
      "Mandale un mensaje a Juan que diga si puede mañana" to message("si puede mañana"),
      "Mandale un mensaje a Juan que diga avisame cuando llegues" to message("avisame cuando llegues"),
      "Mandale un mensaje a Juan que diga Pasá por casa, si podés." to message("Pasá por casa, si podés."),
      "Che, mandale un WhatsApp a Ana diciendo Si llueve no voy" to message("Si llueve no voy", "Ana"),
      "Podés mandarle un mensaje a Juan que diga si puede" to message("si puede"),
      "Enviale un mensaje a Juan con el texto Cuando salga te aviso" to message("Cuando salga te aviso"),
      "Mandale un mensaje a Juan que dice si querés vamos" to message("si querés vamos"),
      "Escribile a Ana por WhatsApp que diga si viene" to message("si viene", "Ana"),
      "Mandale un mensaje a +541112345678 que diga si puede" to message("si puede", "+541112345678"),
      "Mandale un mensaje a Juan que diga llego en 10 minutos" to message("llego en 10 minutos"),
      "Mandale un mensaje a Juan que diga nos vemos mañana a las 8" to message("nos vemos mañana a las 8"),
      "Mandale un mensaje a Juan que diga hay 50% de descuento" to message("hay 50% de descuento"),
    )
  }

  /** The grammar does not read this one: it is not held as a condition, and Decisions still classifies it. */
  @Test fun theRuleCoversTheOrderWithTheCliticFirst() {
    val text = "Quiero que le mandes un mensaje a Juan que diga si puede"
    assertEquals(null, RequestSafetyPolicy.refusal(text))
    assertEquals(null, RequestSafetyPolicy.executionCondition(text))
  }

  @Test fun aConditionOutsideTheWordsStillHoldsTheOrder() = runTest {
    val conditioned = arrayOf(
      "si llueve, mandale un mensaje a Juan que diga hola",
      "cuando llegue mandale un mensaje a Juan que diga si puede",
      "mandale un mensaje a Juan cuando llegue que diga hola",
      "mandale un mensaje a Juan si llueve que diga si puede",
      "mandale un mensaje a Juan cuando llegue",
      "mandale un mensaje a Juan que diga “hola” cuando llegue",
    )
    held(RejectionReason.BLOCKING_CONDITION, *conditioned)
    for (text in conditioned)
      assertEquals(text, RejectionReason.BLOCKING_CONDITION, RequestSafetyPolicy.executionCondition(text)?.reason)
    held(RejectionReason.PROHIBITED, "no le mandes un mensaje a Juan que diga hola",
      "no le mandes un mensaje a Juan que diga si puede")
  }

  // ---- 4. One of each local family that carries a duration, a time, a date or a percentage --------------------

  @Test fun everyLocalFamilyKeepsItsData() = runTest {
    direct(
      "poné un timer de una hora y media para el horno" to PhoneCommand.Timer(5400, "el horno"),
      "avisame en 10 minutos" to PhoneCommand.Timer(600),
      "poné una alarma mañana a las 7:30" to PhoneCommand.Alarm(7, 30, date = "2026-12-23"),
      "alarma a las 7 de la mañana todos los días" to PhoneCommand.Alarm(7, 0, (1..7).toList()),
      "despertame en 20 minutos" to PhoneCommand.Alarm(10, 20),
      "poné el volumen al 30%" to PhoneCommand.Volume(VolumeOp.SET, 30),
      "subí el volumen 10" to PhoneCommand.Volume(VolumeOp.UP, points = 10),
      "poné el brillo al 40 por ciento" to PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 40),
      "poné el volumen al 20% durante 10 minutos" to PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 600, 20),
      "poné el volumen al 20% hasta las 23:00" to until(ModeKind.MEDIA_VOLUME, at(2026, 12, 22, 23, 0), 20),
      "silenciá el teléfono por media hora" to PhoneCommand.TemporaryMode(ModeKind.SILENT, 1800),
      "no molestar hasta mañana a las 7:00" to until(ModeKind.DND, at(2026, 12, 23, 7, 0)),
      "va a llover mañana" to PhoneCommand.Platform(PlatformAction.WEATHER_FORECAST, "tomorrow"),
      "qué tengo mañana a las 10:00" to query("2026-12-23", at = "10:00"),
      "hacé que la reunión del 5 de enero dure dos horas" to
        CalendarSelection(title = "reunion", from = "2027-01-05", durationSeconds = 7200).command(PlatformAction.CALENDAR_UPDATE),
      "buscá en youtube receta de 10 minutos" to PhoneCommand.YouTubeSearch("receta de 10 minutos"),
    )
  }

  // ---- 5. Reminders at a time (1.94.0) ----------------------------------------------------------------------

  /**
   * The panel's own path up to a reminder (MainViewModel.routeTurn, then PanelLocalExtras): the safety review and every
   * earlier local reader let it go, and only then it is read. There is no provider on that path.
   */
  private fun reminder(text: String): TimeReminderRequest? {
    val now = { clock.clone() as Calendar }
    assertEquals(text, null, RequestSafetyPolicy.prohibitionRefusal(text))
    assertEquals(text, null, CourtesyFormulas.strip(text))
    assertEquals(text, null, MathQuery.parse(text))
    assertEquals(text, null, com.example.phone.ActionRepeatParser.parse(text))
    assertEquals(text, null, RoutineVoice.request(text))
    assertEquals(text, null, DayBriefingParser.parse(text))
    assertEquals(text, null, HolidayQuestion.parse(text))
    assertEquals(text, null, ContactMemory.parseNickname(text))
    assertEquals(text, null, NotesCommandParser.parse(text))
    assertEquals(text, null, UserReminderParser.parse(text))
    return TimeReminderParser(now).parse(text)
  }

  @Test fun aReminderAtATimeKeepsItsTextDayAndHour() {
    fun draft(text: String, date: String, hour: Int, days: Set<Int> = emptySet()) =
      TimeReminderRequest.Create(TimeReminderDraft(text, java.time.LocalDate.parse(date), ClockTime.Exact(hour, 0), days))
    for ((text, expected) in listOf(
      "Recordame a las 8 de la noche sacar la basura" to draft("sacar la basura", "2026-12-22", 20),
      "recordame sacar la basura a las 20:00" to draft("sacar la basura", "2026-12-22", 20),
      "Recordame sacar la basura mañana a las 20:00" to draft("sacar la basura", "2026-12-23", 20),
      "recordame el lunes a las 9 de la mañana pagar el alquiler" to draft("pagar el alquiler", "2026-12-28", 9),
      "recordame el 15 de enero a las 10 de la mañana renovar el carnet" to draft("renovar el carnet", "2027-01-15", 10),
      "Avisame a las 8 de la noche que saque la basura" to draft("saque la basura", "2026-12-22", 20),
      "haceme acordar mañana a las 9 de la mañana de llamar a Juan" to draft("llamar a Juan", "2026-12-23", 9),
      "Recordame todos los días a las 9 de la mañana tomar agua" to draft("tomar agua", "2026-12-23", 9, (1..7).toSet()),
      "Recordame de lunes a viernes a las 9 de la mañana tomar agua" to draft("tomar agua", "2026-12-23", 9, (2..6).toSet()),
    )) assertEquals(text, expected, reminder(text))
    assertTrue(reminder("Recordame comprar pan") is TimeReminderRequest.Ask)
    assertEquals(null, reminder("Avisame a las 8 cómo salió Boca"))
  }

  @Test fun aTimerIsStillATimer() = runTest {
    assertEquals(null, reminder("recordame en 10 minutos sacar la pizza"))
    direct("recordame en 10 minutos sacar la pizza" to PhoneCommand.Timer(600, "sacar la pizza"))
  }
}
