package com.example.phone.weather

import android.content.Context
import com.example.phone.LocalCounterDays
import com.example.phone.LocalCounters
import org.json.JSONObject

/**
 * Which source answered the weather queries, for the Centro de salud: the last result (source, failure kind of the
 * preferred source, query and time) in the private weather file, and one [LocalCounters] count per answer. Recorded
 * from what each query already did: never an extra request.
 */
object WeatherSourceLog {
  internal const val KEY = "lastSource"

  data class Last(val source: WeatherSource, val error: SmnErrorKind?, val action: String, val atMillis: Long) {
    fun json(): JSONObject = JSONObject().put("source", source.id).put("error", error?.name).put("action", action).put("at", atMillis)
  }

  val sources = listOf(WeatherSource.SMN, WeatherSource.SMN_MODEL, WeatherSource.OPEN_METEO, WeatherSource.SAVED, WeatherSource.NONE)

  fun counter(source: WeatherSource): LocalCounters.Key = when (source) {
    WeatherSource.SMN -> LocalCounters.Key.WEATHER_SMN
    WeatherSource.SMN_MODEL -> LocalCounters.Key.WEATHER_SMN_MODEL
    WeatherSource.OPEN_METEO -> LocalCounters.Key.WEATHER_OPEN_METEO
    WeatherSource.SAVED -> LocalCounters.Key.WEATHER_SAVED
    WeatherSource.NONE -> LocalCounters.Key.WEATHER_NONE
  }

  fun parse(json: JSONObject?): Last? {
    json ?: return null
    val source = WeatherSource.of(json.optString("source")) ?: return null
    val error = json.optString("error").takeIf { !json.isNull("error") }?.let { name -> SmnErrorKind.entries.firstOrNull { it.name == name } }
    return Last(source, error, json.optString("action"), json.optLong("at"))
  }

  /** Answers per source over the stored days (at most [LocalCounterDays.MAX_DAYS]). */
  fun totals(days: List<LocalCounterDays.Day>): Map<WeatherSource, Long> =
    sources.associateWith { source -> days.sumOf { it.counts[counter(source)] ?: 0L } }

  private fun query(action: String) = when (action) {
    "WEATHER_TEMPERATURE" -> "Temperatura"
    "WEATHER_RAIN" -> "Lluvia"
    "WEATHER_FORECAST" -> "Pronóstico"
    else -> "Clima"
  }

  /** «Pronóstico · Modelo del SMN · falla previa: TIMEOUT». */
  fun describe(last: Last): String = listOfNotNull(query(last.action), last.source.label,
    last.error?.let { "falla previa: ${it.name}" }.takeIf { last.source != WeatherSource.NONE } ?: last.error?.let { "error: ${it.name}" })
    .joinToString(" · ")

  /** The last result from the private weather file; read off the main thread. */
  fun last(context: Context): Last? = WeatherLocationStore(context).get { parse(it.optJSONObject(KEY)) }
}
