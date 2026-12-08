package com.example.phone

import android.content.Context
import android.os.SystemClock
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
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
  private val record: (SpotifyAttempt) -> Unit,
) {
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

  suspend fun execute(command: PhoneCommand, launchPlayer: suspend () -> Boolean = { false }): Observation {
    val music = command as? PhoneCommand.MusicSearch
    val play = music != null || (command as? PhoneCommand.Media)?.operation == MediaOp.PLAY
    val attempt = SpotifyAttempt(if (music != null) "play" else if (play) "resume" else "pause")
    val session = tokens.session(attempt)
    try {
      val active = Authorized(session, attempt, tokens.token(session, attempt))
      val item = if (music == null) null else resolve(active, music)
      requireScopes(active.token)
      var device = findDevice(active, play, launchPlayer)
      val already = if (device.active) attempt.measure(SpotifyStage.DEVICES) {
        val current = active.request { api.get(attempt, SpotifyStage.DEVICES, it.value, "v1/me/player") }
        spotifyPlaybackMatches(current, device, item, play)
      } else false
      val content = item?.title?.takeIf { it.isNotBlank() }?.let { title ->
        " «$title»" + item.artist?.takeIf { it.isNotBlank() }?.let { " de $it" }.orEmpty()
      }.orEmpty()
      if (already) {
        attempt.result = "already"
        attempt.verification = "confirmed"
        return Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.ALREADY,
          detail = if (play) "Ya está sonando$content en Spotify." else "Spotify ya estaba en pausa.")
      }
      try {
        device = sendPlayback(active, device, item, play)
      } catch (e: SpotifyApiException) {
        // A definitive no-device rejection is safe to recover. A timed-out or accepted write must never be repeated.
        if (!play || e.failure.stage != SpotifyStage.PLAY || e.failure.status != 404 ||
          e.failure.problem != SpotifyProblem.NO_DEVICE || attempt.playerLaunch != null) throw e
        device = startPlayer(active, launchPlayer, failedDevice = device.id)
        device = sendPlayback(active, device, item, play)
      }
      attempt.result = "accepted"
      attempt.verification = "pending"
      val verified = attempt.measure(SpotifyStage.VERIFY) {
        // The Player endpoint acknowledges commands asynchronously. Read back within a short, finite window.
        repeat(4) { index ->
          if (index > 0) delay(400L * index)
          val state = active.request { api.get(attempt, SpotifyStage.VERIFY, it.value, "v1/me/player") }
          if (spotifyPlaybackMatches(state, device, item, play)) return@measure true
        }
        false
      }
      if (!verified) fail(SpotifyProblem.UNCONFIRMED, SpotifyStage.VERIFY, attempt)
      attempt.verification = "confirmed"
      attempt.result = "confirmed"
      return Observation(OutcomeVerdict.VERIFIED, ExecutionAttribution.CAUSED,
        detail = when { !play -> "Spotify en pausa."; music == null -> "Spotify reanudó la reproducción."; else -> "Reproduciendo$content en Spotify." })
    } catch (e: CancellationException) {
      attempt.result = "cancelled"
      throw e
    } catch (e: SpotifyApiException) {
      val accepted = attempt.result == "accepted"
      val uncertainWrite = e.failure.stage == SpotifyStage.PLAY && e.failure.problem in
        setOf(SpotifyProblem.TIMEOUT, SpotifyProblem.NETWORK, SpotifyProblem.SERVER)
      attempt.failure = e.failure
      attempt.result = when { accepted -> "accepted"; uncertainWrite -> "possibly_sent"; else -> "failed" }
      if (accepted || uncertainWrite) attempt.verification = "unconfirmed"
      val detail = when {
        uncertainWrite -> "${SpotifyProblem.UNKNOWN_WRITE.label} ${e.failure.description()}"
        accepted && e.failure.problem != SpotifyProblem.UNCONFIRMED ->
          "${SpotifyProblem.UNCONFIRMED.label} ${e.failure.description()}"
        else -> e.failure.description()
      }
      return Observation(if (accepted || uncertainWrite) OutcomeVerdict.NOT_OBSERVABLE else OutcomeVerdict.NOT_ACHIEVED,
        detail = detail)
    } finally {
      record(attempt)
    }
  }

  /**
   * 1.54.0: alias y catálogo personal ([MusicNameResolver]), la búsqueda tolerante ([SpotifyLookup]) y, si la mejor
   * opción es una duda, «¿Cuál?» en el panel ([SpotifyMusicMemory.choose]) fuera del tiempo de la búsqueda. Lo que se
   * eligió tocando se guarda como alias; también lo que llega después de una corrección ([MusicLearning]).
   */
  private suspend fun resolve(active: Authorized, music: PhoneCommand.MusicSearch): SpotifyLink {
    val attempt = active.attempt
    val heard = MusicNameResolver.heardName(music)
    // «No era esto» y el mismo nombre otra vez: no se repite lo que sonó; ni el alias que lo eligió ni la duda en silencio.
    val rejected = MusicLearning.rejected(heard)
    if (rejected != null) runCatching { memory.forget(heard) }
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

  private suspend fun findDevice(active: Authorized, play: Boolean, launchPlayer: suspend () -> Boolean): SpotifyDevice {
    val attempt = active.attempt
    val first = attempt.measure(SpotifyStage.DEVICES) { devices(active, SpotifyStage.DEVICES) }
    selectDevice(first, play)?.let { device ->
      if (!canControl(device)) fail(SpotifyProblem.RESTRICTED, SpotifyStage.DEVICES, attempt)
      return device
    }
    if (!play || first.any(SpotifyDevice::active)) unavailable(first, SpotifyStage.DEVICES, attempt)

    return startPlayer(active, launchPlayer, initial = first)
  }

  private suspend fun startPlayer(
    active: Authorized,
    launchPlayer: suspend () -> Boolean,
    initial: List<SpotifyDevice> = emptyList(),
    failedDevice: String? = null,
  ): SpotifyDevice {
    val attempt = active.attempt
    return attempt.measure(SpotifyStage.START_DEVICE) {
      currentCoroutineContext().ensureActive()
      if (!launchPlayer()) {
        attempt.playerLaunch = "unavailable"
        unavailable(initial, SpotifyStage.START_DEVICE, attempt)
      }
      attempt.playerLaunch = "requested"
      var latest = initial
      // Spotify Connect can register the Android app after the launcher returns. Probe only for this request.
      for (wait in listOf(300L, 500L, 900L, 1_400L, 1_800L, 2_000L)) {
        delay(wait)
        latest = devices(active, SpotifyStage.START_DEVICE)
        selectDevice(latest, play = true)?.takeIf { it.active || it.id != failedDevice }?.let { device ->
          if (!canControl(device)) fail(SpotifyProblem.RESTRICTED, SpotifyStage.START_DEVICE, attempt)
          attempt.playerLaunch = "device_available"
          return@measure device
        }
      }
      attempt.playerLaunch = "no_device"
      unavailable(latest, SpotifyStage.START_DEVICE, attempt)
    }
  }

  private suspend fun sendPlayback(
    active: Authorized, chosen: SpotifyDevice, item: SpotifyLink?, play: Boolean,
  ): SpotifyDevice = active.attempt.measure(SpotifyStage.PLAY) {
    val attempt = active.attempt
    val target = if (chosen.active) chosen else {
      // Recheck before targeting an idle device explicitly. An active Connect device takes priority.
      val current = devices(active, SpotifyStage.PLAY)
      val next = selectDevice(current, play = true) ?: unavailable(current, SpotifyStage.PLAY, attempt)
      if (!next.active && next.id != chosen.id) unavailable(current, SpotifyStage.PLAY, attempt)
      next
    }
    if (!canControl(target)) fail(SpotifyProblem.RESTRICTED, SpotifyStage.PLAY, attempt)
    active.request {
      requireScopes(it)
      api.playback(attempt, it.value, item, play, target.id.takeUnless { target.active })
    }
    target
  }

  private fun canControl(device: SpotifyDevice) = !device.restricted && device.id.isNotBlank()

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

  private inner class Authorized(val session: SpotifyTokens.Session, val attempt: SpotifyAttempt, var token: SpotifyAccess) {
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
  private val service = SpotifyService(api, tokens, music, ::record)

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
  suspend fun execute(command: PhoneCommand, launchPlayer: suspend () -> Boolean): Observation =
    service.execute(command, launchPlayer).also { if (command is PhoneCommand.MusicSearch) MusicCatalogRefresh.request(app) }
  suspend fun refreshCatalog(now: Long) = service.refreshCatalog(now)
  suspend fun diagnose() = service.diagnose(clientId() != null, tokens.credentials().second)

  companion object {
    val api = SpotifyWebApi()
    private var sharedTokens: SpotifyTokens? = null
  }
}
