package com.example.ui

import com.example.ui.SurfacePermission.CALENDAR
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfacePermissionRequestsTest {
  private val requests = SurfacePermissionRequests()

  @Test fun handoffAndRotationCannotLaunchOrConsumePermissionTwice() {
    val token = requireNotNull(requests.claim(CALENDAR, "home", 1))
    assertNull(requests.claim(CALENDAR, "pill", 1))
    assertNull(requests.claim(CALENDAR, "home", 1))
    assertFalse(requests.consume(CALENDAR, "pill", token, 1))
    assertTrue(requests.consume(CALENDAR, "home", token, 1))
    assertFalse(requests.consume(CALENDAR, "home", token, 1))
  }

  @Test fun aResultFromBeforeProcessDeathCannotResumeAnotherRequest() {
    val oldToken = requireNotNull(requests.claim(CALENDAR, "home", 1))
    val restarted = SurfacePermissionRequests()
    val newToken = requireNotNull(restarted.claim(CALENDAR, "home", 1))
    assertNotEquals(oldToken, newToken)
    assertFalse(restarted.consume(CALENDAR, "home", oldToken, 1))
    assertTrue(restarted.consume(CALENDAR, "home", newToken, 1))
  }

  @Test fun staleResultsCannotResumeANewerGeneration() {
    val token = requireNotNull(requests.claim(CALENDAR, "home", 1))
    assertFalse(requests.consume(CALENDAR, "home", token, 2))
    assertFalse(requests.hasPrompt(2))
  }
}
