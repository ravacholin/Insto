package com.example.phone

import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ActionResourcesTest {
  @Test fun overlappingSettingsAndUndoConflictUntilVerificationReleasesTheReservation() {
    val silent = PhoneCommand.Platform(PlatformAction.SILENT_ON)
    val dnd = PhoneCommand.Platform(PlatformAction.DND_ON)
    val volume = PhoneCommand.Volume(VolumeOp.SET, 15)
    val temporaryVolume = PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 30, 10)

    checkNotNull(ActionResources.acquire(silent)).use { admitted ->
      assertTrue(admitted.start(silent))
      assertFalse(admitted.start(silent))
      assertNull(ActionResources.acquire(dnd))
      assertNull(ActionResources.acquire(PhoneCommand.EndMode))
      checkNotNull(ActionResources.acquire(volume)).use {
        assertNull(ActionResources.acquire(temporaryVolume))
      }
    }
    ActionResources.acquire(dnd).use { assertNotNull(it) }
  }
}
