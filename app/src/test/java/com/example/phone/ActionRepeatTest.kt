package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Otra vez», «lo de ayer»: the phrase is read locally and the action comes from the history, with a fixed clock. */
class ActionRepeatTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private fun at(day: Int, hour: Int, minute: Int = 0): Long =
    Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, day, hour, minute, 0) }.timeInMillis
  /** Sunday 2026-12-06, 09:00 in Buenos Aires. */
  private val now = at(6, 9)

  private fun entry(id: String, command: PhoneCommand, at: Long, verdict: OutcomeVerdict = OutcomeVerdict.VERIFIED) =
    PanelHistory.Entry(id, command, PanelHistoryPolicy.name(command), at, verdict)

  private fun select(request: RepeatRequest, vararg entries: PanelHistory.Entry, otherAt: Long? = null) =
    ActionRepeatPolicy.select(request, entries.toList(), now, zone, otherAt)

  @Test fun `whole short phrases only`() {
    listOf("Otra vez", "de nuevo", "Repetilo", "repetí lo último", "lo mismo", "Hacé lo mismo", "che, otra vez",
      "Dale, de nuevo por favor", "bueno, a ver, lo mismo", "otra vez, porfa").forEach {
      assertEquals(it, RepeatRequest.Last, ActionRepeatParser.parse(it))
    }
    listOf("Lo mismo que ayer", "lo de ayer", "che, lo de ayer por favor").forEach {
      assertEquals(it, RepeatRequest.Yesterday(night = false), ActionRepeatParser.parse(it))
    }
    assertEquals(RepeatRequest.Yesterday(night = true), ActionRepeatParser.parse("Lo mismo que anoche"))
    listOf("otra vez la alarma pero a las 8", "no lo hagas otra vez", "dale", "otra", "lo mismo que ayer a las 9",
      "contame otra vez el chiste", "nunca más lo mismo").forEach { assertNull(it, ActionRepeatParser.parse(it)) }
  }

  @Test fun `otra vez repeats the last finished action within 12 hours`() {
    val timer = entry("t", PhoneCommand.Timer(600), at(6, 8))
    val older = entry("o", PhoneCommand.Torch(true), at(6, 7))
    assertEquals(ActionRepeatPolicy.Selection.One(timer), select(RepeatRequest.Last, older, timer))
    val handedOff = entry("a", PhoneCommand.OpenApp("spotify"), at(6, 8, 30), OutcomeVerdict.NOT_OBSERVABLE)
    assertEquals(ActionRepeatPolicy.Selection.One(handedOff), select(RepeatRequest.Last, timer, handedOff))
    assertEquals(ActionRepeatPolicy.Selection.Nothing, select(RepeatRequest.Last, entry("x", PhoneCommand.Timer(60), at(5, 20))))
    assertEquals(ActionRepeatPolicy.Selection.Nothing, select(RepeatRequest.Last))
  }

  @Test fun `a failure, an unconfirmed result or something never repeated is refused, never skipped`() {
    val timer = entry("t", PhoneCommand.Timer(600), at(6, 7))
    for (verdict in listOf(OutcomeVerdict.NOT_ACHIEVED, OutcomeVerdict.INDETERMINATE)) {
      val last = entry("f", PhoneCommand.Torch(true), at(6, 8), verdict)
      assertEquals(ActionRepeatPolicy.Selection.Refused, select(RepeatRequest.Last, timer, last))
    }
    val remote = entry("r", PhoneCommand.Platform(PlatformAction.INSTINCT_CAPABILITY, argument = "x"), at(6, 8))
    assertEquals(ActionRepeatPolicy.Selection.Refused, select(RepeatRequest.Last, timer, remote))
    // A message or a request sent to Instinct after the timer: not in the history, but it was the last thing.
    assertEquals(ActionRepeatPolicy.Selection.Refused, select(RepeatRequest.Last, timer, otherAt = at(6, 8)))
    assertEquals(ActionRepeatPolicy.Selection.One(timer), select(RepeatRequest.Last, timer, otherAt = at(6, 6)))
  }

  @Test fun `what is never repeated`() {
    assertFalse(ActionRepeatPolicy.repeatable(PhoneCommand.Dial("Ana")))
    assertFalse(ActionRepeatPolicy.repeatable(PhoneCommand.Platform(PlatformAction.DIALER_OPEN)))
    assertFalse(ActionRepeatPolicy.repeatable(PhoneCommand.Platform(PlatformAction.FILES_BROWSE)))
    assertFalse(ActionRepeatPolicy.repeatable(PhoneCommand.Platform(PlatformAction.CALENDAR_DELETE)))
    assertTrue(ActionRepeatPolicy.repeatable(PhoneCommand.Alarm(7, 0)))
    assertTrue(ActionRepeatPolicy.repeatable(PhoneCommand.Timer(60)))
  }

  @Test fun `lo de ayer is the run closest to this time yesterday, within 90 minutes`() {
    val close = entry("c", PhoneCommand.Alarm(7, 0), at(5, 9, 20))
    val far = entry("f", PhoneCommand.Torch(true), at(5, 12))
    val today = entry("h", PhoneCommand.Timer(60), at(6, 8, 50))
    assertEquals(ActionRepeatPolicy.Selection.One(close), select(RepeatRequest.Yesterday(false), close, far, today))
    assertEquals(ActionRepeatPolicy.Selection.Nothing, select(RepeatRequest.Yesterday(false), far, today))
    val failed = entry("x", PhoneCommand.Timer(300), at(5, 9), OutcomeVerdict.NOT_ACHIEVED)
    assertEquals(ActionRepeatPolicy.Selection.Nothing, select(RepeatRequest.Yesterday(false), failed))
  }

  @Test fun `several different candidates are offered, at most three, closest first`() {
    val a = entry("a", PhoneCommand.Timer(600), at(5, 9, 5))
    val b = entry("b", PhoneCommand.Torch(true), at(5, 8, 0))
    val c = entry("c", PhoneCommand.Volume(VolumeOp.SET, 30), at(5, 10, 5))
    val d = entry("d", PhoneCommand.Alarm(7, 0), at(5, 7, 45))
    val again = entry("a2", PhoneCommand.Timer(600), at(5, 9, 40))
    val selection = select(RepeatRequest.Yesterday(false), a, b, c, d, again) as ActionRepeatPolicy.Selection.Choices
    assertEquals(listOf("a", "b", "c"), selection.entries.map { it.id })
    // The same command twice is one candidate.
    assertEquals(ActionRepeatPolicy.Selection.One(a), select(RepeatRequest.Yesterday(false), a, again))
  }

  @Test fun `anoche is from 18 to 4`() {
    val evening = entry("e", PhoneCommand.TemporaryMode(ModeKind.DND, 3600), at(5, 23, 30))
    val afternoon = entry("a", PhoneCommand.Torch(true), at(5, 17, 30))
    val lateNight = entry("l", PhoneCommand.Timer(600), at(6, 3, 30))
    assertEquals(ActionRepeatPolicy.Selection.One(evening), select(RepeatRequest.Yesterday(true), evening, afternoon))
    val both = select(RepeatRequest.Yesterday(true), evening, lateNight, afternoon) as ActionRepeatPolicy.Selection.Choices
    assertEquals(setOf("e", "l"), both.entries.map { it.id }.toSet())
    assertEquals(ActionRepeatPolicy.Selection.Nothing, select(RepeatRequest.Yesterday(true), afternoon))
  }

  @Test fun `repeat phrases are never kept as missed requests`() {
    assertFalse(MissedRequests.admits("otra vez", null))
    assertFalse(MissedRequests.admits("Lo mismo que ayer", null))
    assertEquals("Repetir: Alarma 7:00", ActionRepeatPolicy.prompt("Alarma 7:00"))
  }
}
