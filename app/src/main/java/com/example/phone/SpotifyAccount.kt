package com.example.phone

import android.content.Context
import android.os.SystemClock
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONObject

/** Versioned, encrypted together. A legacy raw refresh token keeps its original client and historical grant. */
internal class SpotifyGrant(val client: String, val refresh: String, val scopes: Set<String>) {
  fun encode(): String = PREFIX + JSONObject().put("client", client).put("refresh", refresh)
    .put("scopes", scopes.joinToString(" ")).toString().encodeUtf8().base64Url()

  companion object {
    private const val PREFIX = "v2:"
    fun decode(value: String, legacyClient: String?): SpotifyGrant? {
      if (!value.startsWith(PREFIX))
        return legacyClient?.takeIf(SpotifyPkce::validClientId)?.let { SpotifyGrant(it, value, setOf(SpotifyPkce.PLAYLISTS)) }
      return runCatching {
        val json = JSONObject(value.removePrefix(PREFIX).decodeBase64()?.utf8() ?: return null)
        val client = json.getString("client").takeIf(SpotifyPkce::validClientId) ?: return null
        val refresh = json.getString("refresh").takeIf { it.isNotBlank() } ?: return null
        SpotifyGrant(client, refresh, scopes(json.getString("scopes")))
      }.getOrNull()
    }

    fun scopes(value: String) = value.split(' ').filter { it.isNotBlank() }.toSet()
  }
}

internal class SpotifyAccess(val value: String, val expiresAt: Long, val scopes: Set<String>) {
  companion object {
    fun read(response: JSONObject, fallbackScopes: Set<String>, now: Long): SpotifyAccess {
      val token = response.optString("access_token").takeIf { !response.isNull("access_token") && it.isNotBlank() && it.none(Char::isWhitespace) }
      val expires = response.getLong("expires_in").takeIf { it > 0 }
      if (token == null || expires == null || !response.optString("token_type").equals("Bearer", true))
        throw org.json.JSONException("Invalid token response")
      val scopes = if (response.has("scope")) SpotifyGrant.scopes(response.getString("scope")) else fallbackScopes
      return SpotifyAccess(token, now + expires.coerceAtMost(86_400) * 1_000, scopes)
    }
  }
}

/** Serializes refreshes, and checks the same grant is still installed before using or saving a result. */
internal class SpotifyTokens(
  private val read: () -> Pair<SpotifyGrant?, Boolean>,
  private val save: (SpotifyGrant) -> Unit,
  private val clock: () -> Long,
  private val api: SpotifyWebApi,
) {
  private val lock = Any()
  private val renewal = Mutex()
  private var epoch = 0L
  private var access: SpotifyAccess? = null

  fun credentials(): Pair<SpotifyGrant?, Boolean> = synchronized(lock) { read() }

  fun replace(write: () -> Unit) = synchronized(lock) {
    write()
    epoch++
    access = null
  }

  class Session internal constructor(internal val epoch: Long)

  fun session(attempt: SpotifyAttempt): Session = synchronized(lock) {
    val (grant, stored) = read()
    attempt.auth = if (grant != null) "stored" else if (stored) "unreadable" else "missing"
    Session(epoch)
  }

  fun check(session: Session) = synchronized(lock) {
    if (epoch != session.epoch) throw CancellationException("Spotify authorization changed")
  }

  suspend fun token(session: Session, attempt: SpotifyAttempt, force: Boolean = false, rejected: SpotifyAccess? = null): SpotifyAccess =
    attempt.measure(SpotifyStage.AUTH) {
      renewal.withLock {
        val grant = synchronized(lock) {
          check(session)
          val cached = access
          if (cached != null && !force && cached !== rejected && cached.expiresAt > clock() + 30_000) {
            attempt.auth = "cached"
            return@withLock cached
          }
          if (cached === rejected) access = null
          val (value, stored) = read()
          value ?: throw SpotifyApiException(SpotifyFailure(
            if (stored) SpotifyProblem.EXPIRED else SpotifyProblem.UNLINKED, SpotifyStage.AUTH))
        }
        val reply = api.exchange(attempt, mapOf("grant_type" to "refresh_token", "refresh_token" to grant.refresh, "client_id" to grant.client))
        val next = SpotifyAccess.read(reply, grant.scopes, clock())
        val refresh = reply.optString("refresh_token").takeIf { !reply.isNull("refresh_token") && it.isNotBlank() } ?: grant.refresh
        currentCoroutineContext().ensureActive()
        synchronized(lock) {
          check(session)
          if (refresh != grant.refresh || next.scopes != grant.scopes)
            save(SpotifyGrant(grant.client, refresh, next.scopes))
          access = next
        }
        attempt.auth = "renewed"
        next
      }
    }
}

internal data class SpotifyConnectionCheck(
  val configured: Boolean,
  val stored: Boolean,
  val renewed: Boolean = false,
  val catalog: Boolean = false,
  val api: Boolean = false,
  val readPlayback: Boolean? = null,
  val modifyPlayback: Boolean? = null,
  val device: SpotifyDeviceStatus? = null,
  val error: SpotifyFailure? = null,
  val catalogError: SpotifyFailure? = null,
) {
  fun json(): JSONObject = JSONObject().put("state", state).put("client_id_configured", configured)
    .put("authorization_stored", stored).put("token_renewed", renewed).put("api_operational", api)
    .put("catalog_operational", catalog)
    .put("player_read_granted", readPlayback).put("player_modify_granted", modifyPlayback).put("device", device?.name)
    .put("catalog_error", catalogError?.json())

  val state: String get() = when {
    error?.problem == SpotifyProblem.EXPIRED -> "Autorización vencida"
    !api && error?.problem in setOf(SpotifyProblem.DENIED, SpotifyProblem.CLIENT, SpotifyProblem.PREMIUM) -> "Acceso rechazado"
    !configured || !stored -> "Sin configurar"
    error != null || readPlayback == false || modifyPlayback == false ||
      (device != null && device !in setOf(SpotifyDeviceStatus.AVAILABLE, SpotifyDeviceStatus.READY)) -> "Conexión degradada"
    catalog -> "API operativa"
    renewed -> "Autenticado"
    else -> "Autorización guardada"
  }
}

/**
 * Lo que la resolución de nombres de música (1.54.0) necesita fuera de lo puro: el catálogo personal y los alias
 * guardados, aprender un alias, anotar el rastro en el Centro de salud y preguntar «¿Cuál?» en el panel. Sin nada de
 * eso (pruebas, cuenta sin catálogo), todo sigue como antes.
 */
internal interface SpotifyMusicMemory {
  fun catalog(): MusicCatalog = MusicCatalog.EMPTY
  fun aliases(): List<MusicAlias> = emptyList()
  fun learn(alias: MusicAlias) {}
  fun forget(heard: String) {}
  fun trace(trace: MusicTrace) {}
  /** El índice elegido entre [options], o null si nadie eligió a tiempo. */
  suspend fun choose(options: List<MusicCandidate>): Int? = null

  companion object {
    val NONE = object : SpotifyMusicMemory {}
  }
}

/** Runs the same token, catalog and player paths for both real commands and on-demand diagnostics. */
internal class SpotifyService(
  private val api: SpotifyWebApi,
  private val tokens: SpotifyTokens,
  private val memory: SpotifyMusicMemory = SpotifyMusicMemory.NONE,
  /** Monotonic milliseconds: every wait and budget of a request is measured on it. */
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  private val sleep: suspend (Long) -> Unit = { delay(it) },
  private val record: (SpotifyAttempt) -> Unit,
) {
  private companion object {
    /** However often Android signals, Spotify Connect is read at most this often. */
    const val MIN_POLL_MILLIS = 400L
  }

  suspend fun diagnose(configured: Boolean, stored: Boolean): SpotifyConnectionCheck {
    var check = SpotifyConnectionCheck(configured, stored)
    val attempt = SpotifyAttempt("connection_test")
    val session = tokens.session(attempt)
    try {
      if (!configured) fail(SpotifyProblem.UNCONFIGURED, SpotifyStage.AUTH)
      val token = tokens.token(session, attempt, force = true)
      check = check.copy(renewed = true, readPlayback = SpotifyPkce.READ_PLAYBACK in token.scopes,
        modifyPlayback = SpotifyPkce.MODIFY_PLAYBACK in token.scopes)
      val active = Authorized(session, attempt, token)
      try {
        attempt.measure(SpotifyStage.CATALOG) {
          catalog(active, "https://api.spotify.com/v1/search?q=Spotify&type=track&limit=1".toHttpUrl())
            .getJSONObject("tracks").getJSONArray("items")
        }
        check = check.copy(catalog = true, api = true)
      } catch (e: SpotifyApiException) {
        if (e.failure.problem !in setOf(SpotifyProblem.DENIED, SpotifyProblem.REQUEST, SpotifyProblem.RESPONSE)) throw e
        check = check.copy(catalogError = e.failure)
        attempt.failure = e.failure
      }
      val scopes = active.token.scopes
      check = check.copy(readPlayback = SpotifyPkce.READ_PLAYBACK in scopes, modifyPlayback = SpotifyPkce.MODIFY_PLAYBACK in scopes)
      if (check.readPlayback == true) {
        val devices = attempt.measure(SpotifyStage.DEVICES) { devices(active, SpotifyStage.DEVICES) }
        val availability = when {
          devices.count(SpotifyDevice::active) > 1 || selectDevice(devices, play = true) == null &&
            devices.count(::canControl) > 1 -> SpotifyDeviceStatus.AMBIGUOUS
          else -> spotifyDeviceStatus(selectDevice(devices, play = true))
        }
        check = check.copy(api = true, device = availability)
      }
      attempt.result = if (attempt.failure == null) "checked" else "failed"
      check = check.copy(error = attempt.failure)
      return check
    } catch (e: CancellationException) {
      attempt.result = "cancelled"
      throw e
    } catch (e: SpotifyApiException) {
      attempt.failure = e.failure
      attempt.result = "failed"
      return check.copy(error = e.failure)
    } finally {
      attempt.connection = check.copy(error = attempt.failure)
      record(attempt)
    }
  }

  /** The old contract: a launcher that returns whether Android accepted opening Spotify. */
  suspend fun execute(command: PhoneCommand, launchPlayer: suspend () -> Boolean): Observation =
    execute(command, SpotifyPlayerHost.of(launchPlayer))

  /**
   * One request, from the order to the confirmed playback (1.56.0, Spotify Playback Reliability). Permissions first;
   * then the music resolution and, beside it, a look at Spotify Connect (no visible effect); a player: the active one,
   * the device that is this phone, or Spotify opened here and waited for with growing pauses inside a bounded budget
   * ([SpotifyTiming]); one write; at most one recovery when Spotify refused it for want of a player, never when the
   * write may have been taken; and a check that ends as soon as the content is confirmed. The resolved content is the
   * one played at every step: a recovery never searches again. A newer media order cancels all of it
   * ([MediaPlaybackGate]).
   */
  suspend fun execute(command: PhoneCommand, host: SpotifyPlayerHost = SpotifyPlayerHost.NONE): Observation {
    val music = command as? PhoneCommand.MusicSearch
    val play = music != null || (command as? PhoneCommand.Media)?.operation == MediaOp.PLAY
    val attempt = SpotifyAttempt(if (music != null) "play" else if (play) "resume" else "pause")
    attempt.reach(SpotifyPhase.INTERPRETED)
    val session = tokens.session(attempt)
    val run = Run(attempt, host, play)
    var item: SpotifyLink? = null
    try {
      val active = Authorized(session, attempt, tokens.token(session, attempt))
      // Before anything visible: no search, no «¿Cuál?» and no Spotify opened for a request that cannot play.
      requireScopes(active.token)
      var probe: Listing? = null
      if (music != null) {
        val (resolved, early) = coroutineScope {
          val look = if (play) async { probeDevices(active) } else null
          val resolved = resolve(active, music, run)
          resolved to look?.await()
        }
        item = resolved
        probe = early
        attempt.resolvedMs = run.since()
        attempt.reach(SpotifyPhase.CONTENT)
      }
      val budget = SpotifyBudget(clock, SpotifyTiming.PLAYBACK_MILLIS)
      attempt.reach(SpotifyPhase.PREPARING)
      var device = findDevice(active, run, probe, budget)
      val content = item?.title?.takeIf { it.isNotBlank() }?.let { title ->
        " «$title»" + item.artist?.takeIf { it.isNotBlank() }?.let { " de $it" }.orEmpty()
      }.orEmpty()
      val already = if (device.active) attempt.measure(SpotifyStage.DEVICES) {
        spotifyPlaybackMatches(player(active, SpotifyStage.DEVICES), device, item, play)
      } else false
      if (already) {
        attempt.result = "already"
        attempt.verification = "confirmed"
        attempt.reach(SpotifyPhase.RESULT)
        if (music != null) SpotifyRetryMemory.clear()
        return Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.ALREADY,
          detail = if (play) "Ya está sonando$content en Spotify." else "Spotify ya estaba en pausa.")
      }
      var fresh = attempt.startup == "cold"
      var recovered = false
      var written = false
      while (!written) {
        val writesBefore = attempt.writes
        try {
          device = sendPlayback(active, device, item, play, fresh)
          written = true
        } catch (e: SpotifyApiException) {
          val sent = attempt.writes > writesBefore
          val failure = e.failure
          // Timed out, cut or a server error after the write left: Spotify may have taken it. Read, never resend.
          if (sent && failure.stage == SpotifyStage.PLAY &&
            failure.problem in setOf(SpotifyProblem.TIMEOUT, SpotifyProblem.NETWORK, SpotifyProblem.SERVER)) {
            attempt.result = "possibly_sent"
            if (!verify(active, run, device, item, play, budget, cold = true)) throw e
            attempt.recovered("uncertain_write_confirmed")
            attempt.failure = null
            return confirmed(attempt, run, device, music, play, content)
          }
          // Refused for want of a player (an explicit 404), or the device left before the write: nothing was played.
          val refused = play && failure.stage == SpotifyStage.PLAY && failure.problem == SpotifyProblem.NO_DEVICE &&
            (!sent || failure.status == 404)
          // A recovery needs time to wait for the player and still write and check: never open Spotify to give up.
          if (!refused || recovered || !SpotifyTargets.phoneLike(device) ||
            budget.remaining() - SpotifyTiming.RESERVE_MILLIS < SpotifyTiming.MIN_RECOVERY_MILLIS) throw e
          recovered = true
          attempt.recovered(if (sent) "player_404" else "device_gone")
          run.progress(SpotifyProgress.RECOVERING)
          device = recoverPlayer(active, run, device, budget)
          // Something started playing while Insto waited (the user, another app): it is never interrupted.
          val now = attempt.measure(SpotifyStage.DEVICES) { player(active, SpotifyStage.DEVICES) }
          if (spotifyPlaybackMatches(now, device, item, play)) written = true
          else if (now?.optBoolean("is_playing") == true) fail(SpotifyProblem.SUPERSEDED, SpotifyStage.PLAY, attempt)
          fresh = true
        }
      }
      attempt.reach(SpotifyPhase.ACCEPTED)
      attempt.acceptedMs = run.since()
      attempt.result = "accepted"
      attempt.verification = "pending"
      val cold = attempt.startup == "cold" || recovered
      if (cold) run.progress(SpotifyProgress.PLAYING)
      if (!verify(active, run, device, item, play, budget, cold)) fail(SpotifyProblem.UNCONFIRMED, SpotifyStage.VERIFY, attempt)
      return confirmed(attempt, run, device, music, play, content)
    } catch (e: CancellationException) {
      attempt.result = "cancelled"
      attempt.failedPhase = attempt.phase
      throw e
    } catch (e: SpotifyApiException) {
      val accepted = attempt.result == "accepted"
      val uncertainWrite = attempt.result == "possibly_sent"
      attempt.failure = e.failure
      attempt.failedPhase = attempt.phase
      attempt.result = when { accepted -> "accepted"; uncertainWrite -> "possibly_sent"; else -> "failed" }
      if (accepted || uncertainWrite) attempt.verification = "unconfirmed"
      val detail = when {
        uncertainWrite -> "${SpotifyProblem.UNKNOWN_WRITE.label} ${e.failure.description()}"
        accepted && e.failure.problem != SpotifyProblem.UNCONFIRMED ->
          "${SpotifyProblem.UNCONFIRMED.label} ${e.failure.description()}"
        else -> e.failure.description()
      }
      // «Reintentar» plays the same content without searching again (nothing was played this time).
      val resolved = item
      if (music != null && resolved != null && !accepted && !uncertainWrite && e.failure.problem.canRetry)
        SpotifyRetryMemory.remember(music, resolved)
      return Observation(if (accepted || uncertainWrite) OutcomeVerdict.NOT_OBSERVABLE else OutcomeVerdict.NOT_ACHIEVED,
        detail = detail)
    } finally {
      record(attempt)
    }
  }

  private fun confirmed(attempt: SpotifyAttempt, run: Run, device: SpotifyDevice, music: PhoneCommand.MusicSearch?,
    play: Boolean, content: String): Observation {
    attempt.verification = "confirmed"
    attempt.result = "confirmed"
    attempt.reach(SpotifyPhase.RESULT)
    // The device that appeared because Insto opened Spotify, and then played: this phone's player, for a few hours.
    if (play && device.id == run.appeared) SpotifyDeviceHint.learn(device.id)
    if (music != null) SpotifyRetryMemory.clear()
    return Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.CAUSED,
      detail = when { !play -> "Spotify en pausa."; music == null -> "Spotify reanudó la reproducción."; else -> "Reproduciendo$content en Spotify." })
  }

  /** What one request knows beyond its attempt: the host, this phone's evidence and whether it opened Spotify. */
  private inner class Run(val attempt: SpotifyAttempt, val host: SpotifyPlayerHost, val play: Boolean) {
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

  private class Listing(val devices: List<SpotifyDevice>, val at: Long)

  /**
   * Spotify Connect's devices, read while the music is resolved: a plain read with no visible effect, on its own
   * attempt (the request's fields are not shared between the two). Null when it failed: the device step reads again.
   */
  private suspend fun probeDevices(active: Authorized): Listing? {
    val probe = SpotifyAttempt("probe")
    val start = clock()
    return try {
      val fork = active.fork(probe)
      Listing(probe.measure(SpotifyStage.DEVICES) { devices(fork, SpotifyStage.DEVICES) }, clock())
    } catch (e: CancellationException) {
      throw e
    } catch (_: Exception) {
      null
    } finally {
      active.attempt.absorbProbe(probe, clock() - start)
    }
  }

  private suspend fun player(active: Authorized, stage: SpotifyStage): JSONObject? =
    active.request { api.get(active.attempt, stage, it.value, "v1/me/player") }

  /**
   * The check after the write: reads the player at growing intervals until it plays what was asked on the device it
   * was sent to, or the window ends (longer after a cold start, never past the request's budget but always one read).
   * Accepted-but-not-playing yet is loading, not a failure; another device playing it is noted, not confirmed.
   */
  private suspend fun verify(active: Authorized, run: Run, device: SpotifyDevice, item: SpotifyLink?, play: Boolean,
    budget: SpotifyBudget, cold: Boolean): Boolean {
    val attempt = active.attempt
    return attempt.measure(SpotifyStage.VERIFY) {
      val window = if (cold) SpotifyTiming.VERIFY_COLD_MILLIS else SpotifyTiming.VERIFY_WARM_MILLIS
      val until = minOf(clock() + window, maxOf(budget.deadline, clock() + SpotifyTiming.SETTLE_MILLIS))
      val signals = Channel<Unit>(Channel.CONFLATED)
      val handle = if (play) runCatching { run.host.watch { signals.trySend(Unit) } }.getOrNull() else null
      var confirmed = false
      try {
        var index = 0
        while (true) {
          pause(minOf(SpotifyTiming.verifyPause(index++), (until - clock()).coerceAtLeast(0)), signals.takeIf { handle != null })
          val state = try {
            player(active, SpotifyStage.VERIFY)
          } catch (e: SpotifyApiException) {
            // A read that failed is not a rejection: keep reading within the window. A rate limit or a revoked
            // authorization ends it.
            if (e.failure.problem in setOf(SpotifyProblem.RATE, SpotifyProblem.EXPIRED, SpotifyProblem.DENIED)) throw e
            null
          }
          val seen = state?.optJSONObject("device")?.optString("id")
          if (seen == device.id && state?.optBoolean("is_playing") == play) attempt.reach(SpotifyPhase.STARTED)
          if (spotifyPlaybackMatches(state, device, item, play)) {
            attempt.reach(SpotifyPhase.CONFIRMED)
            attempt.confirmedMs = run.since()
            confirmed = true
            break
          }
          if (seen != null && seen != device.id && spotifyPlaybackMatches(state, SpotifyDevice(seen, true, false), item, play))
            attempt.deviceChanged = true
          if (clock() >= until) break
        }
      } finally {
        runCatching { handle?.close() }
        signals.close()
      }
      confirmed
    }
  }

  /** Waits [millis], or until Android signals a change in Spotify's session (then at least [MIN_POLL_MILLIS]). */
  private suspend fun pause(millis: Long, signals: Channel<Unit>?) {
    if (millis <= 0) return
    if (signals == null) {
      sleep(millis)
      return
    }
    val start = clock()
    withTimeoutOrNull(millis) { signals.receive() }
    val waited = clock() - start
    if (waited < minOf(millis, MIN_POLL_MILLIS)) sleep(minOf(millis, MIN_POLL_MILLIS) - waited)
  }

  /**
   * 1.54.0: alias y catálogo personal ([MusicNameResolver]), la búsqueda tolerante ([SpotifyLookup]) y, si la mejor
   * opción es una duda, «¿Cuál?» en el panel ([SpotifyMusicMemory.choose]) fuera del tiempo de la búsqueda. Lo que se
   * eligió tocando se guarda como alias; también lo que llega después de una corrección ([MusicLearning]).
   */
  private suspend fun resolve(active: Authorized, music: PhoneCommand.MusicSearch, run: Run): SpotifyLink {
    val attempt = active.attempt
    val heard = MusicNameResolver.heardName(music)
    // «No era esto» y el mismo nombre otra vez: no se repite lo que sonó; ni el alias que lo eligió ni la duda en silencio.
    val rejected = MusicLearning.rejected(heard)
    if (rejected != null) runCatching { memory.forget(heard) }
    // 1.56.0: «Reintentar» (o la misma frase) después de un pedido que no pudo sonar: exactamente el mismo contenido.
    val retry = if (rejected == null) SpotifyRetryMemory.take(music) else null.also { SpotifyRetryMemory.clear() }
    if (retry != null) {
      runCatching { memory.trace(MusicTrace(MusicRequestText.what(music)).apply { decision = "reintento"; score = 1.0; chosen = retry }) }
      MusicLearning.played(heard, retry.uri)
      return retry
    }
    val catalog = runCatching { memory.catalog() }.getOrDefault(MusicCatalog.EMPTY)
    val aliases = runCatching { memory.aliases() }.getOrDefault(emptyList())
      .let { list -> if (rejected != null) MusicAliases.remove(list, heard) else list }
    val resolution = MusicNameResolver.resolve(music, catalog, aliases)
    val trace = MusicTrace(MusicRequestText.what(music)).apply { corrections = resolution.corrections }
    try {
      val chosen: SpotifyLink = resolution.direct?.also {
        trace.decision = "alias"
        trace.score = 1.0
      } ?: run {
        run.progress(SpotifyProgress.SEARCHING)
        val lookup = attempt.measure(SpotifyStage.CATALOG) {
          val search = SpotifyLookup(SpotifyPkce.PLAYLISTS in active.token.scopes, catalog) { catalog(active, it) }
          var found = search.lookup(resolution.command)
          // La sugerencia del catálogo que quedó en duda se busca también y nunca gana en silencio.
          resolution.doubt?.let { alternative ->
            found += MusicLookup(search.lookup(alternative).ranked.map {
              it.copy(score = minOf(it.score * resolution.doubtScore, MusicThresholds.SILENT - 0.01), exact = false,
                similarity = minOf(it.similarity * resolution.doubtScore, MusicThresholds.SILENT - 0.01))
            })
          }
          found
        }
        suspend fun ask(options: List<MusicCandidate>): SpotifyLink {
          val index = attempt.measure(SpotifyStage.CHOICE) { runCatching { memory.choose(options) }.getOrNull() }
          val picked = options[index?.takeIf { it in options.indices } ?: 0]
          trace.score = picked.similarity
          if (index != null) {
            trace.decision = "elegido"
            runCatching { memory.learn(MusicAlias(heard, picked.link.title.orEmpty(), picked.link.uri, picked.link.artist, System.currentTimeMillis())) }
          } else trace.decision = "duda sin respuesta"
          return picked.link
        }
        if (rejected != null) {
          // Lo que sonó la vez anterior no vuelve a ofrecerse; las demás opciones, siempre a elegir.
          val others = MusicChoicePolicy.options(lookup.ranked.filter { it.link.uri != rejected })
          when {
            others.size >= 2 -> return@run ask(others)
            others.size == 1 -> {
              trace.decision = "otra opción"
              trace.score = others.single().similarity
              return@run others.single().link
            }
          }
        }
        when (val decision = MusicChoicePolicy.decide(lookup.ranked)) {
          is MusicChoicePolicy.Decision.Play -> {
            trace.decision = if (resolution.corrections.isEmpty()) "reproducir" else "corregido"
            trace.score = decision.candidate.similarity
            decision.candidate.link
          }
          is MusicChoicePolicy.Decision.Ask -> ask(decision.options)
          MusicChoicePolicy.Decision.Undecided -> {
            // Nada se parece lo suficiente: con varias opciones algo parecidas, se pregunta en vez de adivinar.
            val options = MusicChoicePolicy.options(lookup.ranked)
            if (options.size >= 2) return@run ask(options)
            trace.decision = "comportamiento anterior"
            lookup.fallback ?: run {
              trace.decision = "sin resultado"
              fail(SpotifyProblem.NOT_FOUND, SpotifyStage.CATALOG, attempt)
            }
          }
        }
      }
      trace.chosen = chosen
      MusicLearning.played(heard, chosen.uri)
      // «No, mejor …» o la frase oída corregida: lo que se había oído pasa a nombrar lo que se eligió ahora.
      MusicLearning.take(heard)?.let { before ->
        runCatching { memory.learn(MusicAlias(before, chosen.title.orEmpty(), chosen.uri, chosen.artist, System.currentTimeMillis())) }
      }
      return chosen
    } finally {
      runCatching { memory.trace(trace) }
    }
  }

  /**
   * 1.54.0: el catálogo musical personal, en segundo plano ([MusicCatalogRefresh]). Null sin los permisos, o si Spotify
   * no respondió (un 429 deja el enfriamiento de [SpotifyWebApi] puesto y no se insiste).
   */
  suspend fun refreshCatalog(now: Long): MusicCatalog? {
    val attempt = SpotifyAttempt("catalog_refresh")
    val session = tokens.session(attempt)
    var fetched = false
    try {
      val token = tokens.token(session, attempt)
      if (!token.scopes.containsAll(SpotifyPkce.CATALOG_SCOPES)) return null
      fetched = true
      val active = Authorized(session, attempt, token)
      val base = "https://api.spotify.com/v1/".toHttpUrl()
      suspend fun get(path: String, vararg query: Pair<String, String>): JSONObject = attempt.measure(SpotifyStage.CATALOG) {
        catalog(active, base.newBuilder().addPathSegments(path).apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build())
      }
      val builder = MusicCatalogBuilder()
        .topArtists(get("me/top/artists", "time_range" to "short_term", "limit" to "50"), 3.0)
        .topArtists(get("me/top/artists", "time_range" to "medium_term", "limit" to "50"), 2.0)
        .followed(get("me/following", "type" to "artist", "limit" to "50"))
        .recent(get("me/player/recently-played", "limit" to "50"))
        .savedAlbums(get("me/albums", "limit" to "50"))
      if (SpotifyPkce.PLAYLISTS in active.token.scopes) builder.playlists(get("me/playlists", "limit" to "50"))
      attempt.result = "refreshed"
      return builder.build(now)
    } catch (e: CancellationException) {
      attempt.result = "cancelled"
      throw e
    } catch (e: SpotifyApiException) {
      attempt.failure = e.failure
      attempt.result = "failed"
      fetched = true
      return null
    } finally {
      if (fetched) record(attempt)
    }
  }

  private fun requireScopes(token: SpotifyAccess) {
    if (SpotifyPkce.MODIFY_PLAYBACK !in token.scopes || SpotifyPkce.READ_PLAYBACK !in token.scopes)
      fail(SpotifyProblem.SCOPES, SpotifyStage.AUTH)
  }

  /**
   * The player for this request, before anything is opened: the active device (the user's choice, even a remote one),
   * else the device that is this phone ([SpotifyTargets.choose]). Without one, Spotify is opened here and waited for.
   */
  private suspend fun findDevice(active: Authorized, run: Run, probe: Listing?, budget: SpotifyBudget): SpotifyDevice {
    val attempt = active.attempt
    val first = probe?.takeIf { clock() - it.at <= SpotifyTiming.PROBE_FRESH_MILLIS }?.devices
      ?: attempt.measure(SpotifyStage.DEVICES) { devices(active, SpotifyStage.DEVICES) }
    return when (val choice = SpotifyTargets.choose(first, run.play, run::evidence)) {
      is SpotifyTargets.Choice.Use -> choice.device.also { attempt.startup = if (it.active) "warm" else "inactive" }
      is SpotifyTargets.Choice.Restricted -> fail(SpotifyProblem.RESTRICTED, SpotifyStage.DEVICES, attempt)
      SpotifyTargets.Choice.Ambiguous -> fail(SpotifyProblem.AMBIGUOUS_DEVICE, SpotifyStage.DEVICES, attempt)
      is SpotifyTargets.Choice.Launch -> {
        if (!run.play) unavailable(first, SpotifyStage.DEVICES, attempt)
        attempt.startup = "cold"
        startPlayer(active, run, first, budget)
      }
    }
  }

  /**
   * Opens Spotify (once per request) and waits for its player; [before] is what Spotify Connect listed before. Android
   * accepting the launch only starts the wait: a player counts once Spotify Connect announces it.
   */
  private suspend fun startPlayer(active: Authorized, run: Run, before: List<SpotifyDevice>, budget: SpotifyBudget,
    trusted: Set<String> = emptySet()): SpotifyDevice {
    val attempt = active.attempt
    return attempt.measure(SpotifyStage.START_DEVICE) {
      currentCoroutineContext().ensureActive()
      run.progress(SpotifyProgress.PREPARING)
      val outcome = try {
        run.host.launch()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        SpotifyLaunch.REFUSED
      }
      attempt.launch = outcome.code
      attempt.launchMs = run.since()
      if (outcome != SpotifyLaunch.STARTED) {
        attempt.playerLaunch = "unavailable"
        val others = before.filter(SpotifyTargets::canControl).distinctBy(SpotifyDevice::id)
        fail(when {
          others.size > 1 || before.count(SpotifyDevice::active) > 1 -> SpotifyProblem.AMBIGUOUS_DEVICE
          others.size == 1 && !SpotifyTargets.phoneLike(others.single()) -> SpotifyProblem.OTHER_DEVICE
          else -> outcome.problem
        }, SpotifyStage.START_DEVICE, attempt)
      }
      run.launchedAt = clock()
      attempt.playerLaunch = "requested"
      attempt.reach(SpotifyPhase.LAUNCH_REQUESTED)
      val limit = minOf(SpotifyTiming.STARTUP_MILLIS, budget.remaining() - SpotifyTiming.RESERVE_MILLIS)
      waitForPlayer(active, run, before, trusted, limit, recovering = false)
    }
  }

  /**
   * After a write refused for want of a player: Spotify is opened if this request has not opened it yet (an old
   * registration of the phone, the app not running); otherwise its player is waited for again. The device it failed
   * on counts as known: it is used again only after [SpotifyTiming.SETTLE_MILLIS].
   */
  private suspend fun recoverPlayer(active: Authorized, run: Run, failed: SpotifyDevice, budget: SpotifyBudget): SpotifyDevice {
    val attempt = active.attempt
    val current = attempt.measure(SpotifyStage.DEVICES) { devices(active, SpotifyStage.DEVICES) }
    if (run.launchedAt == null) return startPlayer(active, run, current + failed, budget, trusted = setOf(failed.id))
    return attempt.measure(SpotifyStage.START_DEVICE) {
      val limit = minOf(SpotifyTiming.RECOVERY_MILLIS, budget.remaining() - SpotifyTiming.RESERVE_MILLIS)
      waitForPlayer(active, run, current + failed, setOf(failed.id), limit, recovering = true)
    }
  }

  /**
   * Looks for this phone's player with growing pauses ([SpotifyTiming.startupPause]), earlier when Android reports a
   * change in Spotify's session, until [limitMillis] on the service's clock (HTTP time included). Never takes over a
   * device that became active elsewhere meanwhile ([SpotifyTargets.afterLaunch]).
   */
  private suspend fun waitForPlayer(active: Authorized, run: Run, known: List<SpotifyDevice>, trusted: Set<String>,
    limitMillis: Long, recovering: Boolean): SpotifyDevice {
    val attempt = active.attempt
    val knownIds = known.map(SpotifyDevice::id).toSet()
    val from = clock()
    val deadline = from + limitMillis.coerceAtLeast(0)
    val signals = Channel<Unit>(Channel.CONFLATED)
    val handle = runCatching { run.host.watch { signals.trySend(Unit) } }.getOrNull()
    var latest = known
    var ambiguous = false
    try {
      var index = 0
      while (clock() < deadline) {
        pause(minOf(SpotifyTiming.startupPause(index++), deadline - clock()), signals.takeIf { handle != null })
        if (!recovering && clock() - from >= SpotifyTiming.WAITING_NOTICE_MILLIS) run.progress(SpotifyProgress.WAITING)
        latest = try {
          devices(active, SpotifyStage.START_DEVICE)
        } catch (e: SpotifyApiException) {
          // A read that failed while Spotify starts is not the end: the next look decides, within the same limit.
          if (e.failure.problem !in setOf(SpotifyProblem.TIMEOUT, SpotifyProblem.NETWORK, SpotifyProblem.SERVER)) throw e
          attempt.recovered("devices_${e.failure.problem.name.lowercase()}")
          continue
        } finally {
          attempt.devicePolls++
        }
        val settled = clock() - from >= SpotifyTiming.SETTLE_MILLIS
        val choice = SpotifyTargets.afterLaunch(latest, knownIds, trusted, settled, run::evidence)
        ambiguous = choice == SpotifyTargets.Choice.Ambiguous
        when (choice) {
          is SpotifyTargets.Choice.Use -> {
            if (choice.device.id !in knownIds) run.appeared = choice.device.id
            attempt.deviceMs = clock() - (run.launchedAt ?: from)
            attempt.playerLaunch = "device_available"
            attempt.reach(SpotifyPhase.DEVICE_AVAILABLE)
            return choice.device
          }
          is SpotifyTargets.Choice.Restricted -> fail(SpotifyProblem.RESTRICTED, SpotifyStage.START_DEVICE, attempt)
          else -> Unit
        }
      }
    } finally {
      runCatching { handle?.close() }
      signals.close()
    }
    attempt.playerLaunch = "no_device"
    fail(if (ambiguous) SpotifyProblem.AMBIGUOUS_DEVICE else SpotifyProblem.NO_DEVICE, SpotifyStage.START_DEVICE, attempt)
  }

  /**
   * The one write. An idle device chosen before is checked again first (an active device that appeared meanwhile takes
   * priority); one just announced by Spotify Connect ([fresh]) is not read twice.
   */
  private suspend fun sendPlayback(
    active: Authorized, chosen: SpotifyDevice, item: SpotifyLink?, play: Boolean, fresh: Boolean,
  ): SpotifyDevice = active.attempt.measure(SpotifyStage.PLAY) {
    val attempt = active.attempt
    val target = if (chosen.active || fresh) chosen else {
      val current = devices(active, SpotifyStage.PLAY)
      val actives = current.filter(SpotifyDevice::active)
      val next = when {
        actives.size > 1 -> unavailable(current, SpotifyStage.PLAY, attempt)
        actives.size == 1 -> actives.single()
        // The device left Spotify Connect before the write: nothing was sent ([execute] may recover).
        else -> current.firstOrNull { it.id == chosen.id } ?: fail(SpotifyProblem.NO_DEVICE, SpotifyStage.PLAY, attempt)
      }
      if (next.id != chosen.id) attempt.deviceChanged = true
      next
    }
    if (!SpotifyTargets.canControl(target)) fail(SpotifyProblem.RESTRICTED, SpotifyStage.PLAY, attempt)
    active.request {
      requireScopes(it)
      attempt.writes++
      attempt.reach(SpotifyPhase.SENT)
      api.playback(attempt, it.value, item, play, target.id.takeUnless { target.active })
    }
    target
  }

  private fun canControl(device: SpotifyDevice) = SpotifyTargets.canControl(device)

  /** For the on-demand check only: the device a request would use without opening anything. */
  private fun selectDevice(devices: List<SpotifyDevice>, play: Boolean): SpotifyDevice? {
    val active = devices.filter(SpotifyDevice::active)
    if (active.isNotEmpty()) return active.singleOrNull()
    return if (play) devices.filter(::canControl).distinctBy(SpotifyDevice::id).singleOrNull() else null
  }

  private fun unavailable(devices: List<SpotifyDevice>, stage: SpotifyStage, attempt: SpotifyAttempt): Nothing {
    val problem = if (devices.count(SpotifyDevice::active) > 1 || devices.count(::canControl) > 1)
      SpotifyProblem.AMBIGUOUS_DEVICE else SpotifyProblem.NO_DEVICE
    fail(problem, stage, attempt)
  }

  private suspend fun devices(active: Authorized, stage: SpotifyStage): List<SpotifyDevice> = active.request { token ->
    val found = api.get(active.attempt, stage, token.value, "v1/me/player/devices")?.getJSONArray("devices")
      ?: fail(SpotifyProblem.RESPONSE, stage, active.attempt)
    (0 until found.length()).map { SpotifyDevice.read(found.getJSONObject(it)) }
  }

  private suspend fun catalog(active: Authorized, url: HttpUrl) = active.request { api.catalog(active.attempt, it.value, url) }

  private inner class Authorized(val session: SpotifyTokens.Session, val attempt: SpotifyAttempt, @Volatile var token: SpotifyAccess) {
    /** The same authorization for a branch that runs beside this one, with its own attempt. Renewals stay serialized. */
    fun fork(other: SpotifyAttempt) = Authorized(session, other, token)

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

  private fun fail(problem: SpotifyProblem, stage: SpotifyStage, attempt: SpotifyAttempt? = null): Nothing =
    throw SpotifyApiException(SpotifyFailure(problem, stage, attempt?.endpoint, attempt?.http))
}

/** Android storage adapter. The legacy preference is read until a successful refresh or authorization upgrades it. */
internal class SpotifyAccount(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences("spotify", Context.MODE_PRIVATE)
  private val keys = GroqKeyStore(app, "spotify")
  private val diagnostics = SpotifyDiagnostics(app)
  private val tokens = synchronized(Companion) {
    sharedTokens ?: SpotifyTokens(::read, ::save, SystemClock::elapsedRealtime, api).also { sharedTokens = it }
  }
  private val music = object : SpotifyMusicMemory {
    override fun catalog() = MusicCatalogStore(app).read()
    override fun aliases() = MusicAliasStore(app).read()
    override fun learn(alias: MusicAlias) { MusicAliasStore(app).learn(alias) }
    override fun forget(heard: String) { MusicAliasStore(app).remove(heard) }
    override fun trace(trace: MusicTrace) = diagnostics.music(trace.json())
    override suspend fun choose(options: List<MusicCandidate>): Int? =
      MusicChoices.ask(options.map { MusicChoices.Option(it.link.title.orEmpty(), it.link.artist) })
  }
  private val service = SpotifyService(api, tokens, music, record = ::record)

  private fun read(): Pair<SpotifyGrant?, Boolean> {
    val stored = keys.read()
    return stored.valueOrNull()?.let { SpotifyGrant.decode(it, prefs.getString("client_id", null)) } to
      (stored.status != StoredKey.Status.MISSING)
  }

  private fun save(grant: SpotifyGrant) {
    keys.save(grant.encode())
  }

  fun clientId(): String? = tokens.credentials().first?.client ?: prefs.getString("client_id", null)?.takeIf(SpotifyPkce::validClientId)
  fun linked(): Boolean = tokens.credentials().first != null
  fun missingPlaybackScopes(): Boolean = tokens.credentials().first?.scopes?.let {
    SpotifyPkce.READ_PLAYBACK !in it || SpotifyPkce.MODIFY_PLAYBACK !in it
  } == true
  /** 1.54.0: una autorización anterior sin los permisos del catálogo musical; reproducir sigue igual. */
  fun missingCatalogScopes(): Boolean = tokens.credentials().first?.scopes?.containsAll(SpotifyPkce.CATALOG_SCOPES) == false
  fun hasUnreadableGrant(): Boolean = tokens.credentials().let { (grant, stored) -> stored && grant == null }

  fun connect(client: String, answer: JSONObject) {
    val scopes = SpotifyGrant.scopes(SpotifyPkce.SCOPES)
    val access = SpotifyAccess.read(answer, scopes, SystemClock.elapsedRealtime())
    if (SpotifyPkce.MODIFY_PLAYBACK !in access.scopes || SpotifyPkce.READ_PLAYBACK !in access.scopes)
      throw SpotifyApiException(SpotifyFailure(SpotifyProblem.SCOPES, SpotifyStage.AUTH))
    val refresh = answer.optString("refresh_token").takeIf { !answer.isNull("refresh_token") && it.isNotBlank() }
      ?: throw org.json.JSONException("Missing grant")
    tokens.replace {
      save(SpotifyGrant(client, refresh, access.scopes))
      prefs.edit().putString("client_id", client).apply()
      diagnostics.authorizationChanged()
    }
    MusicCatalogRefresh.request(app, force = true)
  }

  fun disconnect() = tokens.replace {
    keys.clear()
    diagnostics.authorizationChanged()
    runCatching { MusicCatalogStore(app).clear() }
  }
  fun record(attempt: SpotifyAttempt) = diagnostics.record(attempt)
  suspend fun execute(command: PhoneCommand, host: SpotifyPlayerHost): Observation =
    service.execute(command, host).also { if (command is PhoneCommand.MusicSearch) MusicCatalogRefresh.request(app) }
  suspend fun refreshCatalog(now: Long) = service.refreshCatalog(now)
  suspend fun diagnose() = service.diagnose(clientId() != null, tokens.credentials().second)

  companion object {
    val api = SpotifyWebApi()
    private var sharedTokens: SpotifyTokens? = null
  }
}
