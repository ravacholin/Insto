package com.example.clock

import android.app.NotificationManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimerAlarmLevelsTest {
  @Test fun theFloorIsSeventyPercentOfTheStream() {
    assertEquals(5, TimerAlarmVolume.floor(7))
    assertEquals(11, TimerAlarmVolume.floor(15))
    assertEquals(1, TimerAlarmVolume.floor(1))
    assertEquals(0, TimerAlarmVolume.floor(0))
  }

  @Test fun aSilentOrLowStreamIsRaisedAndALoudOneIsLeft() {
    assertEquals(5, TimerAlarmVolume.raisedVolume(current = 0, max = 7, muted = false))
    assertEquals(5, TimerAlarmVolume.raisedVolume(current = 1, max = 7, muted = false))
    assertNull(TimerAlarmVolume.raisedVolume(current = 6, max = 7, muted = false))
    assertEquals(6, TimerAlarmVolume.raisedVolume(current = 6, max = 7, muted = true))
    assertNull(TimerAlarmVolume.raisedVolume(current = 0, max = 0, muted = true))
  }

  @Test fun onlyFiltersThatSilenceAlarmsAreChanged() {
    val alarms = 1 shl 5
    assertTrue(TimerAlarmVolume.blocksAlarms(NotificationManager.INTERRUPTION_FILTER_NONE, null))
    assertTrue(TimerAlarmVolume.blocksAlarms(NotificationManager.INTERRUPTION_FILTER_PRIORITY, 0))
    assertFalse(TimerAlarmVolume.blocksAlarms(NotificationManager.INTERRUPTION_FILTER_PRIORITY, alarms))
    assertFalse(TimerAlarmVolume.blocksAlarms(NotificationManager.INTERRUPTION_FILTER_PRIORITY, null))
    assertFalse(TimerAlarmVolume.blocksAlarms(NotificationManager.INTERRUPTION_FILTER_ALARMS, 0))
    assertFalse(TimerAlarmVolume.blocksAlarms(NotificationManager.INTERRUPTION_FILTER_ALL, 0))
  }
}
