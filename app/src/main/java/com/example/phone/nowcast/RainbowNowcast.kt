package com.example.phone.nowcast

import com.example.phone.ProviderHttp
import com.example.phone.weather.WeatherPoint
import java.util.Locale
import kotlinx.coroutines.CancellationException
import okhttp3.Interceptor
import org.json.JSONException
import org.json.JSONObject

/**
 * Rainbow Weather's nowcast (1.107.0): one bounded GET, no redirects, no retries, eight seconds in all. The key goes in
 * a header, never in the URL, and neither reaches a log. The request carries the coordinates, longitude first.
 */
class RainbowNowcast(private val key: () -> String?, private val transport: Interceptor? = null) : RainNowcastSource {
  override val name = NAME

  override suspend fun forecast(point: WeatherPoint): NowcastReply {
    val secret = key() ?: return NowcastReply.Failed(NowcastError.KEY)
    val url = "%s/%.3f/%.3f".format(Locale.ROOT, ENDPOINT, point.longitude, point.latitude)
    val response = try {
      ProviderHttp.bounded("GET", url, mapOf(KEY_HEADER to secret, "Accept" to "application/json"), null, LIMITS, MAX_BYTES,
        transport, retainErrorStatus = true)
    } catch (error: CancellationException) {
      throw error
    } catch (_: ProviderHttp.ResponseTooLarge) {
      return NowcastReply.Failed(NowcastError.MALFORMED)
    } catch (_: Exception) {
      return NowcastReply.Failed(NowcastError.NETWORK)
    }
    return when (response.code) {
      200 -> parse(String(response.body, Charsets.UTF_8))?.let(NowcastReply::Forecast) ?: NowcastReply.Failed(NowcastError.MALFORMED)
      401, 403 -> NowcastReply.Failed(NowcastError.KEY)
      404 -> NowcastReply.Failed(NowcastError.NO_COVERAGE)
      429 -> NowcastReply.Failed(NowcastError.QUOTA,
        ProviderHttp.retryAfterMillis(429, response.headers["retry-after"], maximum = MAX_WAIT_MILLIS))
      else -> NowcastReply.Failed(NowcastError.SERVER)
    }
  }

  /** 1.112.0: the documentation says it is not charged to the quota. Whatever goes wrong, null: the check goes on without it. */
  override suspend fun snapshot(): Long? {
    val secret = key() ?: return null
    val response = try {
      ProviderHttp.bounded("GET", SNAPSHOT, mapOf(KEY_HEADER to secret, "Accept" to "application/json"), null, SNAPSHOT_LIMITS, SNAPSHOT_BYTES,
        transport, retainErrorStatus = true)
    } catch (error: CancellationException) {
      throw error
    } catch (_: Exception) {
      return null
    }
    if (response.code != 200) return null
    return try { seconds(JSONObject(String(response.body, Charsets.UTF_8)).opt("snapshot")) } catch (_: JSONException) { null }
  }

  companion object {
    const val NAME = "Rainbow Weather"
    const val ENDPOINT = "https://api.rainbow.ai/nowcast/v1/precip-global"
    const val SNAPSHOT = "https://api.rainbow.ai/tiles/v1/snapshot?layer=precip-global"
    const val SNAPSHOT_MILLIS = 2_000L
    private const val SNAPSHOT_BYTES = 4 * 1024
    const val KEY_HEADER = "Ocp-Apim-Subscription-Key"
    const val MAX_BYTES = 128 * 1024
    /** The longest wait a 429 may ask for: a monthly quota. */
    private const val MAX_WAIT_MILLIS = 31 * 24 * 60 * 60_000L
    private val LIMITS = ProviderHttp.Limits(connectMillis = 5_000, writeMillis = 5_000, readMillis = 8_000, callMillis = 8_000)
    private val SNAPSHOT_LIMITS = ProviderHttp.Limits(connectMillis = 2_000, writeMillis = 2_000, readMillis = 2_000, callMillis = SNAPSHOT_MILLIS)

    /**
     * Pure parser of `forecast[]`: `timestampBegin` and `timestampEnd` in epoch seconds, `precipRate` in mm/h and
     * `precipType`. Null when it is not that. A stretch without its times is dropped; one without a valid rate keeps null.
     * The type is only kept: with a rate above zero, a type nobody listed is precipitation too.
     */
    fun parse(text: String): List<NowcastSlot>? {
      val rows = try { JSONObject(text).optJSONArray("forecast") } catch (_: JSONException) { null } ?: return null
      return (0 until rows.length()).mapNotNull { rows.optJSONObject(it) }.mapNotNull { row ->
        val begin = seconds(row.opt("timestampBegin")) ?: return@mapNotNull null
        val end = seconds(row.opt("timestampEnd")) ?: return@mapNotNull null
        if (end - begin !in 1..3_600) return@mapNotNull null
        NowcastSlot(begin * 1_000, end * 1_000, (row.opt("precipRate") as? Number)?.toDouble()?.takeIf { it.isFinite() && it >= 0.0 },
          (row.opt("precipType") as? String)?.takeIf(String::isNotBlank))
      }.takeIf { it.isNotEmpty() }
    }

    private fun seconds(value: Any?): Long? = (value as? Number)?.toLong()?.takeIf { it in 1..99_999_999_999L }
  }
}
