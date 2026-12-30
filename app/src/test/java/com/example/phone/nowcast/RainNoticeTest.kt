package com.example.phone.nowcast

import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.NotificationManager.IMPORTANCE_HIGH
import android.app.NotificationManager.IMPORTANCE_LOW
import android.app.NotificationManager.IMPORTANCE_NONE
import com.example.R
import com.example.phone.weather.HourlyRain
import org.junit.Assert.assertEquals
import org.junit.Test

class RainNoticeTest {
  @Test fun `each intensity has its drawing, at the limits of the words`() {
    val drawings = listOf("0.3", "2.49", "2.5", "7.59", "7.6").map { RainNoticeViews.drawing(HourlyRain.intensityOf(it.toBigDecimal())) }
    assertEquals(listOf(R.id.notification_rain_light, R.id.notification_rain_light, R.id.notification_rain_moderate, R.id.notification_rain_moderate,
      R.id.notification_rain_heavy), drawings)
  }

  @Test fun `only a channel the person had lowered keeps its importance`() {
    assertEquals(listOf(IMPORTANCE_HIGH, IMPORTANCE_HIGH, IMPORTANCE_HIGH, IMPORTANCE_LOW, IMPORTANCE_NONE),
      listOf(null, IMPORTANCE_HIGH, IMPORTANCE_DEFAULT, IMPORTANCE_LOW, IMPORTANCE_NONE).map(RainNoticeChannel::importance))
  }
}
