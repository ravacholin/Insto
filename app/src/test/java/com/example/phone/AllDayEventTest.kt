package com.example.phone

import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.114.0: events of whole days and of several days. Fixed clock: Wednesday 16 December 2026, 10:00 in Buenos Aires. */
class AllDayEventTest {
  private val buenosAires = "America/Argentina/Buenos_Aires"
  private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0, zone: String = buenosAires): Calendar =
    Calendar.getInstance(TimeZone.getTimeZone(zone)).apply { timeInMillis = ZonedDateTime.of(year, month, day, hour, minute, 0, 0, ZoneId.of(zone)).toInstant().toEpochMilli() }
  private fun now() = at(2026, 12, 16, 10)
  private fun parse(text: String, now: Calendar = now()) = PhoneCommandParser { now.clone() as Calendar }.parse(text)
  private fun event(text: String, now: Calendar = now()): PhoneCommand.CalendarEvent {
    val route = parse(text, now)
    assertTrue("$text: $route", route is PhoneRoute.Local)
    return (route as PhoneRoute.Local).command as PhoneCommand.CalendarEvent
  }
  private fun asks(text: String): String = (parse(text) as? PhoneRoute.Clarify)?.prompt ?: error("$text: ${parse(text)}")
  private fun whole(title: String, first: String, last: String = first) = AllDay.event(title, LocalDate.parse(first), LocalDate.parse(last))
  private fun utc(date: String) = LocalDate.parse(date).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

  @Test fun everyWayOfSayingWholeDays() {
    for ((text, expected) in listOf(
      "agendá cumpleaños de Ana el 3 de febrero" to whole("cumpleaños de Ana", "2027-02-03"),
      "agendá el cumpleaños de Ana el 3 de febrero" to whole("cumpleaños de Ana", "2027-02-03"),
      "agendá rodaje del 10 al 14 de enero" to whole("rodaje", "2027-01-10", "2027-01-14"),
      "agendá feria mañana todo el día" to whole("feria", "2026-12-17"),
      "agendame todo el día mañana feria del libro" to whole("feria del libro", "2026-12-17"),
      "agendá vacaciones desde el 10 hasta el 14 de enero" to whole("vacaciones", "2027-01-10", "2027-01-14"),
      "agendá viaje del 28 de enero al 3 de febrero" to whole("viaje", "2027-01-28", "2027-02-03"),
      "agendá congreso del 30 de diciembre al 2 de enero" to whole("congreso", "2026-12-30", "2027-01-02"),
      "agendá congreso del 10/1 al 14/1" to whole("congreso", "2027-01-10", "2027-01-14"),
      "agendá congreso del 10 al 14 de enero de 2028" to whole("congreso", "2028-01-10", "2028-01-14"),
      "programá rodaje del 10 al 14 de enero" to whole("rodaje", "2027-01-10", "2027-01-14"),
      "agendá del 10 al 14 de enero rodaje en Mendoza" to whole("rodaje en Mendoza", "2027-01-10", "2027-01-14"),
      // It already began: valid while its last day has not passed.
      "agendá festival del 14 al 18 de diciembre" to whole("festival", "2026-12-14", "2026-12-18"),
      "agendá aniversario hoy" to whole("aniversario", "2026-12-16"),
      "agendá feriado el 9 de julio" to whole("feriado", "2027-07-09"),
    )) {
      assertEquals(text, expected, event(text))
      assertTrue(text, CompleteReading.of(text, event(text), now()))
    }
  }

  @Test fun theCalendarGetsUtcMidnightsWithAnExclusiveEnd() {
    for (zone in listOf(buenosAires, "Asia/Tokyo", "Pacific/Auckland")) {
      val event = event("agendá rodaje del 10 al 14 de enero", at(2026, 12, 16, 10, zone = zone))
      assertEquals(zone, utc("2027-01-10") to utc("2027-01-15"), event.beginMillis to event.endMillis)
      val spec = NativeIntentSpec.forCommand(event)!!
      assertEquals("android.intent.action.INSERT", spec.action)
      assertEquals(mapOf("allDay" to true), spec.booleanExtras)
      assertEquals(mapOf("beginTime" to utc("2027-01-10"), "endTime" to utc("2027-01-15")), spec.longExtras)
      assertEquals("Rodaje · dom 10/1 al jue 14/1 · todo el día", PhoneCommandCodec.summary(event))
    }
    assertEquals(emptyMap<String, Boolean>(), NativeIntentSpec.forCommand(event("agendá reunión mañana a las 17:00"))!!.booleanExtras)
  }

  @Test fun todayIsValidUntilItEndsWhereThePhoneIs() {
    for (now in listOf(at(2026, 12, 16, 23, 30), at(2026, 12, 16, 0, 30, "Asia/Tokyo"))) {
      val event = event("agendá cumpleaños de Ana hoy", now)
      assertEquals(LocalDate.of(2026, 12, 16), AllDay.first(event))
      assertTrue(!AllDay.passed(event, now.timeInMillis, now.timeZone))
      assertTrue(AllDay.passed(event, now.timeInMillis + 86_400_000L, now.timeZone))
      assertTrue(PanelHistoryPolicy.replay(event, now.timeInMillis, now.timeZone) is PanelHistoryPolicy.Replay.Review)
      assertTrue(PanelHistoryPolicy.replay(event, now.timeInMillis + 86_400_000L, now.timeZone) is PanelHistoryPolicy.Replay.Stale)
    }
  }

  @Test fun onlyWhatIsMissingIsAsked() {
    assertEquals("¿A qué hora? También podés decir \"todo el día\"", asks("agendá reunión mañana"))
    assertEquals("¿Es de todo el día del 10 al 14, o solo el 10 a las 9:00?", asks("agendá rodaje del 10 al 14 de enero a las 9:00"))
    assertEquals(EventDays.ASK_MONTH, asks("agendá rodaje del 10 al 14"))
    assertEquals(EventDays.BACKWARDS, asks("agendá rodaje del 14 al 10 de enero"))
    assertEquals(EventDays.BACKWARDS, asks("agendá rodaje del 3 de febrero al 28 de enero"))
    assertEquals(EventDays.NO_SUCH_DAY, asks("agendá rodaje del 28 al 30 de febrero"))
    assertEquals(CalendarRequestParser.NO_SUCH_DATE, asks("agendá cumpleaños de Ana el 30 de febrero"))
    assertEquals(CalendarRequestParser.ASK_DAY, asks("agendá feria todo el día"))
    assertEquals(CalendarRequestParser.ALL_DAY_REPEATS, (parse("agendá feria todos los lunes todo el día") as PhoneRoute.Unsupported).message)
    // What it could not place is never dropped.
    assertEquals(CalendarRequestParser.DAYS_UNCLEAR, asks("agendá vacaciones del 10 al 14 de enero por 5 días"))
  }

  @Test fun theAnswerCompletesTheRequestWithoutAModel() {
    for ((text, reply, expected) in listOf(
      Triple("agendá reunión mañana", "todo el día", whole("reunión", "2026-12-17")),
      Triple("agendá rodaje del 10 al 14 de enero a las 9:00", "todo el día", whole("rodaje", "2027-01-10", "2027-01-14")),
      Triple("agendá rodaje del 10 al 14 de enero a las 9:00", "del 10 al 15 de enero", whole("rodaje", "2027-01-10", "2027-01-15")),
      Triple("agendá rodaje del 10 al 14", "de enero", whole("rodaje", "2027-01-10", "2027-01-14")),
      Triple("agendá rodaje del 14 al 10 de enero", "del 10 al 14 de enero", whole("rodaje", "2027-01-10", "2027-01-14")),
      Triple("agendá cumpleaños de Ana el 30 de febrero", "el 3 de febrero", whole("cumpleaños de Ana", "2027-02-03")),
      Triple("agendá feria todo el día", "mañana", whole("feria", "2026-12-17")),
      Triple("agendá reunión mañana", "a las 17:00", event("agendá reunión mañana a las 17:00")),
      Triple("agendá reunión mañana", "de 15 a 17", event("agendá reunión mañana de 15 a 17")),
      Triple("agendá rodaje del 10 al 14 de enero a las 9:00", "solo el 10", event("agendá rodaje el 10 de enero a las 9:00")),
      Triple("agendá rodaje del 10 al 14 de enero a las 9:00", "solo el 12", event("agendá rodaje el 12 de enero a las 9:00")),
      Triple("agendá rodaje del 10 al 14 de enero a las 9:00", "el 10 a las 9:30", event("agendá rodaje el 10 de enero a las 9:30")),
    )) {
      val session = ConversationSession(::now)
      val asked = session.accept(text)
      assertTrue("$text: $asked", asked is ConversationResult.Prompt)
      assertEquals(text, asks(text), (asked as ConversationResult.Prompt).message)
      assertTrue(text, PeriodQuestion.only(text, now()))
      val answered = session.accept(reply, allowSemantic = true)
      assertTrue("$text, $reply: $answered", answered is ConversationResult.Plan)
      assertEquals("$text, $reply", expected, (answered as ConversationResult.Plan).commands.single())
    }
  }

  @Test fun aReadyEventIsStillCorrectedInTheConversation() {
    fun after(text: String, reply: String) = ConversationSession(::now).run { accept(text); accept(reply, allowSemantic = true) }
    assertEquals(listOf(event("agendá cumpleaños de Ana el 3 de febrero a las 19:00")),
      (after("agendá cumpleaños de Ana el 3 de febrero", "mejor a las 19") as ConversationResult.Plan).commands)
    assertEquals(listOf(whole("rodaje", "2027-01-12", "2027-01-16")),
      (after("agendá rodaje del 10 al 14 de enero", "mejor el 12 de enero") as ConversationResult.Plan).commands)
    assertEquals("¿Es de todo el día del 10 al 14, o solo el 10 a las 19?".replace("19?", "19:00?"),
      (after("agendá rodaje del 10 al 14 de enero", "mejor a las 19") as ConversationResult.Prompt).message)
    assertTrue(after("agendá rodaje del 10 al 14 de enero", "que dure 2 horas") is ConversationResult.Prompt)
  }

  @Test fun titlesAreCleanAndEventsWithAnHourStayAsTheyWere() {
    val meeting = event("agendá reunión del 10 de enero a las 17:00")
    assertEquals("reunión", meeting.title)
    assertEquals(at(2027, 1, 10, 17).timeInMillis, meeting.beginMillis)
    assertTrue(!meeting.allDay)
    val session = ConversationSession(::now).accept("agendá reunión del 10 de enero a las 17:00") as ConversationResult.Plan
    assertEquals(meeting, session.commands.single())
    // An hour makes a timed event of any title, and days that repeat stay a repetition.
    assertTrue(!event("agendá viaje el 10 de enero a las 9:00").allDay)
    assertEquals(listOf(2), event("agendá rodaje todos los lunes a las 9:00").days)
    assertTrue(parse("agendá rodaje todos los lunes") is PhoneRoute.Clarify)
    assertNotEquals(PhoneRoute.Local::class, parse("programá apagar el wifi del 10 al 14 de enero")::class)
  }

  @Test fun theCodecRoundTripsAndReadsAnOldCommand() {
    val event = AllDay.event("rodaje", LocalDate.of(2027, 1, 10), LocalDate.of(2027, 1, 14), "llevar abrigo")
    val stored = PhoneCommandCodec.encode(event)
    assertEquals(event, PhoneCommandCodec.decode(JSONObject(stored.toString())))
    assertEquals("Rodaje · dom 10/1 al jue 14/1 · todo el día · llevar abrigo", PhoneCommandCodec.summary(event))
    val old = JSONObject("""{"type":"calendar","title":"reunión","beginMillis":1800000000000,"endMillis":1800003600000}""")
    val read = PhoneCommandCodec.decode(old) as PhoneCommand.CalendarEvent
    assertTrue(!read.allDay)
    assertEquals(old.toString(), PhoneCommandCodec.encode(read).toString())
    // Whole days that are not the calendar's midnights, or that repeat, are not a command.
    assertTrue(runCatching { PhoneCommandCodec.decode(JSONObject(old.toString()).put("allDay", true)) }.isFailure)
    assertTrue(runCatching { PhoneCommandCodec.decode(JSONObject(stored.toString()).put("days", JSONArray(listOf(2)))) }.isFailure)
    assertTrue(!InstinctProposalValidator.allowed(event))
  }

  @Test fun theEditorChangesTheTitleAndTheDays() {
    val event = event("agendá rodaje del 10 al 14 de enero")
    for (zone in listOf(buenosAires, "Asia/Tokyo").map(TimeZone::getTimeZone)) {
      assertEquals(listOf("title" to "rodaje", "first" to "2027-01-10", "last" to "2027-01-14"), CommandEditor.fields(event, zone).map { it.key to it.value })
      assertEquals(CommandEditor.Edit.Ok(whole("Rodaje 2", "2027-01-11", "2027-01-14")),
        CommandEditor.apply(event, mapOf("title" to "Rodaje 2", "first" to "2027-01-11"), zone))
      assertTrue(CommandEditor.apply(event, mapOf("last" to "2027-01-09"), zone) is CommandEditor.Edit.Invalid)
      assertEquals(CommandEditor.Edit.Ok(whole("feria", "2027-01-20")), CommandEditor.apply(whole("feria", "2027-01-18"), mapOf("first" to "2027-01-20"), zone))
    }
  }

  @Test fun aVoiceCorrectionMovesTheDays() {
    val parser = ActionCorrectionParser(::now)
    val zone = now().timeZone
    fun corrected(text: String, last: PhoneCommand) = parser.parse(text, last, zone = zone)
    val birthday = whole("cumpleaños de Ana", "2027-02-03")
    val shoot = whole("rodaje", "2027-01-10", "2027-01-14")
    assertEquals(whole("cumpleaños de Ana", "2027-02-04"), corrected("no, el 4", birthday)!!.command)
    assertEquals("Evento cambiado: mié 3/2 · todo el día → jue 4/2 · todo el día", corrected("no, el 4", birthday)!!.summary)
    assertEquals(whole("rodaje", "2027-01-12", "2027-01-16"), corrected("no, el 12 de enero", shoot)!!.command)
    assertEquals(whole("rodaje", "2027-01-10", "2027-01-15"), corrected("no, del 10 al 15", shoot)!!.command)
    assertNull(corrected("no, a las 9", shoot))
    assertEquals(whole("reunión", "2026-12-17"), corrected("no, todo el día", event("agendá reunión mañana a las 22:30"))!!.command)
  }

  // ---- What a model proposes ---------------------------------------------------------------------------------------

  private fun read(text: String, vararg commands: String): InterpretationResult = runBlocking {
    val reader = object : RequestReader {
      override fun ready() = true
      override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(com.example.ai.AiProvider.GEMINI, "m") {
        RequestContract.parse(JSONObject().put("kind", "plan").put("unrepresented", JSONArray())
          .put("steps", JSONArray(commands.mapIndexed { i, c -> JSONObject().put("id", "s${i + 1}").put("command", JSONObject(c)) })))
      })
    }
    GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions") }), StructuredCommandExtractor { error("clásico") },
      readers = listOf(reader), modelFirst = { true }).interpret(InterpretationRequest(text, now = now()), PhoneRoute.Instinct)
  }

  @Test fun aModelsDaysHoldOnlyWhenTheyWereSaid() {
    fun shoot(first: String, last: String?, extra: String = "") = """{"type":"calendar","title":"rodaje","date":"$first"${last?.let { ""","lastDate":"$it"""" }.orEmpty()},"allDay":true$extra}"""
    val said = "anotame en el calendario el rodaje del 10 al 14 de enero"
    assertEquals(whole("rodaje", "2027-01-10", "2027-01-14"), (read(said, shoot("2027-01-10", "2027-01-14")) as InterpretationResult.Direct).command)
    // An hour nobody said is taken out, as always.
    assertEquals(whole("rodaje", "2027-01-10", "2027-01-14"), (read(said, shoot("2027-01-10", "2027-01-14", ""","time":"09:00"""")) as InterpretationResult.Direct).command)
    for (wrong in listOf(shoot("2027-01-10", "2027-01-15"), shoot("2027-01-10", "2027-01-13"), shoot("2027-01-10", null),
      """{"type":"calendar","title":"rodaje","date":"2027-01-14","time":"09:00"}"""))
      assertTrue(wrong, read(said, wrong).let { it is InterpretationResult.Rejected || it is InterpretationResult.Incomplete })
    // Nobody said whole days: the hour is asked, and «todo el día» may answer it.
    val asked = read("tengo que ir al dentista mañana, anotalo", """{"type":"calendar","title":"dentista","date":"2026-12-17","allDay":true}""") as InterpretationResult.Incomplete
    assertEquals(CalendarRequestParser.HOUR_PROMPT, asked.prompt)
    assertEquals(whole("dentista", "2026-12-17"), (asked.draft.reply("todo el día", now()) as InterpretationResult.Plan).commands.single())
    assertEquals(whole("cumpleaños de Ana", "2027-02-03"), (read("el 3 de febrero es el cumpleaños de Ana, anotalo",
      """{"type":"calendar","title":"cumpleaños de Ana","date":"2027-02-03"}""") as InterpretationResult.Direct).command)
  }

  @Test fun aReviewedPlanKeepsItsDays() {
    val event = event("agendá rodaje del 10 al 14 de enero")
    val draft = DraftPlan.fromCommands(listOf(event), now())
    assertEquals(event, draft.steps.single().complete(now()))
    assertEquals(whole("rodaje", "2027-01-12", "2027-01-16"), (draft.reply("el 12 de enero", now()) as InterpretationResult.Plan).commands.single())
  }
}
