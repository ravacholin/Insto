package com.example.phone

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import com.example.BackgroundScope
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
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okio.ByteString.Companion.toByteString
import org.json.JSONArray
import org.json.JSONObject

internal data class SpotifyLink(val uri: String, val title: String?, val artist: String? = null)

/** Authorization Code with PKCE and a registered loopback redirect. */
internal object SpotifyPkce {
  const val PORT = 43827
  const val REDIRECT = "http://127.0.0.1:$PORT/callback"
  const val READ_PLAYBACK = "user-read-playback-state"
  const val MODIFY_PLAYBACK = "user-modify-playback-state"
  /** Read the person's private playlists when resolving a named playlist. */
  const val PLAYLISTS = "playlist-read-private"
  const val SCOPES = "$PLAYLISTS $READ_PLAYBACK $MODIFY_PLAYBACK"

  fun verifier(random: SecureRandom = SecureRandom()): String = base64url(ByteArray(48).also(random::nextBytes))
  fun challenge(verifier: String): String = base64url(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII)))
  fun state(random: SecureRandom = SecureRandom()): String = base64url(ByteArray(16).also(random::nextBytes))
  private fun base64url(bytes: ByteArray): String = bytes.toByteString().base64Url().trimEnd('=')

  fun validClientId(id: String): Boolean = Regex("^[0-9a-fA-F]{32}$").matches(id)

  fun authorizeUrl(clientId: String, challenge: String, state: String): String = "https://accounts.spotify.com/authorize".toHttpUrl()
    .newBuilder().addQueryParameter("client_id", clientId).addQueryParameter("response_type", "code")
    .addQueryParameter("redirect_uri", REDIRECT).addQueryParameter("code_challenge_method", "S256")
    .addQueryParameter("code_challenge", challenge).addQueryParameter("scope", SCOPES).addQueryParameter("state", state)
    .addQueryParameter("show_dialog", "true")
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

/** Resolve names to canonical Spotify URIs accepted by the Player API. */
internal class SpotifyLookup(private val readPrivatePlaylists: Boolean = true, private val fetch: suspend (HttpUrl) -> JSONObject) {
  private val api = "https://api.spotify.com/v1/".toHttpUrl()

  private data class Artist(val id: String, val name: String)
  private data class Track(val uri: String, val name: String, val artists: List<Artist>)

  suspend fun find(command: PhoneCommand.MusicSearch): SpotifyLink? = when (command.kind) {
    MusicKind.TRACK -> track(command.title ?: command.query, command.artist)
    MusicKind.ALBUM -> album(command.album ?: command.query, command.artist)
    MusicKind.PLAYLIST -> playlist(command.query)
    MusicKind.ARTIST -> artist(command.artist ?: command.query)
    MusicKind.AUTO -> auto(command.query)
  }

  private suspend fun search(q: String, types: String): JSONObject {
    val answer = fetch(api.newBuilder().addPathSegment("search")
      .addQueryParameter("q", q).addQueryParameter("type", types)
      .addQueryParameter("limit", "10").build())
    types.split(',').forEach { answer.getJSONObject(it + "s").getJSONArray("items") }
    return answer
  }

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
    val chosen = found.firstOrNull { t -> artist == null || t.artists.any { same(it.name, artist) } }
    return chosen?.let(::link)
  }

  private suspend fun artist(name: String): SpotifyLink? =
    search(name, "artist").items("artists")
      .firstOrNull { same(it.optString("name"), name) }
      ?.let(::artistLink)

  private fun artistLink(artist: JSONObject): SpotifyLink? {
    val id = artist.optString("id").takeIf { it.matches(Regex("[a-zA-Z0-9]+")) } ?: return null
    return SpotifyLink("spotify:artist:$id", artist.optString("name"))
  }

  /** A name that is exactly an artist's is that artist; otherwise the best track for the words. */
  private suspend fun auto(query: String): SpotifyLink? {
    val result = search(query, "artist,track")
    result.items("artists").firstOrNull { same(it.optString("name"), query) }?.let { a ->
      return artistLink(a)
    }
    return tracks(result).firstOrNull()?.let(::link)
  }

  private suspend fun album(name: String, artist: String?): SpotifyLink? {
    val found = search(listOfNotNull(name, artist).joinToString(" "), "album").items("albums")
      .filter { it.optString("uri").startsWith("spotify:album:") }
    val chosen = found.firstOrNull { a -> artist == null || artists(a).any { same(it.name, artist) } } ?: return null
    return SpotifyLink(chosen.optString("uri"), chosen.optString("name"), artists(chosen).firstOrNull()?.name)
  }

  /** The person's own playlist first; Spotify's search otherwise. */
  private suspend fun playlist(name: String): SpotifyLink? {
    val own = if (readPrivatePlaylists)
      fetch(api.newBuilder().addPathSegments("me/playlists").addQueryParameter("limit", "50").build())
        .getJSONArray("items").objects()
    else emptyList()
    val fold = PlaybackMatcher.fold(name)
    val chosen = own.firstOrNull { same(it.optString("name"), name) }
      ?: own.firstOrNull { PlaybackMatcher.fold(it.optString("name")).contains(fold) }
      ?: search(name, "playlist").items("playlists").firstOrNull()
    val uri = chosen?.optString("uri")?.takeIf { it.startsWith("spotify:playlist:") } ?: return null
    return SpotifyLink(uri, chosen.optString("name"))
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
  private var listener: ServerSocket? = null
  private var generation = 0L
  private const val WAIT_MILLIS = 5 * 60_000L

  /** Opens Spotify's login; null when it opened, otherwise why it could not. */
  @Synchronized fun start(context: Context, clientId: String): String? {
    val app = context.applicationContext
    if (!SpotifyPkce.validClientId(clientId)) return "El Client ID tiene 32 letras y números; copialo de nuevo desde el panel de Spotify."
    cancel()
    val attempt = generation
    val verifier = SpotifyPkce.verifier()
    val expected = SpotifyPkce.state()
    val server = try {
      ServerSocket(SpotifyPkce.PORT, 4, InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))).apply { soTimeout = 1_000 }
    } catch (_: IOException) {
      return "No pude preparar la conexión en este teléfono; probá de nuevo en un momento."
    }
    listener = server
    val browser = Intent(Intent.ACTION_VIEW, Uri.parse(SpotifyPkce.authorizeUrl(clientId, SpotifyPkce.challenge(verifier), expected)))
      .addCategory(Intent.CATEGORY_BROWSABLE).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    try {
      app.startActivity(browser)
    } catch (_: RuntimeException) {
      server.close()
      return "No hay un navegador para abrir el inicio de sesión de Spotify."
    }
    mutableState.value = State.Waiting
    job = BackgroundScope.scope.launch {
      val account = SpotifyAccount(app)
      val diagnostic = SpotifyAttempt("authorization")
      val result = try {
        when (val callback = await(server, expected)) {
          is SpotifyPkce.Callback.Code -> {
            diagnostic.measure(SpotifyStage.AUTH) {
              val answer = SpotifyAccount.api.exchange(diagnostic, mapOf(
                "grant_type" to "authorization_code", "code" to callback.code, "redirect_uri" to SpotifyPkce.REDIRECT,
                "client_id" to clientId, "code_verifier" to verifier))
              kotlinx.coroutines.currentCoroutineContext().ensureActive()
              synchronized(this@SpotifyLogin) {
                if (generation != attempt) throw CancellationException()
                account.connect(clientId, answer)
              }
            }
            diagnostic.auth = "stored"
            diagnostic.result = "linked"
            State.Linked
          }
          is SpotifyPkce.Callback.Denied -> {
            diagnostic.result = "failed"
            diagnostic.failure = SpotifyFailure(SpotifyProblem.DENIED, SpotifyStage.AUTH,
              reason = callback.error.takeIf { it == "access_denied" })
            State.Failed("Spotify no concedió la autorización.")
          }
          else -> {
            diagnostic.result = "failed"
            diagnostic.failure = SpotifyFailure(SpotifyProblem.TIMEOUT, SpotifyStage.AUTH)
            State.Failed("No llegó la respuesta de Spotify a tiempo. Volvé a iniciar la autorización.")
          }
        }
      } catch (e: CancellationException) {
        diagnostic.result = "cancelled"
        throw e
      } catch (e: SpotifyApiException) {
        diagnostic.result = "failed"
        diagnostic.failure = e.failure
        State.Failed(if (e.failure.problem == SpotifyProblem.EXPIRED)
          "Spotify rechazó el código de este intento de autorización. Volvé a iniciarlo." else e.failure.description())
      } catch (_: Exception) {
        diagnostic.result = "failed"
        diagnostic.failure = SpotifyFailure(SpotifyProblem.RESPONSE, SpotifyStage.AUTH)
        State.Failed("No pude completar la autorización de Spotify. Podés volver a intentarlo.")
      } finally {
        runCatching { server.close() }
        account.record(diagnostic)
      }
      synchronized(this@SpotifyLogin) { if (generation == attempt) mutableState.value = result }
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
        val line = runCatching {
          val reader = s.getInputStream().bufferedReader(Charsets.ISO_8859_1)
          val request = StringBuilder()
          repeat(4_096) {
            val next = reader.read()
            if (next < 0 || next == '\n'.code) return@runCatching request.toString()
            request.append(next.toChar())
          }
          ""
        }.getOrDefault("")
        val callback = SpotifyPkce.callback(line, expected)
        val (status, text) = when (callback) {
          is SpotifyPkce.Callback.Code -> "200 OK" to "Recibimos la respuesta de Spotify. Volvé a Insto para ver el resultado."
          is SpotifyPkce.Callback.Denied -> "200 OK" to "No se conectó. Podés volver a Insto."
          SpotifyPkce.Callback.Mismatch -> "400 Bad Request" to "Esta respuesta no corresponde al último intento. Volvé a Insto y tocá «Conectar»."
          SpotifyPkce.Callback.Ignored -> "404 Not Found" to ""
        }
        val html = "<!doctype html><meta charset=utf-8><meta name=viewport content=\"width=device-width\"><title>Insto</title>" +
          "<p style=\"font:18px sans-serif;margin:2em\">$text</p>"
        val bytes = html.toByteArray(Charsets.UTF_8)
        runCatching {
          s.getOutputStream().apply {
            write("HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\nCache-Control: no-store\r\nReferrer-Policy: no-referrer\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            write(bytes)
            flush()
          }
        }
        callback
      }
      if (callback is SpotifyPkce.Callback.Code || callback is SpotifyPkce.Callback.Denied) return callback
    }
    return null
  }

  @Synchronized fun cancel() {
    generation++
    job?.cancel()
    runCatching { listener?.close() }
    listener = null
    mutableState.value = State.Idle
  }

  @Synchronized fun disconnect(context: Context) {
    cancel()
    SpotifyAccount(context).disconnect()
  }
}
