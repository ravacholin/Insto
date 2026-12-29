package com.example.phone.nowcast

import android.app.AlarmManager
import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlarmManager

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class RainNowcastSchedulerTest {
  private val app = ApplicationProvider.getApplicationContext<Application>()
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
  private val realClock = RainNowcastScheduler.clock
  private val realSource = RainNowcastScheduler.sourceFor
  private val realSignals = RainNowcastScheduler.signalsFor
  private val realRadar = RainNowcastScheduler.radarFor
  private val realKey = RainNowcastSettings.readKey
  private var key: String? = null
  private var time = now
  private var requests = 0

  @Before fun setUp() {
    RainNowcastScheduler.clock = { time }
    RainNowcastSettings.readKey = { key }
    RainNowcastScheduler.signalsFor = { RainNowcastScheduler.Signals() }
    RainNowcastScheduler.radarFor = { _, _, _, _ -> error("the radar failed") }
    // Dry until a start fixed at 15:20, strong enough to need no confirmation.
    RainNowcastScheduler.sourceFor = { object : RainNowcastSource {
      override val name = "prueba"
      override suspend fun forecast(point: WeatherPoint): NowcastReply {
        requests++
        return NowcastReply.Forecast(List(240) {
          val begin = time + it * MINUTE
          NowcastSlot(begin, begin + MINUTE, if (begin >= now + 20 * MINUTE) 3.0 else 0.0, "rain")
        })
      }
    } }
    ShadowAlarmManager.setCanScheduleExactAlarms(true)
  }

  @After fun tearDown() {
    RainNowcastScheduler.clock = realClock
    RainNowcastScheduler.sourceFor = realSource
    RainNowcastScheduler.signalsFor = realSignals
    RainNowcastScheduler.radarFor = realRadar
    RainNowcastSettings.readKey = realKey
    ShadowAlarmManager.setCanScheduleExactAlarms(false)
  }

  private fun alarms(): List<Long> = shadowOf(app.getSystemService(AlarmManager::class.java)).scheduledAlarms
    .filter { shadowOf(it.operation).savedIntent.action == RainNowcastScheduler.ACTION_TICK }.map { it.triggerAtTime }

  @Test fun `one alarm is armed again after each run and turning it off cancels it`() = runBlocking<Unit> {
    assertFalse("without a key it stays off", RainNowcastScheduler.setOn(app, true))
    assertEquals(emptyList<Long>(), alarms())
    key = "clave"
    assertTrue(RainNowcastScheduler.setOn(app, true))
    assertEquals(listOf(now + 5_000), alarms())

    RainNowcastScheduler.tick(app)
    assertEquals("rain ahead: every ten minutes", listOf(now + 10 * MINUTE), alarms())
    assertEquals(1, RainNowcastScheduler.log(app).records.size)
    time = now + 2 * MINUTE
    RainNowcastScheduler.rearm(app)
    RainNowcastScheduler.tick(app)
    assertEquals("neither a boot nor an early run asks again", 1, requests)
    assertEquals(listOf(now + 12 * MINUTE), alarms())

    RainNowcastScheduler.setOn(app, false)
    assertEquals(emptyList<Long>(), alarms())
    RainNowcastScheduler.tick(app)
    assertEquals(emptyList<Long>(), alarms())
    assertEquals(1, requests)
    assertEquals(NowcastLog.Answer.NONE, RainNowcastScheduler.log(app).records.single().answer)
  }
}
