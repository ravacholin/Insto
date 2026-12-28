package com.example.phone.weather

import com.example.phone.PhoneCommandParser
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

enum class WeatherLocationMode(val label: String) {
  HABITUAL("Habitual"), ADAPTIVE("Adaptativo"), TRAVEL("Viaje"),
}

internal data class WeatherLocationPolicy(
  val maxFixAgeMillis: Long = 10 * 60_000L,
  val stationMoveKm: Double = 15.0,
  val fixTimeoutMillis: Long = 3_000,
  val retryDelayMillis: Long = 30_000,
  val maxStationDistanceKm: Double = 150.0,
  /** 1.105.0: how far the phone moves before its place (point and name) changes, for every reading at once. */
  val placeMoveKm: Double = 5.0,
)

internal data class WeatherModeState(
  val mode: WeatherLocationMode = WeatherLocationMode.HABITUAL,
  val previous: WeatherLocationMode = WeatherLocationMode.HABITUAL,
  val expiresAt: Long? = null,
) {
  fun effective(now: Long): WeatherModeState =
    if (mode == WeatherLocationMode.TRAVEL && expiresAt != null && now >= expiresAt)
      WeatherModeState(previous) else this

  fun select(next: WeatherLocationMode, deadline: Long? = null): WeatherModeState =
    if (next == WeatherLocationMode.TRAVEL)
      WeatherModeState(next, if (mode == next) previous else mode, deadline)
    else WeatherModeState(next)

  fun endTravel(): WeatherModeState = if (mode == WeatherLocationMode.TRAVEL) WeatherModeState(previous) else this
}

data class WeatherPoint(val latitude: Double, val longitude: Double) {
  fun distanceTo(other: WeatherPoint): Double {
    val lat = Math.toRadians(other.latitude - latitude)
    val lon = Math.toRadians(other.longitude - longitude)
    val a = sin(lat / 2).pow(2) + cos(Math.toRadians(latitude)) *
      cos(Math.toRadians(other.latitude)) * sin(lon / 2).pow(2)
    return 12_742 * asin(sqrt(a.coerceIn(0.0, 1.0)))
  }
}

internal data class WeatherFix(val point: WeatherPoint, val time: Long, val approximate: Boolean)

internal data class SmnStation(val name: String, val province: String, val point: WeatherPoint) {
  val key = stationKey(name)
}

internal data class SmnLocality(val id: Int, val name: String, val province: String, val point: WeatherPoint?)

/** Place names as they are written: the station catalog comes in capitals and without accents. */
internal object PlaceNames {
  private val accented = listOf("Antártida", "Bahía", "Bolívar", "Bolsón", "Córdoba", "Gualeguaychú", "Iguazú", "Ituzaingó",
    "Jáchal", "Juárez", "Julián", "Junín", "Malargüe", "María", "Martín", "Metán", "Morón", "Neuquén", "Oberá", "Olavarría",
    "Orán", "Paraná", "Pehuajó", "Peña", "Pigüé", "Río", "Ríos", "Sáenz", "Suárez", "Trébol", "Tucumán")
    .associateBy(PhoneCommandParser::normalize)
  private val small = setOf("de", "del", "la", "las", "los", "el")

  /** «mar del plata, BUENOS AIRES» → «Mar del Plata, Buenos Aires»; a name already written stays the same. */
  fun written(name: String): String = name.split(", ").joinToString(", ") { part ->
    part.split(' ').mapIndexed { index, word ->
      val key = word.lowercase()
      accented[PhoneCommandParser.normalize(word)] ?: if (index > 0 && key in small) key
        else if (word.any(Char::isLowerCase) && word.any(Char::isUpperCase)) word else key.replaceFirstChar(Char::uppercase)
    }.joinToString(" ")
  }
}

internal fun stationKey(name: String): String = when (val key = PhoneCommandParser.normalize(name)
    .removeSuffix(" aeropuerto").removeSuffix(" aero")) {
  "la quiaca observatorio" -> "la quiaca"
  else -> key
}

internal fun selectStation(
  stations: List<SmnStation>,
  point: WeatherPoint,
  observations: List<SmnCurrentObservation>,
  fresh: (Long) -> Boolean,
  maxKm: Double,
  preferred: SmnStation? = null,
): Pair<SmnStation, SmnCurrentObservation>? {
  val byName = observations.groupBy { PhoneCommandParser.normalize(it.stationName) }
  val stationCounts = stations.groupingBy { it.key }.eachCount()
  val shortNames = observations.groupBy { stationKey(it.stationName) }
  return stations.asSequence().mapNotNull { station ->
    val distance = station.point.distanceTo(point)
    if (distance > maxKm) return@mapNotNull null
    val exact = byName[PhoneCommandParser.normalize(station.name)]
    val rows = exact ?: shortNames[station.key]?.takeIf { stationCounts[station.key] == 1 }
    val observation = rows?.filter { fresh(it.observedAtMillis) }?.maxByOrNull { it.observedAtMillis }
      ?: return@mapNotNull null
    Triple(station, observation, if (station == preferred) -1.0 else distance)
  }.minByOrNull { it.third }?.let { it.first to it.second }
}

/** Weekday deadlines start at midnight in the phone's time zone. A named day today means next week. */
internal fun travelDeadline(value: String?, now: java.util.Calendar): Long? {
  if (value == null) return null
  value.toIntOrNull()?.let { return now.timeInMillis + it * 1_000L }
  val target = com.example.phone.WeatherIntentParser.weekdays.indexOf(value) + 1
  require(target in java.util.Calendar.SUNDAY..java.util.Calendar.SATURDAY)
  val days = (target - now.get(java.util.Calendar.DAY_OF_WEEK) + 7) % 7
  return (now.clone() as java.util.Calendar).apply {
    add(java.util.Calendar.DAY_OF_MONTH, if (days == 0) 7 else days)
    set(java.util.Calendar.HOUR_OF_DAY, 0)
    set(java.util.Calendar.MINUTE, 0)
    set(java.util.Calendar.SECOND, 0)
    set(java.util.Calendar.MILLISECOND, 0)
  }.timeInMillis
}

/**
 * 1.50.0: whether the phone is in Argentina, for choosing the main source. Coarse on purpose: near an SMN station it
 * is Argentina, outside the bounding box it is not, and in between Open-Meteo's own zone for the point decides.
 */
internal object WeatherRegion {
  /** Within this of a station in the SMN's catalog the place is treated as Argentina (border towns included). */
  const val NEAR_STATION_KM = 60.0

  fun inBox(point: WeatherPoint): Boolean = point.latitude in -55.2..-21.7 && point.longitude in -73.7..-53.5

  /** Open-Meteo's IANA zone for a point in Argentina: «America/Argentina/…» or one of its older aliases. */
  fun argentineZone(zone: String): Boolean = zone.startsWith("America/Argentina/") ||
    zone in setOf("America/Buenos_Aires", "America/Catamarca", "America/Cordoba", "America/Jujuy", "America/Mendoza", "America/Rosario")
}
