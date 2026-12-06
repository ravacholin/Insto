package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spoken durations, read locally: «media hora», «hora y media», «un cuarto de hora»… never a clock time. */
class CommandDurationTest {
  private fun seconds(text: String) = CommandDuration.seconds(PhoneCommandParser.normalize(text))

  @Test fun `quantities keep working`() {
    assertEquals(600, seconds("diez minutos"))
    assertEquals(3600 + 1200, seconds("una hora y veinte minutos"))
    assertEquals(35 * 60, seconds("treinta y cinco minutos"))
    assertEquals(90, seconds("1 minuto 30 segundos"))
    assertNull(seconds("cero minutos"))
  }

  @Test fun `spoken fractions`() {
    mapOf(
      "media hora" to 1800, "una media hora" to 1800, "una hora y media" to 5400, "hora y media" to 5400,
      "dos horas y media" to 9000, "un cuarto de hora" to 900, "cuarto de hora" to 900, "tres cuartos de hora" to 2700,
      "una hora y cuarto" to 4500, "hora y cuarto" to 4500, "dos horas y cuarto" to 8100, "un minuto y medio" to 90,
      "minuto y medio" to 90, "cinco minutos y medio" to 330, "medio minuto" to 30,
      "una hora y media hora" to null,
    ).forEach { (text, expected) -> assertEquals(text, expected, seconds(text)) }
  }

  @Test fun `fractions combine with quantities`() {
    assertEquals(1800 + 600, seconds("media hora y diez minutos"))
    assertEquals(5400 + 300, seconds("una hora y media y cinco minutos"))
    assertEquals(900 + 30, seconds("un cuarto de hora y treinta segundos"))
  }

  @Test fun `anything that is not a duration makes it null`() {
    listOf("media", "ocho y media", "las ocho y media", "a las ocho y media", "y cuarto", "media hora para fideos",
      "hora y media mas o menos", "minuto y media", "hora y medio", "de hora y media", "medias horas", "")
      .forEach { assertNull(it, seconds(it)) }
  }

  @Test fun `the shared pattern finds a whole duration inside a sentence`() {
    val pattern = Regex("\\b(${CommandDuration.PATTERN})(?![a-z0-9])")
    assertEquals("una hora y media", pattern.find("agenda reunion durante una hora y media")?.value)
    assertNull(pattern.find("despertame a las ocho y media"))
    assertNull(pattern.find("alarma a las nueve y cuarto"))
  }

  @Test fun `timers and temporary modes use them`() {
    val parser = PhoneCommandParser()
    assertEquals(PhoneRoute.Local(PhoneCommand.Timer(1800)), parser.parse("Poné un temporizador de media hora"))
    assertEquals(PhoneRoute.Local(PhoneCommand.Timer(5400)), parser.parse("temporizador de una hora y media"))
    assertEquals(PhoneRoute.Local(PhoneCommand.Timer(900, "fideos")), parser.parse("timer de un cuarto de hora para fideos"))
    assertEquals(PhoneRoute.Local(PhoneCommand.TemporaryMode(ModeKind.DND, 5400)), parser.parse("No molestar por una hora y media"))
    assertEquals(PhoneRoute.Local(PhoneCommand.TemporaryMode(ModeKind.DND, 1800)), parser.parse("poné no molestar durante media hora"))
  }

  @Test fun `a clock time with y media stays a clock time`() {
    val parser = PhoneCommandParser()
    assertEquals(PhoneRoute.Local(PhoneCommand.Alarm(8, 30)), parser.parse("despertame a las ocho y media de la mañana"))
    val ambiguous = parser.parse("poné una alarma a las ocho y media")
    assertTrue(ambiguous is PhoneRoute.Clarify)
    assertFalse(ambiguous is PhoneRoute.Local && (ambiguous.command is PhoneCommand.Timer))
    assertTrue(SemanticCommandGuard.durations("alarma a las ocho y media").isEmpty())
    assertEquals(listOf(5400), SemanticCommandGuard.durations("temporizador de una hora y media").map { it.seconds })
  }

  @Test fun `a voice correction and a draft reply`() {
    val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
    val now = { Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, 5, 10, 0, 0) } }
    val correction = ActionCorrectionParser(now)
    assertEquals(PhoneCommand.Timer(1800), correction.parse("mejor media hora", PhoneCommand.Timer(600), 0, zone)?.command)
    assertEquals(PhoneCommand.Alarm(19, 30), correction.parse("mejor 7 y media", PhoneCommand.Alarm(19, 0), 0, zone)?.command)
    val mode = correction.parse("mejor una hora y media", PhoneCommand.TemporaryMode(ModeKind.DND, 3600), 0, zone)?.command
    assertEquals(5400, (mode as PhoneCommand.TemporaryMode).seconds)
  }
}
