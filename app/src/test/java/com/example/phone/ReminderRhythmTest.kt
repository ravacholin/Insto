package com.example.phone

import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.114.0: reminders by month, at several hours and every few hours. Tuesday 22/12/2026, 10:00 in Buenos Aires. */
class ReminderRhythmTest {
  @get:Rule val folder = TemporaryFolder()
  private val baires = ZoneId.of("America/Argentina/Buenos_Aires")
  private var zone = baires
  private var now = at("2026-12-22T10:00")
  private val daily = (1..7).toSet()

  private fun at(text: String, zone: ZoneId = baires) = LocalDateTime.parse(text).atZone(zone).toInstant().toEpochMilli()
  private fun calendar() = Calendar.getInstance(TimeZone.getTimeZone(zone)).apply { timeInMillis = now }
  private fun hour(text: String) = text.split(':').let { ClockTime.Exact(it[0].toInt(), it[1].toInt()) }
  private fun hours(vararg all: String) = all.map(::hour)
  private fun read(text: String) = TimeReminderParser { calendar() }.parse(text)
  private fun draft(text: String): TimeReminderDraft = read(text).let { read ->
    assertTrue("$text -> $read", read is TimeReminderRequest.Create); (read as TimeReminderRequest.Create).draft as TimeReminderDraft }
  private fun asks(text: String): TimeReminderQuestion = read(text).let { read ->
    assertTrue("$text -> $read", read is TimeReminderRequest.Ask); (read as TimeReminderRequest.Ask).question }
  private fun reply(text: String, answer: String) = TimeReminderParser { calendar() }.reply(asks(text), answer)
  private fun refusal(text: String): String = read(text).let { read ->
    assertTrue("$text -> $read", read is TimeReminderRequest.Unclear); (read as TimeReminderRequest.Unclear).also { assertTrue(text, it.final) }.message }
  private fun said(text: String) = draft(text).confirmation(now, TimeZone.getTimeZone(zone))

  // ---- By month -------------------------------------------------------------------------------------------------

  @Test fun everyWayOfSayingADayOfTheMonth() {
    val rent = TimeReminderDraft("pagar el alquiler", LocalDate.parse("2027-01-05"), hour("10:00"), monthDay = 5)
    for (text in listOf("recordame el 5 de cada mes a las 10 de la mañana pagar el alquiler", "recordame pagar el alquiler todos los 5 a las 10 de la mañana",
      "recordame todos los meses el 5 a las 10:00 pagar el alquiler", "recordame el día 5 de cada mes a las 10:00 pagar el alquiler",
      "todos los meses el 5 a las 10:00 recordame pagar el alquiler", "recordame pagar el alquiler el cinco de cada mes a las 10:00")) assertEquals(text, rent, draft(text))
    assertEquals(rent.copy(date = LocalDate.parse("2026-12-31"), monthDay = 31), draft("recordame el último día de cada mes a las 10:00 pagar el alquiler"))
    assertEquals(rent.copy(date = LocalDate.parse("2027-01-01"), monthDay = 1), draft("recordame el primero de cada mes a las 10:00 pagar el alquiler"))
    assertEquals("Te aviso «pagar el alquiler» el 5 de cada mes a las 10:00. El primero es el mar 5/1/2027 a las 10:00.", said("recordame el 5 de cada mes a las 10:00 pagar el alquiler"))
  }

  @Test fun theDayAndTheHourOfTheMonthAreAskedWhenMissing() {
    val hourless = "recordame todos los 5 pagar el alquiler"
    assertEquals(TimeReminderParser.ASK_HOUR, asks(hourless).prompt)
    assertTrue(PeriodQuestion.only(hourless, asks(hourless)))
    val rent = TimeReminderDraft("pagar el alquiler", LocalDate.parse("2027-01-05"), hour("10:00"), monthDay = 5)
    assertEquals(TimeReminderRequest.Create(rent), reply(hourless, "a las 10 de la mañana"))
    for (text in listOf("recordame todos los meses pagar el alquiler", "recordame pagar el alquiler todos los meses")) {
      assertEquals(TimeReminderParser.ASK_MONTH_DAY, asks(text).prompt)
      assertTrue(PeriodQuestion.only(text, asks(text)))
      val next = reply(text, "el 5") as TimeReminderRequest.Ask
      assertEquals(TimeReminderParser.ASK_HOUR, next.question.prompt)
      assertEquals(TimeReminderRequest.Create(rent), TimeReminderParser { calendar() }.reply(next.question, "a las 10:00"))
      assertEquals(TimeReminderRequest.Create(rent), reply(text, "el 5 a las 10:00"))
    }
    assertEquals(TimeReminderRequest.Create(rent.copy(date = LocalDate.parse("2026-12-31"), monthDay = 31)), reply("recordame todos los meses a las 10:00 pagar el alquiler", "el último día"))
  }

  // ---- Several hours --------------------------------------------------------------------------------------------

  @Test fun severalHoursOfTheSameReminder() {
    val pill = TimeReminderDraft("tomar la pastilla", LocalDate.parse("2026-12-22"), hour("21:00"), daily, times = hours("9:00", "21:00"))
    for (text in listOf("recordame todos los días a las 9 y a las 21 tomar la pastilla", "recordame tomar la pastilla todos los días a las 9:00 y 21:00",
      "recordame todos los días a las 9 tomar la pastilla y a las 21")) assertEquals(text, pill, draft(text))
    assertEquals(pill.copy(time = hour("13:00"), days = (2..6).toSet(), times = hours("9:00", "13:00", "18:00")),
      draft("recordame de lunes a viernes a las 9, a las 13 y a las 18 tomar la pastilla"))
    assertEquals("Te aviso «tomar la pastilla» todos los días a las 9:00 y 21:00. El primero es hoy a las 21:00.", said("recordame todos los días a las 9 y a las 21 tomar la pastilla"))
    val question = asks("recordame todos los días a las 9 y a las 11 tomar la pastilla")
    assertEquals(CalendarRequestParser.PERIOD_PROMPT, question.prompt)
    assertEquals(TimeReminderRequest.Create(pill.copy(time = hour("11:00"), times = hours("9:00", "11:00"))), TimeReminderParser { calendar() }.reply(question, "de la mañana"))
  }

  @Test fun severalHoursWithoutARepetitionAreSingleNotices() {
    val draft = draft("recordame tomar la pastilla a las 9 y a las 21")
    assertEquals(draft, draft("recordame tomar la pastilla a las 9:00 y a las 21:00"))
    assertEquals(listOf(at("2026-12-22T21:00"), at("2026-12-23T09:00")), draft.reminders { "x" }.map { it.instant(baires) })
    assertTrue(draft.reminders { "x" }.none { it.repeats })
    assertEquals("Te aviso «tomar la pastilla» hoy a las 21:00 y mañana a las 9:00.", draft.confirmation(now, TimeZone.getTimeZone(zone)))
    assertEquals(listOf(at("2026-12-23T09:00"), at("2026-12-23T21:00")), draft("recordame mañana a las 9 y a las 21 tomar la pastilla").reminders { "x" }.map { it.instant(baires) })
    assertTrue(read("recordame hoy a las 9:00 y a las 21:00 tomar la pastilla") is TimeReminderRequest.Unclear)
    // Saved with one «Guardar»: all or none.
    var id = 0
    repeat(TimeReminderBook.MAX - 1) { book.add(TimeReminder("${id++}", "x", LocalDate.parse("2027-01-01"), hour("9:00"))) }
    assertFalse(book.add(draft.reminders { "${id++}" }))
    assertEquals(TimeReminderBook.MAX - 1, book.all().size)
    book.remove("0"); assertTrue(book.add(draft.reminders { "${id++}" }))
  }

  // ---- Every few hours ------------------------------------------------------------------------------------------

  @Test fun everyFewHoursAreFixedHours() {
    val from = draft("recordame cada 8 horas desde las 8 de la mañana tomar el antibiótico")
    assertEquals(TimeReminderDraft("tomar el antibiótico", LocalDate.parse("2026-12-22"), hour("16:00"), daily, times = hours("8:00", "16:00", "0:00")), from)
    assertEquals("Te aviso «tomar el antibiótico» todos los días a las 8:00, 16:00 y 0:00. El primero es hoy a las 16:00.", from.confirmation(now, TimeZone.getTimeZone(zone)))
    assertEquals(from, draft("recordame tomar el antibiótico cada ocho horas a partir de las 8 de la mañana"))
    assertEquals(from, (reply("recordame cada 8 horas desde las 8 tomar el antibiótico", "de la mañana") as TimeReminderRequest.Create).draft)
    now = at("2026-12-22T10:07")
    assertEquals(hours("18:07", "2:07", "10:07") to hour("18:07"), draft("recordame tomar el antibiótico cada 8 horas").let { it.times to it.time })
    // The hour said is the first one while it is still to come.
    val evening = draft("recordame cada 12 horas desde las 8 de la noche tomar el antibiótico")
    assertEquals(hour("20:00") to hours("20:00", "8:00"), evening.time to evening.times)
    now = at("2026-12-22T06:00")
    assertEquals(at("2026-12-22T20:00"), draft("recordame cada 8 horas desde las 8 de la noche tomar el antibiótico").reminders { "x" }.single().instant(baires))
  }

  @Test fun aRangeOfHoursIncludesBothEndsAndNotTheNight() {
    val water = draft("recordame cada 2 horas de 9 a 21 tomar agua")
    assertEquals(hours("9:00", "11:00", "13:00", "15:00", "17:00", "19:00", "21:00"), water.times)
    assertEquals("Te aviso «tomar agua» todos los días cada 2 horas de 9:00 a 21:00. El primero es hoy a las 11:00.", water.confirmation(now, TimeZone.getTimeZone(zone)))
    for (text in listOf("recordame tomar agua cada 2 horas de 9 a 21", "recordame cada 2 horas tomar agua de 9 a 21", "recordame de 9 a 21 cada 2 horas tomar agua",
      "recordame todos los días cada 2 horas desde las 9 hasta las 21 tomar agua")) assertEquals(text, water, draft(text))
    assertEquals((2..6).toSet(), draft("recordame de lunes a viernes cada 2 horas de 9 a 17 tomar agua").days)
    assertEquals(hours("22:00", "2:00", "6:00"), draft("recordame cada 4 horas de 22:00 a 6:00 controlar la fiebre").times)
    assertTrue(refusal("recordame de lunes a viernes cada 2 horas tomar agua").contains("de qué hora a qué hora"))
  }

  @Test fun whatIsNotKeptIsNamed() {
    for ((text, named) in listOf(
      "recordame cada 5 horas tomar agua" to "«cada 5 horas»", "recordame tomar agua cada 5 horas" to "«cada 5 horas»",
      "recordame cada media hora tomar agua" to "«cada media hora»", "recordame tomar agua cada 30 minutos" to "«cada 30 minutos»",
      "recordame todos los días a las 9:00 tomar la pastilla durante 7 días" to "«durante 7 días»",
      "recordame cada 8 horas durante 7 días tomar el antibiótico" to "«durante 7 días»",
      "recordame a las 9:00 tomar la pastilla durante 7 días" to "«durante 7 días»",
      "recordame todos los días a las 9:00 tomar la pastilla hasta el viernes" to "«hasta el viernes»",
      "recordame todos los días a las 9:00 hasta el viernes tomar la pastilla" to "«hasta el viernes»",
      "recordame cada 15 días regar" to "«cada 15 días»", "recordame regar cada 15 días a las 9:00" to "«cada 15 días»",
      "recordame cada dos semanas a las 9:00 regar" to "«cada dos semanas»",
      "recordame el primer lunes de cada mes a las 9:00 pagar" to "«el primer lunes de cada mes»",
      "recordame todos los días desde mañana a las 9:00 regar" to "«desde mañana»",
      "recordame el 5 y el 20 de cada mes a las 9:00 pagar" to "«el 5 y el 20 de cada mes»",
      "recordame todos los días menos los domingos a las 9:00 regar" to "«menos los domingos»",
    )) refusal(text).let { assertTrue("$text -> $it", named in it && "No guardé nada" in it) }
    assertTrue(ReminderRhythm.EVERY_ALLOWED in refusal("recordame cada 5 horas tomar agua"))
  }

  @Test fun whatIsNotARhythmStaysAsItWas() {
    assertNull(read("recordame en 8 horas sacar la ropa"))
    assertEquals(TimeReminderDraft("sacar la ropa", LocalDate.parse("2026-12-23"), hour("20:00")), draft("recordame mañana a las 20:00 sacar la ropa"))
    assertEquals("reservar el hotel hasta el viernes", draft("recordame mañana a las 20:00 reservar el hotel hasta el viernes").text)
    assertEquals(hour("9:21"), draft("recordame a las 9 y 21 de la mañana salir").time)
  }

  // ---- When each one is told -----------------------------------------------------------------------------------------

  private class Killed : Error()
  private val told = ArrayList<Pair<String, Long>>()
  private val screen = HashMap<String, Long>()
  private var armed: Long? = null
  private var dies = false
  private val file by lazy { File(folder.root, TimeReminderBook.FILE) }
  private val notices = object : TimeReminderBook.Notices {
    override fun showing(reminder: TimeReminder, due: Long) = screen[reminder.id] == due
    override fun show(reminder: TimeReminder, due: Long): Boolean {
      told += reminder.text to due; screen[reminder.id] = due
      if (dies) throw Killed()
      return true
    }
  }
  /** A new one each time, as after the process died. */
  private val book get() = TimeReminderBook(file, notices, { armed = it }, { now }, { zone })
  private fun save(text: String) = book.add(draft(text).reminders { text })
  private fun tellNext(): Long { now = armed!!; assertEquals(1, book.refresh()); assertEquals(0, book.refresh()); return told.last().second }

  @Test fun theThirtyFirstIsTheLastDayAndComesBack() {
    now = at("2027-01-31T09:00"); save("recordame el 31 de cada mes a las 10:00 pagar")
    assertEquals(listOf("2027-01-31T10:00", "2027-02-28T10:00", "2027-03-31T10:00", "2027-04-30T10:00").map(::at), List(4) { tellNext() })
    // A leap year.
    now = at("2028-01-30T11:00"); book.remove("recordame el 31 de cada mes a las 10:00 pagar"); save("recordame el 30 de cada mes a las 10:00 pagar")
    assertEquals(listOf("2028-02-29T10:00", "2028-03-30T10:00").map(::at), List(2) { tellNext() })
  }

  @Test fun aMonthlyOneFarAheadIsCorrectedAndARightOneIsNot() {
    save("recordame el 21 de cada mes a las 10:00 pagar")
    book.refresh(); assertEquals(at("2027-01-21T10:00"), armed)
    // The clock was in 2030 for a while.
    val here = now; now = at("2030-05-21T10:00"); book.refresh(); now = here; screen.clear(); book.refresh()
    assertEquals(at("2027-01-21T10:00"), armed)
  }

  @Test fun eachHourOfTheDayIsToldOnceWithOneAlarm() {
    save("recordame cada 8 horas desde las 8 de la mañana tomar")
    assertEquals(listOf("2026-12-22T16:00", "2026-12-23T00:00", "2026-12-23T08:00", "2026-12-23T16:00").map(::at), List(4) { tellNext() })
    assertEquals(at("2026-12-24T00:00"), armed)
  }

  @Test fun aPhoneOffForThreeDaysTellsOneOfAll() {
    save("recordame cada 8 horas desde las 8 de la mañana tomar")
    now = at("2026-12-25T17:30"); assertEquals(1, book.refresh()); assertEquals(0, book.refresh())
    assertEquals(at("2026-12-25T16:00"), told.single().second); assertEquals(at("2026-12-26T00:00"), armed)
  }

  @Test fun dyingBetweenShowingAndWritingNeitherRepeatsNorLosesAnHour() {
    save("recordame todos los días a las 9 y a las 21 tomar"); now = at("2026-12-22T21:00"); dies = true
    try { book.refresh() } catch (_: Killed) {}
    dies = false
    assertEquals(0, book.refresh()); assertEquals(at("2026-12-23T09:00"), armed)
    // Dead again, and nobody opens Insto until the next hour already passed: closing the old notice ends only its own.
    now = armed!!; dies = true
    try { book.refresh() } catch (_: Killed) {}
    dies = false; val due = now; now = at("2026-12-23T21:05"); screen.clear()
    book.told(told.last().let { "recordame todos los días a las 9 y a las 21 tomar" }, due)
    assertEquals(1, book.refresh())
    assertEquals(listOf("2026-12-22T21:00", "2026-12-23T09:00", "2026-12-23T21:00").map(::at), told.map { it.second })
  }

  @Test fun postponingOneHourLeavesTheOthers() {
    val id = "recordame de lunes a viernes a las 11, a las 13 y a las 18 tomar"
    save(id); val due = tellNext(); assertEquals(at("2026-12-22T11:00"), due)
    now += 60_000; book.snooze(id, "tomar", due, 10); book.snooze(id, "tomar", due, 10)
    assertEquals(2, book.all().size)
    assertEquals(at("2026-12-22T11:11"), tellNext())
    assertEquals(listOf("2026-12-22T13:00", "2026-12-22T18:00", "2026-12-23T11:00").map(::at), List(3) { tellNext() })
  }

  @Test fun theLocalHoursSurviveAChangeOfZone() {
    save("recordame todos los días a las 9 y a las 21 tomar")
    zone = ZoneId.of("Europe/Madrid"); book.refresh(); assertEquals(at("2026-12-22T21:00", zone), armed)
    assertEquals(at("2026-12-22T21:00", zone), tellNext()); assertEquals(at("2026-12-23T09:00", zone), armed)
    // Back west, an hour already told is not told again.
    zone = baires; book.refresh(); assertEquals(at("2026-12-23T09:00"), armed); assertEquals(1, told.size)
  }

  // ---- Stored -----------------------------------------------------------------------------------------------------

  @Test fun anOldFileAndBackupAreReadAndWrittenAsAlways() {
    val old = """[{"id":"a","text":"agua","date":"2026-12-23","time":"09:00","days":[1,2,3,4,5,6,7]},{"id":"b","text":"pan","date":"2026-12-24","time":"20:00","days":[]}]"""
    file.writeText(old)
    assertEquals(listOf(TimeReminder("a", "agua", LocalDate.parse("2026-12-23"), hour("9:00"), daily), TimeReminder("b", "pan", LocalDate.parse("2026-12-24"), hour("20:00"))), book.all())
    book.add(TimeReminder("c", "luz", LocalDate.parse("2026-12-24"), hour("20:00"))); book.remove("c")
    assertEquals(JSONArray(old).toString(), JSONArray(file.readText()).toString())
  }

  @Test fun theNewOnesComeBackFromTheFileAndABackup() {
    save("recordame el 5 de cada mes a las 10:00 pagar"); save("recordame cada 8 horas desde las 8 de la mañana tomar")
    val all = book.all()
    assertEquals(all, all.map { TimeReminder.decode(JSONObject(it.encode().toString())) })
    now = at("2027-02-10T09:00")
    assertEquals(listOf("2027-03-05T10:00", "2027-02-10T16:00").map(::at), TimeReminder.restorable(all, now, zone).map { it.instant(zone) })
    // The same ones, whichever occurrence is next, are not repeated.
    assertTrue(book.put(TimeReminder.restorable(all, now, zone).map { it.copy(id = "otro ${it.id}") }, replace = false)); assertEquals(2, book.all().size)
    val stored = all.last().encode()
    for (wrong in listOf<JSONObject.() -> Unit>({ put("times", JSONArray(listOf("08:00"))) }, { put("times", JSONArray(listOf("08:00", "09:00"))) }, { put("monthDay", 5) }, { put("days", JSONArray()) }))
      assertTrue(runCatching { TimeReminder.decode(JSONObject(stored.toString()).apply(wrong)) }.isFailure)
  }

  @Test fun theBriefingNamesEveryHourOfItsDay() {
    val timed = draft("recordame cada 8 horas desde las 8 de la mañana tomar").reminders { "x" } + draft("recordame el 23 de cada mes a las 10:00 pagar").reminders { "y" }
    val here = TimeZone.getTimeZone(zone)
    assertEquals(listOf("tomar a las 16:00"), DayBriefing.reminders(BriefingDay.TODAY, now, here, emptyList(), timed))
    assertEquals(listOf("tomar a las 0:00, 8:00 y 16:00", "pagar a las 10:00"), DayBriefing.reminders(BriefingDay.TOMORROW, now, here, emptyList(), timed))
  }

  // ---- What a model proposes ---------------------------------------------------------------------------------------

  private fun propose(text: String, vararg commands: String): InterpretationResult = runBlocking {
    val reader = object : RequestReader {
      override fun ready() = true
      override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(com.example.ai.AiProvider.GEMINI, "m") {
        RequestContract.parse(JSONObject().put("kind", "plan").put("unrepresented", JSONArray())
          .put("steps", JSONArray(commands.mapIndexed { i, c -> JSONObject().put("id", "s${i + 1}").put("command", JSONObject(c)) })))
      })
    }
    GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions") }), StructuredCommandExtractor { error("clásico") },
      readers = listOf(reader), modelFirst = { true }).interpret(InterpretationRequest(text, now = calendar()), PhoneRoute.Instinct)
  }
  private fun accepted(text: String, command: String): TimeReminderDraft = propose(text, command).let { result ->
    assertTrue("$text -> $result", result is InterpretationResult.Direct)
    val order = ((result as InterpretationResult.Direct).command as PhoneCommand.Reminder)
    assertEquals(order, PhoneCommandCodec.decode(PhoneCommandCodec.encode(order)))
    StoreCommands.timeDraft(order.order as ReminderOrder.At, calendar()) }

  @Test fun aModelsRhythmHoldsOnlyWhenItWasSaid() {
    val rent = "necesito pagar el alquiler el 5 de cada mes, avisame a las 10 de la mañana"
    assertEquals(5 to hour("10:00"), accepted(rent, """{"type":"reminder","text":"pagar el alquiler","time":"10:00","monthDay":5}""").let { it.monthDay to it.time })
    val pill = "tengo que tomar la pastilla todos los días a las 9 y a las 21, haceme acordar"
    assertEquals(hours("9:00", "21:00"), accepted(pill, """{"type":"reminder","text":"tomar la pastilla","time":"09:00","times":["21:00"],"days":[1,2,3,4,5,6,7]}""").times)
    val dose = "tengo que tomar el antibiótico cada 8 horas desde las 8 de la mañana, haceme acordar"
    // The hours of an interval are the phone's, whatever the model wrote.
    for (times in listOf("""["16:00","00:00"]""", """["17:00"]""")) assertEquals(hours("16:00", "0:00", "8:00"),
      accepted(dose, """{"type":"reminder","text":"tomar el antibiótico","time":"08:00","times":$times,"days":[1,2,3,4,5,6,7]}""").times)
    for ((said, wrong) in listOf(
      rent to """{"type":"reminder","text":"pagar el alquiler","time":"10:00","monthDay":6}""",
      rent to """{"type":"reminder","text":"pagar el alquiler","date":"2027-01-05","time":"10:00"}""",
      pill to """{"type":"reminder","text":"tomar la pastilla","time":"09:00","days":[1,2,3,4,5,6,7]}""",
      pill to """{"type":"reminder","text":"tomar la pastilla","time":"09:00","times":["22:00"],"days":[1,2,3,4,5,6,7]}""",
      pill to """{"type":"reminder","text":"tomar la pastilla","time":"09:00","times":["21:00"]}""",
      "$dose durante 7 días" to """{"type":"reminder","text":"tomar el antibiótico","time":"08:00","times":["16:00","00:00"],"days":[1,2,3,4,5,6,7]}""",
      "tengo que regar mañana a las 9 de la mañana, haceme acordar" to """{"type":"reminder","text":"regar","time":"09:00","monthDay":23}""",
    )) propose(said, wrong).let { assertTrue("$said + $wrong -> $it", it !is InterpretationResult.Direct && it !is InterpretationResult.Plan) }
    propose("$dose durante 7 días", """{"type":"reminder","text":"tomar el antibiótico","time":"08:00","days":[1,2,3,4,5,6,7]}""").let { assertTrue("$it", "durante 7" in it.toString()) }
    assertTrue(!InstinctProposalValidator.allowed(PhoneCommand.Reminder(draft(pill.let { "recordame todos los días a las 9:00 y a las 21:00 tomar" }).order())))
  }
}
