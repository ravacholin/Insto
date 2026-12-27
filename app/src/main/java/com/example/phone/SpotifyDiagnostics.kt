package com.example.phone

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

internal enum class SpotifyStage(val label: String, val budget: Long) {
  AUTH("autorización", 8_000), CATALOG("catálogo", 12_000), DEVICES("dispositivo", 6_000),
  /**
   * 1.56.0: the start-up wait is bounded by [SpotifyTiming.STARTUP_MILLIS] on the service's clock, HTTP included; this
   * is only the safety net above it. The same for the check ([SpotifyTiming.VERIFY_COLD_MILLIS]).
   */
  START_DEVICE("arranque del reproductor", 20_000), PLAY("inicio", 6_000), VERIFY("verificación", 12_000),
  /** 1.54.0: «¿Cuál?» en el panel, hasta [MusicChoices.WAIT_MILLIS]. */
  CHOICE("elección", 13_000),
}

internal enum class SpotifyProblem(val label: String) {
  UNCONFIGURED("Configurá Spotify en Ajustes › Spotify."),
  UNLINKED("Conectá la cuenta en Ajustes › Spotify."),
  EXPIRED("Spotify rechazó la autorización guardada. Volvé a conectarla en Ajustes › Spotify."),
  CLIENT("Spotify rechazó la aplicación OAuth. Abrí Ajustes › Spotify para ver el detalle."),
  SCOPES("Faltan permisos de reproducción. Volvé a autorizar en Ajustes › Spotify."),
  DENIED("Spotify rechazó el acceso. Abrí Ajustes › Spotify para ver el detalle."),
  PREMIUM("Spotify exige Premium para esta operación."),
  RATE("Spotify limitó las solicitudes."),
  NETWORK("No se pudo conectar con Spotify."),
  TIMEOUT("Spotify tardó demasiado."),
  SERVER("Spotify devolvió un error de servidor."),
  RESPONSE("Spotify devolvió una respuesta inválida."),
  /** 1.103.1: over the byte limit of [SpotifyWebApi]; the content was never read. */
  TOO_LARGE("Spotify devolvió una respuesta demasiado grande."),
  REQUEST("Spotify rechazó la solicitud."),
  NOT_FOUND("Spotify no encontró el contenido pedido."),
  /** 1.57.0: «¿Cuál?» sin respuesta o con «Ninguna»: no se reproduce la primera opción por descarte. */
  UNCHOSEN("No elegiste ninguna opción, así que no reproduje nada."),
  NO_DEVICE("Spotify todavía no ofrece un reproductor disponible. Si acaba de abrirse, probá «Reintentar»."),
  AMBIGUOUS_DEVICE("Hay varios reproductores de Spotify disponibles. Elegí dónde escuchar desde Spotify Connect."),
  RESTRICTED("Spotify no permite controlar el dispositivo activo a distancia."),
  UNKNOWN_WRITE("Insto no pudo confirmar si Spotify recibió el pedido."),
  UNCONFIRMED("Spotify aceptó el pedido. Insto no pudo confirmar el resultado."),
  /** 1.56.0: Android did not let Insto open Spotify from where the request ran (panel closed, background). */
  LAUNCH_BLOCKED("Android no dejó que Insto abriera Spotify desde acá. Abrí Spotify y tocá «Reintentar»."),
  LOCKED("Desbloqueá el teléfono para que Insto pueda abrir Spotify y tocá «Reintentar»."),
  NOT_INSTALLED("Spotify no está instalado en este teléfono."),
  /** Only devices that are not this phone (a computer, a TV, a speaker), none playing: Insto does not pick one. */
  OTHER_DEVICE("Spotify solo ofrece otros dispositivos, no este teléfono. Abrí Spotify acá o elegí dónde escuchar desde Spotify Connect."),
  /** Something else started playing while Insto was recovering: it is not interrupted. */
  SUPERSEDED("Spotify empezó a reproducir otra cosa mientras Insto esperaba; no la interrumpí.");

  val canRetry get() = this in setOf(NETWORK, TIMEOUT, SERVER, NO_DEVICE, RESTRICTED, LAUNCH_BLOCKED, LOCKED, OTHER_DEVICE)

  companion object {
    fun of(detail: String?) = entries.firstOrNull { detail?.startsWith(it.label) == true }
  }
}

internal data class SpotifyFailure(
  val problem: SpotifyProblem,
  val stage: SpotifyStage,
  val endpoint: String? = null,
  val status: Int? = null,
  val message: String? = null,
  val reason: String? = null,
  val requestId: String? = null,
  val retryAt: Long? = null,
  val upstreamTextOmitted: Boolean = false,
) {
  fun description(): String = buildString {
    append(problem.label)
    append(" Etapa: ${stage.label}")
    status?.let { append(" · HTTP $it") }
    endpoint?.let { append(" · $it") }
    append(".")
    message?.let { append(" Spotify: $it") }
    if (upstreamTextOmitted) append(" El texto de Spotify se omitió al sanitizar el diagnóstico.")
    reason?.let { append(" ($it)") }
    retryAt?.let {
      val seconds = ((it - System.currentTimeMillis()).coerceAtLeast(0) + 999) / 1000
      if (seconds > 0) append(" Volvé a probar en $seconds s.")
    }
  }

  fun json() = JSONObject().put("category", problem.name).put("stage", stage.name)
    .put("endpoint", endpoint).put("http", status).put("message", message).put("reason", reason)
    .put("request_id", requestId).put("retry_after_until", retryAt)
    .put("upstream_text_omitted", upstreamTextOmitted)
}

internal class SpotifyApiException(val failure: SpotifyFailure) : java.io.IOException(failure.problem.name)

/** Upstream text is untrusted. Persist recognized static messages only, plus opaque UUID request IDs. */
internal object SpotifyErrorResponse {
  private val messages = setOf(
    "Forbidden", "Unauthorized", "Bad request", "Invalid market", "Invalid market code", "Invalid limit",
    "Invalid access token", "The access token expired", "Insufficient client scope", "Insufficient scope",
    "User not registered in the Developer Dashboard", "The user is not registered in the Developer Dashboard",
    "This request requires premium", "Premium required", "Permissions missing", "No active device found",
    "Device not found", "Restriction violated", "Rate limit exceeded", "Too many requests",
    "The refresh token is invalid", "Refresh token revoked", "Invalid refresh token", "Invalid client",
    "Invalid client secret", "Invalid redirect URI", "Invalid authorization code",
    "Player command failed: No active device found", "Player command failed: Restriction violated",
    "Player command failed: Premium required",
  )
  private val reasons = setOf("NO_ACTIVE_DEVICE", "DEVICE_NOT_CONTROLLABLE", "RESTRICTION_VIOLATED",
    "PREMIUM_REQUIRED", "UNKNOWN", "ENDLESS_CONTEXT", "CONTEXT_DISALLOW", "NOT_PLAYING_LOCALLY",
    "NO_PREV_TRACK", "NO_NEXT_TRACK", "RATE_LIMITED", "AD_PLAYING", "ALREADY_PAUSED", "ALREADY_PLAYING",
    "invalid_grant", "invalid_client", "invalid_scope", "invalid_request", "access_denied")
  private val uuid = Regex("[0-9a-fA-F]{8}(?:-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")

  fun read(
    stage: SpotifyStage,
    path: String,
    response: ProviderHttp.BoundedResponse,
    retryAt: Long?,
    excluded: Collection<String> = emptyList(),
  ): SpotifyFailure {
    val json = runCatching { JSONObject(response.body.toString(Charsets.UTF_8)) }.getOrNull()
    val nested = json?.optJSONObject("error")
    val original = (nested?.optString("message") ?: json?.optString("error_description"))?.trim()?.takeIf(String::isNotEmpty)
    val message = original?.takeIf { text ->
      messages.any { it.equals(text.removeSuffix("."), ignoreCase = true) } && text !in excluded
    }
    val reason = sequenceOf(nested?.optString("reason"), json?.optString("reason"), json?.optString("error"))
      .filterNotNull().firstOrNull { it in reasons && it !in excluded }
    val scopeRejected = response.headers["www-authenticate"]?.contains("insufficient_scope", ignoreCase = true) == true
    val problem = when {
      response.code == 429 -> SpotifyProblem.RATE
      response.code in 500..599 -> SpotifyProblem.SERVER
      response.code == 408 -> SpotifyProblem.TIMEOUT
      reason == "invalid_client" -> SpotifyProblem.CLIENT
      reason == "invalid_grant" || response.code == 401 -> SpotifyProblem.EXPIRED
      scopeRejected || reason == "invalid_scope" || message?.startsWith("Insufficient", ignoreCase = true) == true -> SpotifyProblem.SCOPES
      reason == "PREMIUM_REQUIRED" || message?.contains("premium", ignoreCase = true) == true -> SpotifyProblem.PREMIUM
      reason == "NO_ACTIVE_DEVICE" || message?.contains("No active device", ignoreCase = true) == true ||
        (response.code == 404 && message.equals("Device not found", ignoreCase = true)) -> SpotifyProblem.NO_DEVICE
      reason in setOf("DEVICE_NOT_CONTROLLABLE", "RESTRICTION_VIOLATED", "AD_PLAYING", "NOT_PLAYING_LOCALLY") -> SpotifyProblem.RESTRICTED
      response.code == 403 -> SpotifyProblem.DENIED
      else -> SpotifyProblem.REQUEST
    }
    val requestId = sequenceOf("spotify-request-id", "x-spotify-request-id", "x-request-id")
      .mapNotNull(response.headers::get).firstOrNull { uuid.matches(it) && it !in excluded }
    return SpotifyFailure(problem, stage, path, response.code, message, reason, requestId, retryAt,
      upstreamTextOmitted = original != null && message == null)
  }
}

/**
 * One play, control, authorization or on-demand check. No search terms, account or device identifiers: what was heard
 * goes apart, in [SpotifyDiagnostics.music]. 1.56.0: the start-up (warm, inactive device, cold), the stage reached and
 * the stage of the failure ([SpotifyPhase]), how long Spotify took to open, to announce a player, to accept and to
 * play, how many times Insto looked for a player, and each automatic recovery with its reason.
 *
 * Written by one coroutine at a time; the device look-up that runs beside the music resolution has its own attempt,
 * merged afterwards ([absorbProbe]). The stage table is still guarded, so a late write can never corrupt it.
 */
internal class SpotifyAttempt(val operation: String) {
  val at = System.currentTimeMillis()
  private val started = System.nanoTime()
  private val stages = linkedMapOf<SpotifyStage, Long>()
  private val recoveries = mutableListOf<String>()
  @Volatile var auth = "unchecked"
  @Volatile var failure: SpotifyFailure? = null
  @Volatile var result = "pending"
  @Volatile var verification = "not_attempted"
  @Volatile var http: Int? = null
  @Volatile var endpoint: String? = null
  @Volatile var requestStage: SpotifyStage? = null
  @Volatile var playerLaunch: String? = null
  @Volatile var connection: SpotifyConnectionCheck? = null
  /** warm (active device), inactive (a listed device started by id), cold (Spotify opened), none. */
  @Volatile var startup: String? = null
  @Volatile var phase: SpotifyPhase? = null
  @Volatile var failedPhase: SpotifyPhase? = null
  @Volatile var launch: String? = null
  /** Milliseconds from the start of the request, on the service's monotonic clock. */
  @Volatile var resolvedMs: Long? = null
  @Volatile var launchMs: Long? = null
  @Volatile var deviceMs: Long? = null
  @Volatile var acceptedMs: Long? = null
  @Volatile var confirmedMs: Long? = null
  @Volatile var probeMs: Long? = null
  @Volatile var devicePolls = 0
  @Volatile var deviceChanged = false
  @Volatile var writes = 0

  fun reach(next: SpotifyPhase) {
    val current = phase
    if (current == null || next.ordinal > current.ordinal) phase = next
  }

  fun recovered(reason: String) = synchronized(recoveries) { recoveries += reason }

  fun recoveries(): List<String> = synchronized(recoveries) { recoveries.toList() }

  /** The device look-up that ran beside the music resolution: its time and its polls, not its request fields. */
  fun absorbProbe(probe: SpotifyAttempt, millis: Long) {
    probeMs = millis
    if (auth == "cached" && probe.auth == "renewed") auth = probe.auth
  }

  suspend fun <T> measure(stage: SpotifyStage, block: suspend () -> T): T {
    val start = System.nanoTime()
    try {
      val result = kotlinx.coroutines.withTimeoutOrNull(stage.budget) { StageResult(block()) }
        ?: throw SpotifyApiException(SpotifyFailure(SpotifyProblem.TIMEOUT, stage, endpoint.takeIf { requestStage == stage }))
      return result.value
    } catch (e: org.json.JSONException) {
      throw SpotifyApiException(SpotifyFailure(SpotifyProblem.RESPONSE, stage, endpoint.takeIf { requestStage == stage }, http.takeIf { requestStage == stage }))
    } finally {
      val elapsed = (System.nanoTime() - start) / 1_000_000
      synchronized(stages) { stages[stage] = (stages.remove(stage) ?: 0) + elapsed }
    }
  }

  private class StageResult<T>(val value: T)

  fun json(): JSONObject {
    val table = synchronized(stages) { LinkedHashMap(stages) }
    return JSONObject().put("at", at).put("operation", operation).put("mechanism", "web_api")
      .put("authorization", auth).put("result", result).put("verification", verification)
      .put("last_stage", table.keys.lastOrNull()?.name).put("http", http).put("endpoint", endpoint)
      .put("duration_ms", (System.nanoTime() - started) / 1_000_000)
      .put("stage_ms", JSONObject(table.mapKeys { it.key.name })).put("failure", failure?.json())
      .put("connection", connection?.json()).put("player_launch", playerLaunch)
      .put("startup", startup).put("phase", phase?.name).put("failed_phase", failedPhase?.name).put("launch", launch)
      .put("resolved_ms", resolvedMs).put("probe_ms", probeMs).put("launch_ms", launchMs).put("device_ms", deviceMs)
      .put("accepted_ms", acceptedMs).put("confirmed_ms", confirmedMs)
      .put("device_polls", devicePolls.takeIf { it > 0 }).put("writes", writes.takeIf { it > 0 })
      .put("device_changed", deviceChanged.takeIf { it })
      .put("recoveries", recoveries().takeIf { it.isNotEmpty() }?.let(::JSONArray))
  }
}

/** Uses the same atomic writer as the health report. Diagnostic data stays outside Android backups. */
internal class SpotifyDiagnostics(private val file: File) {
  constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, "spotify-health.json"))

  private val lock = DurableFiles.lockFor(file)

  private fun read(): JSONObject = runCatching {
    require(file.length() <= MAX_BYTES)
    JSONObject(file.readText())
  }.getOrElse { JSONObject() }

  private fun write(state: JSONObject) {
    writeAtomically(file, state.toString(), "spotify-health-")
    changes.value++
  }

  /** Lo exportable: sin la fecha de autorización ni los nombres oídos ([musicResolutions]), que no salen del teléfono. */
  fun report(): JSONObject = synchronized(lock) {
    read().also { it.remove("authorization_since"); it.remove(MUSIC) }
  }

  /**
   * 1.54.0: qué oyó Insto en un pedido de música, qué corrigió, la puntuación y lo elegido ([MusicTrace]). Solo para el
   * Centro de salud de este teléfono: a lo sumo [MAX_MUSIC], nunca en el informe exportado.
   */
  fun music(trace: JSONObject) {
    synchronized(lock) {
      runCatching {
        val state = read()
        val rows = listOf(trace) + musicRows(state)
        state.put(MUSIC, JSONArray(rows.take(MAX_MUSIC)))
        write(state)
      }
    }
  }

  fun musicResolutions(): List<JSONObject> = synchronized(lock) { musicRows(read()) }

  private fun musicRows(state: JSONObject): List<JSONObject> {
    val rows = state.optJSONArray(MUSIC) ?: return emptyList()
    return (0 until rows.length()).mapNotNull(rows::optJSONObject)
  }

  fun lastError(): JSONObject? = synchronized(lock) { read().optJSONObject("last_error") }

  fun authorizationChanged() = synchronized(lock) {
    runCatching { write(read().put("authorization_since", System.currentTimeMillis())) }
  }

  fun latestPlaybackConfirmed(): Boolean = synchronized(lock) {
    val state = read()
    val latest = attempts(state).firstOrNull {
      it.optLong("at") >= state.optLong("authorization_since") && it.optString("operation") in setOf("play", "resume") &&
        it.optString("result") != "cancelled"
    }
    latest != null && latest.optString("verification") == "confirmed" &&
      (System.currentTimeMillis() - latest.optLong("at")) in 0..15 * 60_000L
  }

  fun currentAuthorizationExpired(): Boolean = synchronized(lock) {
    val state = read()
    val latest = attempts(state).firstOrNull {
      it.optLong("at") >= state.optLong("authorization_since") && it.optString("operation") != "authorization" &&
        (it.optString("authorization") == "renewed" || it.optJSONObject("failure")?.optString("category") == "EXPIRED")
    }
    latest?.optJSONObject("failure")?.optString("category") == "EXPIRED"
  }

  fun record(attempt: SpotifyAttempt) {
    synchronized(lock) {
      runCatching {
        val state = read()
        val json = attempt.json()
        val rows = listOf(json) + attempts(state)
        state.put("recent_attempts", JSONArray(rows.sortedByDescending { it.optLong("at") }.take(12)))
        if (attempt.failure != null && attempt.at >= (state.optJSONObject("last_error")?.optLong("at") ?: 0))
          state.put("last_error", json)
        write(state)
      }
    }
  }

  private fun attempts(state: JSONObject): List<JSONObject> {
    val rows = state.optJSONArray("recent_attempts") ?: return emptyList()
    return (0 until rows.length()).mapNotNull(rows::optJSONObject)
  }

  companion object {
    private const val MAX_BYTES = 64_000L
    private const val MUSIC = "music_resolutions"
    const val MAX_MUSIC = 10
    val changes = MutableStateFlow(0L)
  }
}
