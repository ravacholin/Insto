package com.example.phone

import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Parameters are edited on the command itself and validated like a stored command; nothing goes through words. */
class CommandEditorTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")

  private fun ok(command: PhoneCommand, values: Map<String, String>) =
    (CommandEditor.apply(command, values, zone) as CommandEditor.Edit.Ok).command

  @Test fun `a timer's duration`() {
    val timer = PhoneCommand.Timer(720, "pasta")
    assertEquals(listOf("minutes" to "12", "seconds" to "0"), CommandEditor.fields(timer, zone).map { it.key to it.value })
    assertEquals(PhoneCommand.Timer(930, "pasta"), ok(timer, mapOf("minutes" to "15", "seconds" to "30")))
    assertTrue(CommandEditor.apply(timer, mapOf("minutes" to "0", "seconds" to "0"), zone) is CommandEditor.Edit.Invalid)
    assertTrue(CommandEditor.apply(timer, mapOf("minutes" to "doce"), zone) is CommandEditor.Edit.Invalid)
  }

  @Test fun `an alarm's time, date and label`() {
    val alarm = PhoneCommand.Alarm(7, 30, date = "2027-01-15", label = "Gym")
    assertEquals(PhoneCommand.Alarm(8, 5, date = "2027-01-20", label = "Gym"), ok(alarm, mapOf("time" to "08:05", "date" to "2027-01-20")))
    assertEquals("an empty date is the next time", null, (ok(alarm, mapOf("date" to "")) as PhoneCommand.Alarm).date)
    assertTrue(CommandEditor.apply(alarm, mapOf("time" to "25:00"), zone) is CommandEditor.Edit.Invalid)
    assertTrue(CommandEditor.apply(alarm, mapOf("date" to "2027-02-30"), zone) is CommandEditor.Edit.Invalid)
    val weekly = PhoneCommand.Alarm(6, 0, days = listOf(2, 3))
    assertTrue("a repeating alarm keeps its days, no date field", CommandEditor.fields(weekly, zone).none { it.key == "date" })
    assertEquals(listOf(2, 3), (ok(weekly, mapOf("time" to "06:15")) as PhoneCommand.Alarm).days)
  }

  @Test fun `volume, brightness and a temporary mode`() {
    assertEquals(PhoneCommand.Volume(VolumeOp.SET, 35), ok(PhoneCommand.Volume(VolumeOp.SET, 60), mapOf("percent" to "35")))
    assertTrue(CommandEditor.apply(PhoneCommand.Volume(VolumeOp.SET, 60), mapOf("percent" to "120"), zone) is CommandEditor.Edit.Invalid)
    assertTrue("a step has nothing to edit", CommandEditor.fields(PhoneCommand.Volume(VolumeOp.UP), zone).isEmpty())
    val brightness = PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 40)
    assertEquals(brightness.copy(percent = 80), ok(brightness, mapOf("percent" to "80")))
    val until = PhoneCommand.TemporaryMode(ModeKind.DND, 600, deadlineMillis = 1_800_000_000_000L)
    assertEquals(until, ok(until, mapOf("minutes" to "45")))
    assertEquals(until.copy(deadlineMillis = 1_800_000_060_000L), ok(until, mapOf("time" to "05:01")))
    val relative = until.copy(deadlineMillis = null)
    assertEquals(relative.copy(seconds = 2700), ok(relative, mapOf("minutes" to "45")))
  }

  @Test fun `an event's title, date, time and length in the device's zone`() {
    val event = PhoneCommand.CalendarEvent("Dentista", 1_800_000_000_000L, 1_800_003_600_000L)
    val fields = CommandEditor.fields(event, zone).associate { it.key to it.value }
    assertEquals(mapOf("title" to "Dentista", "date" to "2027-01-15", "time" to "05:00", "minutes" to "60"), fields)
    val moved = ok(event, mapOf("time" to "10:30", "minutes" to "30", "title" to "Médico")) as PhoneCommand.CalendarEvent
    assertEquals("Médico", moved.title)
    assertEquals(1_800_000_000_000L + (5 * 60 + 30) * 60_000L, moved.beginMillis)
    assertEquals(30 * 60_000L, moved.endMillis - moved.beginMillis)
  }

  @Test fun `unchanged displayed fields preserve the original command`() {
    val mode = PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 601, 40, true, 1_800_000_000_123L)
    val event = PhoneCommand.CalendarEvent(" Dentista ", 1_800_000_001_234L, 1_800_003_612_345L, "Detalle")
    for (command in listOf(mode, event, PhoneCommand.Alarm(7, 5, label = " Gym "))) {
      assertEquals(command, ok(command, CommandEditor.fields(command, zone).associate { it.key to it.value }))
    }
    assertEquals(mode.copy(percent = 35), ok(mode, mapOf("percent" to "35")))
    assertEquals(event.copy(title = "Turno"), ok(event, mapOf("title" to "Turno")))
    assertEquals(event.copy(beginMillis = event.beginMillis + 60_000, endMillis = event.endMillis + 60_000),
      ok(event, mapOf("time" to "05:01")))
  }

  @Test fun `nothing to edit leaves the list empty`() {
    assertTrue(CommandEditor.fields(PhoneCommand.Torch(true), zone).isEmpty())
    assertTrue(CommandEditor.fields(PhoneCommand.OpenApp("Spotify"), zone).isEmpty())
  }
}
