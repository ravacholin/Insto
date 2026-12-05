package com.example.phone.weather

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal object SmnDirectory {
  fun localities(body: String, fromMap: Boolean = false): List<SmnLocality> = rows(body) { row ->
    val item = if (fromMap) row.optJSONObject("location") ?: return@rows null else row
    val id = item.optInt("id").takeIf { it in 1..999_999 } ?: return@rows null
    val name = item.optString("name").takeIf { it.isNotBlank() && it.length <= 100 } ?: return@rows null
    SmnLocality(id, name, province(item), point(item))
  }.distinctBy { it.id }

  private fun province(row: JSONObject): String =
    row.optJSONObject("province")?.optString("name") ?: (row.opt("province") as? String).orEmpty()

  private fun point(row: JSONObject): WeatherPoint? {
    val coord = row.optJSONObject("coord") ?: row
    val array = row.optJSONArray("coord")
    val lat = coord.optDouble("lat", coord.optDouble("latitude", array?.optDouble(1) ?: Double.NaN))
    val lon = coord.optDouble("lon", coord.optDouble("lng", coord.optDouble("longitude", array?.optDouble(0) ?: Double.NaN)))
    return if (lat in -90.0..90.0 && lon in -180.0..180.0) WeatherPoint(lat, lon) else null
  }

  private fun <T> rows(body: String, parse: (JSONObject) -> T?): List<T> {
    val array = try { JSONArray(body) } catch (e: JSONException) {
      throw SmnException(SmnErrorKind.MALFORMED, "El catálogo del SMN no tiene el formato esperado.", e)
    }
    return (0 until array.length()).mapNotNull { array.optJSONObject(it)?.let(parse) }
  }
}
