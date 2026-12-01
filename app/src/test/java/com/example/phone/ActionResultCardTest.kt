package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel's result card: what is reversible, and what it says for each verdict. */
class ActionResultCardTest {
  @Test fun `only real state changes and Insto's own calendar events can be undone`() {
    assertEquals(UndoKind.VOLUME, ResultUndoPolicy.kind(PhoneCommand.Volume(VolumeOp.SET, 30)))
    assertEquals(UndoKind.VOLUME, ResultUndoPolicy.kind(PhoneCommand.Volume(VolumeOp.UP)))
    assertEquals(UndoKind.TORCH, ResultUndoPolicy.kind(PhoneCommand.Torch(true)))
    assertEquals(UndoKind.RINGER, ResultUndoPolicy.kind(PhoneCommand.Platform(PlatformAction.SILENT_ON)))
    assertEquals(UndoKind.RINGER, ResultUndoPolicy.kind(PhoneCommand.Platform(PlatformAction.VIBRATE_ON)))
    assertEquals(UndoKind.DND, ResultUndoPolicy.kind(PhoneCommand.Platform(PlatformAction.DND_ON)))
    assertEquals(UndoKind.DND, ResultUndoPolicy.kind(PhoneCommand.Platform(PlatformAction.DND_OFF)))
    assertEquals(UndoKind.TEMPORARY_MODE, ResultUndoPolicy.kind(PhoneCommand.TemporaryMode(ModeKind.SILENT, 600)))
    val created = """{"calendarId":3,"eventId":9,"revision":"r","undo":"create"}"""
    assertEquals(UndoKind.CALENDAR_EVENT, ResultUndoPolicy.kind(PhoneCommand.Platform(PlatformAction.INSTINCT_CAPABILITY), created))
    assertNull("an update is not an event Insto created",
      ResultUndoPolicy.kind(PhoneCommand.Platform(PlatformAction.INSTINCT_CAPABILITY), created.replace("create", "update")))
    assertNull("handed to the Calendar app", ResultUndoPolicy.kind(PhoneCommand.CalendarEvent("x", 1L, 2L)))
    // Never: messages, calls, opening apps, nor anything else handed to another app.
    listOf(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola"), PhoneCommand.Platform(PlatformAction.CALL_DIRECT, "Ana"),
      PhoneCommand.Dial("Ana"), PhoneCommand.OpenApp("Spotify"), PhoneCommand.Alarm(7, 0), PhoneCommand.Timer(60),
      PhoneCommand.Media(MediaOp.PLAY), PhoneCommand.Navigate("casa"), PhoneCommand.EndMode)
      .forEach { assertNull(it.toString(), ResultUndoPolicy.kind(it)) }
    assertNull(ResultUndoPolicy.kind(PhoneCommand.OpenApp("Spotify"), "no es json"))
  }

  @Test fun `undo is offered only for what was observed to happen, and only within the window`() {
    assertTrue(ResultUndoPolicy.offered(UndoKind.VOLUME, OutcomeVerdict.VERIFIED))
    OutcomeVerdict.entries.filter { it != OutcomeVerdict.VERIFIED }.forEach { assertFalse(ResultUndoPolicy.offered(UndoKind.VOLUME, it)) }
    assertFalse(ResultUndoPolicy.offered(null, OutcomeVerdict.VERIFIED))
    val card = ActionResultCard(OutcomeVerdict.VERIFIED, "Hecho", "x", undoUntil = 1_000L + ResultUndoPolicy.WINDOW_MILLIS)
    assertTrue(ResultUndoPolicy.open(card, 1_000L))
    assertFalse(ResultUndoPolicy.open(card, 1_000L + ResultUndoPolicy.WINDOW_MILLIS + 1))
    assertFalse(ResultUndoPolicy.open(card.copy(undoUntil = null), 1_000L))
  }

  @Test fun `wording follows the verdict`() {
    val volume = PhoneCommand.Volume(VolumeOp.SET, 30)
    assertEquals("Hecho", ResultCardText.of(OutcomeVerdict.VERIFIED, volume, "Volumen al 30 %.", "quedó en 4 de 15").title)
    val handed = ResultCardText.of(OutcomeVerdict.NOT_OBSERVABLE, PhoneCommand.Alarm(7, 0), "Alarma pedida al Reloj.", ActionOutcomeRules.HANDED_OFF)
    assertEquals("handing an intent is never «Hecho»", "Se lo pasé a la app", handed.title)
    assertEquals("Alarma pedida al Reloj.", handed.line); assertNull(handed.reason)
    assertEquals("No pude confirmarlo", ResultCardText.of(OutcomeVerdict.INDETERMINATE, volume, "Listo.", "").title)
    val failed = ResultCardText.of(OutcomeVerdict.NOT_ACHIEVED, volume, "Volumen al 30 %.", "pedí 4 de 15 y quedó en 3 de 15")
    assertEquals("No se pudo", failed.title)
    assertEquals("pedí 4 de 15 y quedó en 3 de 15", failed.reason)
    val refused = ResultCardText.of(OutcomeVerdict.NOT_ACHIEVED, PhoneCommand.Platform(PlatformAction.DND_ON), "Falta el acceso a No molestar.", "")
    assertEquals("without an observation, the action's own message is the reason", "Falta el acceso a No molestar.", refused.reason)
    assertNull("no reason unless it failed", ResultCardText.of(OutcomeVerdict.VERIFIED, volume, "ok", "detalle").reason)
  }

  @Test fun `an undo is checked against the state read again`() {
    val volume = Reversal.Volume(PhoneCommand.Volume(VolumeOp.SET, 30), previous = 8, applied = 4)
    assertEquals(OutcomeVerdict.VERIFIED, ResultUndoPolicy.judgeUndo(volume, true, DeviceReading(volume = 8)).verdict)
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, ResultUndoPolicy.judgeUndo(volume, true, DeviceReading(volume = 4)).verdict)
    assertEquals(OutcomeVerdict.INDETERMINATE, ResultUndoPolicy.judgeUndo(volume, true, null).verdict)
    assertEquals("changed by hand after the order", OutcomeVerdict.NOT_ACHIEVED, ResultUndoPolicy.judgeUndo(volume, false, DeviceReading(volume = 8)).verdict)
    val torch = Reversal.Torch(PhoneCommand.Torch(true), restore = false)
    assertEquals(OutcomeVerdict.VERIFIED, ResultUndoPolicy.judgeUndo(torch, true, DeviceReading(torch = false)).verdict)
    val dnd = Reversal.Interruptions(PhoneCommand.Platform(PlatformAction.DND_ON), previous = 1, applied = 2)
    assertEquals(OutcomeVerdict.VERIFIED, ResultUndoPolicy.judgeUndo(dnd, true, DeviceReading(interruptionFilter = 1)).verdict)
    val mode = Reversal.Temporary(PhoneCommand.TemporaryMode(ModeKind.SILENT, 600), "lease", previous = 2)
    assertEquals(OutcomeVerdict.VERIFIED, ResultUndoPolicy.judgeUndo(mode, true, DeviceReading(temporaryActive = false, temporaryCurrent = 2)).verdict)
    val undone = ResultCardText.undone(OutcomeVerdict.VERIFIED, PhoneCommand.Torch(true), "")
    assertEquals("Hecho", undone.title); assertTrue(undone.isUndo); assertNull(undone.undoUntil)
    assertEquals(ExecutionState.FAILED, ResultUndoPolicy.journalState(OutcomeVerdict.NOT_ACHIEVED))
    assertEquals(ExecutionState.UNCERTAIN, ResultUndoPolicy.journalState(OutcomeVerdict.INDETERMINATE))
  }

  @Test fun `a calendar undo's own result becomes a verdict`() {
    assertEquals(OutcomeVerdict.VERIFIED, ResultUndoPolicy.verdictOf(PhoneActionResult("Alta deshecha.", verifiedLocally = true)))
    assertEquals(OutcomeVerdict.NOT_ACHIEVED, ResultUndoPolicy.verdictOf(PhoneActionResult("El evento cambió.", outcome = PhoneActionOutcome.REJECTED)))
    assertEquals(OutcomeVerdict.INDETERMINATE, ResultUndoPolicy.verdictOf(PhoneActionResult("?", outcome = PhoneActionOutcome.UNCERTAIN)))
  }
}
