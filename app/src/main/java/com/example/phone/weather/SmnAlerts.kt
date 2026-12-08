package com.example.phone.weather

import java.util.Locale

/**
 * One SMN short-term warning («Aviso a muy corto plazo», 1.50.0) as the GeoRSS feed publishes it: the event in the
 * SMN's own words, the departments it names, when it was issued and the polygon it covers.
 */
data class SmnAlert(
  val number: String?,
  /** «tormentas fuertes con lluvias intensas y ocasional caida de granizo», lower case, as published. */
  val event: String,
  /** «Formosa: Bermejo - Patino»; null when the item does not list them. */
  val areas: String?,
  val issuedAtMillis: Long,
  val polygon: List<WeatherPoint>,
)

/**
 * Pure parser for `ssl.smn.gob.ar/feeds/avisocorto_GeoRSS.xml`.
 *
 * Verified format (08/12/2026): RSS 2.0 in UTF-8; each `<item>` has a CDATA `<title>` («Aviso Meteorológico a muy
 * Corto Plazo N° 4729 del 08-12-2026 a las 11:53 HOA.»), a CDATA `<description>` whose first `<b>` holds «AVISO A
 * CORTO PLAZO por ocurrencia de …» and whose `<b>PROVINCIA:</b> departamentos.` lines name the area, `<dc:date>` with
 * its offset (`2026-12-08T11:53:00-03:00`) and `<georss:polygon>` as «lat lon lat lon …». The feed publishes no expiry.
 * An item without a date or a polygon is skipped: it cannot be placed or dated, so it is never guessed.
 */
object SmnAlertParser {
  const val MAX_BYTES = 256 * 1024
  private val item = Regex("<item>(.*?)</item>", RegexOption.DOT_MATCHES_ALL)
  private val title = Regex("<title>\\s*(?:<!\\[CDATA\\[)?(.*?)(?:]]>)?\\s*</title>", RegexOption.DOT_MATCHES_ALL)
  private val description = Regex("<description>(.*?)</description>", RegexOption.DOT_MATCHES_ALL)
  private val date = Regex("<dc:date>\\s*([^<]+?)\\s*</dc:date>")
  private val polygon = Regex("<georss:polygon>\\s*([^<]+?)\\s*</georss:polygon>")
  private val bold = Regex("<b>(.*?)</b>", RegexOption.DOT_MATCHES_ALL)
  private val area = Regex("<b>\\s*([^<:]{2,40}):\\s*</b>\\s*([^<]{1,400})")
  private val number = Regex("N°\\s*([0-9]{1,6})")
  private val tags = Regex("<[^>]+>")
  private val spaces = Regex("\\s+")

  fun parse(xml: String): List<SmnAlert> {
    val head = xml.trimStart().take(512)
    if (!head.startsWith("<?xml") && !head.startsWith("<rss")) throw SmnException(SmnErrorKind.MALFORMED, "El SMN no devolvió el feed de avisos.")
    if (!xml.contains("<channel")) throw SmnException(SmnErrorKind.MALFORMED, "El feed de avisos del SMN está incompleto.")
    return item.findAll(xml).take(200).mapNotNull { parseItem(it.groupValues[1]) }.toList()
  }

  private fun parseItem(text: String): SmnAlert? {
    val issued = date.find(text)?.groupValues?.get(1)?.let(SmnForecastParser::instant) ?: return null
    val points = polygon.find(text)?.groupValues?.get(1)?.let(::points) ?: return null
    val heading = title.find(text)?.groupValues?.get(1)?.let(::clean)
    val body = description.find(text)?.groupValues?.get(1).orEmpty()
    val headline = bold.find(body)?.groupValues?.get(1)?.let(::clean)
    val event = (headline?.substringAfter("por ocurrencia de ", "")?.takeIf { it.isNotBlank() } ?: headline ?: heading)
      ?.trim()?.trimEnd('.')?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() && it.length <= 200 } ?: return null
    val areas = area.findAll(body).map { m ->
      val province = clean(m.groupValues[1]).lowercase(Locale.ROOT).split(' ').joinToString(" ") { it.replaceFirstChar(Char::uppercase) }
      "$province: ${clean(m.groupValues[2]).trimEnd('.')}"
    }.filter { !it.startsWith("Aviso") }.toList().joinToString(" · ").takeIf { it.isNotEmpty() }
    return SmnAlert(heading?.let { number.find(it)?.groupValues?.get(1) }, event, areas, issued, points)
  }

  private fun clean(text: String) = text.replace(tags, " ").replace(spaces, " ").trim()

  private fun points(text: String): List<WeatherPoint>? {
    val values = text.trim().split(spaces).map { it.toDoubleOrNull() ?: return null }
    if (values.size < 6 || values.size % 2 != 0 || values.size > 2000) return null
    return values.chunked(2).map { (lat, lon) ->
      if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
      WeatherPoint(lat, lon)
    }
  }
}

/** Which warnings apply at a place and a moment. */
object SmnAlerts {
  /**
   * How long a warning is shown after it was issued. The feed has no expiry; the SMN gives these warnings between two
   * and three hours of validity, so the shorter one is used: an expired warning is never shown.
   */
  @JvmField var validMillis: Long = 2 * 60 * 60_000L
  /** A warning dated a little after the phone's clock is still read; one further ahead is not. */
  private const val FUTURE_TOLERANCE_MILLIS = 10 * 60_000L

  fun current(alert: SmnAlert, now: Long): Boolean =
    alert.issuedAtMillis <= now + FUTURE_TOLERANCE_MILLIS && now < alert.issuedAtMillis + validMillis

  /** In force at [point] now, newest first; one per event (the SMN reissues the same warning as it moves). */
  fun active(alerts: List<SmnAlert>, point: WeatherPoint, now: Long): List<SmnAlert> =
    alerts.filter { current(it, now) && contains(it.polygon, point) }
      .sortedByDescending { it.issuedAtMillis }.distinctBy { it.event }

  /** Ray casting; longitude as x, latitude as y. Points on an edge may fall either way. */
  fun contains(polygon: List<WeatherPoint>, point: WeatherPoint): Boolean {
    var inside = false
    var j = polygon.size - 1
    for (i in polygon.indices) {
      val a = polygon[i]
      val b = polygon[j]
      if ((a.latitude > point.latitude) != (b.latitude > point.latitude) &&
        point.longitude < (b.longitude - a.longitude) * (point.latitude - a.latitude) / (b.latitude - a.latitude) + a.longitude)
        inside = !inside
      j = i
    }
    return inside
  }
}

/** What the alert check found: the warnings in force, or that the SMN could not be asked. Never «none» on failure. */
sealed interface AlertCheck {
  data class Checked(val active: List<SmnAlert>) : AlertCheck
  data class Failed(val kind: SmnErrorKind) : AlertCheck
}

/** Downloads the national feed: no token, one GET, the same open-data host as `tiepre`. */
class SmnAlertClient(private val transport: SmnTransport, private val cooldown: SmnCooldown) {
  suspend fun alerts(): List<SmnAlert> {
    val host = SmnHosts.host(URL)
    cooldown.check(host)
    val response = transport.get(URL, mapOf("Accept" to "application/rss+xml, text/xml", "Cache-Control" to "no-cache"),
      SmnAlertParser.MAX_BYTES)
    SmnResponses.rejectBlocked(host, response, cooldown)
    if (response.code != 200) throw SmnException(SmnErrorKind.NETWORK, "El SMN respondió con el estado ${response.code}.")
    if (response.header("content-type").orEmpty().lowercase(Locale.ROOT).contains("html"))
      throw SmnException(SmnErrorKind.MALFORMED, "El SMN devolvió una página en lugar del feed de avisos.")
    return SmnAlertParser.parse(String(response.body, Charsets.UTF_8))
  }

  companion object {
    const val URL = "https://ssl.smn.gob.ar/feeds/avisocorto_GeoRSS.xml"
  }
}

/** Texts of the alert answers. The source is always named; a failure is never «there are none». */
object SmnAlertText {
  const val FAILED = "No pude consultar las alertas del SMN."
  /** What this check covers, said once when nothing is in force. */
  const val SCOPE = "Las alertas amarillas, naranjas y rojas por zona todavía no las consulto."
  const val ABROAD = "No tengo alertas oficiales para esta ubicación: las del SMN son solo para Argentina."

  /** «Aviso del SMN: tormentas fuertes con lluvias intensas (emitido a las 11:53)». */
  fun line(alert: SmnAlert, clock: (Long) -> String = SmnWeatherText::clock): String =
    "Aviso del SMN: ${alert.event} (emitido a las ${clock(alert.issuedAtMillis)})"

  fun active(alerts: List<SmnAlert>, place: String): String {
    val first = alerts.first()
    val more = if (alerts.size > 1) " Hay ${alerts.size} avisos vigentes para la zona." else ""
    return "Hay un aviso a corto plazo del SMN vigente para $place por ${first.event}, emitido a las " +
      "${SmnWeatherText.clock(first.issuedAtMillis)}.$more"
  }

  fun none(place: String) = "No hay avisos a corto plazo del SMN vigentes para $place. $SCOPE"
}
