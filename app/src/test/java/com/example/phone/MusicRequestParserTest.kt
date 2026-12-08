package com.example.phone

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Orders to play (1.50.0): read on the phone, kept apart from searches, questions and transport control. */
class MusicRequestParserTest {
  private val parser = PhoneCommandParser()
  private fun local(text: String): PhoneCommand = (parser.parse(text) as? PhoneRoute.Local)?.command
    ?: error("$text: ${parser.parse(text)}")

  @Test fun playOrdersArePlaybackRequestsNeverSearches() {
    val billordo = PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY)
    for (text in listOf("Reproducir Billordo en Spotify", "Reproducí Billordo en Spotify", "Poné Billordo en Spotify",
      "Escuchá Billordo en Spotify", "¿Podés poner Billordo en Spotify?")) {
      assertEquals(text, billordo, local(text))
    }
    assertEquals(PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY, MusicKind.ARTIST, artist = "Billordo"),
      local("Quiero escuchar a Billordo en Spotify"))
    assertEquals(PhoneCommand.MusicSearch("Billordo"), local("Poneme algo de Billordo"))
    for (other in listOf("Poné algo de Netflix", "Poné algo de comer", "Poneme algo de tomar"))
      assertFalse(other, parser.parse(other) is PhoneRoute.Local)
    assertEquals(PhoneCommand.MusicSearch("Billordo"), local("Escuchar música de Billordo"))
    assertEquals(PhoneCommand.MusicSearch("Billordo", kind = MusicKind.ARTIST, artist = "Billordo"), local("Quiero escuchar a Billordo"))
    assertEquals(PhoneCommand.MusicSearch("Billordo", kind = MusicKind.ARTIST, artist = "Billordo"), local("Poné música del artista Billordo"))
  }

  @Test fun theKindIsSetOnlyWhenTheWordsNameIt() {
    assertEquals(PhoneCommand.MusicSearch("Artaud", kind = MusicKind.ALBUM, album = "Artaud"), local("Reproducí el álbum Artaud"))
    assertEquals(PhoneCommand.MusicSearch("Artaud", MediaApp.SPOTIFY, MusicKind.ALBUM, album = "Artaud"), local("Poné el disco Artaud en Spotify"))
    assertEquals(PhoneCommand.MusicSearch("Domingo", kind = MusicKind.PLAYLIST), local("Reproducí mi playlist Domingo"))
    assertEquals(PhoneCommand.MusicSearch("Rock Nacional", MediaApp.SPOTIFY, MusicKind.PLAYLIST), local("Poné la playlist Rock Nacional en Spotify"))
    assertEquals(PhoneCommand.MusicSearch("De Música Ligera", kind = MusicKind.TRACK, title = "De Música Ligera"),
      local("reproducí la canción De Música Ligera"))
    // «Poné la canción X de Y»: the title and the artist are split where the request marks them.
    assertEquals(PhoneCommand.MusicSearch("Canción de Alicia en el país Serú Girán", kind = MusicKind.TRACK,
      title = "Canción de Alicia en el país", artist = "Serú Girán"), local("Poné la canción «Canción de Alicia en el país» de Serú Girán"))
    assertEquals(PhoneCommand.MusicSearch("Crimen Gustavo Cerati", MediaApp.SPOTIFY, MusicKind.TRACK, title = "Crimen", artist = "Gustavo Cerati"),
      local("Poné el tema Crimen del artista Gustavo Cerati en Spotify"))
    assertEquals(PhoneCommand.MusicSearch("Clics modernos Charly García", kind = MusicKind.ALBUM, artist = "Charly García", album = "Clics modernos"),
      local("Reproducí el álbum «Clics modernos» de Charly García"))
    // A «de» alone may be the title's own: never split, the whole text is searched.
    assertEquals(PhoneCommand.MusicSearch("Muchacha ojos de papel de Almendra"), local("Poné la canción Muchacha ojos de papel de Almendra"))
    assertEquals(PhoneCommand.MusicSearch("Artaud de Spinetta"), local("Poné el disco Artaud de Spinetta"))
    // «Algo de X», «música de X»: an artist or a genre; not told apart.
    assertEquals(MusicKind.AUTO, (local("Poné algo de jazz") as PhoneCommand.MusicSearch).kind)
  }

  @Test fun searchesOpeningTransportAndQuestionsStayWhatTheyAre() {
    assertEquals(PhoneCommand.SpotifySearch("Billordo"), local("Buscá Billordo en Spotify"))
    assertEquals(PhoneRoute.Instinct, parser.parse("Mostrame los discos de Billordo"))
    assertEquals(PhoneCommand.OpenApp("spotify"), local("Abrí Spotify"))
    assertEquals(PhoneCommand.Media(MediaOp.PLAY, MediaApp.SPOTIFY.packageName), local("Reanudá Spotify"))
    assertEquals(PhoneCommand.Media(MediaOp.PLAY, MediaApp.YOUTUBE.packageName), local("Seguí con la música en YouTube"))
    assertEquals(PhoneCommand.Media(MediaOp.PAUSE, MediaApp.SPOTIFY.packageName), local("Pausá Spotify"))
    assertEquals(PhoneCommand.Media(MediaOp.STATUS), local("¿Qué está sonando?"))
    assertEquals(PhoneCommand.Media(MediaOp.STOP), local("Pará la música"))
    assertEquals(PhoneCommand.Media(MediaOp.PLAY), local("Seguí con la música"))
  }

  @Test fun negationsCompoundsAndSettingsAreNotPlaybackRequests() {
    assertEquals(PhoneRoute.Instinct, parser.parse("No pongas Billordo en Spotify"))
    assertEquals(PhoneRoute.Instinct, parser.parse("¿Qué canción es De Música Ligera?"))
    assertTrue(parser.parse("Poné Billordo en Spotify y bajá el volumen") is PhoneRoute.Unsupported)
    assertTrue(parser.parse("Reproducir Jazz y pausar YouTube en Spotify") is PhoneRoute.Unsupported)
    assertFalse(parser.parse("Poné el volumen al 20 por ciento en Spotify") is PhoneRoute.Local)
    // «Poné …» alone is not a title: other grammars keep their requests.
    assertEquals(PhoneCommand.Timer(600), local("Poné un timer de diez minutos"))
    assertEquals(PhoneCommand.Volume(VolumeOp.SET, 30), local("Poné el volumen al 30"))
    assertFalse((parser.parse("Poné el tema oscuro") as? PhoneRoute.Local)?.command is PhoneCommand.MusicSearch)
    assertFalse((parser.parse("Poné a cargar el teléfono") as? PhoneRoute.Local)?.command is PhoneCommand.MusicSearch)
    assertTrue(parser.parse("Poné música") is PhoneRoute.Clarify)
    assertTrue(parser.parse("Poné música de") is PhoneRoute.Clarify)
  }

  @Test fun titlesKeepTheirSpellingAccentsAndSigns() {
    assertEquals(PhoneCommand.MusicSearch("Björk & París", MediaApp.YOUTUBE), local("Reproducir \"Björk & París\" en YouTube."))
    assertEquals(PhoneCommand.MusicSearch("Canción de Alicia en el país", MediaApp.SPOTIFY), local("Reproducí «Canción de Alicia en el país» en Spotify"))
    // Titles with words that look like orders are titles.
    assertEquals(PhoneCommand.MusicSearch("Cuando pase el temblor", MediaApp.SPOTIFY), local("Poné Cuando pase el temblor en Spotify"))
    assertEquals(PhoneCommand.MusicSearch("Yo y para ti", MediaApp.SPOTIFY), local("Reproducir Yo y para ti en Spotify"))
    assertEquals(PhoneCommand.MusicSearch("Pará de llorar", kind = MusicKind.TRACK, title = "Pará de llorar"), local("Poné la canción «Pará de llorar»"))
  }

  @Test fun theIntentCarriesTheDocumentedFocusAndExtrasForEachKind() {
    fun extras(command: PhoneCommand.MusicSearch) = NativeIntentSpec.forCommand(command)!!.stringExtras
    val auto = extras(PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY))
    assertEquals(mapOf("query" to "Billordo", "android.intent.extra.focus" to "vnd.android.cursor.item/*"), auto)
    assertEquals(mapOf("query" to "Billordo", "android.intent.extra.focus" to "vnd.android.cursor.item/artist", "android.intent.extra.artist" to "Billordo"),
      extras(PhoneCommand.MusicSearch("Billordo", kind = MusicKind.ARTIST, artist = "Billordo")))
    assertEquals(mapOf("query" to "Crimen Gustavo Cerati", "android.intent.extra.focus" to "vnd.android.cursor.item/audio",
      "android.intent.extra.title" to "Crimen", "android.intent.extra.artist" to "Gustavo Cerati"),
      extras(PhoneCommand.MusicSearch("Crimen Gustavo Cerati", kind = MusicKind.TRACK, title = "Crimen", artist = "Gustavo Cerati")))
    assertEquals(mapOf("query" to "Artaud", "android.intent.extra.focus" to "vnd.android.cursor.item/album", "android.intent.extra.album" to "Artaud"),
      extras(PhoneCommand.MusicSearch("Artaud", kind = MusicKind.ALBUM, album = "Artaud")))
    assertEquals(mapOf("query" to "Domingo", "android.intent.extra.focus" to "vnd.android.cursor.item/playlist", "android.intent.extra.playlist" to "Domingo"),
      extras(PhoneCommand.MusicSearch("Domingo", kind = MusicKind.PLAYLIST)))
    val spec = NativeIntentSpec.forCommand(PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY))!!
    assertEquals("android.media.action.MEDIA_PLAY_FROM_SEARCH", spec.action)
    assertEquals(MediaApp.SPOTIFY.packageName, spec.preferredPackage)
    assertNull(spec.dataUri)
  }

  @Test fun storedCommandsFromBeforeKeepWorkingAndNewOnesRoundTrip() {
    // As stored before 1.50.0 (history, learned phrases, workflows, Instinct): AUTO.
    assertEquals(PhoneCommand.MusicSearch("Soda Stereo", MediaApp.SPOTIFY),
      PhoneCommandCodec.decode(JSONObject("""{"type":"music","query":"Soda Stereo","app":"SPOTIFY"}""")))
    assertEquals(PhoneCommand.MusicSearch("Soda Stereo"), PhoneCommandCodec.decode(JSONObject("""{"type":"music","query":"Soda Stereo"}""")))
    // An AUTO request is still written the old way.
    assertEquals(setOf("type", "query", "app"), PhoneCommandCodec.encode(PhoneCommand.MusicSearch("x", MediaApp.SPOTIFY)).keys().asSequence().toSet())
    for (command in listOf(
      PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY, MusicKind.ARTIST, artist = "Billordo"),
      PhoneCommand.MusicSearch("Crimen Cerati", null, MusicKind.TRACK, title = "Crimen", artist = "Cerati"),
      PhoneCommand.MusicSearch("Artaud", MediaApp.YOUTUBE, MusicKind.ALBUM, album = "Artaud"),
      PhoneCommand.MusicSearch("Domingo", MediaApp.SPOTIFY, MusicKind.PLAYLIST))) {
      assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    }
    for (bad in listOf("""{"type":"music","query":"x","kind":"ARTIST"}""", """{"type":"music","query":"x","kind":"AUTO","title":"x"}""",
      """{"type":"music","query":"x","kind":"GENRE"}""", """{"type":"music","query":"x","extra":"y"}""")) {
      try { PhoneCommandCodec.decode(JSONObject(bad)); fail(bad) } catch (_: Exception) {}
    }
  }

  @Test fun summariesSayPlayNotSearch() {
    assertEquals("Reproducir Billordo en Spotify", PhoneCommandCodec.summary(PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY)))
    assertEquals("Reproducir música de Billordo", PhoneCommandCodec.summary(PhoneCommand.MusicSearch("Billordo", kind = MusicKind.ARTIST, artist = "Billordo")))
    assertEquals("Reproducir la playlist «Domingo» en Spotify",
      PhoneCommandCodec.summary(PhoneCommand.MusicSearch("Domingo", MediaApp.SPOTIFY, MusicKind.PLAYLIST)))
    assertEquals("Buscar en Spotify: Billordo", PhoneCommandCodec.summary(PhoneCommand.SpotifySearch("Billordo")))
  }

  @Test fun anExplicitSearchIsNeverFollowedAsPlayback() {
    val search = PhoneCommand.SpotifySearch("Billordo")
    val opened = PhoneActionResult("Búsqueda abierta en Spotify.", outcome = PhoneActionOutcome.HANDOFF)
    assertEquals(0L, OutcomeSettling.timeoutMillis(search, opened))
    assertEquals(OutcomeVerdict.NOT_OBSERVABLE, ActionOutcomeRules.judge(search, null, null, opened).verdict)
  }

  @Test fun theCardSaysWhatWasObserved() {
    val command = PhoneCommand.MusicSearch("Billordo", MediaApp.SPOTIFY)
    val verified = ResultCardText.of(OutcomeVerdict.VERIFIED, command, "Le pedí a Spotify que reproduzca Billordo.",
      "Reproduciendo «Tema uno» de Billordo en Spotify.")
    assertEquals("Reproduciendo «Tema uno» de Billordo en Spotify.", verified.line)
    val unverified = ResultCardText.of(OutcomeVerdict.NOT_OBSERVABLE, command, "Le pedí a Spotify que reproduzca Billordo.",
      "Envié la solicitud a Spotify, pero no pude verificar la reproducción.")
    assertEquals("Se lo pasé a la app", unverified.title)
    assertEquals("Envié la solicitud a Spotify, pero no pude verificar la reproducción.", unverified.line)
    val failed = ResultCardText.of(OutcomeVerdict.NOT_ACHIEVED, command, "Le pedí a Spotify que reproduzca Billordo.", "Spotify no inició la reproducción.")
    assertEquals("No se pudo", failed.title)
    assertEquals("Spotify no inició la reproducción.", failed.reason)
  }
}
