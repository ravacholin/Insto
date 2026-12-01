package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the panel's history keeps and how a recorded command comes back. */
class PanelHistoryPolicyTest {
  private val now = 1_800_000_000_000L
  private val today = "2027-01-15"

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
    assertEquals(PanelHistoryPolicy.Replay.Run(PhoneCommand.Timer(720)), PanelHistoryPolicy.replay(PhoneCommand.Timer(720), now, today))
    val mode = PhoneCommand.TemporaryMode(ModeKind.SILENT, 1800)
    assertEquals(PanelHistoryPolicy.Replay.Run(mode), PanelHistoryPolicy.replay(mode, now, today))
  }

  @Test fun `dates and times are reviewed, and expired ones never come back silently`() {
    val alarm = PhoneCommand.Alarm(7, 30)
    assertEquals(PanelHistoryPolicy.Replay.Review(alarm), PanelHistoryPolicy.replay(alarm, now, today))
    assertEquals(PanelHistoryPolicy.Replay.Review(alarm.copy(date = today)), PanelHistoryPolicy.replay(alarm.copy(date = today), now, today))
    assertTrue(PanelHistoryPolicy.replay(alarm.copy(date = "2027-01-14"), now, today) is PanelHistoryPolicy.Replay.Stale)
    val event = PhoneCommand.CalendarEvent("Dentista", now + 3_600_000, now + 7_200_000)
    assertEquals("an event is reviewed to avoid duplicates", PanelHistoryPolicy.Replay.Review(event), PanelHistoryPolicy.replay(event, now, today))
    assertTrue(PanelHistoryPolicy.replay(event.copy(beginMillis = now - 1, endMillis = now + 1), now, today) is PanelHistoryPolicy.Replay.Stale)
    val until = PhoneCommand.TemporaryMode(ModeKind.DND, 600, deadlineMillis = now - 1)
    assertTrue(PanelHistoryPolicy.replay(until, now, today) is PanelHistoryPolicy.Replay.Stale)
  }

  @Test fun `quick actions are repeatable commands without a fixed date`() {
    assertTrue(PanelHistoryPolicy.pinnable(PhoneCommand.Torch(true)))
    assertTrue(PanelHistoryPolicy.pinnable(PhoneCommand.Alarm(7, 30)))
    assertFalse(PanelHistoryPolicy.pinnable(PhoneCommand.Alarm(7, 30, date = today)))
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
}
