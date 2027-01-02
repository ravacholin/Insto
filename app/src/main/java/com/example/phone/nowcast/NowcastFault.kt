package com.example.phone.nowcast

import com.example.phone.HealthCode
import com.example.phone.ProviderHttp
import java.io.IOException
import java.net.ProtocolException
import org.json.JSONObject

/** What was behind a failure of «Lluvia inminente» (1.125.0). It is only told and measured: no rule and no pace looks at it, only at [NowcastError]. */
enum class NowcastCause(val text: String) {
  OFFLINE("sin Internet"),
  UNVALIDATED("red conectada, pero Android no confirmó que tenga Internet"),
  DNS("no se pudo resolver el nombre del servidor (DNS)"),
  CONNECT("no se pudo abrir la conexión"),
  TLS("falló la conexión segura (TLS)"),
  DROPPED("la conexión se cortó antes de la respuesta completa"),
  STALE_CONNECTION("una conexión reutilizada que no respondió"),
  REQUEST_TIMEOUT("la petición no terminó a tiempo"),
  RUN_TIMEOUT("la ejecución no terminó a tiempo"),
  HTTP("error del servidor"),
  INVALID("respuesta inválida"),
  EXPIRED("datos vencidos"),
  CANCELLED("cancelada"),
  INTERNAL("error interno de Insto"),
  STORAGE("no se pudo guardar"),
  SKIPPED("omitida a propósito"),
}

/**
 * The [cause] of a failure and what is known of it. [phase]: what the exchange was waiting on. [seen]: what it looked like
 * before the state of the network explained it ([on]). It holds no address, header or payload.
 */
data class NowcastFault(val cause: NowcastCause, val code: Int? = null, val phase: Phase? = null, val seen: NowcastCause? = null) {
  enum class Phase(val text: String) { DNS("esperando el DNS"), CONNECT("abriendo la conexión"), TLS("en la conexión segura"), ANSWER("esperando la respuesta") }

  /** With the network as it was when it failed: [connected] null when Android did not say. Only what the network can explain changes. */
  fun on(connected: Boolean?, validated: Boolean?): NowcastFault = when {
    cause !in TRANSPORT || connected == null -> this
    !connected -> copy(cause = NowcastCause.OFFLINE, seen = cause)
    validated == false -> copy(cause = NowcastCause.UNVALIDATED, seen = cause)
    else -> this
  }

  val text: String get() = cause.text + (code?.let { " $it" } ?: "") + (seen?.let { ": ${it.text}" } ?: "") +
    (phase?.takeIf { (seen ?: cause) in TIMEOUTS }?.let { ", ${it.text}" } ?: "")

  fun json(): JSONObject = JSONObject().put("cause", cause.name).put("code", code).put("phase", phase?.name).put("seen", seen?.name)

  companion object {
    private val TIMEOUTS = setOf(NowcastCause.STALE_CONNECTION, NowcastCause.REQUEST_TIMEOUT, NowcastCause.RUN_TIMEOUT)
    private val TRANSPORT = setOf(NowcastCause.DNS, NowcastCause.CONNECT, NowcastCause.TLS, NowcastCause.DROPPED) + TIMEOUTS

    /** What [exchange] was waiting on; null when it had not left. */
    internal fun phase(exchange: ProviderHttp.Exchange): Phase? = when (exchange.failurePhase) {
      HealthCode.DNS -> Phase.DNS
      HealthCode.CONNECT -> Phase.CONNECT
      HealthCode.TLS -> Phase.TLS
      HealthCode.NETWORK, HealthCode.HTTP_RESPONSE -> Phase.ANSWER
      else -> null
    }

    /** Of an exchange that failed by itself. */
    internal fun of(error: Throwable, exchange: ProviderHttp.Exchange): NowcastFault = when (ProviderHttp.classify(error)) {
      ProviderHttp.FailureKind.CANCELLED -> NowcastFault(NowcastCause.CANCELLED, phase = phase(exchange))
      ProviderHttp.FailureKind.TOO_LARGE -> NowcastFault(NowcastCause.INVALID)
      ProviderHttp.FailureKind.TIMEOUT -> cut(exchange)
      ProviderHttp.FailureKind.NETWORK -> if (error is ProtocolException) NowcastFault(NowcastCause.INVALID, phase = phase(exchange))
        else ProviderHttp.networkHealth(error, exchange).let { health -> NowcastFault(when (health) {
          HealthCode.DNS -> NowcastCause.DNS
          HealthCode.CONNECT -> NowcastCause.CONNECT
          HealthCode.TLS -> NowcastCause.TLS
          else -> NowcastCause.DROPPED
        }, phase = phase(exchange)) }
      else -> NowcastFault(NowcastCause.INTERNAL)
    }

    /** Of an exchange that ran out of time, its own or that of whoever was waiting for it. */
    internal fun cut(exchange: ProviderHttp.Exchange): NowcastFault =
      NowcastFault(if (exchange.timeoutHealth == HealthCode.STALE_CONNECTION) NowcastCause.STALE_CONNECTION else NowcastCause.REQUEST_TIMEOUT, phase = phase(exchange))

    /** Of Insto's own work: only files are touched there, the network's errors are already told apart. */
    fun inside(error: Throwable) = NowcastFault(if (error is IOException) NowcastCause.STORAGE else NowcastCause.INTERNAL)

    fun of(o: JSONObject): NowcastFault? {
      fun cause(key: String) = NowcastCause.entries.firstOrNull { it.name == o.optString(key) }
      return NowcastFault(cause("cause") ?: return null, if (o.has("code")) o.getInt("code") else null,
        Phase.entries.firstOrNull { it.name == o.optString("phase") }, cause("seen"))
    }
  }
}
