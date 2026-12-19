package com.example.shadow

import org.json.JSONObject

/**
 * «Modo sombra» of Decisions (docs/DECISIONS-MULTIDIMENSIONAL.md): off by default. While on, a sample of eligible
 * requests is also classified by the multidimensional architecture after the main path finished, to compare; the
 * comparison never acts. [keepText]: the person agreed to keep, on the phone only, the text of the discrepancies to
 * review them; off, only the categories and numbers are kept.
 */
data class ShadowSettings(
  val enabled: Boolean = false,
  val ratePercent: Int = 25,
  val dailyMax: Int = 30,
  val dailyTokens: Int = 20_000,
  val days: Int = 3,
  val startedAt: Long? = null,
  val keepText: Boolean = false,
) {
  init {
    require(ratePercent in RATES && days in DAYS && dailyMax in DAILY_MAX && dailyTokens in DAILY_TOKENS)
  }

  val endsAt: Long? get() = startedAt?.let { it + days * DAY_MILLIS }

  /** On, and its duration over: it ends by itself. */
  fun expired(now: Long): Boolean = enabled && endsAt?.let { now >= it } == true

  fun started(now: Long) = copy(enabled = true, startedAt = now)

  companion object {
    const val DAY_MILLIS = 86_400_000L
    val RATES = listOf(10, 25, 50, 100)
    val DAILY_MAX = listOf(10, 30, 60, 100)
    val DAILY_TOKENS = listOf(5_000, 20_000, 50_000)
    val DAYS = listOf(1, 3, 7)

    fun encode(s: ShadowSettings): String = JSONObject().put("enabled", s.enabled).put("rate", s.ratePercent)
      .put("dailyMax", s.dailyMax).put("dailyTokens", s.dailyTokens).put("days", s.days)
      .put("startedAt", s.startedAt ?: JSONObject.NULL).put("keepText", s.keepText).toString()

    /** Anything unreadable is the default: off. */
    fun decode(text: String?): ShadowSettings = runCatching {
      val o = JSONObject(text!!)
      ShadowSettings(o.getBoolean("enabled"), o.getInt("rate"), o.getInt("dailyMax"), o.getInt("dailyTokens"),
        o.getInt("days"), if (o.isNull("startedAt")) null else o.getLong("startedAt"), o.optBoolean("keepText", false))
    }.getOrDefault(ShadowSettings())
  }
}

/** Today's use: comparisons run and tokens the provider reported for them. */
data class ShadowDay(val day: String, val runs: Int = 0, val tokens: Int = 0)

/** Why a request was not compared. Counted, never shown per request. */
enum class ShadowSkip(val label: String) {
  OFF("apagado"), EXPIRED("terminó su duración"), SIMULATION("Laboratorio o prueba"),
  LOCAL_ONLY("Solo local"), MULTIDIMENSIONAL("ya usa la multidimensional"), CANCELLED("pedido cancelado"),
  OFFLINE("sin conexión"), DAILY_LIMIT("límite diario de comparaciones"), TOKEN_LIMIT("límite diario de tokens"),
  SENSITIVE("contenido sensible"), SAMPLED_OUT("fuera de la muestra"),
  BUSY("otra comparación en curso"),
  INTERACTIVE("un pedido en curso tenía prioridad"),
}

/** What the gate looks at for one request; all of it is known when the main path finished. */
data class ShadowRequest(
  val text: String,
  val localOnly: Boolean,
  val multidimensional: Boolean,
  val cancelled: Boolean,
  val online: Boolean,
  val simulation: Boolean,
  val hasSourceContext: Boolean,
)

object ShadowGate {
  /**
   * Null: compare. [roll]: a uniform 0..99, drawn by the caller so tests choose it. [reserve]: the tokens this
   * comparison would reserve; it is skipped if they do not fit in what is left of today's budget.
   */
  fun skip(settings: ShadowSettings, today: ShadowDay, request: ShadowRequest, now: Long, roll: Int, reserve: Int = 0): ShadowSkip? = when {
    !settings.enabled -> ShadowSkip.OFF
    settings.expired(now) -> ShadowSkip.EXPIRED
    request.simulation -> ShadowSkip.SIMULATION
    request.localOnly -> ShadowSkip.LOCAL_ONLY
    request.multidimensional -> ShadowSkip.MULTIDIMENSIONAL
    request.cancelled -> ShadowSkip.CANCELLED
    !request.online -> ShadowSkip.OFFLINE
    today.runs >= settings.dailyMax -> ShadowSkip.DAILY_LIMIT
    today.tokens >= settings.dailyTokens || today.tokens + reserve > settings.dailyTokens -> ShadowSkip.TOKEN_LIMIT
    request.hasSourceContext || ShadowSensitivity.isSensitive(request.text) -> ShadowSkip.SENSITIVE
    roll >= settings.ratePercent -> ShadowSkip.SAMPLED_OUT
    else -> null
  }
}

/**
 * Requests never sent for a comparison: credentials, identifiers, money, health and contact data, and anything that
 * carries a previous turn or shared text. Deliberately broad: a missed comparison costs nothing.
 */
object ShadowSensitivity {
  private val email = Regex("[\\w.+-]+@[\\w-]+\\.[\\w.]+")
  private val longNumber = Regex("\\d[\\d .-]{5,}\\d")
  private val words = Regex(
    "\\b(contrase[nñ]a|clave|password|pin|token|c[oó]digo de (verificaci[oó]n|seguridad)|cbu|cvu|alias|tarjeta|" +
      "cuenta bancaria|transfer[ií]|transferencia|dni|pasaporte|cuil|cuit|m[eé]dic[oa]|diagn[oó]stico|an[aá]lisis|" +
      "receta|embaraz|terapia|psic[oó]log|mensaje|whatsapp|mail|correo|llam[aá]|escribile|decile|avisale|mandale)",
    RegexOption.IGNORE_CASE,
  )

  fun isSensitive(text: String): Boolean {
    val trimmed = text.trimStart()
    // A turn with context (a previous answer, a draft) is JSON: it may quote anything.
    if (trimmed.startsWith("{")) return true
    return email.containsMatchIn(text) || longNumber.containsMatchIn(text) || words.containsMatchIn(text)
  }
}
