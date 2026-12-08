package com.example.phone

import android.app.Application
import android.provider.AlarmClock
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class PhoneActionExecutorTest {
  @Test fun timersRunInInstoAndAreControlledByName() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val executor = PhoneActionExecutor(app)
    val started = executor.execute(PhoneCommand.Timer(600, "fideos"))
    assertTrue(started.message, started.verifiedLocally)
    assertNull(org.robolectric.Shadows.shadowOf(app).nextStartedActivity)
    assertEquals(listOf("fideos"), com.example.clock.LocalClockController.timers(app).map { it.label })
    assertTrue(executor.execute(PhoneCommand.TimerControl(TimerOp.PAUSE, "los fideos")).verifiedLocally)
    assertEquals(com.example.clock.LocalTimerState.PAUSED, com.example.clock.LocalClockController.timers(app).single().state)
    assertTrue(executor.execute(PhoneCommand.TimerControl(TimerOp.CANCEL)).verifiedLocally)
    assertTrue(com.example.clock.LocalClockController.timers(app).isEmpty())
    assertEquals(PhoneActionOutcome.REJECTED, executor.execute(PhoneCommand.TimerControl(TimerOp.CANCEL)).outcome)
  }
  @Test fun alarmIntentsCarryExactTime() {
    val alarm = PhoneActionExecutor.clockIntent(PhoneCommand.Alarm(7, 30, listOf(2, 4)))!!
    assertEquals(7, alarm.getIntExtra(AlarmClock.EXTRA_HOUR, -1))
    assertEquals(30, alarm.getIntExtra(AlarmClock.EXTRA_MINUTES, -1))
    assertEquals(arrayListOf(2, 4), alarm.getIntegerArrayListExtra(AlarmClock.EXTRA_DAYS))
  }
  @Test fun pastTimeRequiresConfirmationBeforeLaunching() {
    val app = ApplicationProvider.getApplicationContext<Application>()
    val executor = PhoneActionExecutor(app, nowHourMinute = { 20 to 0 })
    assertNotNull(executor.execute(PhoneCommand.Alarm(7, 0)).confirmation)
  }
}
