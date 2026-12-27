package com.example.phone

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody
import okio.BufferedSink
import org.json.JSONArray
import org.json.JSONObject

internal class SpotifyWebApi(
  private val transport: Interceptor? = null,
  private val cooldown: SpotifyCooldown = SpotifyCooldown(),
) {
  private val api = "https://api.spotify.com".toHttpUrl()

  suspend fun exchange(attempt: SpotifyAttempt, values: Map<String, String>): JSONObject =
    request(attempt, SpotifyStage.AUTH, "POST", "https://accounts.spotify.com/api/token".toHttpUrl(),
      body = oneShot(SpotifyPkce.form(values), "application/x-www-form-urlencoded"), excluded = values.values)
      ?: throw SpotifyApiException(SpotifyFailure(SpotifyProblem.RESPONSE, SpotifyStage.AUTH, "/api/token", attempt.http))

  suspend fun get(attempt: SpotifyAttempt, stage: SpotifyStage, token: String, path: String): JSONObject? =
    request(attempt, stage, "GET", api.newBuilder().addPathSegments(path).build(), token)

  suspend fun catalog(attempt: SpotifyAttempt, token: String, url: HttpUrl): JSONObject =
    request(attempt, SpotifyStage.CATALOG, "GET", url, token)
      ?: throw SpotifyApiException(SpotifyFailure(SpotifyProblem.RESPONSE, SpotifyStage.CATALOG, url.encodedPath, attempt.http))

  suspend fun playback(attempt: SpotifyAttempt, token: String, item: SpotifyLink?, play: Boolean, deviceId: String? = null) {
    val path = if (play) "v1/me/player/play" else "v1/me/player/pause"
    // Without an explicit destination, Spotify targets the active device.
    val url = api.newBuilder().addPathSegments(path).apply {
      deviceId?.let { addQueryParameter("device_id", it) }
    }.build()
    val json = JSONObject()
    item?.let {
      if (it.uri.startsWith("spotify:track:")) json.put("uris", JSONArray(listOf(it.uri)))
      else json.put("context_uri", it.uri)
    }
    val body = if (item == null) oneShot("", null) else oneShot(json.toString(), "application/json")
    request(attempt, SpotifyStage.PLAY, "PUT", url, token, body)
  }

  private suspend fun request(
    attempt: SpotifyAttempt,
    stage: SpotifyStage,
    method: String,
    url: HttpUrl,
    token: String? = null,
    body: RequestBody? = null,
    excluded: Collection<String> = emptyList(),
  ): JSONObject? {
    val path = url.encodedPath
    currentCoroutineContext().ensureActive()
    val blocked = cooldown.until
    if (blocked > System.currentTimeMillis())
      throw SpotifyApiException(SpotifyFailure(SpotifyProblem.RATE, stage, path, retryAt = blocked))
    attempt.requestStage = stage
    attempt.endpoint = path
    attempt.http = null
    val headers = buildMap {
      put("Accept", "application/json")
      token?.let { put("Authorization", "Bearer $it") }
    }
    val response = try {
      ProviderHttp.bounded(method, url.toString(), headers, body, ProviderHttp.Limits.json(stage.budget),
        if (stage == SpotifyStage.AUTH) 16_384 else 1_000_000, transport, retainErrorStatus = true)
    } catch (e: java.io.IOException) {
      val problem = when (ProviderHttp.classify(e)) {
        ProviderHttp.FailureKind.TIMEOUT -> SpotifyProblem.TIMEOUT
        ProviderHttp.FailureKind.NETWORK -> SpotifyProblem.NETWORK
        ProviderHttp.FailureKind.TOO_LARGE -> SpotifyProblem.TOO_LARGE
        else -> SpotifyProblem.RESPONSE
      }
      throw SpotifyApiException(SpotifyFailure(problem, stage, path))
    }
    attempt.http = response.code
    if (response.code !in 200..299) {
      val retryAt = if (response.code == 429) {
        val now = System.currentTimeMillis()
        val wait = ProviderHttp.retryAfterMillis(429, response.headers["retry-after"], now, maximum = Long.MAX_VALUE - now - 1_000)
        cooldown.block(now + (wait ?: 1_000))
      } else null
      throw SpotifyApiException(SpotifyErrorResponse.read(stage, path, response, retryAt, excluded + listOfNotNull(token)))
    }
    if (method == "PUT" || response.code == 204 && stage in setOf(SpotifyStage.DEVICES, SpotifyStage.START_DEVICE, SpotifyStage.VERIFY)) return null
    return try {
      JSONObject(response.body.toString(Charsets.UTF_8))
    } catch (_: org.json.JSONException) {
      throw SpotifyApiException(SpotifyFailure(SpotifyProblem.RESPONSE, stage, path, response.code))
    }
  }

  private fun oneShot(value: String, type: String?): RequestBody = object : RequestBody() {
    private val bytes = value.toByteArray(Charsets.UTF_8)
    override fun isOneShot() = true
    override fun contentType() = type?.toMediaType()
    override fun contentLength() = bytes.size.toLong()
    override fun writeTo(sink: BufferedSink) { sink.write(bytes) }
  }
}

internal class SpotifyCooldown {
  @Volatile var until = 0L
    private set

  @Synchronized fun block(deadline: Long): Long {
    until = maxOf(until, deadline)
    return until
  }
}

/**
 * One Spotify Connect device. [type] and [name] only help tell this phone from other devices ([SpotifyTargets]); like
 * the id, they never go into a diagnosis.
 */
internal class SpotifyDevice(
  val id: String,
  val active: Boolean,
  val restricted: Boolean,
  val type: String = "",
  val name: String = "",
) {
  companion object {
    fun read(value: JSONObject) = SpotifyDevice(
      if (value.isNull("id")) "" else value.getString("id"),
      value.getBoolean("is_active"), value.getBoolean("is_restricted"),
      if (value.isNull("type")) "" else value.optString("type"),
      if (value.isNull("name")) "" else value.optString("name"))
  }
}

internal enum class SpotifyDeviceStatus(val label: String) {
  AVAILABLE("dispositivo activo compatible"), READY("dispositivo disponible para iniciar"),
  NONE("sin dispositivo disponible"), AMBIGUOUS("varios dispositivos disponibles sin uno activo"),
  RESTRICTED("control remoto restringido");
}

internal fun spotifyDeviceStatus(device: SpotifyDevice?): SpotifyDeviceStatus = when {
  device == null -> SpotifyDeviceStatus.NONE
  device.restricted || device.id.isBlank() -> SpotifyDeviceStatus.RESTRICTED
  device.active -> SpotifyDeviceStatus.AVAILABLE
  else -> SpotifyDeviceStatus.READY
}

internal fun spotifyPlaybackMatches(state: JSONObject?, device: SpotifyDevice, item: SpotifyLink?, play: Boolean): Boolean {
  if (state == null || state.optJSONObject("device")?.optString("id") != device.id ||
    !state.has("is_playing") || state.getBoolean("is_playing") != play) return false
  if (item == null) return true
  val current = state.optJSONObject("item") ?: return false
  if (item.uri.startsWith("spotify:track:"))
    return current.optString("uri") == item.uri || current.optJSONObject("linked_from")?.optString("uri") == item.uri
  return state.optJSONObject("context")?.optString("uri") == item.uri
}
