package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the panel's history keeps and how a recorded command comes back. */
class PanelHistoryPolicyTest {
  private val now = 1_800_000_000_000L
  private val zone = java.util.TimeZone.getTimeZone("America/Argentina/Buenos_Aires")

  @Test fun `only repeatable actions are kept, never messages, calls, contacts or files`() {
    listOf(PhoneCommand.Torch(true), PhoneCommand.Timer(720), PhoneCommand.Volume(VolumeOp.SET, 40),
      PhoneCommand.Platform(PlatformAction.DND_ON), PhoneCommand.Platform(PlatformAction.WEATHER_RAIN),
      PhoneCommand.OpenApp("Spotify")).forEach { assertTrue(it.toString(), PanelHistoryPolicy.recordable(it)) }
    listOf(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola"), PhoneCommand.Platform(PlatformAction.CALL_DIRECT, "Ana"),
      PhoneCommand.Dial("1155550000"), PhoneCommand.SavePlace("casa", "Av. Siempre Viva 742"),
      PhoneCommand.Platform(PlatformAction.CONTACT_SEARCH, "Ana"), PhoneCommand.Platform(PlatformAction.FILE_DELETE, "x"),
      PhoneCommand.Platform(PlatformAction.TEXT_SHARE, content = "texto"), PhoneCommand.Platform(PlatformAction.NOTIFICATION_LIST),
      PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, "Estudio"))
      .forEach { assertFalse(it.toString(), PanelHistoryPolicy.recordable(it)) }
  }

  @Test fun `a relative value repeats as it was, a new 12-minute timer`() {
    assertEquals(PanelHistoryPolicy.Replay.Run(PhoneCommand.Timer(720)), PanelHistoryPolicy.replay(PhoneCommand.Timer(720), now, zone))
    val mode = PhoneCommand.TemporaryMode(ModeKind.SILENT, 1800)
    assertEquals(PanelHistoryPolicy.Replay.Run(mode), PanelHistoryPolicy.replay(mode, now, zone))
  }

  @Test fun `dates and times are reviewed, and expired ones never come back silently`() {
    val alarm = PhoneCommand.Alarm(7, 30)
    assertTrue("no date: the next 07:30, reviewed", PanelHistoryPolicy.replay(alarm, now, zone) is PanelHistoryPolicy.Replay.Review)
    assertTrue("repeating: never stale, reviewed",
      PanelHistoryPolicy.replay(alarm.copy(days = listOf(2, 3)), now, zone) is PanelHistoryPolicy.Replay.Review)
    assertTrue(PanelHistoryPolicy.replay(alarm.copy(date = "2027-01-14"), now, zone) is PanelHistoryPolicy.Replay.Stale)
    val event = PhoneCommand.CalendarEvent("Dentista", now + 3_600_000, now + 7_200_000)
    assertEquals("an event is reviewed to avoid duplicates", PanelHistoryPolicy.Replay.Review(event), PanelHistoryPolicy.replay(event, now, zone))
    assertTrue(PanelHistoryPolicy.replay(event.copy(beginMillis = now - 1, endMillis = now + 1), now, zone) is PanelHistoryPolicy.Replay.Stale)
    val until = PhoneCommand.TemporaryMode(ModeKind.DND, 600, deadlineMillis = now - 1)
    assertTrue(PanelHistoryPolicy.replay(until, now, zone) is PanelHistoryPolicy.Replay.Stale)
  }

  @Test fun `an alarm for today compares its time too, not only its date`() {
    // 2027-01-15 08:00 in Buenos Aires.
    val eight = PanelHistoryPolicy.alarmMillis(PhoneCommand.Alarm(8, 0, date = "2027-01-15"), zone)!!
    val earlier = PhoneCommand.Alarm(7, 30, date = "2027-01-15")
    val later = PhoneCommand.Alarm(9, 15, date = "2027-01-15")
    assertTrue("07:30 today is past at 08:00", PanelHistoryPolicy.replay(earlier, eight, zone) is PanelHistoryPolicy.Replay.Stale)
    assertTrue(PanelHistoryPolicy.replay(later, eight, zone) is PanelHistoryPolicy.Replay.Review)
    assertTrue("the same minute counts as past", PanelHistoryPolicy.stale(PhoneCommand.Alarm(8, 0, date = "2027-01-15"), eight, zone))
    // The same instant in another zone: 08:00 in Buenos Aires is 11:00 UTC, so 09:15 UTC already passed.
    assertTrue(PanelHistoryPolicy.stale(later, eight, java.util.TimeZone.getTimeZone("UTC")))
    assertTrue("an unreadable date is never guessed", PanelHistoryPolicy.stale(earlier.copy(date = "15/01/2027"), eight, zone))
    assertTrue(PanelHistoryPolicy.stale(earlier.copy(date = "2027-02-30"), eight, zone))
  }

  @Test fun `quick actions are repeatable commands without a fixed date`() {
    assertTrue(PanelHistoryPolicy.pinnable(PhoneCommand.Torch(true)))
    assertTrue(PanelHistoryPolicy.pinnable(PhoneCommand.Alarm(7, 30)))
    assertFalse(PanelHistoryPolicy.pinnable(PhoneCommand.Alarm(7, 30, date = "2027-01-15")))
    assertFalse(PanelHistoryPolicy.pinnable(PhoneCommand.CalendarEvent("x", now + 1, now + 2)))
    assertFalse("routines refuse SMN queries", PanelHistoryPolicy.pinnable(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)))
    assertFalse(PanelHistoryPolicy.pinnable(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola")))
    assertEquals("Encender linterna", PanelHistoryPolicy.name(PhoneCommand.Torch(true)))
  }

  @Test fun `the history says what was observed, as the result card does`() {
    assertEquals(OutcomeVerdict.VERIFIED, PanelHistoryPolicy.verdict(ExecutionState.VERIFIED))
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, PanelHistoryPolicy.verdict(ExecutionState.HANDED_OFF))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, PanelHistoryPolicy.verdict(ExecutionState.FAILED))
    assertEquals(OutcomeVerdict.INDETERMINATE, PanelHistoryPolicy.verdict(ExecutionState.UNCERTAIN))
  }

  @Test fun `a row is running only while this process dispatches or checks it, and not forever`() {
    val at = now - 5_000
    assertTrue(PanelHistoryPolicy.running(ExecutionState.VERIFYING, ownedHere = true, updatedAt = at, now = now))
    assertTrue(PanelHistoryPolicy.running(ExecutionState.DISPATCHING, ownedHere = true, updatedAt = at, now = now))
    assertFalse("another process's row was interrupted", PanelHistoryPolicy.running(ExecutionState.VERIFYING, false, at, now))
    assertFalse("a check that never settled reads as unconfirmed",
      PanelHistoryPolicy.running(ExecutionState.VERIFYING, true, now - PanelHistoryPolicy.RUNNING_MILLIS, now))
    ExecutionState.TERMINAL.forEach { assertFalse(it.name, PanelHistoryPolicy.running(it, true, at, now)) }
    assertEquals(OutcomeVerdict.INDETERMINATE, PanelHistoryPolicy.verdict(ExecutionState.VERIFYING))
  }
}
