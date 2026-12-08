package com.example.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfirmHoldPolicyTest {
  @Test fun whatLeavesThePhoneOrCannotBeUndoneIsHeld() {
    listOf(
      PhoneCommand.Platform(PlatformAction.CALL_DIRECT, "Juli"),
      PhoneCommand.Dial("1155550000"),
      PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Juli", content = "llego tarde"),
      PhoneCommand.Arrival("Laura"),
      PhoneCommand.Platform(PlatformAction.FILE_DELETE, "foto.jpg"),
      PhoneCommand.Platform(PlatformAction.FILE_MOVE, "foto.jpg"),
      PhoneCommand.Platform(PlatformAction.CALENDAR_DELETE, "dentista"),
      PhoneCommand.Platform(PlatformAction.NOTIFICATION_DISMISS),
    ).forEach { assertTrue("$it", ConfirmHoldPolicy.requiresHold(it)) }
  }

  @Test fun theRestKeepsTheTap() {
    listOf(
      null,
      PhoneCommand.Timer(600),
      PhoneCommand.Alarm(7, 30),
      PhoneCommand.OpenApp("Spotify"),
      PhoneCommand.Platform(PlatformAction.FILE_COPY, "foto.jpg"),
      PhoneCommand.CalendarEvent("Dentista", 0L, 3_600_000L),
      // What «Deshacer» puts back.
      PhoneCommand.Platform(PlatformAction.DND_ON),
      PhoneCommand.Volume(VolumeOp.entries.first(), 50),
      PhoneCommand.Torch(true),
    ).forEach { assertFalse("$it", ConfirmHoldPolicy.requiresHold(it)) }
  }

  @Test fun aChainOrRoutineIsHeldWhenAnyStepIs() {
    assertTrue(ConfirmHoldPolicy.requiresHold(listOf(PhoneCommand.Torch(true), PhoneCommand.Dial("123"))))
    assertFalse(ConfirmHoldPolicy.requiresHold(listOf(PhoneCommand.Torch(true), PhoneCommand.Timer(60))))
    assertFalse(ConfirmHoldPolicy.requiresHold(emptyList()))
  }
}
