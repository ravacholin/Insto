package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Desbloquear y seguir»: a held request resumes once, for the same request and attempt, within a minute. */
class UnlockThenResumeTest {
  private var now = 1_000L
  private val unlock = UnlockThenResume<String>({ now })

  @Test fun `the same request resumes once after unlocking`() {
    val operation = unlock.hold(generation = 7, message = PhoneActionExecutor.LOCKED, request = "alarm")
    assertTrue(unlock.claim(operation))
    assertFalse("asked once, even if the panel is recreated", unlock.claim(operation))
    now += 59_000
    assertEquals("alarm", unlock.take(operation, generation = 7))
    assertNull("never twice", unlock.take(operation, generation = 7))
  }

  @Test fun `a late unlock never runs an old request`() {
    val operation = unlock.hold(7, "m", "alarm")
    now += UnlockThenResume.TTL_MILLIS + 1
    assertNull(unlock.current())
    assertFalse(unlock.claim(operation))
    assertNull(unlock.take(operation, 7))
  }

  @Test fun `another request or another attempt makes it unusable`() {
    val first = unlock.hold(7, "m", "alarm")
    assertNull("the panel started another request", unlock.take(first, generation = 8))
    val second = unlock.hold(8, "m", "timer")
    val third = unlock.hold(8, "m", "torch")
    assertNull("an earlier attempt's answer", unlock.take(second, 8))
    assertEquals("torch", unlock.take(third, 8))
    unlock.hold(9, "m", "x").also { unlock.drop(); assertNull(unlock.take(it, 9)) }
  }

  @Test fun `a cancelled unlock gives back the message and runs nothing`() {
    val operation = unlock.hold(7, "Desbloqueá el teléfono para abrir el evento.", "event")
    assertNull("another attempt's cancellation", unlock.cancel(operation + 1))
    assertEquals("Desbloqueá el teléfono para abrir el evento.", unlock.cancel(operation)?.message)
    assertNull(unlock.take(operation, 7))
  }

  @Test fun `only a rejection by the lock screen is held`() {
    assertTrue(UnlockThenResume.lockedOnly(PhoneActionResult(PhoneActionExecutor.LOCKED, outcome = PhoneActionOutcome.REJECTED)))
    assertTrue(UnlockThenResume.lockedOnly(PhoneActionResult(AndroidShortcutEngine.LOCKED_MESSAGE, outcome = PhoneActionOutcome.REJECTED)))
    assertFalse(UnlockThenResume.lockedOnly(PhoneActionResult("Sin permiso.", outcome = PhoneActionOutcome.REJECTED)))
    assertFalse(UnlockThenResume.lockedOnly(PhoneActionResult(PhoneActionExecutor.LOCKED, outcome = PhoneActionOutcome.COMPLETED)))
  }
}
