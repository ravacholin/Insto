package com.example.phone.weather

import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Whether the sun is down at a given instant, for the weather pictogram (a moon instead of the sun). SMN stations
 * come without coordinates, so the default place is Capital Federal, as in [OpenMeteoFallback]; across the country
 * the error is minutes around dusk and dawn, which a pictogram can live with.
 *
 * The sun's position uses the usual low-precision formulas (about 0.01° in this century). It counts as night once the
 * sun's upper edge goes below the horizon, the same moment the published sunset times use.
 */
internal object Daylight {
  const val BUENOS_AIRES_LATITUDE = -34.6037
  const val BUENOS_AIRES_LONGITUDE = -58.3816

  /** Refraction plus the sun's radius: at this altitude of its center the sun has just set. */
  private const val SUNSET_ALTITUDE = -0.833

  fun isNight(
    millis: Long,
    latitude: Double = BUENOS_AIRES_LATITUDE,
    longitude: Double = BUENOS_AIRES_LONGITUDE,
  ): Boolean = sunAltitude(millis, latitude, longitude) < SUNSET_ALTITUDE

  /** Altitude of the sun's center over the horizon, in degrees. */
  fun sunAltitude(millis: Long, latitude: Double, longitude: Double): Double {
    val days = millis / 86_400_000.0 - 10_957.5 // days since J2000.0 (2000-01-01 12:00 UTC)
    val meanLongitude = 280.460 + 0.9856474 * days
    val meanAnomaly = rad(357.528 + 0.9856003 * days)
    val eclipticLongitude = rad(meanLongitude + 1.915 * sin(meanAnomaly) + 0.020 * sin(2 * meanAnomaly))
    val obliquity = rad(23.439 - 0.0000004 * days)
    val rightAscension = atan2(cos(obliquity) * sin(eclipticLongitude), cos(eclipticLongitude))
    val declination = asin(sin(obliquity) * sin(eclipticLongitude))
    val siderealDegrees = 280.46061837 + 360.98564736629 * days
    val hourAngle = rad(siderealDegrees + longitude) - rightAscension
    val lat = rad(latitude)
    val altitude = asin(sin(lat) * sin(declination) + cos(lat) * cos(declination) * cos(hourAngle))
    return altitude * 180 / PI
  }

  private fun rad(degrees: Double): Double = degrees * PI / 180
}
