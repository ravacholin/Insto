package com.example.phone

import com.example.phone.OmniremoteAdapter.Control
import com.example.phone.TeachableActions.Built
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The catalogue of teachable actions (docs/APRENDIZAJE.md): every registered capability is either offered or excluded
 * with a reason, every action builds, validates and round-trips, and Omniremote actions follow what each device
 * announced. Pure JVM: nothing here can execute an action.
 */
class TeachableActionsTest {
  private fun ok(id: String, values: Map<String, String>): PhoneCommand {
    val built = TeachableActions.action(id)!!.build(values)
    assertTrue("$id $values → $built", built is Built.Ok)
    return (built as Built.Ok).command
  }

  private fun invalid(id: String, values: Map<String, String>): String {
    val built = TeachableActions.action(id)!!.build(values)
    assertTrue("$id $values → $built", built is Built.Invalid)
    return (built as Built.Invalid).message
  }

  /** The example, and one variant per value of each choice: what the action can produce. */
  private fun variants(action: TeachableActions.Action): List<PhoneCommand> = buildList {
    add(action.example)
    action.params.filter { it.kind == TeachableActions.Kind.CHOICE }.forEach { param ->
      (param.choices.map { it.value } + "").forEach { add(action.example + (param.key to it)) }
    }
  }.mapNotNull { (action.build(it) as? Built.Ok)?.command }

  private fun universe(): Set<String> = buildSet {
    PhoneCommand::class.java.declaredClasses
      .filter { PhoneCommand::class.java.isAssignableFrom(it) && it != PhoneCommand.Platform::class.java }
      .forEach { add("type:${it.simpleName}") }
    PlatformAction.entries.filter { it != PlatformAction.INSTINCT_CAPABILITY }.forEach { add("platform:${it.name}") }
    InstinctCapabilities.specs.keys.forEach { add("instinct:$it") }
    LocalIntentRegistry.default.definitions.forEach { add("intent:${it.id}") }
  }

  @Test fun everyRegisteredCapabilityIsOfferedOrExcludedWithAReason() {
    val covered = TeachableActions.actions.flatMap(::variants).flatMap(TeachableActions::keysOf).toSet()
    val all = universe()
    val omitted = all - covered - TeachableActions.excluded.keys
    assertEquals("Capacidades sin clasificar: agregalas al catálogo o a «excluded» con el motivo", emptySet<String>(), omitted)
    val stale = TeachableActions.excluded.keys - all
    assertEquals("Exclusiones de capacidades que ya no existen", emptySet<String>(), stale)
    val both = TeachableActions.excluded.keys intersect covered
    assertEquals("Excluidas pero ofrecidas a la vez", emptySet<String>(), both)
    TeachableActions.excluded.forEach { (key, reason) -> assertTrue(key, reason.length >= 20) }
  }

  @Test fun everyActionBuildsIsTeachableRoundTripsAndIsRecognizedForEditing() {
    val ids = TeachableActions.actions.map { it.id }
    assertEquals("ids repetidos", ids.distinct(), ids)
    for (action in TeachableActions.actions) {
      for (command in variants(action)) {
        assertTrue("${action.id} $command", TeachableActions.teachable(command))
        val stored = (command as? PhoneCommand.OpenApp)?.copy(packageName = null) ?: command
        assertEquals(action.id, stored, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
        val (matched, values) = TeachableActions.match(command)!!
        assertEquals("${action.id} $command", action, matched)
        assertEquals(action.id, Built.Ok(command), matched.build(values))
        val description = TeachableActions.describe(command)
        assertTrue(description, description.isNotBlank() && "omniremote_" !in description)
      }
      assertTrue(action.id, action.label.isNotBlank() && action.params.all { it.label.isNotBlank() })
      action.params.filter { it.kind == TeachableActions.Kind.NUMBER }.forEach { assertTrue(action.id, it.min <= it.max) }
    }
  }

  @Test fun theParametersAreValidatedBeforeAnythingIsBuilt() {
    for ((id, values) in listOf(
      "volume_set" to mapOf("percent" to "101"), "volume_set" to mapOf("percent" to ""),
      "timer" to mapOf("minutes" to "0"), "timer" to mapOf("minutes" to "diez"),
      "navigate" to mapOf("place" to " "), "routine_run" to mapOf("routine" to " "),
      "alarm" to mapOf("time" to "25:00"), "alarm" to mapOf("time" to "7"), "alarm" to mapOf("time" to "07:00", "repeat" to "martes"),
      "mode_volume" to mapOf("minutes" to "60"), "brightness_set" to mapOf("percent" to "-1"),
      "open_app" to mapOf("app" to "Spotify"), "app_shortcut" to mapOf("shortcut" to "abc"),
      "arrival" to mapOf("contact" to "x".repeat(61)), "settings" to mapOf("kind" to "nfc"),
      "omniremote_volume" to mapOf("device" to "omniremote:3", "percent" to "150"),
      "omniremote_power" to mapOf("device" to "Tele del living", "on" to "true"),
      "omniremote_power" to mapOf("on" to "true"),
      "omniremote_open_link" to mapOf("device" to "omniremote:3", "url" to "ftp://example.org/a"),
      "omniremote_media" to mapOf("device" to "omniremote:3", "operation" to "reveal"),
      "omniremote_media" to mapOf("device" to "omniremote:3", "operation" to "play", "player" to "apple_music"),
      "omniremote_volume_step" to mapOf("device" to "omniremote:3", "direction" to "sideways"),
    )) invalid(id, values)
    assertEquals("Para traer al frente, elegí el reproductor.",
      invalid("omniremote_media", mapOf("device" to "omniremote:3", "operation" to "reveal")))
    assertEquals("Completá «Minutos».", invalid("timer", emptyMap()))
  }

  @Test fun omniremoteActionsMatchTheirCapabilitySchemas() {
    val remote = InstinctCapabilities.specs.values.filter { it.adapter == InstinctCapabilities.Adapter.OMNIREMOTE }
    assertEquals(9, remote.size)
    for (spec in remote) {
      val action = TeachableActions.action(spec.id)
      assertNotNull(spec.id, action)
      assertEquals(spec.id, spec.parameters.fields.keys, action!!.params.map { it.key }.toSet())
      val required = action.params.filter { it.required }.map { it.key }.toSet()
      assertTrue(spec.id, required.containsAll(spec.parameters.required))
      assertEquals(spec.id, Control.entries.single { it.capability == spec.id }, action.control)
      assertEquals(TeachableActions.Category.OMNIREMOTE, action.category)
    }
  }

  @Test fun theSavedReferenceIsTheDeviceIdAndTheOrderIsTyped() {
    val off = ok("omniremote_power", mapOf("device" to "omniremote:42", "on" to "false"))
    val params = JSONObject((off as PhoneCommand.Platform).content!!)
    assertEquals("omniremote:42", params.getString("device"))
    assertEquals(false, params.get("on"))
    val step = ok("omniremote_volume_step", mapOf("device" to "omniremote:42", "direction" to "up", "points" to "5"))
    assertEquals(5, JSONObject((step as PhoneCommand.Platform).content!!).get("points"))
    // The order the voice path builds (other key order) is the same action, so it can be taught and edited.
    val spoken = InstinctCapabilities.command("omniremote_volume_step", JSONObject().put("points", 5).put("direction", "up")
      .put("device", "omniremote:42"))
    assertEquals(TeachableActions.action("omniremote_volume_step"), TeachableActions.actionFor(spoken))
    assertEquals("omniremote:42", TeachableActions.deviceOf(spoken))
  }

  private fun device(type: String, commands: Set<String>, keys: Set<String> = emptySet(), fields: Set<String> = emptySet(),
    id: String = "omniremote:1", name: String = "Equipo") = TeachableActions.device(OmniremoteAdapter.Device(id,
      OmniremoteLocalProvider.controls(type, commands, keys, fields), name, type = type, commands = commands, keys = keys))

  @Test fun eachDeviceOffersOnlyTheControlsItAnnounced() {
    val androidTv = device("ANDROID_TV", setOf("POWER_ON", "POWER_OFF", "KEY", "GET_STATE"), setOf("VOL_UP", "VOL_DOWN"))
    assertEquals(listOf("omniremote_power", "omniremote_volume_step", "omniremote_state"),
      TeachableActions.forDevice(androidTv).map { it.id })
    assertEquals("Android TV o Google TV", androidTv.kind)
    val tizen = device("SAMSUNG_TIZEN", setOf("POWER_OFF", "POWER_ON", "SET_VOLUME", "SET_MUTE", "GET_STATE"), fields = setOf("volume"))
    assertEquals(listOf("omniremote_power", "omniremote_volume", "omniremote_mute", "omniremote_volume_step", "omniremote_state"),
      TeachableActions.forDevice(tizen).map { it.id })
    assertEquals("Samsung (Tizen)", tizen.kind)
    val imac = device("MACOS", setOf("POWER_ON", "POWER_OFF", "SET_VOLUME", "SET_MUTE", "GET_STATE", "MAC_MEDIA_LIST",
      "MAC_MEDIA_KEY", "MAC_OPEN_LINK"), fields = setOf("volume"))
    val macActions = TeachableActions.forDevice(imac).map { it.id }
    // A Mac never offers «Encender o apagar»: its POWER_OFF only sleeps the display, offered as such.
    assertFalse(macActions.contains("omniremote_power"))
    assertTrue(macActions.containsAll(listOf("omniremote_media", "omniremote_media_query", "omniremote_open_link",
      "omniremote_display_sleep", "omniremote_volume", "omniremote_mute")))
    val sleep = ok("omniremote_display_sleep", mapOf("device" to "omniremote:1"))
    assertEquals("iMac: Dormir la pantalla (la Mac sigue encendida)", TeachableActions.describe(sleep) { "iMac" })
    // A TV never offers the Mac's media, links or display.
    assertTrue(TeachableActions.forDevice(androidTv).none { it.control in setOf(Control.MEDIA, Control.OPEN_LINK, Control.DISPLAY_SLEEP) })
  }

  @Test fun theMacPlayersAreSpotifyAndYouTubeNeverAppleMusic() {
    val players = TeachableActions.action("omniremote_media")!!.params.single { it.key == "player" }.choices
    assertEquals(listOf("spotify", "spotify_app", "spotify_web", "youtube", "youtube_music"), players.map { it.value })
    assertTrue(players.none { "apple" in it.value || "Apple" in it.label })
    val pause = ok("omniremote_media", mapOf("device" to "omniremote:1", "operation" to "pause", "player" to "spotify_web"))
    assertEquals("iMac: Pausar · Spotify en Chrome", TeachableActions.describe(pause) { "iMac" })
    val reveal = ok("omniremote_media", mapOf("device" to "omniremote:1", "operation" to "reveal", "player" to "youtube_music"))
    assertEquals("OmniRemote: Traer al frente · YouTube Music", TeachableActions.describe(reveal))
  }

  @Test fun aRemovedRenamedOrChangedDeviceIsReportedNotGuessed() {
    val command = ok("omniremote_mute", mapOf("device" to "omniremote:5", "muted" to "true"))
    val tv = device("SAMSUNG_TIZEN", setOf("SET_MUTE"), id = "omniremote:5", name = "Tele del living")
    assertNull(TeachableActions.deviceProblem(command, listOf(tv)))
    // Renamed: the id is the reference, so the new name is shown and the phrase keeps working.
    val renamed = tv.copy(name = "Tele del comedor")
    assertNull(TeachableActions.deviceProblem(command, listOf(renamed)))
    assertEquals("Tele del comedor: Silenciar", TeachableActions.describe(command) { if (it == "omniremote:5") renamed.name else null })
    // Removed (or added again with another id): never redirected to a device with the same name.
    val readded = tv.copy(id = "omniremote:6")
    assertEquals("El dispositivo ya no está en OmniRemote. Elegí otro o borrá la frase.",
      TeachableActions.deviceProblem(command, listOf(readded)))
    assertEquals("Tele del living ya no anuncia ese control en OmniRemote.",
      TeachableActions.deviceProblem(command, listOf(tv.copy(controls = setOf(Control.POWER)))))
    assertEquals("No pude consultar OmniRemote ahora.", TeachableActions.deviceProblem(command, null))
    assertNull(TeachableActions.deviceProblem(PhoneCommand.Torch(true), emptyList()))
    // Disconnected: the saved action is unchanged and still teachable; nothing is rebuilt from a name.
    assertTrue(TeachableActions.teachable(command))
  }

  @Test fun theSearchFindsActionsByNameCategoryAndKeywordsWithoutAccents() {
    assertTrue(TeachableActions.search("ALARMA").any { it.id == "alarm" })
    assertTrue(TeachableActions.search("tele").any { it.id == "omniremote_power" })
    assertTrue(TeachableActions.search("pronóstico").any { it.id == "weather_forecast_tomorrow" })
    assertTrue(TeachableActions.search("brillo").any { it.id == "brightness_set" })
    assertTrue(TeachableActions.search("zzzz").isEmpty())
    assertTrue(TeachableActions.search(" ").isEmpty())
    assertEquals(TeachableActions.Category.entries, TeachableActions.categories.map { it.first })
    assertTrue(TeachableActions.categories.all { it.second.isNotEmpty() })
  }

  /** What the picker offered before this catalogue keeps being offered and recognized. */
  @Test fun thePreviousActionsAndStoredVariantsStayTeachable() {
    val before = listOf(
      PhoneCommand.Torch(true), PhoneCommand.Volume(VolumeOp.SET, 30), PhoneCommand.Platform(PlatformAction.SILENT_ON),
      PhoneCommand.Platform(PlatformAction.DND_OFF), PhoneCommand.Media(MediaOp.SEEK_FORWARD, seconds = 30),
      PhoneCommand.Media(MediaOp.RESUME_LAST), PhoneCommand.Scene("clase"), PhoneCommand.Scene("clase", end = true),
      PhoneCommand.SpotifySearch("jazz"), PhoneCommand.YouTubeSearch("jazz"), PhoneCommand.OpenApp("Spotify", "com.spotify.music"),
      PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, "Estudio"), PhoneCommand.Camera(true), PhoneCommand.Timer(240),
      PhoneCommand.ClockList(true), PhoneCommand.TimerControl(TimerOp.STATUS), PhoneCommand.Stopwatch(StopwatchOp.RESET),
      PhoneCommand.Navigate("Córdoba"), PhoneCommand.Route("Córdoba"), PhoneCommand.Arrival("Laura"),
      PhoneCommand.Platform(PlatformAction.BATTERY), PhoneCommand.Platform(PlatformAction.NOTIFICATION_LIST),
      PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE), PhoneCommand.Platform(PlatformAction.WEATHER_RAIN),
      WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY), WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW),
    )
    before.forEach { assertNotNull("$it", TeachableActions.actionFor(it)) }
    // Variants a written request produces: still teachable, without a form of their own.
    listOf(
      PhoneCommand.Alarm(7, 0, listOf(3)), PhoneCommand.Timer(90, "huevos"),
      PhoneCommand.TemporaryMode(ModeKind.DND, 3600, approximate = true),
      PhoneCommand.MusicSearch("Bohemian Rhapsody", kind = MusicKind.TRACK, title = "Bohemian Rhapsody"),
      PhoneCommand.Platform(PlatformAction.TIMER_DISMISS), PhoneCommand.Settings("conectividad"),
    ).forEach { assertTrue("$it", TeachableActions.teachable(it)) }
  }

  @Test fun callsMessagesFilesAndCalendarChangesAreNeverTeachable() {
    listOf(
      PhoneCommand.Dial("Ana"), PhoneCommand.CalendarEvent("Reunión", 1, 2), PhoneCommand.SavePlace("casa", "Colón 123"),
      PhoneCommand.Platform(PlatformAction.CALL_DIRECT, "+541112345678"),
      PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola"),
      PhoneCommand.Platform(PlatformAction.FILE_DELETE, "informe.pdf"),
      PhoneCommand.Platform(PlatformAction.CAPTURE_PHOTO), PhoneCommand.TimerControl(TimerOp.ADD, seconds = 60),
      PhoneCommand.Alarm(7, 0, date = "2027-01-15"),
      CalendarSelection(from = "2027-01-15").command(PlatformAction.CALENDAR_QUERY),
      CalendarSelection(title = "Reunión").command(PlatformAction.CALENDAR_DELETE),
      PhoneCommand.Platform(PlatformAction.CAPABILITY_HEALTH, "STATUS"),
    ).forEach { assertFalse("$it", TeachableActions.teachable(it)) }
    // The upcoming events are relative to the moment they are asked: that query is teachable, a fixed day is not.
    assertTrue(TeachableActions.teachable(CalendarSelection(next = true).command(PlatformAction.CALENDAR_QUERY)))
  }

  @Test fun theCodecSummaryNamesOmniremoteActionsInSpanish() {
    val volume = ok("omniremote_volume", mapOf("device" to "omniremote:1", "percent" to "25"))
    assertEquals("OmniRemote: Volumen al 25 %", PhoneCommandCodec.summary(volume))
    val link = ok("omniremote_open_link", mapOf("device" to "omniremote:1", "url" to "https://www.youtube.com/watch?v=1"))
    assertEquals("OmniRemote: Abrir www.youtube.com", PhoneCommandCodec.summary(link))
  }
}
