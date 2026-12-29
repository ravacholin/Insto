package com.example.phone.weather

import android.content.Context
import android.util.AtomicFile
import java.io.File
import org.json.JSONObject

/** One small, private, atomic file. Android cloud backups never include this data. */
internal class WeatherLocationStore(context: Context, name: String = "weather-location.json") {
  private val file = AtomicFile(File(context.noBackupFilesDir, name))
  private var data: JSONObject? = null

  private fun read(): JSONObject = data ?: try {
    JSONObject(file.readFully().toString(Charsets.UTF_8))
  } catch (_: java.io.FileNotFoundException) {
    JSONObject()
  } catch (_: org.json.JSONException) {
    JSONObject()
  }.also { data = it }

  @Synchronized
  fun <T> get(readValue: (JSONObject) -> T): T = readValue(read())

  @Synchronized
  fun update(change: (JSONObject) -> Unit) {
    val next = JSONObject(read().toString())
    change(next)
    val stream = file.startWrite()
    try {
      stream.write(next.toString().toByteArray(Charsets.UTF_8))
      file.finishWrite(stream)
      data = next
    } catch (error: Exception) {
      file.failWrite(stream)
      throw error
    }
  }
}

internal fun JSONObject.weatherPoint() = WeatherPoint(getDouble("lat"), getDouble("lon"))

internal fun WeatherPoint.json() = JSONObject().put("lat", latitude).put("lon", longitude)

internal fun JSONObject.weatherFix() = WeatherFix(weatherPoint(), getLong("time"), optBoolean("approximate"))

internal fun WeatherFix.json() = point.json().put("time", time).put("approximate", approximate)

internal fun JSONObject.modeState() = WeatherModeState(
  WeatherLocationMode.entries.firstOrNull { it.name == optString("mode") } ?: WeatherLocationMode.HABITUAL,
  WeatherLocationMode.entries.firstOrNull { it != WeatherLocationMode.TRAVEL && it.name == optString("previous") }
    ?: WeatherLocationMode.HABITUAL,
  optLong("expiresAt").takeIf { it > 0 },
)

internal fun WeatherModeState.writeTo(json: JSONObject) {
  json.put("mode", mode.name).put("previous", previous.name)
  json.put("expiresAt", expiresAt)
}
