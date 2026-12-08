package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Correcting the last panel action with the voice: deterministic, local and never a guess. */
class ActionCorrectionTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  /** Saturday 2026-12-05, 10:00 in Buenos Aires. */
  private fun now(): Calendar = Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, 5, 10, 0, 0) }
  private val parser = ActionCorrectionParser(::now)

  private fun corrected(text: String, last: PhoneCommand, elapsed: Long = 0) = parser.parse(text, last, elapsed, zone)?.command

  @Test fun `an alarm moves to the new time`() {
    val alarm = PhoneCommand.Alarm(7, 0, label = "Gym")
    assertEquals(PhoneCommand.Alarm(7, 30, label = "Gym"), corrected("No, mejor a las 7:30", alarm))
    assertEquals(PhoneCommand.Alarm(7, 30, label = "Gym"), corrected("mejor 7 y media", alarm))
    assertEquals(PhoneCommand.Alarm(8, 0, label = "Gym"), corrected("que sea a las 8", alarm))
    assertEquals(PhoneCommand.Alarm(7, 10, label = "Gym"), corrected("sumale diez minutos", alarm))
    val correction = parser.parse("no, mejor a las 7:30", alarm, 0, zone)!!
    assertEquals("Alarma cambiada: 7:00 → 7:30", correction.summary)
    assertEquals(ActionCorrectionPolicy.Mode.NEW_CLOCK, correction.mode)
    assertTrue(correction.note!!.contains("7:00"))
  }

  @Test fun `an hour without period keeps the half of the day`() {
    assertEquals(PhoneCommand.Alarm(19, 30), corrected("mejor 7 y media", PhoneCommand.Alarm(19, 0)))
    assertEquals(PhoneCommand.Alarm(7, 30), corrected("mejor 7 y media de la mañana", PhoneCommand.Alarm(19, 0)))
  }

  @Test fun `a timer's new length, absolute or a delta on what is left`() {
    val timer = PhoneCommand.Timer(600)
    assertEquals(PhoneCommand.Timer(900), corrected("que sean quince", timer))
    assertEquals(PhoneCommand.Timer(900), corrected("mejor quince minutos", timer))
    assertEquals(PhoneCommand.Timer(900), corrected("no, de 15", timer))
    assertEquals(PhoneCommand.Timer(1200), corrected("que sea de 20 minutos", timer))
    assertEquals("five more on the 9:30 left", PhoneCommand.Timer(870), corrected("sumale cinco minutos", timer, elapsed = 30_000))
    assertEquals(PhoneCommand.Timer(480), corrected("sacale dos minutos", timer))
    assertNull("nothing left", corrected("restale diez minutos", timer, elapsed = 60_000))
    assertNull("a bare number is not a correction", corrected("quince", timer))
  }

  @Test fun `an Insto timer is replaced in place, an alarm still makes a new one`() {
    val timer = PhoneCommand.Timer(600, label = "pasta")
    val correction = parser.parse("no, de 15", timer, 0, zone)!!.copy(timerId = "t-10")
    assertEquals(PhoneCommand.Timer(900, label = "pasta"), correction.command)
    assertEquals(ActionCorrectionPolicy.Mode.IN_PLACE, correction.mode)
    assertEquals("Temporizador cambiado: 10 min → 15 min", correction.summary)
    assertNull("nothing is left running", correction.note)
    assertEquals(TimerEdit("t-10"), correction.timerEdit())
    assertNull(correction.temporaryEdit())
    assertEquals("El de 10 minutos ya no estaba, así que este es uno nuevo.", ActionCorrectionParser.timerGone(timer))

    val alarm = parser.parse("no, mejor a las 7:30", PhoneCommand.Alarm(7, 0), 0, zone)!!
    assertEquals(ActionCorrectionPolicy.Mode.NEW_CLOCK, alarm.mode)
    assertNull(alarm.timerEdit())
  }

  @Test fun `volume and brightness change in place`() {
    val volume = PhoneCommand.Volume(VolumeOp.SET, 5)
    assertEquals(PhoneCommand.Volume(VolumeOp.SET, 15), corrected("un poco más", volume))
    assertEquals(PhoneCommand.Volume(VolumeOp.SET, 8), corrected("mejor al 8", volume))
    val brightness = PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 40)
    assertEquals(PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 20), corrected("más bajo", brightness))
    assertEquals(PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 20), corrected("al 20", brightness))
    assertEquals(ActionCorrectionPolicy.Mode.IN_PLACE, parser.parse("al 20", brightness, 0, zone)!!.mode)
    assertEquals("Brillo cambiado: 40 % → 20 %", parser.parse("al 20", brightness, 0, zone)!!.summary)
    assertNull("relative volume has no value to correct", corrected("un poco más", PhoneCommand.Volume(VolumeOp.UP)))
  }

  @Test fun `a temporary mode and a calendar event`() {
    val mode = PhoneCommand.TemporaryMode(ModeKind.SILENT, 1800)
    assertEquals(PhoneCommand.TemporaryMode(ModeKind.SILENT, 3600), corrected("mejor por una hora", mode))
    val begin = now().apply { set(Calendar.HOUR_OF_DAY, 17) }.timeInMillis
    val event = PhoneCommand.CalendarEvent("Dentista", begin, begin + 3_600_000)
    val later = corrected("mejor a las 18", event) as PhoneCommand.CalendarEvent
    assertEquals(begin + 3_600_000, later.beginMillis)
    assertEquals(later.beginMillis + 3_600_000, later.endMillis)
    val tomorrow = corrected("pasalo a mañana", event) as PhoneCommand.CalendarEvent
    assertEquals(begin + 24 * 3_600_000, tomorrow.beginMillis)
    assertEquals(ActionCorrectionPolicy.Mode.CALENDAR_REVIEW, parser.parse("pasalo a mañana", event, 0, zone)!!.mode)
  }

  @Test fun `phrases that are not corrections`() {
    val alarm = PhoneCommand.Alarm(7, 0)
    assertNull("a lone no", corrected("no", alarm))
    assertNull("a negation", corrected("no la pongas", alarm))
    assertNull("a condition", corrected("mejor a las 8 si llueve", alarm))
    assertNull("a hypothesis", corrected("suponete que a las 8", alarm))
    assertNull("a question", corrected("¿mejor a las 8?", alarm))
    assertNull("another order", corrected("prendé la linterna", alarm))
    assertNull("the wrong kind", corrected("un poco más", alarm))
    assertNull("a duration for a volume", corrected("que sean quince", PhoneCommand.Volume(VolumeOp.SET, 5)))
    assertNull("the same value", corrected("mejor al 5", PhoneCommand.Volume(VolumeOp.SET, 5)))
    assertNull("out of range", corrected("mejor al 150", PhoneCommand.Volume(VolumeOp.SET, 5)))
  }

  @Test fun `which actions are correctable`() {
    val done = PhoneActionOutcome.COMPLETED
    assertTrue(ActionCorrectionPolicy.correctable(PhoneCommand.Alarm(7, 0), PhoneActionOutcome.HANDOFF))
    assertTrue(ActionCorrectionPolicy.correctable(PhoneCommand.Timer(60), done))
    assertTrue(ActionCorrectionPolicy.correctable(PhoneCommand.Volume(VolumeOp.SET, 5), done))
    assertTrue(ActionCorrectionPolicy.correctable(PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 40), done))
    assertTrue(ActionCorrectionPolicy.correctable(PhoneCommand.TemporaryMode(ModeKind.DND, 600), done))
    assertTrue(ActionCorrectionPolicy.correctable(PhoneCommand.CalendarEvent("x", 1, 2), done))
    assertFalse(ActionCorrectionPolicy.correctable(PhoneCommand.Alarm(7, 0), PhoneActionOutcome.REJECTED))
    assertFalse(ActionCorrectionPolicy.correctable(PhoneCommand.Alarm(7, 0), PhoneActionOutcome.UNCERTAIN))
    assertFalse(ActionCorrectionPolicy.correctable(PhoneCommand.Dial("123"), done))
    assertFalse(ActionCorrectionPolicy.correctable(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola"), done))
    assertFalse(ActionCorrectionPolicy.correctable(PhoneCommand.Platform(PlatformAction.INSTINCT_CAPABILITY, content = "{}"), done))
    assertFalse(ActionCorrectionPolicy.correctable(PhoneCommand.Volume(VolumeOp.UP), done))
    assertFalse(ActionCorrectionPolicy.correctable(PhoneCommand.TemporaryMode(ModeKind.DND, 600, deadlineMillis = 5), done))
  }

  @Test fun `the last action expires by time, by a new request and by cancelling`() {
    var clock = 1_000L
    val last = CorrectableAction({ clock })
    last.remember(PhoneCommand.Timer(600), "panel-1")
    clock += 119_999
    assertNotNull(last.current())
    assertEquals(119_999L, last.elapsed())
    clock += 1
    assertNull("120 s", last.current())

    last.remember(PhoneCommand.Timer(600), null)
    last.newRequest(isCorrection = true)
    assertNotNull("a correction keeps it until it runs", last.current())
    last.newRequest(isCorrection = false)
    assertNull("another request ends it", last.current())

    last.remember(PhoneCommand.Timer(600), null, timerId = "t-10")
    assertEquals("the timer it started", "t-10", last.current()!!.timerId)
    last.clear()
    assertNull("cancelling or closing ends it", last.current())
  }
}
