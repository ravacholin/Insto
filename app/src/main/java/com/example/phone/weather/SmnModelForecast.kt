package com.example.phone.weather

import java.math.BigDecimal
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** One 3-hour row of the model file, as published. */
data class ModelSample(
  val atMillis: Long,
  val temperatureCelsius: BigDecimal,
  val windDegrees: Int,
  val windKmh: Int,
  val precipitationMm: BigDecimal,
)

/** The whole `pron5d` file: rows per station name exactly as written there (BUENOS_AIRES, CORDOBA_OBSERVATORIO). */
data class SmnModelForecast(val issuedAtMillis: Long?, val stations: Map<String, List<ModelSample>>)

/**
 * Pure parser for the SMN numerical model forecast (`zipopendata.php?dato=pron5d`).
 *
 * Verified 05/12/2026 (HTTP 200, no token, ~41 KB): a ZIP with one `pronostico_5diasYYYYMMDD.txt` of ~347 KB, UTF-8,
 * CRLF. A header of asterisks says it «puede diferir del pronóstico emitido por el SMN». Then, per station (118 that
 * day): the name in capitals with underscores, a `====` line, two header lines, another `====` line and rows every
 * 3 hours for 5 days: `  05/DIC/2026 00Hs.        15.7        10 |   8         0.0` (date, °C, direction | km/h, mm).
 * Unreadable rows are skipped, never guessed.
 */
object SmnModelForecastParser {
  const val MAX_COMPRESSED_BYTES = 128 * 1024
  const val MAX_UNCOMPRESSED_BYTES = 768 * 1024
  private val windows1252: Charset = Charset.forName("windows-1252")
  private val months = listOf("ENE", "FEB", "MAR", "ABR", "MAY", "JUN", "JUL", "AGO", "SEP", "OCT", "NOV", "DIC")
  private val row = Regex(
    "^\\s*([0-9]{2})/([A-Z]{3})/([0-9]{4})\\s+([0-9]{2})Hs\\.?\\s+(-?[0-9]{1,2}(?:\\.[0-9])?)\\s+([0-9]{1,3})\\s*\\|\\s*([0-9]{1,3})\\s+([0-9]{1,3}(?:\\.[0-9]{1,2})?)\\s*$")
  private val separator = Regex("^\\s*={10,}\\s*$")
  private val name = Regex("^\\s*([A-Z0-9][A-Z0-9_.()\\-ÑÁÉÍÓÚÜ]{1,59})\\s*$")
  private val fileDate = Regex("([0-9]{4})([0-9]{2})([0-9]{2})\\.txt$")

  fun parseZip(bytes: ByteArray): SmnModelForecast {
    val (entry, content) = SmnZip.single(bytes, MAX_COMPRESSED_BYTES, MAX_UNCOMPRESSED_BYTES)
    val issued = fileDate.find(entry)?.destructured?.let { (y, m, d) ->
      runCatching { SmnDate(y.toInt(), m.toInt(), d.toInt()).atHour(0) }.getOrNull()
    }
    val forecast = parse(decode(content)).copy(issuedAtMillis = issued)
    if (forecast.stations.isEmpty()) throw SmnException(SmnErrorKind.MALFORMED, "El pronóstico del modelo del SMN no tiene filas legibles.")
    return forecast
  }

  /** UTF-8 when it decodes cleanly (the verified encoding); otherwise Windows-1252, like `tiepre`. */
  internal fun decode(bytes: ByteArray): String = try {
    Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
      .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString()
  } catch (_: CharacterCodingException) {
    String(bytes, windows1252)
  }

  fun parse(text: String): SmnModelForecast {
    val stations = LinkedHashMap<String, MutableList<ModelSample>>()
    var current: MutableList<ModelSample>? = null
    var previous: String? = null
    for (line in text.split("\r\n", "\n")) {
      if (line.isBlank()) continue
      if (separator.matches(line)) {
        // A name line right before a separator opens a station; the second separator (after the header) does not.
        val station = previous?.let { name.matchEntire(it) }?.groupValues?.get(1)
        if (station != null && row.matchEntire(previous!!) == null) current = stations.getOrPut(station) { ArrayList() }
        previous = line
        continue
      }
      sample(line)?.let { current?.add(it) }
      previous = line
    }
    return SmnModelForecast(null, stations.filterValues { it.isNotEmpty() })
  }

  internal fun sample(line: String): ModelSample? {
    val m = row.matchEntire(line) ?: return null
    val (d, mon, y, h, t, dir, kmh, mm) = m.destructured
    val month = months.indexOf(mon).takeIf { it >= 0 } ?: (if (mon == "SET") 8 else return null)
    val hour = h.toInt().takeIf { it in 0..23 } ?: return null
    val day = d.toInt().takeIf { it in 1..31 } ?: return null
    val at = SmnDate(y.toInt(), month + 1, day).atHour(hour) ?: return null
    val temperature = BigDecimal(t).takeIf { it > BigDecimal(-90) && it < BigDecimal(70) } ?: return null
    val degrees = dir.toInt().takeIf { it in 0..360 } ?: return null
    return ModelSample(at, temperature, degrees, kmh.toInt(), BigDecimal(mm))
  }

  /** «CORDOBA_OBSERVATORIO» → the catalog key of «CORDOBA OBSERVATORIO»: no underscores, accents or parentheses. */
  internal fun key(station: String): String {
    val plain = stationKey(station.replace('_', ' ').replace('.', ' ').replace(Regex("\\([^)]*\\)"), " "))
    return aliases[plain] ?: plain
  }

  // Model names that differ from the station catalog (smn-stations.tsv) for the same station.
  private val aliases = mapOf(
    "aeroparque" to "aeroparque buenos aires",
    "jujuy u n" to "jujuy universidad nacional",
    "la quiaca obs" to "la quiaca",
    "santa rosa de conlara" to "santa rosa del conlara",
    "sauce viejo" to "santa fe",
  )

  /** The model station closest to [point] that maps to a catalog station within [maxKm], with that station. */
  internal fun nearest(forecast: SmnModelForecast, catalog: List<SmnStation>, point: WeatherPoint, maxKm: Double): Pair<String, SmnStation>? {
    val byKey = catalog.groupBy { it.key }
    return forecast.stations.keys.mapNotNull { name ->
      val station = byKey[key(name)]?.minByOrNull { it.point.distanceTo(point) } ?: return@mapNotNull null
      Triple(name, station, station.point.distanceTo(point))
    }.filter { it.third <= maxKm }.minByOrNull { it.third }?.let { it.first to it.second }
  }

  /**
   * One day of one station: lowest and highest 3-hour temperature and accumulated millimetres, and the same per part
   * of the day. For today, parts already over at [now] are left out (the daily values still use the whole day).
   */
  internal fun day(samples: List<ModelSample>, date: SmnDate, now: Long, place: String, issuedAt: Long): DayForecast? {
    val rows = samples.filter { SmnDate.of(it.atMillis) == date }.sortedBy { it.atMillis }
    if (rows.isEmpty()) return null
    val slots = SmnPeriod.entries.mapNotNull { period ->
      val start = date.atHour(period.startHour) ?: return@mapNotNull null
      val end = date.atHour(period.endHour) ?: return@mapNotNull null
      if (end <= now) return@mapNotNull null
      val inside = rows.filter { it.atMillis in start until end }.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
      DaySlot(period, inside.minOf { it.temperatureCelsius }, inside.maxOf { it.temperatureCelsius },
        rainMillimetres = inside.fold(BigDecimal.ZERO) { sum, it -> sum + it.precipitationMm })
    }
    return DayForecast(date, WeatherSource.SMN_MODEL, place,
      minCelsius = rows.minOf { it.temperatureCelsius }, maxCelsius = rows.maxOf { it.temperatureCelsius },
      rainMillimetres = rows.fold(BigDecimal.ZERO) { sum, it -> sum + it.precipitationMm }, slots = slots, issuedAtMillis = issuedAt)
  }
}

/** Downloads and parses `pron5d`. No token, no cookies, one GET per call; shares the `ssl.smn.gob.ar` cooldown. */
class SmnModelForecastClient(
  private val transport: SmnTransport,
  private val cooldown: SmnCooldown,
) {
  suspend fun forecast(): SmnModelForecast {
    val host = SmnHosts.host(URL)
    cooldown.check(host)
    val response = transport.get(URL, mapOf("Accept" to "application/zip, application/octet-stream", "Cache-Control" to "no-cache"),
      SmnModelForecastParser.MAX_COMPRESSED_BYTES)
    SmnResponses.rejectBlocked(host, response, cooldown)
    if (response.code != 200) throw SmnException(SmnErrorKind.NETWORK, "El SMN respondió con el estado ${response.code}.")
    if (response.header("content-type").orEmpty().lowercase(java.util.Locale.ROOT).contains("html"))
      throw SmnException(SmnErrorKind.MALFORMED, "El SMN devolvió una página en lugar del archivo de datos.")
    return SmnModelForecastParser.parseZip(response.body)
  }

  companion object {
    const val URL = "https://ssl.smn.gob.ar/dpd/zipopendata.php?dato=pron5d"
  }
}
