package com.example.phone.weather

import com.example.phone.PhoneCommandParser
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import java.util.Locale

/** One place of Open-Meteo's geocoder (GeoNames), with its name and country in Spanish. */
internal data class WeatherCity(
  val name: String,
  val point: WeatherPoint,
  val countryCode: String,
  val country: String,
  val region: String?,
  /** GeoNames' feature code: «PPLC» is a capital, «PPL…» a populated place, anything else an airport, a hill, a country. */
  val feature: String,
  val population: Long,
) {
  val argentine get() = countryCode == WeatherCities.ARGENTINA
  /** «Madrid, España»; in Argentina, the province as everywhere else in Insto. */
  val label get() = "$name, " + (region?.removePrefix("Provincia de ")?.takeIf { argentine } ?: country)
}

/**
 * 1.106.0: which city a name says when the SMN has none. Pure. It never guesses: the name has to be the one said and
 * the city clearly the main one with that name; otherwise the country is asked.
 */
internal object WeatherCities {
  const val ARGENTINA = "AR"
  /** How many times bigger than the next city of that name the chosen one has to be. */
  private const val CLEARLY = 5
  /** Without a country, a hamlet abroad is more likely a word misheard than the place asked for. */
  private const val KNOWN_POPULATION = 1_000L

  /** What was said: the city, and the country or the region that follows it. */
  data class Said(val city: String, val country: String? = null, val region: String? = null) {
    val abroad get() = country != null && country != ARGENTINA
  }

  sealed interface Pick {
    data class One(val city: WeatherCity) : Pick
    /** Several with that name; [example] is the first one, to say how to tell them apart. */
    data class Several(val example: WeatherCity, val sameCountry: Boolean) : Pick
    data object None : Pick
  }

  // «Granada» is asked for the city; the island nation is left out on purpose.
  private val countries: Map<String, String> by lazy {
    val spanish = Locale("es")
    Locale.getISOCountries().filter { it != "GD" }.associateBy { PhoneCommandParser.normalize(Locale("", it).getDisplayCountry(spanish)) } +
      mapOf("eeuu" to "US", "ee uu" to "US", "usa" to "US", "inglaterra" to "GB", "escocia" to "GB", "gales" to "GB",
        "irlanda del norte" to "GB", "gran bretana" to "GB", "holanda" to "NL", "republica checa" to "CZ")
  }

  /** Names said here that the geocoder does not hold in Spanish. */
  private val otherNames = mapOf("san pablo" to "sao paulo", "new york" to "nueva york")

  fun countryName(code: String): String = Locale("", code).getDisplayCountry(Locale("es"))

  /** The country [name] is, when it is one. */
  fun country(name: String): String? = countries[PhoneCommandParser.normalize(name)]

  /** «cordoba, espana» is the city of Córdoba in Spain; «springfield, illinois» keeps the region. */
  fun said(name: String): Said {
    val city = PhoneCommandParser.normalize(name.substringBefore(','))
    val rest = PhoneCommandParser.normalize(name.substringAfter(',', ""))
    if (rest.isEmpty()) return Said(city)
    return country(rest)?.let { Said(city, country = it) } ?: Said(city, region = rest)
  }

  /** «madrid espana», «cordoba de espana»: a voice order has no comma. Null when it does not end in a country. */
  fun withoutComma(name: String): Said? {
    val words = PhoneCommandParser.normalize(name).split(' ')
    for (from in 1 until words.size) {
      val code = countries[words.drop(from).joinToString(" ")] ?: continue
      val city = words.take(from).let { if (it.size > 1 && it.last() in setOf("de", "en")) it.dropLast(1) else it }
      return Said(city.joinToString(" "), country = code)
    }
    return null
  }

  /** What the geocoder is asked for. */
  fun query(said: Said): String = otherNames[said.city]?.takeIf { said.city != "san pablo" || said.country in setOf(null, "BR") } ?: said.city

  fun pick(said: Said, results: List<WeatherCity>): Pick {
    val name = query(said)
    // «Clima en México»: a country has no weather; only its city of the same name («Panamá») answers.
    val onlyCountry = said.country ?: country(said.city)
    val same = results.filter { city ->
      city.feature.startsWith("PPL") && city.feature !in setOf("PPLX", "PPLH", "PPLQ", "PPLW") && called(city, name) &&
        (onlyCountry == null || city.countryCode == onlyCountry) && (said.region == null || inRegion(city, said.region))
    }.sortedByDescending { it.population }
    val first = same.firstOrNull() ?: return Pick.None
    val second = same.getOrNull(1)
    if (second != null && first.population < CLEARLY * maxOf(second.population, 1)) return Pick.Several(first, same.all { it.countryCode == first.countryCode })
    if (onlyCountry == null && said.region == null && first.population < KNOWN_POPULATION && first.feature != "PPLC") return Pick.None
    return Pick.One(first)
  }

  /** «Santiago» is also the one listed as «Santiago de Chile». */
  private fun called(city: WeatherCity, name: String): Boolean = PhoneCommandParser.normalize(city.name).let {
    it == name || it == "$name de ${PhoneCommandParser.normalize(city.country)}"
  }

  private fun inRegion(city: WeatherCity, region: String): Boolean = city.region?.let(PhoneCommandParser::normalize)
    ?.let { it == region || it.endsWith(" de $region") } == true
}

/**
 * Open-Meteo's geocoder (https://open-meteo.com/en/docs/geocoding-api): free, without a key; places from GeoNames. Only
 * the name that was said leaves the phone. A search without results comes without the `results` array.
 */
internal class OpenMeteoGeocoder(private val transport: SmnTransport) {
  suspend fun search(name: String, country: String?): List<WeatherCity> {
    val response = transport.get(url(name, country), mapOf("Accept" to "application/json"), MAX_BYTES)
    if (response.code == 429) throw SmnException(SmnErrorKind.RATE_LIMITED, "Open-Meteo limitó las consultas.")
    if (response.code != 200) throw SmnException(SmnErrorKind.UNAVAILABLE, "Open-Meteo respondió con el estado ${response.code}.")
    return parse(String(response.body, Charsets.UTF_8))
  }

  companion object {
    const val HOST = "geocoding-api.open-meteo.com"
    private const val MAX_BYTES = 64 * 1024

    fun url(name: String, country: String?) = "https://$HOST/v1/search?name=${java.net.URLEncoder.encode(name, "UTF-8")}" +
      "&count=20&language=es&format=json" + (country?.let { "&countryCode=$it" } ?: "")

    fun parse(text: String): List<WeatherCity> {
      val root = try { JsonParser.parseString(text) as? JsonObject } catch (_: JsonParseException) { null }
        ?: throw SmnException(SmnErrorKind.MALFORMED, "Open-Meteo devolvió datos ilegibles.")
      val rows = root.get("results") ?: return emptyList()
      return (rows as? JsonArray ?: throw SmnException(SmnErrorKind.MALFORMED, "Open-Meteo devolvió datos incompletos."))
        .mapNotNull { (it as? JsonObject)?.let(::city) }
    }

    private fun city(row: JsonObject): WeatherCity? {
      fun text(key: String) = (row.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.asString?.trim()?.takeIf(String::isNotEmpty)
      fun number(key: String) = (row.get(key) as? JsonPrimitive)?.takeIf { it.isNumber }?.asString?.toDoubleOrNull()
      val latitude = number("latitude")?.takeIf { it in -90.0..90.0 } ?: return null
      val longitude = number("longitude")?.takeIf { it in -180.0..180.0 } ?: return null
      val code = text("country_code")?.takeIf { it.length == 2 } ?: return null
      return WeatherCity(text("name")?.take(80) ?: return null, WeatherPoint(latitude, longitude), code,
        text("country")?.take(60) ?: WeatherCities.countryName(code), text("admin1")?.take(80), text("feature_code").orEmpty(),
        number("population")?.toLong() ?: 0)
    }
  }
}
