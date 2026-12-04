package com.example.phone.weather

import org.junit.Assert.*
import org.junit.Test

/** Day or night in Capital Federal, around the published sunrise and sunset times. */
class DaylightTest {
  @Test fun veranoDeDiaHastaLasOchoDeLaNoche() {
    // 4 de diciembre: sale 5:37, se pone 20:00.
    assertFalse(Daylight.isNight(smnTime(2026, 12, 4, 12)))
    assertFalse(Daylight.isNight(smnTime(2026, 12, 4, 19, 30)))
    assertFalse(Daylight.isNight(smnTime(2026, 12, 4, 6)))
    assertTrue(Daylight.isNight(smnTime(2026, 12, 4, 20, 30)))
    assertTrue(Daylight.isNight(smnTime(2026, 12, 4, 23)))
    assertTrue(Daylight.isNight(smnTime(2026, 12, 4, 5)))
  }

  @Test fun inviernoAnocheceAntesDeLasSeis() {
    // 21 de junio: sale 8:00, se pone 17:50.
    assertTrue(Daylight.isNight(smnTime(2026, 6, 21, 18, 15)))
    assertTrue(Daylight.isNight(smnTime(2026, 6, 21, 7, 30)))
    assertFalse(Daylight.isNight(smnTime(2026, 6, 21, 8, 30)))
    assertFalse(Daylight.isNight(smnTime(2026, 6, 21, 17, 15)))
  }

  @Test fun alMediodiaElSolEstaAlto() {
    val altitude = Daylight.sunAltitude(smnTime(2026, 12, 21, 13), Daylight.BUENOS_AIRES_LATITUDE,
      Daylight.BUENOS_AIRES_LONGITUDE)
    assertEquals(78.8, altitude, 1.5)
  }
}
