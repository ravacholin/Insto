package com.example.clock

import android.app.Application
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [33])
class TimerAlarmVolumeTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val audio = checkNotNull(app.getSystemService(AudioManager::class.java))
  private val stream = AudioManager.STREAM_ALARM

  @After fun restoreVolume() = TimerAlarmVolume.restore(app)

  @Test fun aSilentAlarmStreamBecomesAudibleWithoutChangingTheRingerMode() {
    for (mode in listOf(AudioManager.RINGER_MODE_SILENT, AudioManager.RINGER_MODE_VIBRATE)) {
      audio.ringerMode = mode
      audio.setStreamVolume(stream, 0, 0)

      TimerAlarmVolume.ensureAudible(app)

      assertTrue(audio.getStreamVolume(stream) > 0)
      assertEquals(mode, audio.ringerMode)

      TimerAlarmVolume.restore(app)

      assertEquals(0, audio.getStreamVolume(stream))
      assertEquals(mode, audio.ringerMode)
    }
  }

  @Test fun preservesTheAlarmVolumeWhenTheUserSetsItWhileRinging() {
    audio.setStreamVolume(stream, 0, 0)
    TimerAlarmVolume.ensureAudible(app)
    val userVolume = audio.getStreamMaxVolume(stream)
    audio.setStreamVolume(stream, userVolume, 0)

    TimerAlarmVolume.restore(app)

    assertEquals(userVolume, audio.getStreamVolume(stream))
  }

  @Test fun aLowAlarmVolumeIsRaisedForTheRingAndThenPutBack() {
    audio.setStreamVolume(stream, 1, 0)
    TimerAlarmVolume.ensureAudible(app)

    assertEquals(TimerAlarmVolume.floor(audio.getStreamMaxVolume(stream)), audio.getStreamVolume(stream))

    TimerAlarmVolume.restore(app)

    assertEquals(1, audio.getStreamVolume(stream))
  }

  @Test fun aLoudAlarmVolumeIsUsedAsConfigured() {
    val max = audio.getStreamMaxVolume(stream)
    audio.setStreamVolume(stream, max, 0)
    TimerAlarmVolume.ensureAudible(app)

    assertEquals(max, audio.getStreamVolume(stream))
  }
}
