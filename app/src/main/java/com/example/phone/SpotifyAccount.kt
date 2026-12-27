package com.example.phone

import android.content.Context
import android.os.SystemClock
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.encodeUtf8
import org.json.JSONArray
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
  /** Un alias confirmado: la persona eligió o corrigió. */
  fun learn(alias: MusicAlias) {}
  /** 1.57.0: una inferencia (la recuperación acertó sin preguntar); nunca pasa a confirmada sola. */
  fun infer(alias: MusicAlias) {}
  /** 1.57.0: lo que sonó para [heard] y la persona rechazó; los demás alias del nombre quedan. */
  fun reject(heard: String, link: SpotifyLink) {}
  /** 1.57.0: algo que la persona pidió y confirmó desde Insto, para el catálogo personal. */
  fun confirmed(link: SpotifyLink) {}
  fun settings(): MusicRecognitionSettings = MusicRecognitionSettings.DEFAULT
  /** 1.57.0: la segunda escucha del audio original de [command], si lo hay; null sin audio. */
  suspend fun rehear(command: PhoneCommand.MusicSearch, prompt: String, timeoutMillis: Long): MusicRehearing? = null
  /** 1.57.0: la resolución de [command] terminó; el audio prestado que quedó sin usar se borra. */
  fun release(command: PhoneCommand.MusicSearch) {}
  fun trace(trace: MusicTrace) {}
  /** El índice elegido entre [options], o null si nadie eligió a tiempo o tocó «Ninguna». */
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
  /** Players, the write and its check ([SpotifyPlayers]). */
  private val players = SpotifyPlayers(api, clock, sleep)
  /** The music of a request ([SpotifyMusicResolver]). */
  private val resolver = SpotifyMusicResolver(api, memory, clock)

  suspend fun diagnose(configured: Boolean, stored: Boolean): SpotifyConnectionCheck {
    var check = SpotifyConnectionCheck(configured, stored)
    val attempt = SpotifyAttempt("connection_test")
    val session = tokens.session(attempt)
    try {
      if (!configured) spotifyFail(SpotifyProblem.UNCONFIGURED, SpotifyStage.AUTH)
      val token = tokens.token(session, attempt, force = true)
      check = check.copy(renewed = true, readPlayback = SpotifyPkce.READ_PLAYBACK in token.scopes,
        modifyPlayback = SpotifyPkce.MODIFY_PLAYBACK in token.scopes)
      val active = SpotifyAuthorized(tokens, session, attempt, token)
      try {
        attempt.measure(SpotifyStage.CATALOG) {
          api.catalogFor(active, "https://api.spotify.com/v1/search?q=Spotify&type=track&limit=1".toHttpUrl())
            .getJSONObject("tracks").getJSONArray("items")
        }
        check = check.copy(catalog = true, api = true)
      } catch (e: SpotifyApiException) {
        if (e.failure.problem !in setOf(SpotifyProblem.DENIED, SpotifyProblem.REQUEST, SpotifyProblem.RESPONSE, SpotifyProblem.TOO_LARGE)) throw e
        check = check.copy(catalogError = e.failure)
        attempt.failure = e.failure
      }
      val scopes = active.token.scopes
      check = check.copy(readPlayback = SpotifyPkce.READ_PLAYBACK in scopes, modifyPlayback = SpotifyPkce.MODIFY_PLAYBACK in scopes)
      if (check.readPlayback == true) {
        val devices = attempt.measure(SpotifyStage.DEVICES) { players.devices(active, SpotifyStage.DEVICES) }
        val availability = when {
          devices.count(SpotifyDevice::active) > 1 || players.selectDevice(devices, play = true) == null &&
            devices.count(players::canControl) > 1 -> SpotifyDeviceStatus.AMBIGUOUS
          else -> spotifyDeviceStatus(players.selectDevice(devices, play = true))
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
    val run = SpotifyRun(attempt, host, play, clock)
    var item: SpotifyLink? = null
    try {
      val active = SpotifyAuthorized(tokens, session, attempt, tokens.token(session, attempt))
      // Before anything visible: no search, no «¿Cuál?» and no Spotify opened for a request that cannot play.
      players.requireScopes(active.token)
      var probe: SpotifyPlayers.Listing? = null
      if (music != null) {
        val (resolved, early) = coroutineScope {
          val look = if (play) async { players.probeDevices(active) } else null
          val resolved = resolver.resolve(active, music, run)
          resolved to look?.await()
        }
        item = resolved
        probe = early
        attempt.resolvedMs = run.since()
        attempt.reach(SpotifyPhase.CONTENT)
      }
      val budget = SpotifyBudget(clock, SpotifyTiming.PLAYBACK_MILLIS)
      attempt.reach(SpotifyPhase.PREPARING)
      var device = players.findDevice(active, run, probe, budget)
      val content = item?.title?.takeIf { it.isNotBlank() }?.let { title ->
        " «$title»" + item.artist?.takeIf { it.isNotBlank() }?.let { " de $it" }.orEmpty()
      }.orEmpty()
      val already = if (device.active) attempt.measure(SpotifyStage.DEVICES) {
        spotifyPlaybackMatches(players.player(active, SpotifyStage.DEVICES), device, item, play)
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
          device = players.sendPlayback(active, device, item, play, fresh)
          written = true
        } catch (e: SpotifyApiException) {
          val sent = attempt.writes > writesBefore
          val failure = e.failure
          // Timed out, cut or a server error after the write left: Spotify may have taken it. Read, never resend.
          if (sent && failure.stage == SpotifyStage.PLAY &&
            failure.problem in setOf(SpotifyProblem.TIMEOUT, SpotifyProblem.NETWORK, SpotifyProblem.SERVER)) {
            attempt.result = "possibly_sent"
            if (!players.verify(active, run, device, item, play, budget, cold = true)) throw e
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
          device = players.recoverPlayer(active, run, device, budget)
          // Something started playing while Insto waited (the user, another app): it is never interrupted.
          val now = attempt.measure(SpotifyStage.DEVICES) { players.player(active, SpotifyStage.DEVICES) }
          if (spotifyPlaybackMatches(now, device, item, play)) written = true
          else if (now?.optBoolean("is_playing") == true) spotifyFail(SpotifyProblem.SUPERSEDED, SpotifyStage.PLAY, attempt)
          fresh = true
        }
      }
      attempt.reach(SpotifyPhase.ACCEPTED)
      attempt.acceptedMs = run.since()
      attempt.result = "accepted"
      attempt.verification = "pending"
      val cold = attempt.startup == "cold" || recovered
      if (cold) run.progress(SpotifyProgress.PLAYING)
      if (!players.verify(active, run, device, item, play, budget, cold)) spotifyFail(SpotifyProblem.UNCONFIRMED, SpotifyStage.VERIFY, attempt)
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

  private fun confirmed(attempt: SpotifyAttempt, run: SpotifyRun, device: SpotifyDevice, music: PhoneCommand.MusicSearch?,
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

  /**
   * 1.54.0: el catálogo musical personal, en segundo plano ([MusicCatalogRefresh]). Null sin los permisos, o si Spotify
   * no respondió (un 429 deja el enfriamiento de [SpotifyWebApi] puesto y no se insiste).
   *
   * 1.57.0: cada fuente se pide y se degrada por separado. Una que Spotify rechaza (403, 404, una respuesta rara) no
   * corta las demás: lo suyo se conserva de [previous]. Un 429 corta el resto (el enfriamiento ya está puesto) y conserva
   * lo anterior de lo que faltó; una autorización vencida corta todo. Lo confirmado desde Insto siempre se conserva.
   * Con todas las fuentes fallidas, null: el catálogo anterior queda como estaba. [skipped] dice qué fuentes fallaron.
   *
   * 1.103.1: los álbumes guardados se piden por páginas (cada uno trae sus temas y 50 juntos pasan el tope de bytes) y
   * fallan aparte de los temas guardados. Una página que falla deja usar las anteriores.
   */
  suspend fun refreshCatalog(now: Long, previous: MusicCatalog = MusicCatalog.EMPTY,
    skipped: (Set<MusicCatalogEntry.Source>) -> Unit = {}): MusicCatalog? {
    val attempt = SpotifyAttempt("catalog_refresh")
    val session = tokens.session(attempt)
    var fetched = false
    try {
      val token = tokens.token(session, attempt)
      if (!token.scopes.containsAll(SpotifyPkce.CATALOG_SCOPES)) return null
      fetched = true
      val active = SpotifyAuthorized(tokens, session, attempt, token)
      val base = "https://api.spotify.com/v1/".toHttpUrl()
      val builder = MusicCatalogBuilder()
      val failed = mutableSetOf<MusicCatalogEntry.Source>()
      var ok = 0
      var limited = false
      suspend fun ask(path: String, vararg query: Pair<String, String>): JSONObject = attempt.measure(SpotifyStage.CATALOG) {
        api.catalogFor(active, base.newBuilder().addPathSegments(path).apply { query.forEach { (k, v) -> addQueryParameter(k, v) } }.build())
      }
      suspend fun guarded(kind: MusicCatalogEntry.Source, read: suspend () -> Unit) {
        if (limited) { failed += kind; return }
        try {
          read()
        } catch (e: CancellationException) {
          throw e
        } catch (e: SpotifyApiException) {
          if (e.failure.problem in setOf(SpotifyProblem.EXPIRED, SpotifyProblem.UNLINKED)) throw e
          if (e.failure.problem == SpotifyProblem.RATE) limited = true
          attempt.failure = e.failure
          failed += kind
        } catch (_: org.json.JSONException) {
          failed += kind
        }
      }
      suspend fun source(kind: MusicCatalogEntry.Source, path: String, vararg query: Pair<String, String>, use: (JSONObject) -> Unit) =
        guarded(kind) { use(ask(path, *query)); ok++ }
      suspend fun albums() {
        val items = JSONArray()
        guarded(MusicCatalogEntry.Source.SAVED_ALBUMS) {
          var size = ALBUM_PAGE
          var offset = 0
          while (offset < ALBUMS) {
            suspend fun page(limit: Int) = ask("me/albums", "limit" to "$limit", "offset" to "$offset")
            var limit = minOf(size, ALBUMS - offset)
            val answer = try { page(limit) } catch (e: SpotifyApiException) {
              if (e.failure.problem != SpotifyProblem.TOO_LARGE || limit < 2) throw e
              // Once per page; the following ones start from the size that fitted.
              limit /= 2
              size = limit
              page(limit)
            }
            val rows = answer.optJSONArray("items")
            if (offset == 0) ok++
            for (i in 0 until (rows?.length() ?: 0)) items.put(rows!!.get(i))
            if ((rows?.length() ?: 0) < limit || answer.has("next") && answer.isNull("next")) break
            offset += limit
          }
        }
        // Una sola vez, con todo lo leído: el tope por artista vale sobre el total.
        if (items.length() > 0) builder.savedAlbums(JSONObject().put("items", items))
      }
      source(MusicCatalogEntry.Source.TOP, "me/top/artists", "time_range" to "short_term", "limit" to "50") { builder.topArtists(it, 3.0) }
      source(MusicCatalogEntry.Source.TOP, "me/top/artists", "time_range" to "medium_term", "limit" to "50") { builder.topArtists(it, 2.0) }
      source(MusicCatalogEntry.Source.TOP, "me/top/tracks", "time_range" to "short_term", "limit" to "50") { builder.topTracks(it, 2.0) }
      source(MusicCatalogEntry.Source.FOLLOWED, "me/following", "type" to "artist", "limit" to "50") { builder.followed(it) }
      source(MusicCatalogEntry.Source.RECENT, "me/player/recently-played", "limit" to "50") { builder.recent(it) }
      source(MusicCatalogEntry.Source.SAVED, "me/tracks", "limit" to "50") { builder.savedTracks(it) }
      albums()
      if (SpotifyPkce.PLAYLISTS in active.token.scopes)
        source(MusicCatalogEntry.Source.PLAYLIST, "me/playlists", "limit" to "50") { builder.playlists(it) }
      runCatching { skipped(failed) }
      if (ok == 0) {
        attempt.result = "failed"
        return null
      }
      attempt.result = if (failed.isEmpty()) "refreshed" else "partial"
      if (failed.isEmpty()) attempt.failure = null
      return builder.carry(previous, failed).build(now)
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

  private companion object {
    /** Álbumes guardados por página y en total. */
    const val ALBUM_PAGE = 20
    const val ALBUMS = 50
  }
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
    override fun infer(alias: MusicAlias) { MusicAliasStore(app).infer(alias) }
    override fun reject(heard: String, link: SpotifyLink) { MusicAliasStore(app).reject(heard, link, System.currentTimeMillis()) }
    override fun confirmed(link: SpotifyLink) { MusicCatalogStore(app).confirm(link, System.currentTimeMillis()) }
    override fun settings() = MusicRecognitionSettings.read(app)
    override suspend fun rehear(command: PhoneCommand.MusicSearch, prompt: String, timeoutMillis: Long) =
      MusicAudio.rehear(command, prompt, timeoutMillis)
    override fun release(command: PhoneCommand.MusicSearch) = MusicAudio.release(command)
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
  fun record(attempt: SpotifyAttempt) {
    diagnostics.record(attempt)
    // «Probar conexión» is the person's check, not a use.
    val (id, code) = SpotifyHealth.observation(attempt) ?: return
    CapabilityHealthRuntime.current()?.report(id, code, (System.currentTimeMillis() - attempt.at).coerceAtLeast(0),
      HealthStage.EXECUTION, HealthEvidence.TRANSPORT)
  }
  suspend fun execute(command: PhoneCommand, host: SpotifyPlayerHost): Observation =
    service.execute(command, host).also { if (command is PhoneCommand.MusicSearch) MusicCatalogRefresh.request(app) }
  suspend fun refreshCatalog(now: Long, previous: MusicCatalog = MusicCatalog.EMPTY) = service.refreshCatalog(now, previous)
  suspend fun diagnose() = service.diagnose(clientId() != null, tokens.credentials().second)

  companion object {
    val api = SpotifyWebApi()
    private var sharedTokens: SpotifyTokens? = null
  }
}
