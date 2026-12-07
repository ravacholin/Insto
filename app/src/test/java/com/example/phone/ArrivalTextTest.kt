package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Test

/** The arrival message (1.46.0): rounded up to 5 minutes, 24 h, «Ya estoy llegando» when near. */
class ArrivalTextTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private val now = Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, 7, 13, 25, 0) }.timeInMillis

  @Test fun `minutes round up to multiples of five`() {
    assertEquals(5L, ArrivalText.roundedMinutes(0))
    assertEquals(5L, ArrivalText.roundedMinutes(60))
    assertEquals(20L, ArrivalText.roundedMinutes(16 * 60 + 1))
    assertEquals(20L, ArrivalText.roundedMinutes(20 * 60))
    assertEquals(25L, ArrivalText.roundedMinutes(20 * 60 + 1))
  }

  @Test fun `the draft says the time of arrival`() {
    assertEquals("Llego en 20 min, a las 13:45 aprox.", ArrivalText.draft(17 * 60, now, TravelMode.DRIVING, zone = zone))
  }

  @Test fun `over an hour`() {
    assertEquals("Llego en 1 h 10 min, a las 14:35 aprox.", ArrivalText.draft(67 * 60, now, TravelMode.DRIVING, zone = zone))
    assertEquals("1 h", ArrivalText.duration(60))
  }

  @Test fun `by public transport it says so`() {
    assertEquals("Llego en 30 min, a las 13:55 aprox. (en colectivo)", ArrivalText.draft(28 * 60, now, TravelMode.TRANSIT, zone = zone))
  }

  @Test fun `near the destination`() {
    assertEquals(ArrivalText.ALMOST_THERE, ArrivalText.draft(5 * 60, now, TravelMode.WALKING, meters = 120, zone = zone))
    assertEquals("Llego en 5 min, a las 13:30 aprox.", ArrivalText.draft(4 * 60, now, TravelMode.WALKING, meters = 300, zone = zone))
  }

  @Test fun `straight distance`() {
    // Obelisco to Plaza de Mayo: about 1 km.
    val meters = ArrivalText.meters(-34.6037, -58.3816, -34.6083, -58.3712)
    assertEquals(true, meters in 900..1200)
  }
}
