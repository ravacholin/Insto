package com.example.phone

/** What each real attempt of the Spotify connection says in the Centro de salud: playback and library, apart. */
internal object SpotifyHealth {
  const val PLAYBACK = "spotify.playback"
  const val CATALOG = "spotify.catalog"

  /** Null: the person's own check of the connection, or an attempt that never ended. */
  fun observation(attempt: SpotifyAttempt): Pair<String, HealthCode>? {
    val id = when (attempt.operation) {
      "play", "resume", "pause" -> PLAYBACK
      "catalog_refresh" -> CATALOG
      else -> return null
    }
    val code = when (attempt.result) {
      "confirmed", "already", "refreshed" -> HealthCode.VERIFIED
      "accepted" -> HealthCode.HANDOFF
      "possibly_sent" -> HealthCode.NO_RESULT
      "partial" -> HealthCode.PARTIAL
      "cancelled" -> HealthCode.CANCELLED
      "failed" -> attempt.failure?.problem?.let(::code) ?: HealthCode.REJECTED
      else -> return null
    }
    return id to code
  }

  fun code(problem: SpotifyProblem): HealthCode = when (problem) {
    SpotifyProblem.UNCONFIGURED -> HealthCode.CONFIG
    SpotifyProblem.UNLINKED -> HealthCode.CREDENTIAL_MISSING
    SpotifyProblem.EXPIRED, SpotifyProblem.CLIENT, SpotifyProblem.DENIED -> HealthCode.CREDENTIAL_REJECTED
    SpotifyProblem.SCOPES -> HealthCode.SCOPES
    SpotifyProblem.RATE -> HealthCode.RATE_LIMIT
    SpotifyProblem.NETWORK -> HealthCode.NETWORK
    SpotifyProblem.TIMEOUT -> HealthCode.TIMEOUT
    SpotifyProblem.SERVER -> HealthCode.PROVIDER_DOWN
    SpotifyProblem.RESPONSE, SpotifyProblem.TOO_LARGE -> HealthCode.RESPONSE
    SpotifyProblem.REQUEST -> HealthCode.HTTP_REQUEST_REJECTED
    // Answered well: there is no such song, which is about the request.
    SpotifyProblem.NOT_FOUND -> HealthCode.SEMANTIC_REJECTION
    SpotifyProblem.UNCHOSEN -> HealthCode.CANCELLED
    SpotifyProblem.SUPERSEDED -> HealthCode.SUPERSEDED
    SpotifyProblem.LOCKED -> HealthCode.UNLOCK
    SpotifyProblem.LAUNCH_BLOCKED -> HealthCode.SYSTEM
    SpotifyProblem.UNKNOWN_WRITE, SpotifyProblem.UNCONFIRMED -> HealthCode.NO_RESULT
    SpotifyProblem.PREMIUM, SpotifyProblem.NO_DEVICE, SpotifyProblem.AMBIGUOUS_DEVICE, SpotifyProblem.RESTRICTED,
    SpotifyProblem.NOT_INSTALLED, SpotifyProblem.OTHER_DEVICE -> HealthCode.REJECTED
  }
}
