package com.example.phone

import okhttp3.HttpUrl
import org.json.JSONObject

/**
 * What one Spotify request shares between its parts ([SpotifyService], [SpotifyPlayers], [SpotifyMusicResolver]): its
 * authorization ([SpotifyAuthorized]), what it knows beyond its attempt ([SpotifyRun]) and how a step fails.
 */

/** What one request knows beyond its attempt: the host, this phone's evidence and whether it opened Spotify. */
internal class SpotifyRun(val attempt: SpotifyAttempt, val host: SpotifyPlayerHost, val play: Boolean, private val clock: () -> Long) {
    private val names = runCatching { host.localNames().map(SpotifyTargets::fold).filter(String::isNotBlank).toSet() }
      .getOrDefault(emptySet())
    private val hint = SpotifyDeviceHint.get()
    private val shown = mutableSetOf<SpotifyProgress>()
    /** When Android accepted opening Spotify for this request, on [clock]; null: not opened. */
    var launchedAt: Long? = null
    /** The device that appeared after this request opened Spotify. */
    var appeared: String? = null

    /** The clock's reading when the request began: every duration in the attempt is measured from it. */
    val origin = clock()

    fun since() = clock() - origin

    fun evidence(device: SpotifyDevice) = SpotifyTargets.evidence(device, names, hint)

    /** Each state at most once, and only those that say something new. */
    fun progress(step: SpotifyProgress) {
      if (synchronized(shown) { shown.add(step) }) runCatching { host.progress(step) }
    }
}

/** A request's access token, renewed once on an expired answer; every read checks that the session still holds. */
internal class SpotifyAuthorized(private val tokens: SpotifyTokens, val session: SpotifyTokens.Session, val attempt: SpotifyAttempt,
  @Volatile var token: SpotifyAccess) {
    /** The same authorization for a branch that runs beside this one, with its own attempt. Renewals stay serialized. */
    fun fork(other: SpotifyAttempt) = SpotifyAuthorized(tokens, session, other, token)

    suspend fun <T> request(fetch: suspend (SpotifyAccess) -> T): T {
      tokens.check(session)
      try {
        return fetch(token).also { tokens.check(session) }
      } catch (e: SpotifyApiException) {
        if (e.failure.status != 401 || e.failure.problem != SpotifyProblem.EXPIRED) throw e
        token = tokens.token(session, attempt, rejected = token)
      }
      return fetch(token).also { tokens.check(session) }
    }
}

/** A catalog read with [active]'s token (renewed once if it expired). */
internal suspend fun SpotifyWebApi.catalogFor(active: SpotifyAuthorized, url: HttpUrl): JSONObject =
  active.request { catalog(active.attempt, it.value, url) }

internal fun spotifyFail(problem: SpotifyProblem, stage: SpotifyStage, attempt: SpotifyAttempt? = null): Nothing =
  throw SpotifyApiException(SpotifyFailure(problem, stage, attempt?.endpoint, attempt?.http))
