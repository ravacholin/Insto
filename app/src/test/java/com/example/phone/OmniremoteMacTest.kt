package com.example.phone

import com.example.phone.OmniremoteAdapter.Control
import com.example.phone.OmniremoteMac.Operation
import com.example.phone.OmniremoteMac.Player
import com.example.phone.OmniremoteMac.Service
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Mac control through Omniremote (docs/OMNIREMOTE-MAC.md): grammar, source choice, links and volume steps. Pure. */
class OmniremoteMacTest {
  private fun order(text: String) = requireNotNull(OmniremoteCommands.parse(text)) { "sin orden: $text" }

  private fun row(id: String, service: String, playback: String? = null, actions: List<String> = emptyList()) =
    JSONObject().put("sourceId", id).put("service", service).apply {
      playback?.let { put("playback", it) }
      if (actions.isNotEmpty()) put("actions", JSONArray(actions))
    }

  private fun listing(vararg rows: JSONObject, issues: List<String> = emptyList()) =
    OmniremoteMac.parse(JSONObject().put("sources", JSONArray(rows.toList())).put("issues", JSONArray(issues)))

  // ---- Grammar: voseo and natural variants ----

  @Test fun `directed media orders keep verb, player and target`() {
    val cases = mapOf(
      "Reanudá Spotify en la Mac" to Triple("play", "spotify", "la mac"),
      "Pausá YouTube en la Mac" to Triple("pause", "youtube", "la mac"),
      "Play pausa en la iMac" to Triple("play_pause", null, "la imac"),
      "Pasá de canción en la Mac" to Triple("next", null, "la mac"),
      "Volvé a la canción anterior en la iMac" to Triple("previous", null, "la imac"),
      "Mostrame Spotify en la Mac" to Triple("reveal", "spotify", "la mac"),
      "Traé YouTube al frente en la iMac" to Triple("reveal", "youtube", "la imac"),
      "Pausá Spotify web en la Mac" to Triple("pause", "spotify_web", "la mac"),
      "Pausá Spotify en Chrome en la Mac" to Triple("pause", "spotify_web", "la mac"),
      "Reanudá la app de Spotify en la iMac" to Triple("play", "spotify_app", "la imac"),
      "Poné en pausa YouTube Music en la compu" to Triple("pause", "youtube_music", "la compu"),
      "Pausá la música en la Mac" to Triple("pause", null, "la mac"),
      "Siguiente canción de Spotify en la Mac" to Triple("next", "spotify", "la mac"),
      "Por favor, pausá Spotify en la Mac" to Triple("pause", "spotify", "la mac"),
    )
    for ((text, expected) in cases) {
      val parsed = order(text)
      assertEquals(text, Control.MEDIA, parsed.control)
      assertTrue(text, parsed.explicit)
      assertEquals(text, expected.first, parsed.params["operation"])
      assertEquals(text, expected.second, parsed.params["player"])
      assertEquals(text, expected.third, parsed.target)
    }
  }

  @Test fun `apple music is refused, never controlled or suggested`() {
    for (text in listOf("Pausá Apple Music en la Mac", "Reanudá iTunes en la iMac", "¿Está sonando Apple Music en la Mac?")) {
      val parsed = order(text)
      assertNotNull(text, parsed.refusal)
      assertTrue(parsed.refusal!!.contains("Apple Music"))
      assertNull(text, parsed.params["player"])
    }
    // Omniremote may still report it: the listing drops it before any choice.
    val found = listing(row("app:com.apple.Music:1", "MUSIC", "PLAYING"), row("tab:1", "YOUTUBE", "PAUSED"))
    assertEquals(listOf(Service.YOUTUBE), found.sources.map { it.service })
    assertEquals(1, found.excluded)
    assertFalse(OmniremoteMac.inventory(found, "la iMac").contains("Música"))
    // Only Apple Music open: nothing compatible, nothing sent.
    val onlyMusic = listing(row("app:com.apple.Music:1", "MUSIC", "PLAYING"))
    assertTrue(OmniremoteMac.choose(onlyMusic, null, Operation.PAUSE, "la iMac") is OmniremoteMac.Choice.Missing)
    assertTrue(OmniremoteMac.choose(onlyMusic, Player.SPOTIFY, Operation.PAUSE, "la iMac") is OmniremoteMac.Choice.Missing)
  }

  @Test fun `volume steps, numeric steps and absolute levels stay distinct`() {
    val up = order("Subí el volumen de la Mac")
    assertEquals(Control.VOLUME_STEP, up.control)
    assertEquals(mapOf("direction" to "up"), up.params)
    assertEquals(mapOf("direction" to "up"), order("Subí un poco el volumen de la Mac").params)
    assertEquals(mapOf("direction" to "down", "points" to 10), order("Bajá diez puntos el volumen de la computadora").params)
    assertEquals(mapOf("direction" to "up", "points" to 15), order("Subile el volumen a la iMac 15 %").params)
    assertEquals("la computadora", order("Bajá diez puntos el volumen de la computadora").target)
    // Absolute: the existing form, untouched.
    val absolute = order("Subí el volumen de la tele al 30")
    assertEquals(Control.VOLUME, absolute.control)
    assertEquals(OmniremoteAdapter.Setting.Volume(30), absolute.setting)
    assertFalse(absolute.explicit)
    assertEquals(Control.VOLUME, order("Poné el volumen de la Mac al 30 por ciento").control)
  }

  @Test fun `queries are read as questions with or without marks`() {
    assertEquals(mapOf("field" to "volume"), order("¿A qué volumen está la iMac?").params)
    assertEquals(mapOf("field" to "volume"), order("qué volumen tiene la Mac").params)
    assertEquals(mapOf("field" to "muted"), order("¿Está muteada la Mac?").params)
    assertEquals(mapOf("field" to "muted"), order("¿Está silenciada la iMac?").params)
    assertEquals(mapOf("field" to "reachable"), order("¿Está accesible la iMac?").params)
    assertEquals(Control.STATE, order("¿Está accesible la iMac?").control)
    val playing = order("¿Está reproduciendo Spotify en la Mac?")
    assertEquals(Control.MEDIA_QUERY, playing.control)
    assertEquals(mapOf("player" to "spotify"), playing.params)
    val players = order("¿Qué reproductores están abiertos en la Mac?")
    assertEquals(Control.MEDIA_QUERY, players.control)
    assertTrue(players.params.isEmpty())
    assertEquals("la mac", players.target)
  }

  @Test fun `links come from the request or the shared text and only http or https`() {
    val explicit = order("Abrí https://www.youtube.com/watch?v=abc123 en la Mac")
    assertEquals(Control.OPEN_LINK, explicit.control)
    assertEquals("https://www.youtube.com/watch?v=abc123", explicit.params["url"])
    val shared = order("Abrí este enlace en la iMac")
    assertTrue(shared.sharedLink)
    assertNull(shared.params["url"])
    assertTrue(order("Abrí este video en la Mac").sharedLink)
    assertNotNull(order("Abrí https://a.example/x y https://b.example/y en la Mac").refusal)

    assertTrue(OmniremoteMac.validLink("https://example.org/a?b=c"))
    assertTrue(OmniremoteMac.validLink("http://example.org"))
    for (bad in listOf("javascript:alert(1)", "file:///etc/passwd", "ftp://example.org", "https://user:pw@example.org",
      "https:///nohost", "https://exa mple.org", "intent://x#Intent;end", "")) assertFalse(bad, OmniremoteMac.validLink(bad))
    assertEquals(listOf("https://example.org/a"), OmniremoteMac.links("mirá esto: https://example.org/a."))
    assertTrue(OmniremoteMac.links("javascript:alert(1) file:///x").isEmpty())
    // The capability validates again.
    assertTrue(runCatching { InstinctCapabilities.command("omniremote_open_link",
      JSONObject().put("device", "omniremote:7").put("url", "javascript:alert(1)")) }.isFailure)
    assertTrue(runCatching { InstinctCapabilities.command("omniremote_open_link",
      JSONObject().put("device", "omniremote:7").put("url", "https://example.org")) }.isSuccess)
  }

  @Test fun `display sleep and power off of the Mac`() {
    val sleep = order("Apagá la pantalla de la Mac")
    assertEquals(Control.DISPLAY_SLEEP, sleep.control)
    assertEquals("la mac", sleep.target)
    assertEquals(Control.DISPLAY_SLEEP, order("Dormí la pantalla de la iMac").control)
    // «Apagá la Mac» stays the power form; the resolver turns it into display sleep for a Mac.
    assertEquals(Control.POWER, order("Apagá la Mac").control)
  }

  @Test fun `local orders are not taken as remote`() {
    for (text in listOf("Pausá Spotify", "Volvé a la canción anterior", "Subí el volumen", "Pausá Spotify en el celular",
      "Pausá Spotify en 5 minutos", "Abrí YouTube", "No pauses Spotify en la Mac", "Pausá Spotify en la Mac y apagá la luz")) {
      val parsed = OmniremoteCommands.parse(text)
      assertTrue(text, parsed == null || !parsed.explicit)
    }
    // A name that is no device leaves the phone's own reading in place (resolve answers null for it).
    assertEquals("la musica", order("Subí el volumen de la música").target)
  }

  // ---- Source choice ----

  @Test fun `spotify app and web open together are told apart`() {
    val both = listing(row("app:spotify:1", "SPOTIFY", "PAUSED"), row("tab:9", "SPOTIFY_WEB", "PAUSED"))
    assertTrue(OmniremoteMac.choose(both, Player.SPOTIFY, Operation.PLAY, "la iMac") is OmniremoteMac.Choice.Ambiguous)
    assertEquals("app:spotify:1", (OmniremoteMac.choose(both, Player.SPOTIFY_APP, Operation.PLAY, "la iMac") as OmniremoteMac.Choice.One).source.id)
    assertEquals("tab:9", (OmniremoteMac.choose(both, Player.SPOTIFY_WEB, Operation.PLAY, "la iMac") as OmniremoteMac.Choice.One).source.id)
    // The playing one is the only one a pause can mean.
    val oneplays = listing(row("app:spotify:1", "SPOTIFY", "PLAYING"), row("tab:9", "SPOTIFY_WEB", "PAUSED"))
    assertEquals("app:spotify:1", (OmniremoteMac.choose(oneplays, Player.SPOTIFY, Operation.PAUSE, "la iMac") as OmniremoteMac.Choice.One).source.id)
    assertEquals("tab:9", (OmniremoteMac.choose(oneplays, Player.SPOTIFY, Operation.PLAY, "la iMac") as OmniremoteMac.Choice.One).source.id)
    // Naming the app never reaches the web player, even when only the web player is open.
    val webOnly = listing(row("tab:9", "SPOTIFY_WEB", "PLAYING"))
    assertTrue(OmniremoteMac.choose(webOnly, Player.SPOTIFY_APP, Operation.PAUSE, "la iMac") is OmniremoteMac.Choice.Missing)
    val ambiguity = OmniremoteMac.choose(both, Player.SPOTIFY, Operation.PLAY, "la iMac") as OmniremoteMac.Choice.Ambiguous
    assertTrue(ambiguity.message, ambiguity.message.contains("Spotify web"))
  }

  @Test fun `several youtube tabs`() {
    val tabs = listing(row("tab:1", "YOUTUBE", "PAUSED"), row("tab:2", "YOUTUBE", "PLAYING"), row("tab:3", "YOUTUBE_MUSIC", "PLAYING"))
    // YouTube is not YouTube Music.
    assertEquals("tab:2", (OmniremoteMac.choose(tabs, Player.YOUTUBE, Operation.PAUSE, "la Mac") as OmniremoteMac.Choice.One).source.id)
    assertEquals("tab:1", (OmniremoteMac.choose(tabs, Player.YOUTUBE, Operation.PLAY, "la Mac") as OmniremoteMac.Choice.One).source.id)
    assertEquals("tab:3", (OmniremoteMac.choose(tabs, Player.YOUTUBE_MUSIC, Operation.NEXT, "la Mac") as OmniremoteMac.Choice.One).source.id)
    val same = listing(row("tab:1", "YOUTUBE", "PLAYING"), row("tab:2", "YOUTUBE", "PLAYING"))
    val ambiguous = OmniremoteMac.choose(same, Player.YOUTUBE, Operation.PAUSE, "la Mac") as OmniremoteMac.Choice.Ambiguous
    assertTrue(ambiguous.message, ambiguous.message.contains("2 pestañas"))
    // Without a player and two things playing: ask; with one playing: that one.
    assertTrue(OmniremoteMac.choose(tabs, null, Operation.PAUSE, "la Mac") is OmniremoteMac.Choice.Ambiguous)
    val one = listing(row("tab:1", "YOUTUBE", "PAUSED"), row("app:spotify:1", "SPOTIFY", "PLAYING"))
    assertEquals("app:spotify:1", (OmniremoteMac.choose(one, null, Operation.NEXT, "la Mac") as OmniremoteMac.Choice.One).source.id)
  }

  @Test fun `closed sources, unsupported actions and issues`() {
    val none = listing(issues = listOf("CHROME_JAVASCRIPT"))
    val missing = OmniremoteMac.choose(none, Player.YOUTUBE, Operation.PAUSE, "la Mac") as OmniremoteMac.Choice.Missing
    assertTrue(missing.message, missing.message.contains("YouTube") && missing.message.contains("JavaScript"))
    val limited = listing(row("tab:1", "YOUTUBE", "PLAYING", listOf("PLAY", "PAUSE")))
    assertTrue(OmniremoteMac.choose(limited, Player.YOUTUBE, Operation.PREVIOUS, "la Mac") is OmniremoteMac.Choice.Unsupported)
    assertTrue(OmniremoteMac.choose(limited, Player.YOUTUBE, Operation.PAUSE, "la Mac") is OmniremoteMac.Choice.One)
    // Malformed rows and oversized IDs are skipped, not trusted.
    val odd = OmniremoteMac.parse(JSONObject().put("sources", JSONArray().put("x").put(row("", "SPOTIFY"))
      .put(row("a".repeat(129), "SPOTIFY")).put(row("ok", "SPOTIFY"))))
    assertEquals(listOf("ok"), odd.sources.map { it.id })
    assertEquals("No hay Spotify ni YouTube abiertos en la Mac.", OmniremoteMac.inventory(listing(), "la Mac"))
  }

  @Test fun `a numeric step never treats a missing read as zero`() {
    assertNull(OmniremoteMac.stepTarget(null, up = false, points = 10))
    assertEquals(30, OmniremoteMac.stepTarget(40, up = false, points = 10))
    assertEquals(100, OmniremoteMac.stepTarget(95, up = true, points = 10))
    assertEquals(0, OmniremoteMac.stepTarget(5, up = false, points = 10))
  }

  @Test fun `controls follow what the device announced and stay compatible with older installs`() {
    val mac = OmniremoteLocalProvider.controls("MACOS", setOf("GET_STATE", "KEY", "POWER_ON", "POWER_OFF", "SET_VOLUME",
      "SET_MUTE", "MAC_OPEN_LINK", "MAC_MEDIA_LIST", "MAC_MEDIA_STATE", "MAC_MEDIA_KEY", "MAC_MEDIA_REVEAL"),
      setOf("VOL_UP", "VOL_DOWN", "MUTE"), setOf("controlReachable", "volume", "muted"))
    assertEquals(Control.entries.toSet(), mac)
    // An older Omniremote: no Mac media, no links, no keys list.
    val old = OmniremoteLocalProvider.controls("", setOf("GET_STATE", "POWER_ON", "POWER_OFF", "SET_VOLUME", "SET_MUTE"),
      emptySet(), setOf("volume", "muted"))
    assertEquals(setOf(Control.POWER, Control.VOLUME, Control.MUTE, Control.VOLUME_STEP, Control.STATE), old)
    // Samsung: relative volume by key, never Mac media or display sleep.
    val samsung = OmniremoteLocalProvider.controls("SAMSUNG_TIZEN", setOf("GET_STATE", "KEY", "POWER_ON", "POWER_OFF", "TEXT"),
      setOf("VOL_UP", "VOL_DOWN", "MUTE"), setOf("controlReachable"))
    assertEquals(setOf(Control.POWER, Control.VOLUME_STEP, Control.STATE), samsung)
    // A TV that somehow announces MAC_MEDIA_* is still not a Mac.
    assertFalse(Control.MEDIA in OmniremoteLocalProvider.controls("ANDROID_TV", setOf("MAC_MEDIA_LIST", "MAC_MEDIA_KEY"), emptySet(), emptySet()))
  }

  @Test fun `capabilities validate their enumerations`() {
    val device = "omniremote:7"
    assertTrue(runCatching { InstinctCapabilities.command("omniremote_media",
      JSONObject().put("device", device).put("operation", "pause").put("player", "youtube")) }.isSuccess)
    assertTrue(runCatching { InstinctCapabilities.command("omniremote_media",
      JSONObject().put("device", device).put("operation", "pause").put("player", "apple_music")) }.isFailure)
    assertTrue(runCatching { InstinctCapabilities.command("omniremote_volume_step",
      JSONObject().put("device", device).put("direction", "up").put("points", 101)) }.isFailure)
    assertTrue(runCatching { InstinctCapabilities.command("omniremote_state",
      JSONObject().put("device", device).put("field", "power")) }.isFailure)
    val query = InstinctCapabilities.command("omniremote_state", JSONObject().put("device", device).put("field", "volume"))
    assertEquals(ActionEffect.READ_ONLY, ActionEffect.of(query))
    assertTrue(InstinctCapabilities.isOmniremote(query))
  }
}
