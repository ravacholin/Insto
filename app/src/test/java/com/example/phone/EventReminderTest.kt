package com.example.phone

import com.example.phone.CalendarRows.Event
import com.example.phone.CalendarRows.Instance
import com.example.phone.DeviceCalendar.Occurrence
import java.io.File
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.106.0: reminders on an event: the words, which event, where it is now and when each one is told. JVM only. */
class EventReminderTest {
  @get:Rule val folder = TemporaryFolder()
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private val here: ZoneId = zone.toZoneId()
  private var now = 0L
  private fun at(text: String) = LocalDateTime.parse(text).atZone(here).toInstant().toEpochMilli()
  private fun calendar() = Calendar.getInstance(zone).apply { timeInMillis = now }

  @Before fun setUp() { now = at("2026-12-22T10:00") }

  // ---- Words

  private fun order(text: String) = (EventReminderParser.parse(text, calendar()) as? EventReminderRequest.Create)?.order

  @Test fun theOrderSaysTheEventTheEdgeAndHowFar() {
    for ((text, expected) in listOf(
      "Recordame mandar la tarea 15 minutos antes de la clase con Juliana" to ReminderOrder.Event("mandar la tarea", "clase con Juliana", minutes = -15),
      "Recordame llevar los papeles una hora antes de la reunión con Juan." to ReminderOrder.Event("llevar los papeles", "reunión con Juan", minutes = -60),
      "Recordame mandar la tarea cuando termine la clase con Juliana" to ReminderOrder.Event("mandar la tarea", "clase con Juliana", fromEnd = true),
      "Avisame media hora antes de la clase" to ReminderOrder.Event("", "clase", minutes = -30),
      "Avisame 10 minutos antes del turno con el dentista" to ReminderOrder.Event("", "turno con el dentista", minutes = -10),
      "Avisame 10 minutos antes de que termine la clase" to ReminderOrder.Event("", "clase", fromEnd = true, minutes = -10),
      "15 minutos antes de la clase con Juliana recordame mandar la tarea" to ReminderOrder.Event("mandar la tarea", "clase con Juliana", minutes = -15),
      "Recordame 15 minutos antes de la clase con Juliana que mande la tarea" to ReminderOrder.Event("mande la tarea", "clase con Juliana", minutes = -15),
      "Avisame 15 minutos antes de la clase de mañana" to ReminderOrder.Event("", "clase", minutes = -15, date = "2026-12-23"),
    )) {
      assertEquals(text, expected, order(text))
      assertTrue(text, EventReminderParser.whole(expected))
      val command = PhoneCommand.Reminder(expected)
      assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    }
  }

  @Test fun whatIsNotAnEventByNameIsNotReadHere() {
    for (text in listOf("Recordame cerrar la ventana cuando termine la reunión", "Avisame cuando termine la clase", "Recordame sacar la basura a las 20",
      "Recordame tomar agua 10 minutos antes de salir", "Recordame llamar 10 minutos antes de las 8", "Recordame comer 10 minutos antes del mediodía", "Recordame cerrar una hora antes de la noche", "Recordame comprar pan cuando llegue a casa",
      "Recordame la reunión de mañana a las 10", "Agendá clase con Juliana una hora antes de la reunión",
      "Recordame mandar la tarea 15 minutos antes de la clase si no llueve")) assertNull(text, EventReminderParser.parse(text, calendar()))
  }

  @Test fun everyEventIsSaidUnavailable() {
    for (text in listOf("Avisame 15 minutos antes de cada clase", "Recordame mandar la tarea media hora antes de todas las reuniones"))
      assertEquals(text, EventReminderRequest.Unavailable(EventReminders.EACH), EventReminderParser.parse(text, calendar()))
  }

  // ---- Which event

  private fun occurrence(id: Long, title: String, begin: String, hours: Int = 1, allDay: Boolean = false, series: Boolean = false) =
    Occurrence(id, title, at(begin), at(begin) + hours * 3_600_000L, allDay, 1, "Mío", true, series, series)

  @Test fun theNextOccurrenceAndNoGuesses() {
    val order = order("Avisame media hora antes de la clase")!!
    fun choose(vararg events: Occurrence, by: ReminderOrder.Event = order) = EventReminders.choose(by, events.toList(), now, zone)
    val juliana = occurrence(1, "Clase con Juliana", "2026-12-23T18:00", series = true)
    assertEquals(EventReminders.Choice.One(juliana), choose(occurrence(1, "Clase con Juliana", "2026-12-30T18:00", series = true), juliana))
    val ana = occurrence(2, "Clase con Ana", "2026-12-24T09:00")
    val several = choose(juliana, ana) as EventReminders.Choice.Several
    assertEquals(listOf(juliana, ana), several.events)
    assertEquals(ana, EventReminders.reply(several.events, "la segunda", zone))
    assertEquals(ana, EventReminders.reply(several.events, "con Ana", zone))
    assertEquals(juliana, EventReminders.reply(several.events, "la del miércoles", zone))
    assertNull(EventReminders.reply(several.events, "poné música", zone))
    assertEquals(EventReminders.Choice.One(juliana), choose(juliana, occurrence(3, "Clase con Juliana y Ana", "2026-12-23T08:00"),
      by = order.copy(event = "clase con Juliana")))
    fun said(vararg events: Occurrence) = (choose(*events) as EventReminders.Choice.None).message
    assertTrue(said().startsWith("No encontré «clase»"))
    assertTrue(said(occurrence(1, "Clase abierta", "2026-12-23T00:00", 24, allDay = true)).contains("todo el día"))
    assertTrue(said(occurrence(1, "Clase con Juliana", "2026-12-22T10:20")).startsWith("Ese momento ya pasó"))
  }

  @Test fun theCardShowsTheTextTheEventAndTheExactHour() {
    val event = occurrence(1, "Clase con Juliana", "2026-12-23T18:00")
    val draft = EventReminderDraft("mandar la tarea", EventLocator.anchor(event, false, -15, Rows()))
    assertEquals("Te aviso «mandar la tarea» mañana, mié 23/12, a las 17:45: 15 minutos antes de que empiece «Clase con Juliana» (18:00 a 19:00). " +
      "Si el evento cambia de hora, el aviso también.", draft.confirmation(now, zone))
    assertEquals(at("2026-12-23T17:45"), draft.reminder("x", here).instant(here))
  }

  // ---- Where the event is now

  private inner class Rows(val events: MutableMap<Long, Event> = mutableMapOf(), var instances: List<Instance> = emptyList(), var fails: Boolean = false) : CalendarRows {
    override fun event(id: Long): Event? { check(!fails); return events[id] }
    override fun exception(series: Long, original: Long): Event? { check(!fails); return events.values.find { it.originalId == series && it.originalBegin == original } }
    override fun instances(from: Long, until: Long): List<Instance> { check(!fails); return instances.filter { it.begin in from until until } }
  }
  private fun event(id: Long, begin: String, recurring: Boolean = false, cancelled: Boolean = false, series: Long? = null, original: String? = null, title: String = "Clase con Juliana") =
    Event(id, title, at(begin), at(begin) + 3_600_000L, false, recurring, cancelled, series, original?.let(::at))
  private fun instance(id: Long, begin: String, title: String = "Clase con Juliana") = Instance(id, title, at(begin), at(begin) + 3_600_000L, false)
  private fun anchor(id: Long = 1, begin: String = "2026-12-23T18:00", series: Boolean = false) =
    EventAnchor(id, at(begin), at(begin), at(begin) + 3_600_000L, "Clase con Juliana", series, false, -15)
  private fun begins(anchor: EventAnchor, rows: Rows) = (EventLocator.locate(anchor, rows, here) as EventPlace.Found).anchor.begin

  @Test fun aSingleEventIsFollowedDeletedOrUnknown() {
    val rows = Rows(mutableMapOf(1L to event(1, "2026-12-26T11:00")))
    assertEquals(at("2026-12-26T11:00"), begins(anchor(), rows))
    rows.events[1] = event(1, "2026-12-23T18:00", cancelled = true)
    assertEquals(EventPlace.Gone, EventLocator.locate(anchor(), rows, here))
    rows.events.clear()
    assertEquals(EventPlace.Gone, EventLocator.locate(anchor(), rows, here))
    rows.fails = true
    assertEquals(EventPlace.Unknown, EventLocator.locate(anchor(), rows, here))
  }

  @Test fun anOccurrenceOfASeriesIsFollowedByItsException() {
    val weekly = event(1, "2026-12-02T18:00", recurring = true)
    val rows = Rows(mutableMapOf(1L to weekly), listOf(instance(1, "2026-12-23T18:00"), instance(1, "2026-12-30T18:00")))
    assertEquals(at("2026-12-23T18:00"), begins(anchor(series = true), rows))
    // Moved alone: another row, that points at the series and the original time.
    rows.events[7] = event(7, "2026-12-24T09:00", series = 1, original = "2026-12-23T18:00")
    rows.instances = listOf(instance(7, "2026-12-24T09:00"), instance(1, "2026-12-30T18:00"))
    assertEquals(at("2026-12-24T09:00"), begins(anchor(series = true), rows))
    // Picked once moved, and moved again.
    val moved = EventLocator.anchor(occurrence(7, "Clase con Juliana", "2026-12-24T09:00"), false, -15, rows)
    assertEquals(1L to at("2026-12-23T18:00"), moved.eventId to moved.original)
    rows.events[7] = event(7, "2026-12-25T10:00", series = 1, original = "2026-12-23T18:00")
    assertEquals(at("2026-12-25T10:00"), begins(moved, rows))
    // Cancelled alone.
    rows.events[7] = event(7, "2026-12-23T18:00", cancelled = true, series = 1, original = "2026-12-23T18:00")
    assertEquals(EventPlace.Gone, EventLocator.locate(anchor(series = true), rows, here))
    // The whole series at another hour.
    rows.events.remove(7); rows.instances = listOf(instance(1, "2026-12-23T20:00"), instance(1, "2026-12-30T20:00"))
    assertEquals(at("2026-12-23T20:00"), begins(anchor(series = true), rows))
  }

  @Test fun fromAnotherPhoneItIsFoundByTitleAndTimeOrKeepsItsHour() {
    val copied = anchor().unlinked()
    val rows = Rows(mutableMapOf(40L to event(40, "2026-12-23T18:00"), 1L to event(1, "2026-12-25T08:00", title = "Dentista")),
      listOf(instance(40, "2026-12-23T18:00"), instance(1, "2026-12-25T08:00", "Dentista")))
    assertEquals(40L, (EventLocator.locate(copied, rows, here) as EventPlace.Found).anchor.eventId)
    assertEquals(EventPlace.Unknown, EventLocator.locate(copied, Rows(), here))
  }

  // ---- When it is told

  private var place: EventPlace = EventPlace.Unknown
  private var armed: Long? = null
  private var dies = false
  private val told = ArrayList<String>()
  private val screen = HashSet<String>()
  private val book get() = TimeReminderBook(File(folder.root, TimeReminderBook.FILE), object : TimeReminderBook.Notices {
    override fun showing(reminder: TimeReminder, due: Long) = reminder.id in screen
    override fun show(reminder: TimeReminder, due: Long) = tell(reminder.text)
    override fun showWithoutEvent(reminder: TimeReminder, due: Long) = tell("${reminder.text}, sin evento")
    private fun tell(text: String): Boolean { told += text; screen += "r"; if (dies) error("murió"); return true }
  }, { armed = it }, { now }, { here }, locate = { place })
  private fun save() = book.add(EventReminderDraft("tarea", anchor()).reminder("r", here))
  private fun moved(begin: String) = EventPlace.Found(anchor(begin = begin).copy(original = at("2026-12-23T18:00")))

  @Test fun itFollowsTheEventAndIsToldOnce() {
    save(); assertEquals(at("2026-12-23T17:45"), armed)
    // Moved later, and it was only known when the alarm rang: armed again, nothing shown.
    now = armed!!; place = moved("2026-12-24T11:00"); book.refresh()
    assertEquals(emptyList<String>(), told); assertEquals(at("2026-12-24T10:45"), armed)
    // Moved earlier than now: told at once, and never again though it moves to the future.
    place = moved("2026-12-23T17:50"); book.refresh(); book.refresh()
    assertEquals(listOf("tarea"), told)
    screen.clear(); place = moved("2026-12-26T11:00"); now += 86_400_000L; book.refresh()
    assertEquals(listOf("tarea"), told); assertNull(armed)
  }

  @Test fun deletedIsToldAtItsHourAndUnreadableAsAlways() {
    save(); place = EventPlace.Gone; book.refresh()
    assertEquals(emptyList<String>(), told); assertEquals(at("2026-12-23T17:45"), armed)
    now = armed!!; book.refresh(); assertEquals(listOf("tarea, sin evento"), told)
    told.clear(); screen.clear(); now = at("2026-12-22T10:00"); save(); place = EventPlace.Unknown
    now = at("2026-12-23T17:45"); book.refresh(); assertEquals(listOf("tarea"), told)
  }

  @Test fun aProcessThatDiedWhileTellingDoesNotTellAgainWhenTheEventMoves() {
    save(); now = armed!!; dies = true; runCatching { book.refresh() }; dies = false
    place = moved("2026-12-26T11:00"); book.refresh()
    assertEquals(1, told.size); assertEquals(emptyList<TimeReminder>(), book.all())
  }

  @Test fun inTenMinutesIsLooseFromTheEvent() {
    save(); now = armed!!; val due = now; book.refresh(); screen.clear()
    book.snooze("r", "tarea", due, 10)
    val snoozed = book.all().single()
    assertNull(snoozed.event); assertEquals(due + 600_000L, snoozed.instant(here))
    place = moved("2026-12-26T11:00"); book.refresh()
    assertEquals(due + 600_000L, armed)
  }

  @Test fun theFileAndTheCopiesKeepTheEventAndReadWhatHasNone() {
    val saved = EventReminderDraft("tarea", anchor(series = true)).reminder("r", here)
    assertEquals(saved, TimeReminder.decode(org.json.JSONObject(saved.encode().toString())))
    val copy = TimeReminder.restorable(com.example.backup.UserRemindersSection.decodeTimed(
      com.example.backup.UserRemindersSection.encode(emptyList(), listOf(saved))!!), now, here).single()
    assertEquals(0L, copy.event!!.eventId); assertEquals(saved.instant(here), copy.instant(here))
    assertTrue("the same one is not repeated", copy.sameAs(saved))
    val old = """{"id":"1","text":"pagar","date":"2026-12-23","time":"09:00","days":[]}"""
    assertNull(TimeReminder.decode(org.json.JSONObject(old)).event)
  }

  @Test fun theModelProposesItAndNothingIsChanged() {
    val text = "un cuarto de hora antes de la clase con Juliana haceme acordar de mandar la tarea"
    fun check(json: String) = ModelProposalCheck(InterpretationRequest(text, now = calendar())).check(DraftPlan(listOf(CommandDraft("s1", org.json.JSONObject(json)))), emptyList())
    val fine = check("""{"type":"reminder_event","text":"mandar la tarea","event":"clase con Juliana","minutes":15,"operation":"BEFORE","kind":"START"}""")
    assertEquals("$fine", listOf(PhoneCommand.Reminder(ReminderOrder.Event("mandar la tarea", "clase con Juliana", minutes = -15))),
      (fine as ModelProposalCheck.Verdict.Holds).commands)
    assertTrue(check("""{"type":"reminder_event","text":"mandar la tarea","event":"clase con Juliana","minutes":40,"kind":"START"}""") is ModelProposalCheck.Verdict.Refused)
  }
}
