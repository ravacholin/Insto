package com.example.phone

/** Where the evidence places a cause. [UNDETERMINED] stays so: a timeout does not say whose fault it was. */
internal enum class HealthOrigin(val label: String) {
  LOCAL("teléfono"), CONNECTIVITY("conectividad"), PROVIDER("servicio externo"), INSTO("Insto"), UNDETERMINED("sin determinar"),
}

internal val HealthCode.origin: HealthOrigin get() = when (this) {
  HealthCode.OFFLINE, HealthCode.NETWORK, HealthCode.DNS, HealthCode.CONNECT, HealthCode.TLS, HealthCode.HTTP_RESPONSE,
  HealthCode.STALE_CONNECTION ->
    HealthOrigin.CONNECTIVITY
  HealthCode.PROVIDER_DOWN, HealthCode.RATE_LIMIT, HealthCode.QUOTA, HealthCode.MODEL, HealthCode.GENERATION,
  HealthCode.CREDENTIAL_REJECTED, HealthCode.HTTP_REQUEST_REJECTED, HealthCode.PROVIDER_UNTRUSTED -> HealthOrigin.PROVIDER
  HealthCode.MICROPHONE, HealthCode.MODEL_FILES, HealthCode.MODEL_LOAD, HealthCode.JOB_MISSING, HealthCode.SYSTEM,
  HealthCode.PERMISSION, HealthCode.PUBLICATION_STORAGE, HealthCode.PREFERENCES_UNREADABLE -> HealthOrigin.LOCAL
  HealthCode.INTERNAL -> HealthOrigin.INSTO
  else -> HealthOrigin.UNDETERMINED
}

/**
 * One interruption, from its first failure to the recovery of everything it touched. The rows of [HealthIncident] stay
 * as the event log; this is what counts them once: a request whose provider, fallback and router failed is one, and so
 * is a cut of the network seen by five components.
 */
internal data class HealthEpisode(
  val id: String, val cause: String, val origin: HealthOrigin, val startedAt: Long, val lastAt: Long,
  val components: Map<String, Component>, val occurrences: Long = 1, val resolvedAt: Long? = null,
  val refs: List<String> = emptyList(),
) {
  data class Component(val code: HealthCode, val open: Boolean, val operation: Boolean, val failures: Long)

  /** Without a recovery nor a new failure for a day, nobody knows: neither active nor resolved. */
  fun status(now: Long) = when {
    resolvedAt != null -> "resuelto"
    now - lastAt < HealthHistory.DAY -> "activo"
    else -> "sin_confirmar_resolucion"
  }
}

internal object HealthEpisodes {
  const val MAX = 40
  private const val MAX_COMPONENTS = 16
  private const val MAX_REFS = 8
  /** Failures of the same cause this close belong to the same interruption. */
  const val JOIN_MILLIS = 5 * 60_000L
  /** Two components reporting one failure do it almost at once. */
  private const val SAME_EVENT_MILLIS = 2_000L
  /** They only repeat the result of others: their recovery is not required to close an episode. */
  private val derived = setOf("ai.router", "ai.fallback")

  /** What shares a server, a key or a process. */
  private fun service(id: String) = when {
    id in setOf("ai.gemini", "ai.llm") || id.startsWith("ai.transcription_gemini") -> "gemini"
    id.startsWith("ai.groq") || id == "ai.transcription" -> "groq"
    id.startsWith("instinct.") -> "instinct"
    id.startsWith("agent.slack") -> "slack"
    id.startsWith("omniremote") -> "omniremote"
    id.startsWith("spotify.") -> "spotify"
    else -> id
  }

  private fun cause(id: String, code: HealthCode) =
    if (code.origin == HealthOrigin.CONNECTIVITY) "conectividad" else "${service(id)}:${code.origin.name.lowercase()}"

  fun failed(episodes: List<HealthEpisode>, id: String, code: HealthCode, now: Long, operation: Boolean, ref: String? = null,
    count: Long = 1): List<HealthEpisode> {
    val key = cause(id, code)
    val open = episodes.filter { it.resolvedAt == null }
    val match = ref?.let { episodes.lastOrNull { episode -> ref in episode.refs } }
      ?: open.lastOrNull { it.components[id]?.open == true && now - it.lastAt < HealthHistory.DAY }
      ?: open.lastOrNull { it.cause == key && now - it.lastAt in 0..JOIN_MILLIS }
    if (match == null) return (episodes + HealthEpisode("inc_" + java.util.UUID.randomUUID().toString().replace("-", "").take(12),
      key, code.origin, now, now, mapOf(id to HealthEpisode.Component(code, true, operation, count)), count,
      refs = listOfNotNull(ref))).takeLast(MAX)
    val previous = match.components[id]
    if (previous == null && match.components.size >= MAX_COMPONENTS) return episodes
    val repeated = if (ref != null) ref in match.refs else previous?.open != true && now - match.lastAt in 0..SAME_EVENT_MILLIS
    val updated = match.copy(lastAt = maxOf(now, match.lastAt), resolvedAt = null,
      origin = if (match.origin == HealthOrigin.UNDETERMINED) code.origin else match.origin,
      components = match.components + (id to HealthEpisode.Component(code, true, operation, (previous?.failures ?: 0) + count)),
      occurrences = match.occurrences + if (repeated) 0 else count,
      refs = if (ref == null || ref in match.refs) match.refs else (match.refs + ref).takeLast(MAX_REFS))
    return episodes.map { if (it === match) updated else it }
  }

  /** [operation]: an execution worked. A preflight only closes what a preflight had found. */
  fun recovered(episodes: List<HealthEpisode>, id: String, now: Long, operation: Boolean): List<HealthEpisode> {
    if (episodes.none { closes(it, id, operation) }) return episodes
    return episodes.map { episode ->
      if (!closes(episode, id, operation)) return@map episode
      val components = episode.components + (id to episode.components.getValue(id).copy(open = false))
      val deciding = components.filterKeys { it !in derived }.ifEmpty { components }
      episode.copy(components = components, resolvedAt = now.takeIf { deciding.values.none(HealthEpisode.Component::open) })
    }
  }

  private fun closes(episode: HealthEpisode, id: String, operation: Boolean) = episode.resolvedAt == null &&
    episode.components[id].let { it != null && it.open && (operation || !it.operation) }
}
