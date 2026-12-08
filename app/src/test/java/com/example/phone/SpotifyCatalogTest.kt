package com.example.phone

import kotlinx.coroutines.runBlocking
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Spotify by name (1.50.1): the PKCE login and which item a request names, against canned Web API answers. */
class SpotifyCatalogTest {
  @Test fun pkceFollowsRfc7636() {
    // RFC 7636, appendix B.
    assertEquals("E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM", SpotifyPkce.challenge("dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk"))
    val verifier = SpotifyPkce.verifier()
    assertTrue(verifier.length in 43..128 && verifier.all { it.isLetterOrDigit() || it == '-' || it == '_' })
    val url = SpotifyPkce.authorizeUrl("0123456789abcdef0123456789abcdef", "ch", "st").toHttpUrl()
    assertEquals("accounts.spotify.com", url.host)
    assertEquals(SpotifyPkce.REDIRECT, url.queryParameter("redirect_uri"))
    assertEquals("S256", url.queryParameter("code_challenge_method"))
    assertEquals("code", url.queryParameter("response_type"))
    assertTrue(SpotifyPkce.validClientId("0123456789abcdef0123456789ABCDEF"))
    assertTrue(!SpotifyPkce.validClientId("no es un id"))
  }

  @Test fun onlyTheRedirectOfThisAttemptIsExchanged() {
    assertEquals(SpotifyPkce.Callback.Code("abc"), SpotifyPkce.callback("GET /callback?code=abc&state=s1 HTTP/1.1", "s1"))
    assertEquals(SpotifyPkce.Callback.Mismatch, SpotifyPkce.callback("GET /callback?code=abc&state=otro HTTP/1.1", "s1"))
    assertEquals(SpotifyPkce.Callback.Denied("access_denied"), SpotifyPkce.callback("GET /callback?error=access_denied&state=s1 HTTP/1.1", "s1"))
    assertEquals(SpotifyPkce.Callback.Ignored, SpotifyPkce.callback("GET /favicon.ico HTTP/1.1", "s1"))
    assertEquals(SpotifyPkce.Callback.Ignored, SpotifyPkce.callback("", "s1"))
  }

  private fun track(id: String, name: String, artistId: String, artist: String) =
    """{"uri":"spotify:track:$id","name":"$name","artists":[{"id":"$artistId","name":"$artist"}]}"""

  /** Canned answers by path, `type` and `q`; anything else is an empty result. */
  private fun lookup(vararg answers: Pair<String, String>, forbidden: Set<String> = emptySet()) = SpotifyLookup { url: HttpUrl ->
    val key = url.encodedPath.removePrefix("/v1/") + listOfNotNull(url.queryParameter("type"), url.queryParameter("q")).joinToString("|", "?")
    if (key in forbidden) throw SpotifyApiException("acceso_denegado", 403)
    JSONObject(answers.toMap()[key] ?: "{}")
  }

  @Test fun anArtistPlaysOneOfTheirOwnTracks() = runBlocking {
    val api = lookup(
      "search?artist|Billordo" to """{"artists":{"items":[{"id":"a2","name":"Billordo Tributo"},{"id":"a1","name":"Billordo"}]}}""",
      "search?track|artist:Billordo" to """{"tracks":{"items":[${track("t2", "Homenaje", "a2", "Billordo Tributo")},${track("t1", "Tema uno", "a1", "Billordo")}]}}""",
    )
    val found = api.find(PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY, MusicKind.ARTIST, artist = "Billordo"))
    assertEquals(SpotifyLink("spotify:track:t1", "Tema uno", "Billordo"), found)
  }

  @Test fun aBareNameIsTheArtistWhenItIsExactlyOneAndTheBestTrackOtherwise() = runBlocking {
    val api = lookup(
      "search?artist,track|Billordo" to """{"artists":{"items":[{"id":"a1","name":"Billordo"}]},"tracks":{"items":[]}}""",
      "search?track|artist:Billordo" to """{"tracks":{"items":[${track("t1", "Tema uno", "a1", "Billordo")}]}}""",
      "search?artist,track|Muchacha ojos de papel" to """{"artists":{"items":[{"id":"x","name":"Muchachas"}]},"tracks":{"items":[${track("m1", "Muchacha (Ojos de Papel)", "al", "Almendra")}]}}""",
    )
    assertEquals("spotify:track:t1", api.find(PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY))?.uri)
    assertEquals(SpotifyLink("spotify:track:m1", "Muchacha (Ojos de Papel)", "Almendra"),
      api.find(PhoneCommand.MusicSearch("Muchacha ojos de papel", MediaApp.SPOTIFY)))
    assertNull(api.find(PhoneCommand.MusicSearch("nada que ver", MediaApp.SPOTIFY)))
  }

  @Test fun aTrackPrefersTheArtistNamed() = runBlocking {
    val api = lookup("search?track|Mariposa Fito Páez" to
      """{"tracks":{"items":[${track("c1", "Mariposa", "z", "Otra banda")},${track("c2", "Mariposa Tecknicolor", "f", "Fito Páez")}]}}""")
    val found = api.find(PhoneCommand.MusicSearch("Mariposa Fito Páez", MediaApp.SPOTIFY, MusicKind.TRACK, artist = "Fito Páez", title = "Mariposa"))
    assertEquals("spotify:track:c2", found?.uri)
  }

  @Test fun albumsAndPlaylistsOpenWithPlay() = runBlocking {
    val api = lookup(
      "search?album|Artaud" to """{"albums":{"items":[{"uri":"spotify:album:al1","name":"Artaud","artists":[{"id":"p","name":"Pescado Rabioso"}]}]}}""",
      "me/playlists?" to """{"items":[{"name":"Domingo tranquilo","uri":"spotify:playlist:p1"},{"name":"Domingo","uri":"spotify:playlist:p2"}]}""",
    )
    assertEquals("spotify:album:al1:play", api.find(PhoneCommand.MusicSearch("Artaud", null, MusicKind.ALBUM, album = "Artaud"))?.uri)
    assertEquals("spotify:playlist:p2:play", api.find(PhoneCommand.MusicSearch("Domingo", null, MusicKind.PLAYLIST))?.uri)
    // Without the playlists permission, Spotify's search; a null item in its answer is skipped.
    val searched = lookup("search?playlist|Domingo" to """{"playlists":{"items":[null,{"name":"Domingo","uri":"spotify:playlist:s1"}]}}""",
      forbidden = setOf("me/playlists?"))
    assertEquals("spotify:playlist:s1:play", searched.find(PhoneCommand.MusicSearch("Domingo", null, MusicKind.PLAYLIST))?.uri)
  }

  @Test fun theOpenedTrackIsWhatTheSessionShouldReport() {
    val asked = PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY)
    val track = SpotifyLink("spotify:track:t1", "Tema uno", "Billordo").asCommand(asked)
    assertEquals(MusicKind.TRACK, track.kind)
    assertEquals("Tema uno", track.title)
    assertEquals(asked, SpotifyLink("spotify:album:a:play", "Artaud", null).asCommand(asked))
  }
}
