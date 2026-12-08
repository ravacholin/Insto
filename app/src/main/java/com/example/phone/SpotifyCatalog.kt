package com.example.phone

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import com.example.BackgroundScope
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject

/**
 * Spotify by name (1.50.1). Spotify ignores `MEDIA_PLAY_FROM_SEARCH` and `playFromSearch` from apps it does not know
 * (it only opens its search), but it plays a link to one of its own items (`spotify:track:…`). With the person's own
 * Spotify app (their Client ID, Authorization Code with PKCE, no secret), Insto asks the Web API which item a request
 * names and opens its link; nothing else of the account is read or changed. Without the account, playback requests go
 * as before and say so.
 */
data class SpotifyLink(val uri: String, val title: String?, val artist: String?) {
  /** The request as what was found: what the session should report while it plays. */
  fun asCommand(command: PhoneCommand.MusicSearch): PhoneCommand.MusicSearch =
    if (!uri.startsWith("spotify:track:") || title.isNullOrBlank()) command
    else PhoneCommand.MusicSearch(listOfNotNull(title, artist).joinToString(" "), command.app, MusicKind.TRACK, artist = artist, title = title)
}

/** What the Web API answered for a request. Never throws: every failure is one of these. */
sealed interface LinkLookup {
  data class Found(val link: SpotifyLink) : LinkLookup
  data object NotFound : LinkLookup
  /** No account connected (or it was disconnected meanwhile). */
  data object Unlinked : LinkLookup
  /** The permission expired or was revoked: the person connects the account again. */
  data object Expired : LinkLookup
  /** [code] for the diagnosis: `acceso_denegado`, `cuota`, `red`, `servidor`, `respuesta`, `tiempo`. */
  data class Failed(val code: String) : LinkLookup
}

/** A failed Web API exchange, by cause; never carries a token or the request's text. */
internal class SpotifyApiException(val code: String, val status: Int = 0) : IOException("spotify $code")

/** Authorization Code with PKCE through a loopback redirect, the form Spotify requires of native apps since 2025. */
internal object SpotifyPkce {
  const val PORT = 43827
  const val REDIRECT = "http://127.0.0.1:$PORT/callback"
  /** «Mi playlist X» reads the person's own playlists; search needs no scope. */
  const val SCOPES = "playlist-read-private"

  fun verifier(random: SecureRandom = SecureRandom()): String = base64url(ByteArray(48).also(random::nextBytes))
  fun challenge(verifier: String): String = base64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
  fun state(random: SecureRandom = SecureRandom()): String = base64url(ByteArray(16).also(random::nextBytes))
  private fun base64url(bytes: ByteArray): String = bytes.toByteString().base64Url().trimEnd('=')

  fun validClientId(id: String): Boolean = Regex("^[0-9a-fA-F]{32}$").matches(id)

  fun authorizeUrl(clientId: String, challenge: String, state: String): String = "https://accounts.spotify.com/authorize".toHttpUrl()
    .newBuilder().addQueryParameter("client_id", clientId).addQueryParameter("response_type", "code")
    .addQueryParameter("redirect_uri", REDIRECT).addQueryParameter("code_challenge_method", "S256")
    .addQueryParameter("code_challenge", challenge).addQueryParameter("scope", SCOPES).addQueryParameter("state", state)
    .build().toString()

  sealed interface Callback {
    data class Code(val code: String) : Callback
    /** The person declined, or Spotify refused the app (`error`). */
    data class Denied(val error: String) : Callback
    /** A redirect for another attempt, or forged: never exchanged. */
    data object Mismatch : Callback
    /** Not the redirect (the browser asking for an icon). */
    data object Ignored : Callback
  }

  /** The browser's request line on the loopback port: `GET /callback?code=…&state=… HTTP/1.1`. */
  fun callback(requestLine: String, expectedState: String): Callback {
    val parts = requestLine.trim().split(' ')
    if (parts.size < 2 || parts[0] != "GET") return Callback.Ignored
    val url = runCatching { "http://127.0.0.1:$PORT${parts[1]}".toHttpUrl() }.getOrNull() ?: return Callback.Ignored
    if (url.encodedPath != "/callback") return Callback.Ignored
    if (url.queryParameter("state") != expectedState) return Callback.Mismatch
    url.queryParameter("error")?.let { return Callback.Denied(it) }
    return url.queryParameter("code")?.takeIf { it.isNotBlank() }?.let { Callback.Code(it) } ?: Callback.Mismatch
  }

  fun form(values: Map<String, String>): String =
    values.entries.joinToString("&") { (k, v) -> URLEncoder.encode(k, "UTF-8") + "=" + URLEncoder.encode(v, "UTF-8") }
}

/**
 * Which Spotify item a request names, through the Web API's search (at most 10 results per type for an app in
 * development mode) and, for «mi playlist», the person's playlists. [fetch] is one authorized GET: the account in the
 * app, a double in tests. A track is opened as itself (the one link Spotify plays for sure); an album or a playlist as
 * its link with `:play`.
 */
internal class SpotifyLookup(private val fetch: suspend (HttpUrl) -> JSONObject) {
  private val api = "https://api.spotify.com/v1/".toHttpUrl()

  private data class Artist(val id: String, val name: String)
  private data class Track(val uri: String, val name: String, val artists: List<Artist>)

  suspend fun find(command: PhoneCommand.MusicSearch): SpotifyLink? = when (command.kind) {
    MusicKind.TRACK -> track(command.title ?: command.query, command.artist)
    MusicKind.ALBUM -> album(command.album ?: command.query, command.artist)
    MusicKind.PLAYLIST -> playlist(command.query)
    MusicKind.ARTIST -> artist(command.artist ?: command.query, null)
    MusicKind.AUTO -> auto(command.query)
  }

  private suspend fun search(q: String, types: String): JSONObject = fetch(api.newBuilder().addPathSegment("search")
    .addQueryParameter("q", q).addQueryParameter("type", types).addQueryParameter("market", "from_token")
    .addQueryParameter("limit", "10").build())

  private fun JSONObject.items(type: String): List<JSONObject> = optJSONObject(type)?.optJSONArray("items").objects()
  private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
  private fun artists(o: JSONObject) = o.optJSONArray("artists").objects().mapNotNull { a ->
    a.optString("id").takeIf { it.isNotBlank() }?.let { Artist(it, a.optString("name")) }
  }
  private fun tracks(o: JSONObject) = o.items("tracks").mapNotNull { t ->
    t.optString("uri").takeIf { it.startsWith("spotify:track:") }?.let { Track(it, t.optString("name"), artists(t)) }
  }
  private fun same(a: String?, b: String?) = a != null && b != null && PlaybackMatcher.fold(a).trim() == PlaybackMatcher.fold(b).trim()
  private fun link(track: Track) = SpotifyLink(track.uri, track.name, track.artists.firstOrNull()?.name)

  private suspend fun track(title: String, artist: String?): SpotifyLink? {
    val found = tracks(search(listOfNotNull(title, artist).joinToString(" "), "track"))
    val chosen = found.firstOrNull { t -> artist == null || t.artists.any { same(it.name, artist) } } ?: found.firstOrNull()
    return chosen?.let(::link)
  }

  /** The artist named, or the first one found; then one of their tracks. */
  private suspend fun artist(name: String, known: Artist?): SpotifyLink? {
    val artist = known ?: search(name, "artist").items("artists").mapNotNull { a ->
      a.optString("id").takeIf { it.isNotBlank() }?.let { Artist(it, a.optString("name")) }
    }.let { all -> all.firstOrNull { same(it.name, name) } ?: all.firstOrNull() } ?: return null
    val own = tracks(search("artist:${artist.name}", "track")).firstOrNull { t -> t.artists.any { it.id == artist.id } }
      ?: tracks(search(artist.name, "track")).firstOrNull { t -> t.artists.any { it.id == artist.id } }
    return own?.let(::link)
  }

  /** A name that is exactly an artist's is that artist; otherwise the best track for the words. */
  private suspend fun auto(query: String): SpotifyLink? {
    val result = search(query, "artist,track")
    result.items("artists").firstOrNull { same(it.optString("name"), query) }?.let { a ->
      return artist(query, Artist(a.optString("id"), a.optString("name")))
    }
    return tracks(result).firstOrNull()?.let(::link)
  }

  private suspend fun album(name: String, artist: String?): SpotifyLink? {
    val found = search(listOfNotNull(name, artist).joinToString(" "), "album").items("albums")
      .filter { it.optString("uri").startsWith("spotify:album:") }
    val chosen = found.firstOrNull { a -> artist == null || artists(a).any { same(it.name, artist) } } ?: found.firstOrNull() ?: return null
    return SpotifyLink(chosen.optString("uri") + ":play", chosen.optString("name"), artists(chosen).firstOrNull()?.name)
  }

  /** The person's own playlist first; Spotify's search otherwise. */
  private suspend fun playlist(name: String): SpotifyLink? {
    val own = try {
      fetch(api.newBuilder().addPathSegments("me/playlists").addQueryParameter("limit", "50").build()).optJSONArray("items").objects()
    } catch (e: SpotifyApiException) {
      if (e.status == 403) emptyList() else throw e
    }
    val fold = PlaybackMatcher.fold(name)
    val chosen = own.firstOrNull { same(it.optString("name"), name) }
      ?: own.firstOrNull { PlaybackMatcher.fold(it.optString("name")).contains(fold) }
      ?: search(name, "playlist").items("playlists").firstOrNull()
    val uri = chosen?.optString("uri")?.takeIf { it.startsWith("spotify:playlist:") } ?: return null
    return SpotifyLink("$uri:play", chosen.optString("name"), null)
  }
}

/** The person's Spotify app and permission: Client ID in preferences (not a secret), refresh token in the Keystore. */
class SpotifyAccount(context: Context) {
  private val app = context.applicationContext
  private val prefs = app.getSharedPreferences("spotify", Context.MODE_PRIVATE)
  private val keys = GroqKeyStore(app, "spotify")

  fun clientId(): String? = prefs.getString("client_id", null)?.takeIf { SpotifyPkce.validClientId(it) }
  fun linked(): Boolean = clientId() != null && keys.read().status == StoredKey.Status.PRESENT

  internal fun connect(clientId: String, refreshToken: String) {
    prefs.edit().putString("client_id", clientId).apply()
    keys.save(refreshToken)
    access = null
  }

  fun disconnect() {
    runCatching { keys.clear() }
    access = null
  }

  /** What [command] names in Spotify. Never throws, except to cancel the caller. */
  suspend fun lookup(command: PhoneCommand.MusicSearch): LinkLookup {
    if (!linked()) return LinkLookup.Unlinked
    return try {
      SpotifyLookup(::get).find(command)?.let { LinkLookup.Found(it) } ?: LinkLookup.NotFound
    } catch (e: CancellationException) {
      throw e
    } catch (e: SpotifyApiException) {
      if (e.code == "cuenta") LinkLookup.Expired else LinkLookup.Failed(e.code)
    } catch (_: IOException) {
      LinkLookup.Failed("red")
    } catch (_: Exception) {
      LinkLookup.Failed("respuesta")
    }
  }

  /** One authorized GET; a rejected access token is renewed once. */
  private suspend fun get(url: HttpUrl): JSONObject {
    repeat(2) { attempt ->
      val token = token(force = attempt > 0)
      val response = ProviderHttp.get(url.toString(), mapOf("Authorization" to "Bearer $token", "Accept" to "application/json"),
        connectMillis = 4_000, readMillis = 4_000, maxBytes = 1_000_000)
      when (response.code) {
        in 200..299 -> return JSONObject(response.body.toString(Charsets.UTF_8))
        401 -> if (attempt == 0) access = null else throw SpotifyApiException("cuenta", 401)
        else -> throw failure(response.code)
      }
    }
    throw SpotifyApiException("cuenta", 401)
  }

  private fun failure(code: Int) = SpotifyApiException(when (code) {
    403 -> "acceso_denegado"
    429 -> "cuota"
    in 500..599 -> "servidor"
    else -> "respuesta"
  }, code)

  /** A valid access token, renewed with the refresh token when it is about to expire. */
  private suspend fun token(force: Boolean): String = mutex.withLock {
    val now = SystemClock.elapsedRealtime()
    access?.takeIf { !force && it.second > now + 60_000 }?.let { return it.first }
    val clientId = clientId() ?: throw SpotifyApiException("cuenta")
    val refresh = keys.readValue() ?: throw SpotifyApiException("cuenta")
    val answer = exchange(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to clientId))
    answer.optString("refresh_token").takeIf { it.isNotBlank() && it != refresh }?.let { keys.save(it) }
    val value = answer.getString("access_token")
    access = value to now + answer.optLong("expires_in", 3_600) * 1_000
    value
  }

  internal companion object {
    @Volatile private var access: Pair<String, Long>? = null
    private val mutex = Mutex()

    /** POST to the token endpoint. A refused grant (expired or revoked) is [SpotifyApiException] `cuenta`. */
    suspend fun exchange(values: Map<String, String>): JSONObject {
      val body = SpotifyPkce.form(values).toByteArray(Charsets.UTF_8)
      val (code, text) = ProviderHttp.post("https://accounts.spotify.com/api/token", mapOf("Accept" to "application/json"),
        "application/x-www-form-urlencoded", body.size.toLong(), ProviderHttp.Limits.json(8_000),
        write = { it.write(body) }, read = { code, input -> code to input().use { it.readBytes() }.toString(Charsets.UTF_8) })
      if (code in 200..299) return JSONObject(text)
      val error = runCatching { JSONObject(text).optString("error") }.getOrDefault("")
      throw SpotifyApiException(if (code == 400 && error == "invalid_grant" || code == 401) "cuenta" else if (code == 400) "cliente" else "servidor", code)
    }
  }
}

/**
 * Connecting the account: Spotify's own login page in the browser (with Facebook too: Insto never sees the password),
 * then its redirect to [SpotifyPkce.REDIRECT], a port Insto listens on for at most five minutes, only on this phone.
 */
object SpotifyLogin {
  sealed interface State {
    data object Idle : State
    data object Waiting : State
    data object Linked : State
    data class Failed(val message: String) : State
  }

  private val mutableState = MutableStateFlow<State>(State.Idle)
  val state: StateFlow<State> = mutableState
  private var job: Job? = null
  private const val WAIT_MILLIS = 5 * 60_000L

  /** Opens Spotify's login; null when it opened, otherwise why it could not. */
  @Synchronized fun start(context: Context, clientId: String): String? {
    val app = context.applicationContext
    if (!SpotifyPkce.validClientId(clientId)) return "El Client ID tiene 32 letras y números; copialo de nuevo desde el panel de Spotify."
    job?.cancel()
    val verifier = SpotifyPkce.verifier()
    val expected = SpotifyPkce.state()
    val server = try {
      ServerSocket(SpotifyPkce.PORT, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).apply { soTimeout = 1_000 }
    } catch (_: IOException) {
      return "No pude preparar la conexión en este teléfono; probá de nuevo en un momento."
    }
    val browser = Intent(Intent.ACTION_VIEW, Uri.parse(SpotifyPkce.authorizeUrl(clientId, SpotifyPkce.challenge(verifier), expected)))
      .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      app.startActivity(browser)
    } catch (_: ActivityNotFoundException) {
      server.close()
      return "No hay un navegador para abrir el inicio de sesión de Spotify."
    }
    mutableState.value = State.Waiting
    job = BackgroundScope.scope.launch {
      val result = try {
        when (val callback = await(server, expected)) {
          is SpotifyPkce.Callback.Code -> {
            val answer = SpotifyAccount.exchange(mapOf("grant_type" to "authorization_code", "code" to callback.code,
              "redirect_uri" to SpotifyPkce.REDIRECT, "client_id" to clientId, "code_verifier" to verifier))
            SpotifyAccount(app).connect(clientId, answer.getString("refresh_token"))
            State.Linked
          }
          is SpotifyPkce.Callback.Denied -> State.Failed(if (callback.error == "access_denied") "No se conectó: cancelaste el permiso en Spotify."
            else "Spotify rechazó la conexión. Revisá que en tu app de Spotify el Redirect URI sea exactamente ${SpotifyPkce.REDIRECT}.")
          null -> State.Failed("No llegó la respuesta de Spotify a tiempo. Volvé a tocar «Conectar».")
          else -> State.Failed("La respuesta no correspondía a este intento. Volvé a tocar «Conectar».")
        }
      } catch (e: CancellationException) {
        throw e
      } catch (e: SpotifyApiException) {
        State.Failed(if (e.code == "cliente") "Spotify no aceptó el Client ID o el Redirect URI de tu app; revisalos en el panel de Spotify."
          else "Spotify no completó la conexión. Probá de nuevo.")
      } catch (_: Exception) {
        State.Failed("No pude completar la conexión con Spotify (sin conexión o sin respuesta). Probá de nuevo.")
      } finally {
        runCatching { server.close() }
      }
      mutableState.value = result
    }
    return null
  }

  /** The first redirect that is not the browser's icon, answered with a short page; null after [WAIT_MILLIS]. */
  private suspend fun await(server: ServerSocket, expected: String): SpotifyPkce.Callback? {
    val deadline = SystemClock.elapsedRealtime() + WAIT_MILLIS
    while (kotlin.coroutines.coroutineContext.isActive && SystemClock.elapsedRealtime() < deadline) {
      val socket = try { server.accept() } catch (_: SocketTimeoutException) { continue }
      val callback = socket.use { s ->
        s.soTimeout = 3_000
        val line = runCatching { s.getInputStream().bufferedReader(Charsets.ISO_8859_1).readLine().orEmpty() }.getOrDefault("")
        val callback = SpotifyPkce.callback(line, expected)
        val (status, text) = when (callback) {
          is SpotifyPkce.Callback.Code -> "200 OK" to "Listo: Insto quedó conectado con Spotify. Ya podés volver a Insto."
          is SpotifyPkce.Callback.Denied -> "200 OK" to "No se conectó. Podés volver a Insto."
          SpotifyPkce.Callback.Mismatch -> "400 Bad Request" to "Esta respuesta no corresponde al último intento. Volvé a Insto y tocá «Conectar»."
          SpotifyPkce.Callback.Ignored -> "404 Not Found" to ""
        }
        val html = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><title>Insto</title>" +
          "<p style=\"font:18px sans-serif;margin:2em\">$text</p>"
        val bytes = html.toByteArray(Charsets.UTF_8)
        runCatching {
          s.getOutputStream().apply {
            write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            write(bytes)
            flush()
          }
        }
        callback
      }
      if (callback != SpotifyPkce.Callback.Ignored) return callback
    }
    return null
  }

  fun disconnect(context: Context) {
    job?.cancel()
    SpotifyAccount(context).disconnect()
    mutableState.value = State.Idle
  }
}
