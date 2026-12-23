package com.example.phone

import org.json.JSONObject

/**
 * The one catalogue of actions a person can bind to their own words (docs/APRENDIZAJE.md, «Catálogo de acciones
 * enseñables»). «Enseñar a Insto», «Corregir interpretación» and «Frases aprendidas» all pick from it, and
 * [teachable] (behind [com.example.data.LearnedPhraseStore.allowsManual]) is derived from it: adding an [Action]
 * here is what makes a capability selectable, teachable and editable.
 *
 * It only describes and builds commands. It executes nothing, opens no connection and asks no model: an action is
 * built from its own typed parameters and validated the way a stored command is ([PhoneCommandCodec], or
 * [InstinctCapabilities.command] for Omniremote). Every capability Insto registers is classified in [excluded] when it
 * is not offered here, with the reason; a JVM test keeps that classification complete.
 */
internal object TeachableActions {
  enum class Category(val label: String, val keywords: String) {
    CLOCK("Alarmas, temporizadores y cronómetro", "alarma alarmas despertador reloj temporizador timer cronometro posponer"),
    SOUND("Sonido, volumen, brillo y linterna", "volumen sonido silencio vibrar vibracion no molestar brillo pantalla linterna luz"),
    MODES("Modos temporales y escenas", "modo modos temporal escena escenas restaurar por un rato"),
    MEDIA("Música y video", "musica cancion tema spotify youtube reproducir pausar parar siguiente anterior adelantar buscar"),
    APPS("Apps, accesos directos y ajustes", "app apps aplicacion abrir camara foto video acceso directo atajo ajustes wifi bluetooth accesibilidad"),
    ROUTINES("Rutinas", "rutina rutinas"),
    MAPS("Navegación y transporte", "mapa mapas navegar llevame ruta cuanto tardo colectivo transporte caminando bici auto buscar cerca"),
    MESSAGES("Avisos de llegada", "avisar avisale llegada llego mensaje whatsapp"),
    AGENDA("Agenda", "agenda calendario eventos proximo proxima reunion turno"),
    WEATHER("Clima", "clima tiempo lluvia llover temperatura pronostico smn ropa alerta tormenta"),
    PHONE("Información y herramientas del teléfono", "bateria notificaciones marcador archivos grabadora telefono"),
    OMNIREMOTE("Otros dispositivos (OmniRemote)", "omniremote tele tv televisor mac imac computadora samsung google android tv"),
  }

  /** How a parameter is entered. [APP] is «label\npackage»; [DEVICE] an Omniremote device id, never its name. */
  enum class Kind { NUMBER, TEXT, CHOICE, TIME, APP, ROUTINE, SCENE, SHORTCUT, DEVICE, URL }

  data class Choice(val value: String, val label: String)

  /**
   * One parameter. [example] is a valid value: the preview's sample and what the catalogue test builds. An optional
   * parameter left blank is simply absent from the command ([required] false).
   */
  data class Param(
    val key: String,
    val label: String,
    val kind: Kind,
    val example: String,
    val required: Boolean = true,
    val min: Int = 0,
    val max: Int = 0,
    val maxLength: Int = 200,
    val choices: List<Choice> = emptyList(),
    val hint: String? = null,
  )

  /** What an action needs on this phone besides Insto itself; checked by the picker to show its state. */
  enum class Needs(val label: String) {
    NONE(""),
    NOTIFICATION_ACCESS("acceso a notificaciones"),
    CALENDAR("permiso de calendario"),
    LOCATION("permiso de ubicación"),
    NETWORK("conexión a Internet"),
    SHORTCUTS("acceso a los accesos directos de Android"),
    ROUTINES("una rutina configurada"),
    SCENES("una escena en Ajustes › Escenas"),
    OMNIREMOTE("OmniRemote con un dispositivo registrado"),
  }

  sealed interface Built {
    data class Ok(val command: PhoneCommand) : Built
    data class Invalid(val message: String) : Built
  }

  class Action internal constructor(
    val id: String,
    val label: String,
    val category: Category,
    val params: List<Param> = emptyList(),
    val needs: Needs = Needs.NONE,
    /** What stays true when it runs: a confirmation, a review card, what it does not do. Shown before saving. */
    val note: String? = null,
    /** For Omniremote: the control a device must announce to offer this action. */
    val control: OmniremoteAdapter.Control? = null,
    val keywords: String = "",
    private val make: (Values) -> PhoneCommand,
    private val extract: (PhoneCommand) -> Map<String, String>?,
  ) {
    /** The example values: what the preview shows and the catalogue test builds. */
    val example: Map<String, String> get() = params.associate { it.key to it.example }

    /** True when choosing the action is enough: there is nothing to type or choose. */
    val fixed: Boolean get() = params.isEmpty()

    /** Validates [values] (by [Param.key]) and builds the command, the way a stored one is validated. */
    fun build(values: Map<String, String>): Built = try {
      val checked = Values(params, values)
      val command = make(checked)
      // The codec stores what is said; an app's package travels beside it in the store, so it is compared apart.
      val decoded = PhoneCommandCodec.decode(PhoneCommandCodec.encode(command))
      require(decoded == command || command is PhoneCommand.OpenApp && decoded == command.copy(packageName = null))
      Built.Ok(command)
    } catch (invalid: InvalidValue) {
      Built.Invalid(invalid.message.orEmpty())
    } catch (_: Exception) {
      Built.Invalid("Hay un valor que no es válido. Revisalo.")
    }

    /** The values that rebuild exactly [command], or null when this action did not produce it. */
    fun values(command: PhoneCommand): Map<String, String>? = runCatching { extract(command) }.getOrNull()
      ?.takeIf { (build(it) as? Built.Ok)?.command?.let { built -> same(built, command) } == true }

    override fun toString(): String = "Action($id)"
  }

  /** Values already checked against their [Param]s. Reading a blank optional parameter gives null. */
  class Values internal constructor(private val params: List<Param>, raw: Map<String, String>) {
    private val values: Map<String, String>

    init {
      val known = params.associateBy { it.key }
      values = buildMap {
        raw.forEach { (key, value) ->
          val param = known[key] ?: return@forEach
          val trimmed = value.trim()
          if (trimmed.isEmpty()) return@forEach
          put(key, check(param, trimmed))
        }
      }
      params.firstOrNull { it.required && it.key !in values }?.let { throw InvalidValue("Completá «${it.label}».") }
    }

    fun text(key: String): String = values[key] ?: throw InvalidValue("Falta un dato.")
    fun optional(key: String): String? = values[key]
    fun int(key: String): Int = text(key).toInt()
    fun optionalInt(key: String): Int? = values[key]?.toInt()
    fun has(key: String): Boolean = key in values

    private fun check(param: Param, value: String): String {
      if (value.length > param.maxLength || value.any { it.isISOControl() && it != '\n' })
        throw InvalidValue("«${param.label}»: hasta ${param.maxLength} caracteres.")
      when (param.kind) {
        Kind.NUMBER -> {
          val number = value.toIntOrNull() ?: throw InvalidValue("«${param.label}»: escribí un número.")
          if (number !in param.min..param.max) throw InvalidValue("«${param.label}»: entre ${param.min} y ${param.max}.")
          return number.toString()
        }
        Kind.CHOICE -> if (param.choices.none { it.value == value }) throw InvalidValue("Elegí una opción de «${param.label}».")
        Kind.TIME -> {
          val match = TIME.matchEntire(value) ?: throw InvalidValue("«${param.label}»: escribila como 07:30.")
          val (hour, minute) = match.destructured
          if (hour.toInt() !in 0..23 || minute.toInt() !in 0..59) throw InvalidValue("«${param.label}»: entre 00:00 y 23:59.")
          return "%02d:%02d".format(hour.toInt(), minute.toInt())
        }
        Kind.APP -> {
          val parts = value.split('\n')
          if (parts.size != 2 || parts[0].isBlank() || !PACKAGE.matches(parts[1])) throw InvalidValue("Elegí una app de la lista.")
        }
        Kind.SHORTCUT -> if (!ShortcutResolver.token.matches(value)) throw InvalidValue("Elegí un acceso directo de la lista.")
        Kind.DEVICE -> if (!DEVICE.matches(value)) throw InvalidValue("Elegí un dispositivo de OmniRemote.")
        Kind.URL -> if (!OmniremoteMac.validLink(value)) throw InvalidValue("Escribí un enlace web completo (https://…).")
        Kind.TEXT, Kind.ROUTINE, Kind.SCENE -> Unit
      }
      return value
    }
  }

  private class InvalidValue(message: String) : Exception(message)

  /** Equal commands; an Omniremote order compares its parameters, whatever the order of their JSON keys. */
  private fun same(a: PhoneCommand, b: PhoneCommand): Boolean {
    if (a == b) return true
    if (!InstinctCapabilities.isOmniremote(a) || !InstinctCapabilities.isOmniremote(b)) return false
    val (first, second) = (a as PhoneCommand.Platform) to (b as PhoneCommand.Platform)
    if (first.argument != second.argument) return false
    fun map(command: PhoneCommand.Platform) = JSONObject(command.content.orEmpty()).let { json ->
      json.keys().asSequence().associateWith { json.get(it) }
    }
    return runCatching { map(first) == map(second) }.getOrDefault(false)
  }

  private val TIME = Regex("""(\d{1,2})[:.](\d{2})""")
  private val PACKAGE = Regex("[a-zA-Z][a-zA-Z0-9_]*(?:\\.[a-zA-Z0-9_]+)+")
  /** Omniremote's stable local id (`omniremote:<n>`): what is saved, so a renamed device keeps its phrases. */
  internal val DEVICE = Regex("omniremote:[1-9][0-9]{0,17}")

  // ---- Builders ----

  private fun fixed(id: String, label: String, category: Category, command: PhoneCommand, needs: Needs = Needs.NONE,
    note: String? = null, keywords: String = "") =
    Action(id, label, category, emptyList(), needs, note, keywords = keywords, make = { command },
      extract = { if (it == command) emptyMap() else null })

  private fun platform(id: String, label: String, category: Category, action: PlatformAction, needs: Needs = Needs.NONE,
    note: String? = null, keywords: String = "") = fixed(id, label, category, PhoneCommand.Platform(action), needs, note, keywords)

  private fun number(key: String, label: String, min: Int, max: Int, example: Int, required: Boolean = true, hint: String? = null) =
    Param(key, label, Kind.NUMBER, example.toString(), required, min, max, hint = hint)

  private fun text(key: String, label: String, example: String, max: Int = 200, required: Boolean = true, hint: String? = null) =
    Param(key, label, Kind.TEXT, example, required, maxLength = max, hint = hint)

  private fun choice(key: String, label: String, choices: List<Choice>, example: String = choices.first().value,
    required: Boolean = true) = Param(key, label, Kind.CHOICE, example, required, choices = choices)

  private val percent = number("percent", "Porcentaje (0 a 100)", 0, 100, 30)
  private val minutes = number("minutes", "Minutos", 1, 1440, 30)
  private val seconds = number("seconds", "Segundos", 1, 3600, 30)

  private val modes = listOf(
    Choice(TravelMode.DRIVING.name, "En auto"), Choice(TravelMode.TRANSIT.name, "En transporte público"),
    Choice(TravelMode.WALKING.name, "A pie"), Choice(TravelMode.BICYCLING.name, "En bicicleta"),
  )
  private val musicApps = listOf(Choice(MediaApp.SPOTIFY.name, MediaApp.SPOTIFY.label), Choice(MediaApp.YOUTUBE.name, MediaApp.YOUTUBE.label))
  private val mediaPackages = MediaApp.entries.associate { it.name to it.packageName }

  /** Calendar days: 1 Sunday … 7 Saturday, as [PhoneCommand.Alarm] keeps them. */
  private val repeat = linkedMapOf(
    "daily" to (Choice("daily", "Todos los días") to listOf(1, 2, 3, 4, 5, 6, 7)),
    "weekdays" to (Choice("weekdays", "De lunes a viernes") to listOf(2, 3, 4, 5, 6)),
    "weekend" to (Choice("weekend", "Sábados y domingos") to listOf(1, 7)),
  )

  private val rainDetails = listOf(
    Choice("hourly", "Lluvia hora por hora"), Choice("start", "A qué hora empieza a llover"),
    Choice("stop", "Cuándo para de llover"), Choice("amount", "Cuánto va a llover"),
    Choice("laundry", "Si puedo tender la ropa"), Choice("alerts", "Alertas del SMN"), Choice("storms", "Si hay tormentas"),
    Choice("morning", "Lluvia esta mañana"), Choice("afternoon", "Lluvia esta tarde"), Choice("night", "Lluvia esta noche"),
    Choice("tomorrow_morning", "Lluvia mañana a la mañana"), Choice("tomorrow_afternoon", "Lluvia mañana a la tarde"),
    Choice("tomorrow_night", "Lluvia mañana a la noche"),
  )

  private val settingsKinds = listOf(
    Choice("wifi", "Wi-Fi"), Choice("bluetooth", "Bluetooth"), Choice("internet", "Internet"), Choice("ajustes", "Ajustes generales"),
  )

  // ---- The actions ----

  private val phoneActions: List<Action> = listOf(
    // Clock
    Action("alarm", "Poner una alarma", Category.CLOCK,
      listOf(Param("time", "Hora", Kind.TIME, "07:00"),
        choice("repeat", "Repetir", repeat.values.map { it.first }, "", required = false),
        text("label", "Etiqueta (opcional)", "gimnasio", 60, required = false)),
      note = "La alarma se crea en el Reloj del teléfono, a esa hora y sin fecha fija.",
      keywords = "despertame despertador",
      make = { v ->
        val (hour, minute) = v.text("time").split(':').map(String::toInt)
        PhoneCommand.Alarm(hour, minute, v.optional("repeat")?.let { repeat.getValue(it).second }.orEmpty(), v.optional("label").orEmpty())
      },
      extract = { c ->
        (c as? PhoneCommand.Alarm)?.takeIf { it.date == null }?.let { alarm ->
          buildMap {
            put("time", "%02d:%02d".format(alarm.hour, alarm.minute))
            if (alarm.days.isNotEmpty()) put("repeat", repeat.entries.first { it.value.second == alarm.days }.key)
            if (alarm.label.isNotEmpty()) put("label", alarm.label)
          }
        }
      }),
    fixed("alarms_show", "Mostrar las alarmas", Category.CLOCK, PhoneCommand.ClockList(true)),
    platform("alarm_snooze", "Posponer la alarma que suena", Category.CLOCK, PlatformAction.ALARM_SNOOZE),
    Action("timer", "Poner un temporizador", Category.CLOCK,
      listOf(minutes.copy(example = "10"), text("label", "Nombre (opcional)", "pasta", 60, required = false)),
      keywords = "timer cuenta regresiva",
      make = { v -> PhoneCommand.Timer(v.int("minutes") * 60, v.optional("label").orEmpty()) },
      extract = { c ->
        (c as? PhoneCommand.Timer)?.takeIf { it.seconds % 60 == 0 }?.let {
          buildMap { put("minutes", (it.seconds / 60).toString()); if (it.label.isNotEmpty()) put("label", it.label) }
        }
      }),
    fixed("timers_show", "Mostrar los temporizadores", Category.CLOCK, PhoneCommand.ClockList(false)),
    fixed("timer_status", "Decir cuánto falta del temporizador", Category.CLOCK, PhoneCommand.TimerControl(TimerOp.STATUS)),
    fixed("timer_pause", "Pausar el temporizador", Category.CLOCK, PhoneCommand.TimerControl(TimerOp.PAUSE)),
    fixed("timer_resume", "Reanudar el temporizador", Category.CLOCK, PhoneCommand.TimerControl(TimerOp.RESUME)),
    fixed("timer_cancel", "Cancelar el temporizador", Category.CLOCK, PhoneCommand.TimerControl(TimerOp.CANCEL),
      note = "Con varios temporizadores en marcha, Insto pregunta cuál."),
    fixed("stopwatch_start", "Iniciar el cronómetro", Category.CLOCK, PhoneCommand.Stopwatch(StopwatchOp.START)),
    fixed("stopwatch_pause", "Pausar el cronómetro", Category.CLOCK, PhoneCommand.Stopwatch(StopwatchOp.PAUSE)),
    fixed("stopwatch_resume", "Continuar el cronómetro", Category.CLOCK, PhoneCommand.Stopwatch(StopwatchOp.RESUME)),
    fixed("stopwatch_reset", "Reiniciar el cronómetro", Category.CLOCK, PhoneCommand.Stopwatch(StopwatchOp.RESET)),
    fixed("stopwatch_status", "Decir cuánto lleva el cronómetro", Category.CLOCK, PhoneCommand.Stopwatch(StopwatchOp.STATUS)),

    // Sound, brightness and torch
    fixed("volume_up", "Subir el volumen", Category.SOUND, PhoneCommand.Volume(VolumeOp.UP)),
    fixed("volume_down", "Bajar el volumen", Category.SOUND, PhoneCommand.Volume(VolumeOp.DOWN)),
    Action("volume_set", "Poner el volumen en un porcentaje", Category.SOUND, listOf(percent),
      make = { v -> PhoneCommand.Volume(VolumeOp.SET, v.int("percent")) },
      extract = { c -> (c as? PhoneCommand.Volume)?.takeIf { it.operation == VolumeOp.SET }?.let { mapOf("percent" to it.percent.toString()) } }),
    platform("silent_on", "Modo silencio", Category.SOUND, PlatformAction.SILENT_ON),
    platform("silent_off", "Activar el sonido", Category.SOUND, PlatformAction.SILENT_OFF),
    platform("vibrate_on", "Modo vibración", Category.SOUND, PlatformAction.VIBRATE_ON),
    platform("dnd_on", "Activar No molestar", Category.SOUND, PlatformAction.DND_ON),
    platform("dnd_off", "Desactivar No molestar", Category.SOUND, PlatformAction.DND_OFF),
    Action("brightness_set", "Poner el brillo en un porcentaje", Category.SOUND, listOf(percent.copy(example = "60")),
      keywords = "pantalla",
      make = { v -> PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = v.int("percent")) },
      extract = { c ->
        (c as? PhoneCommand.Platform)?.takeIf { it.action == PlatformAction.BRIGHTNESS && it.argument == null && it.content == null }
          ?.percent?.let { mapOf("percent" to it.toString()) }
      }),
    fixed("torch_on", "Encender la linterna", Category.SOUND, PhoneCommand.Torch(true)),
    fixed("torch_off", "Apagar la linterna", Category.SOUND, PhoneCommand.Torch(false)),

    // Temporary modes and scenes
    Action("mode_silent", "Silenciar el teléfono por un rato", Category.MODES, listOf(minutes.copy(example = "60")),
      note = "Al terminar, Insto vuelve a poner el sonido como estaba.",
      make = { v -> PhoneCommand.TemporaryMode(ModeKind.SILENT, v.int("minutes") * 60) },
      extract = { c -> temporary(c, ModeKind.SILENT) }),
    Action("mode_dnd", "No molestar por un rato", Category.MODES, listOf(minutes.copy(example = "30")),
      note = "Al terminar, Insto restaura el modo anterior.",
      make = { v -> PhoneCommand.TemporaryMode(ModeKind.DND, v.int("minutes") * 60) },
      extract = { c -> temporary(c, ModeKind.DND) }),
    Action("mode_volume", "Volumen multimedia por un rato", Category.MODES, listOf(percent.copy(example = "20"), minutes.copy(example = "60")),
      note = "Al terminar, Insto vuelve el volumen a como estaba.",
      make = { v -> PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, v.int("minutes") * 60, v.int("percent")) },
      extract = { c -> temporary(c, ModeKind.MEDIA_VOLUME)?.plus("percent" to (c as PhoneCommand.TemporaryMode).percent.toString()) }),
    fixed("mode_end", "Terminar el modo temporal y restaurar", Category.MODES, PhoneCommand.EndMode),
    Action("scene_on", "Activar una escena", Category.MODES,
      listOf(Param("scene", "Escena", Kind.SCENE, "clase", maxLength = 200),
        number("minutes", "Durante cuántos minutos (opcional)", 1, 1440, 60, required = false)),
      needs = Needs.SCENES, keywords = "modo clase modo cine",
      make = { v -> PhoneCommand.Scene(v.text("scene"), (v.optionalInt("minutes") ?: 0) * 60) },
      extract = { c ->
        (c as? PhoneCommand.Scene)?.takeIf { !it.end && it.until == null && it.seconds % 60 == 0 }?.let {
          buildMap { put("scene", it.name); if (it.seconds > 0) put("minutes", (it.seconds / 60).toString()) }
        }
      }),
    Action("scene_off", "Terminar una escena", Category.MODES, listOf(Param("scene", "Escena", Kind.SCENE, "clase")),
      needs = Needs.SCENES,
      make = { v -> PhoneCommand.Scene(v.text("scene"), end = true) },
      extract = { c -> (c as? PhoneCommand.Scene)?.takeIf { it.end && it.seconds == 0 && it.until == null }?.let { mapOf("scene" to it.name) } }),

    // Music and video
    fixed("media_play", "Reproducir o continuar", Category.MEDIA, PhoneCommand.Media(MediaOp.PLAY), Needs.NOTIFICATION_ACCESS),
    Action("media_pause", "Pausar", Category.MEDIA, listOf(choice("app", "En qué app (opcional)", musicApps, "", required = false)),
      needs = Needs.NOTIFICATION_ACCESS,
      make = { v -> PhoneCommand.Media(MediaOp.PAUSE, v.optional("app")?.let(mediaPackages::getValue)) },
      extract = { c -> mediaWithApp(c, MediaOp.PAUSE) }),
    Action("media_stop", "Parar la reproducción", Category.MEDIA, listOf(choice("app", "En qué app (opcional)", musicApps, "", required = false)),
      needs = Needs.NOTIFICATION_ACCESS,
      make = { v -> PhoneCommand.Media(MediaOp.STOP, v.optional("app")?.let(mediaPackages::getValue)) },
      extract = { c -> mediaWithApp(c, MediaOp.STOP) }),
    fixed("media_next", "Siguiente", Category.MEDIA, PhoneCommand.Media(MediaOp.NEXT), Needs.NOTIFICATION_ACCESS, keywords = "pasar tema"),
    fixed("media_previous", "Anterior", Category.MEDIA, PhoneCommand.Media(MediaOp.PREVIOUS), Needs.NOTIFICATION_ACCESS),
    fixed("media_status", "Decir qué está sonando", Category.MEDIA, PhoneCommand.Media(MediaOp.STATUS), Needs.NOTIFICATION_ACCESS),
    fixed("media_resume_last", "Poner lo que estaba escuchando", Category.MEDIA, PhoneCommand.Media(MediaOp.RESUME_LAST)),
    Action("media_forward", "Adelantar unos segundos", Category.MEDIA, listOf(seconds), Needs.NOTIFICATION_ACCESS,
      make = { v -> PhoneCommand.Media(MediaOp.SEEK_FORWARD, seconds = v.int("seconds")) },
      extract = { c -> seek(c, MediaOp.SEEK_FORWARD) }),
    Action("media_back", "Atrasar unos segundos", Category.MEDIA, listOf(seconds), Needs.NOTIFICATION_ACCESS,
      make = { v -> PhoneCommand.Media(MediaOp.SEEK_BACK, seconds = v.int("seconds")) },
      extract = { c -> seek(c, MediaOp.SEEK_BACK) }),
    Action("music_play", "Reproducir algo en particular", Category.MEDIA,
      listOf(text("query", "Qué escuchar", "Soda Stereo"), choice("app", "En qué app (opcional)", musicApps, "", required = false)),
      note = "Se pide la reproducción en la app; si no la admite, se abre su búsqueda.",
      make = { v -> PhoneCommand.MusicSearch(v.text("query"), v.optional("app")?.let(MediaApp::valueOf)) },
      extract = { c ->
        (c as? PhoneCommand.MusicSearch)?.takeIf { it.kind == MusicKind.AUTO && it.artist == null && it.title == null && it.album == null }
          ?.let { buildMap { put("query", it.query); it.app?.let { app -> put("app", app.name) } } }
      }),
    Action("spotify_search", "Buscar en Spotify", Category.MEDIA, listOf(text("query", "Qué buscar", "jazz")),
      make = { v -> PhoneCommand.SpotifySearch(v.text("query")) },
      extract = { c -> (c as? PhoneCommand.SpotifySearch)?.let { mapOf("query" to it.query) } }),
    Action("youtube_search", "Buscar en YouTube", Category.MEDIA, listOf(text("query", "Qué buscar", "jazz")),
      make = { v -> PhoneCommand.YouTubeSearch(v.text("query")) },
      extract = { c -> (c as? PhoneCommand.YouTubeSearch)?.let { mapOf("query" to it.query) } }),

    // Apps, shortcuts and settings
    Action("open_app", "Abrir una app", Category.APPS, listOf(Param("app", "App", Kind.APP, "Spotify\ncom.spotify.music", maxLength = 400)),
      make = { v -> v.text("app").split('\n').let { (label, pkg) -> PhoneCommand.OpenApp(label, pkg) } },
      extract = { c -> (c as? PhoneCommand.OpenApp)?.packageName?.let { mapOf("app" to "${(c as PhoneCommand.OpenApp).name}\n$it") } }),
    fixed("camera_photo", "Abrir la cámara para foto", Category.APPS, PhoneCommand.Camera(false),
      note = "Abre la cámara; no saca la foto."),
    fixed("camera_video", "Abrir la cámara para video", Category.APPS, PhoneCommand.Camera(true),
      note = "Abre la cámara en modo video; no empieza a grabar."),
    Action("app_shortcut", "Ejecutar un acceso directo de una app", Category.APPS,
      listOf(Param("shortcut", "Acceso directo", Kind.SHORTCUT, "a".repeat(64), maxLength = 64)), Needs.SHORTCUTS,
      note = "Se ejecuta con las mismas comprobaciones que al pedirlo con la voz.", keywords = "atajo shortcut",
      make = { v -> PhoneCommand.Platform(PlatformAction.EXECUTE_APP_SHORTCUT, v.text("shortcut")) },
      extract = { c ->
        (c as? PhoneCommand.Platform)?.takeIf { it.action == PlatformAction.EXECUTE_APP_SHORTCUT && it.content == null }
          ?.argument?.let { mapOf("shortcut" to it) }
      }),
    Action("settings", "Abrir ajustes de conexión", Category.APPS, listOf(choice("kind", "Qué ajustes", settingsKinds)),
      note = "Abre el panel de ajustes; no activa ni desactiva nada.",
      make = { v -> PhoneCommand.Settings(v.text("kind")) },
      extract = { c -> (c as? PhoneCommand.Settings)?.let { mapOf("kind" to it.kind) } }),
    platform("display_settings", "Abrir los ajustes de pantalla", Category.APPS, PlatformAction.DISPLAY_SETTINGS),
    platform("accessibility_settings", "Abrir los ajustes de accesibilidad", Category.APPS, PlatformAction.ACCESSIBILITY_SETTINGS),

    // Routines
    Action("routine_run", "Ejecutar una rutina", Category.ROUTINES, listOf(Param("routine", "Rutina", Kind.ROUTINE, "Estudio")),
      Needs.ROUTINES, note = "Se revisan los pasos guardados antes de ejecutarla, como al pedirla con la voz.",
      make = { v -> PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, v.text("routine")) },
      extract = { c ->
        (c as? PhoneCommand.Platform)?.takeIf { it.action == PlatformAction.ROUTINE_RUN && it.content == null && it.percent == null }
          ?.argument?.let { mapOf("routine" to it) }
      }),
    platform("routine_list", "Mostrar mis rutinas", Category.ROUTINES, PlatformAction.ROUTINE_LIST),

    // Navigation and transport
    Action("navigate", "Ir a un lugar", Category.MAPS,
      listOf(text("place", "Lugar o dirección", "Plaza de Mayo"), choice("mode", "Cómo", modes, TravelMode.DRIVING.name, required = false)),
      keywords = "llevame navegar",
      make = { v -> PhoneCommand.Navigate(v.text("place"), v.optional("mode")?.let(TravelMode::valueOf) ?: TravelMode.DRIVING) },
      extract = { c -> (c as? PhoneCommand.Navigate)?.let { mapOf("place" to it.destination, "mode" to it.mode.name) } }),
    Action("route", "Cuánto tardo a un lugar", Category.MAPS,
      listOf(text("place", "Lugar o dirección", "casa"), choice("mode", "Cómo (opcional)", modes, "", required = false)),
      Needs.LOCATION, keywords = "tiempo de viaje",
      make = { v -> PhoneCommand.Route(v.text("place"), v.optional("mode")?.let(TravelMode::valueOf)) },
      extract = { c ->
        (c as? PhoneCommand.Route)?.takeIf { it.rememberAs == null }?.let {
          buildMap { put("place", it.destination); it.mode?.let { mode -> put("mode", mode.name) } }
        }
      }),
    Action("map_search", "Buscar lugares en el mapa", Category.MAPS, listOf(text("query", "Qué buscar", "farmacias cerca")),
      make = { v -> PhoneCommand.MapSearch(v.text("query")) },
      extract = { c -> (c as? PhoneCommand.MapSearch)?.let { mapOf("query" to it.query) } }),

    // Arrival notices
    Action("arrival", "Avisarle a alguien cuándo llego", Category.MESSAGES,
      listOf(text("contact", "Contacto (como lo decís, por ejemplo Laura)", "Laura", 60)), Needs.LOCATION,
      note = "Prepara el mensaje en su tarjeta: nada se envía sin tocar «Enviar».",
      make = { v -> PhoneCommand.Arrival(v.text("contact")) },
      extract = { c ->
        (c as? PhoneCommand.Arrival)?.takeIf { it == PhoneCommand.Arrival(it.contact) }?.let { mapOf("contact" to it.contact) }
      }),

    // Agenda
    platform("calendar_agenda", "Abrir la agenda", Category.AGENDA, PlatformAction.CALENDAR_AGENDA),
    Action("calendar_next", "Decir mis próximos eventos", Category.AGENDA,
      listOf(text("title", "Solo los que se llaman (opcional)", "inglés", 120, required = false)), Needs.CALENDAR,
      note = "Siempre consulta desde el momento en que lo pedís: no guarda una fecha.",
      make = { v -> CalendarSelection(title = v.optional("title"), next = true).command(PlatformAction.CALENDAR_QUERY) },
      extract = { c -> calendarNext(c) }),

    // Weather
    platform("weather_temperature", "Decir la temperatura actual", Category.WEATHER, PlatformAction.WEATHER_TEMPERATURE, Needs.NETWORK),
    fixed("weather_feels_like", "Decir la sensación térmica", Category.WEATHER,
      PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE), Needs.NETWORK),
    Action("weather_rain", "Decir si va a llover", Category.WEATHER,
      listOf(choice("detail", "Qué querés saber (opcional)", rainDetails, "", required = false)), Needs.NETWORK,
      make = { v -> PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, v.optional("detail")) },
      extract = { c ->
        (c as? PhoneCommand.Platform)?.takeIf { it.action == PlatformAction.WEATHER_RAIN && it.content == null && it.percent == null &&
          (it.argument == null || rainDetails.any { d -> d.value == it.argument }) }?.let { rain -> rain.argument?.let { mapOf("detail" to it) } ?: emptyMap() }
      }),
    fixed("weather_forecast_today", "Decir el pronóstico de hoy", Category.WEATHER,
      WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY), Needs.NETWORK),
    fixed("weather_forecast_tomorrow", "Decir el pronóstico de mañana", Category.WEATHER,
      WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW), Needs.NETWORK),

    // Phone information and tools
    platform("battery", "Decir el nivel de batería", Category.PHONE, PlatformAction.BATTERY),
    platform("notifications", "Leer las notificaciones", Category.PHONE, PlatformAction.NOTIFICATION_LIST, Needs.NOTIFICATION_ACCESS),
    platform("dialer_open", "Abrir el marcador", Category.PHONE, PlatformAction.DIALER_OPEN, note = "Abre el teclado; no llama a nadie."),
    platform("files_browse", "Abrir el administrador de archivos", Category.PHONE, PlatformAction.FILES_BROWSE),
    platform("recorder_open", "Abrir la grabadora", Category.PHONE, PlatformAction.RECORDER_OPEN, note = "Abre la grabadora; no empieza a grabar."),
  )

  private fun temporary(command: PhoneCommand, kind: ModeKind): Map<String, String>? =
    (command as? PhoneCommand.TemporaryMode)?.takeIf {
      it.kind == kind && it.deadlineMillis == null && it.until == null && !it.approximate && it.seconds % 60 == 0
    }?.let { mapOf("minutes" to (it.seconds / 60).toString()) }

  private fun mediaWithApp(command: PhoneCommand, operation: MediaOp): Map<String, String>? =
    (command as? PhoneCommand.Media)?.takeIf { it.operation == operation && it.seconds == 0 }?.let { media ->
      media.packageName?.let { pkg -> mapOf("app" to MediaApp.entries.first { it.packageName == pkg }.name) } ?: emptyMap()
    }

  private fun seek(command: PhoneCommand, operation: MediaOp): Map<String, String>? =
    (command as? PhoneCommand.Media)?.takeIf { it.operation == operation && it.packageName == null }
      ?.let { mapOf("seconds" to it.seconds.toString()) }

  private fun calendarNext(command: PhoneCommand): Map<String, String>? {
    val platform = (command as? PhoneCommand.Platform)?.takeIf { it.action == PlatformAction.CALENDAR_QUERY } ?: return null
    val selection = CalendarSelection.decode(platform)
    if (!selection.next) return null
    return selection.title?.let { mapOf("title" to it) } ?: emptyMap()
  }

  // ---- Omniremote ----

  private val device = Param("device", "Dispositivo", Kind.DEVICE, "omniremote:1", maxLength = 120)
  private val players = OmniremoteMac.Player.entries.map { Choice(it.param, it.label.replaceFirstChar(Char::uppercaseChar)) }
  private val operations = listOf(
    Choice(OmniremoteMac.Operation.PLAY.param, "Reproducir"), Choice(OmniremoteMac.Operation.PAUSE.param, "Pausar"),
    Choice(OmniremoteMac.Operation.PLAY_PAUSE.param, "Reproducir o pausar"), Choice(OmniremoteMac.Operation.NEXT.param, "Siguiente"),
    Choice(OmniremoteMac.Operation.PREVIOUS.param, "Anterior"), Choice(OmniremoteMac.Operation.REVEAL.param, "Traer al frente"),
  )
  private val fields = listOf(Choice("volume", "El volumen"), Choice("muted", "Si está silenciado"), Choice("reachable", "Si está conectado"))

  /** The order an Omniremote device's own parameters take besides the device: booleans and numbers typed. */
  private fun remote(control: OmniremoteAdapter.Control, label: String, vararg params: Param, note: String? = null,
    keywords: String = "", check: (Values) -> Unit = {}) =
    Action(control.capability, label, Category.OMNIREMOTE, listOf(device) + params, Needs.OMNIREMOTE, note, control, keywords,
      make = { v ->
        check(v)
        val json = JSONObject().put("device", v.text("device"))
        params.forEach { param ->
          val value = v.optional(param.key) ?: return@forEach
          json.put(param.key, when {
            param.kind == Kind.NUMBER -> value.toInt()
            value == "true" || value == "false" -> value.toBooleanStrict()
            else -> value
          })
        }
        InstinctCapabilities.command(control.capability, json)
      },
      extract = { c ->
        if (!InstinctCapabilities.isOmniremote(c) || (c as PhoneCommand.Platform).argument != control.capability) null
        else InstinctCapabilities.platform(c).second.let { json -> json.keys().asSequence().associateWith { json.get(it).toString() } }
      })

  private val onOff = listOf(Choice("true", "Encender"), Choice("false", "Apagar"))

  private val omniremoteActions: List<Action> = listOf(
    remote(OmniremoteAdapter.Control.POWER, "Encender o apagar", choice("on", "Qué hacer", onOff), keywords = "prender"),
    remote(OmniremoteAdapter.Control.VOLUME, "Poner el volumen en un porcentaje", percent),
    remote(OmniremoteAdapter.Control.MUTE, "Silenciar o quitar el silencio",
      choice("muted", "Qué hacer", listOf(Choice("true", "Silenciar"), Choice("false", "Quitar el silencio"))), keywords = "mute"),
    remote(OmniremoteAdapter.Control.VOLUME_STEP, "Subir o bajar el volumen",
      choice("direction", "Hacia dónde", listOf(Choice("up", "Subir"), Choice("down", "Bajar"))),
      number("points", "Cuántos puntos (opcional)", 1, 100, 5, required = false),
      note = "Nunca se repite sola: una tecla relativa se manda una vez."),
    remote(OmniremoteAdapter.Control.STATE, "Consultar el estado", choice("field", "Qué consultar", fields),
      note = "Solo lee: no cambia nada en el dispositivo."),
    remote(OmniremoteAdapter.Control.MEDIA, "Controlar Spotify o YouTube",
      choice("operation", "Qué hacer", operations), choice("player", "En qué reproductor (opcional)", players, "", required = false),
      note = "Solo Spotify (app o web), YouTube y YouTube Music. Apple Music no se controla.",
      keywords = "pausar reproducir siguiente spotify youtube musica",
      check = { v ->
        if (v.optional("operation") == OmniremoteMac.Operation.REVEAL.param && !v.has("player"))
          throw InvalidValue("Para traer al frente, elegí el reproductor.")
      }),
    remote(OmniremoteAdapter.Control.MEDIA_QUERY, "Consultar qué está sonando",
      choice("player", "En qué reproductor (opcional)", players, "", required = false),
      note = "Solo lee: no cambia la reproducción."),
    remote(OmniremoteAdapter.Control.OPEN_LINK, "Abrir un enlace",
      Param("url", "Enlace (https://…)", Kind.URL, "https://www.youtube.com/watch?v=jNQXAC9IVRw", maxLength = OmniremoteMac.MAX_URL),
      note = "Abre ese enlace en la Mac; no confirma que se reproduzca."),
    remote(OmniremoteAdapter.Control.DISPLAY_SLEEP, "Dormir la pantalla",
      note = "Solo apaga la pantalla: la Mac sigue encendida.", keywords = "apagar pantalla monitor reposo"),
  )

  /** Every action, phone and Omniremote. Ids are unique (checked by the catalogue test). */
  val actions: List<Action> = phoneActions + omniremoteActions

  private val byId = actions.associateBy { it.id }

  fun action(id: String): Action? = byId[id]

  /** The phone's own actions by category, in catalogue order; Omniremote's are offered per device ([forDevice]). */
  val categories: List<Pair<Category, List<Action>>> = Category.entries.map { category -> category to actions.filter { it.category == category } }

  /** The action that produced [command] and the values that rebuild it exactly; null when none did. */
  fun match(command: PhoneCommand): Pair<Action, Map<String, String>>? {
    for (action in actions) action.values(command)?.let { return action to it }
    return null
  }

  fun actionFor(command: PhoneCommand): Action? = match(command)?.first

  /** Actions whose name, category or keywords contain every word of [query], ignoring accents and capitals. */
  fun search(query: String, pool: List<Action> = actions): List<Action> {
    val words = PhoneCommandParser.normalize(query).split(' ').filter { it.length >= 2 }
    if (words.isEmpty()) return emptyList()
    fun matches(text: String) = PhoneCommandParser.normalize(text).split(' ').let { hay ->
      words.all { word -> hay.any { it.startsWith(word) || word.length >= 4 && it.contains(word) } }
    }
    // The action's own name and keywords first; then those found only through their category («linterna» → sound).
    return pool.filter { matches("${it.label} ${it.category.label} ${it.category.keywords} ${it.keywords}") }
      .sortedBy { if (matches("${it.label} ${it.keywords}")) 0 else 1 }
  }

  // ---- Devices ----

  /** A registered Omniremote device as the picker shows it: its stable [id] is what an action saves. */
  data class Device(
    val id: String,
    val name: String,
    val kind: String,
    val controls: Set<OmniremoteAdapter.Control>,
    val mac: Boolean,
    val aliases: List<String> = emptyList(),
  )

  internal fun device(device: OmniremoteAdapter.Device, aliases: List<String> = emptyList()) = Device(
    device.id, device.label, kindLabel(device.type), device.controls, device.isMac, aliases,
  )

  fun kindLabel(type: String): String = when (type) {
    "MACOS" -> "Mac"
    "ANDROID_TV" -> "Android TV o Google TV"
    "GOOGLE_TV" -> "Google TV"
    "SAMSUNG_TIZEN" -> "Samsung (Tizen)"
    else -> "Dispositivo"
  }

  /**
   * The actions [device] offers, from the controls it announced: nothing assumed. A Mac never offers «Encender o
   * apagar»: Omniremote's POWER_OFF only sleeps its display, which is offered as such.
   */
  fun forDevice(device: Device): List<Action> = omniremoteActions.filter { action ->
    action.control in device.controls && !(device.mac && action.control == OmniremoteAdapter.Control.POWER)
  }

  /** The device an Omniremote [command] is addressed to, or null. */
  fun deviceOf(command: PhoneCommand): String? = if (!InstinctCapabilities.isOmniremote(command)) null
    else runCatching { InstinctCapabilities.platform(command as PhoneCommand.Platform).second.getString("device") }.getOrNull()

  /**
   * The state of a saved Omniremote action against the devices read now: null when it can run; otherwise why not
   * (device removed or no longer offering the control). [devices] null: the list could not be read.
   */
  fun deviceProblem(command: PhoneCommand, devices: List<Device>?): String? {
    val id = deviceOf(command) ?: return null
    if (devices == null) return "No pude consultar OmniRemote ahora."
    val found = devices.firstOrNull { it.id == id } ?: return "El dispositivo ya no está en OmniRemote. Elegí otro o borrá la frase."
    val control = OmniremoteAdapter.Control.entries.first { it.capability == (command as PhoneCommand.Platform).argument }
    return if (control in found.controls) null else "${found.name} ya no anuncia ese control en OmniRemote."
  }

  // ---- Descriptions ----

  /** «Encender», «Volumen al 30 %»…: what an Omniremote action does, without the device. Null for other commands. */
  fun omniremoteSummary(command: PhoneCommand): String? {
    if (!InstinctCapabilities.isOmniremote(command)) return null
    val (spec, params) = runCatching { InstinctCapabilities.platform(command as PhoneCommand.Platform) }.getOrNull() ?: return null
    fun player(prefix: String) = params.optString("player").takeIf(String::isNotEmpty)
      ?.let { OmniremoteMac.Player.of(it)?.label }?.let { "$prefix$it" }.orEmpty()
    return when (spec.id) {
      "omniremote_power" -> if (params.getBoolean("on")) "Encender" else "Apagar"
      "omniremote_volume" -> "Volumen al ${params.getInt("percent")} %"
      "omniremote_mute" -> if (params.getBoolean("muted")) "Silenciar" else "Quitar el silencio"
      "omniremote_volume_step" -> (if (params.getString("direction") == "up") "Subir el volumen" else "Bajar el volumen") +
        (params.optInt("points").takeIf { it > 0 }?.let { " $it puntos" }.orEmpty())
      "omniremote_state" -> when (params.getString("field")) {
        "volume" -> "Consultar el volumen"
        "muted" -> "Consultar si está silenciado"
        else -> "Consultar si está conectado"
      }
      "omniremote_media" -> (operations.firstOrNull { it.value == params.getString("operation") }?.label ?: "Controlar") + player(" · ")
      "omniremote_media_query" -> "Consultar qué está sonando" + player(" en ")
      "omniremote_open_link" -> "Abrir " + (runCatching { java.net.URI(params.getString("url")).host }.getOrNull() ?: "un enlace")
      "omniremote_display_sleep" -> "Dormir la pantalla (la Mac sigue encendida)"
      else -> spec.id
    }
  }

  /**
   * What [command] does, as the picker and «Lo aprendido» show it. For Omniremote, with the device's current name
   * when [deviceName] knows it; the saved reference is its id, so a renamed device shows its new name.
   */
  fun describe(command: PhoneCommand, deviceName: (String) -> String? = { null }): String {
    val remote = omniremoteSummary(command) ?: return PhoneCommandCodec.summary(command)
    val name = deviceOf(command)?.let(deviceName) ?: "OmniRemote"
    return "$name: $remote"
  }

  // ---- Policy and classification ----

  /**
   * True when [command] may be bound to a phrase on purpose. Every catalogue action is ([match]); besides, a request
   * the person wrote may produce a variant the picker does not build («despertame los martes a las 7»), under the
   * same limits as before. Calls, messages, files and calendar changes always need the full request.
   */
  fun teachable(command: PhoneCommand): Boolean = match(command) != null || written(command)

  private fun written(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Torch, is PhoneCommand.Volume, is PhoneCommand.Camera,
    is PhoneCommand.OpenApp, is PhoneCommand.Media, is PhoneCommand.Stopwatch -> true
    is PhoneCommand.Timer, is PhoneCommand.ClockList, is PhoneCommand.Navigate, is PhoneCommand.MapSearch,
    is PhoneCommand.YouTubeSearch, is PhoneCommand.SpotifySearch, is PhoneCommand.MusicSearch,
    is PhoneCommand.Settings, PhoneCommand.EndMode, is PhoneCommand.Route -> true
    // 1.85.0: «¿cuánto falta?», pausar, seguir o cancelar the running timer; never one by id, label or amount.
    is PhoneCommand.TimerControl -> command.operation != TimerOp.ADD && command.label.isBlank() &&
      command.id.isBlank() && command.seconds == 0
    // 1.45.0: a scene without a fixed end (a duration is relative, like a timer).
    is PhoneCommand.Scene -> command.name.isNotBlank()
    // 1.46.0: only the contact, place and mode; the message is always reviewed and sent from its card.
    is PhoneCommand.Arrival -> command.contact.isNotBlank() && command.message == null && command.number == null &&
      command.then.isEmpty() && !command.withoutTime && !command.choose
    is PhoneCommand.Alarm -> command.date == null
    is PhoneCommand.TemporaryMode -> command.deadlineMillis == null
    is PhoneCommand.Platform -> when (command.action) {
      PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON ->
        command.argument == null && command.percent == null && command.content == null
      PlatformAction.EXECUTE_APP_SHORTCUT -> command.argument?.matches(ShortcutResolver.token) == true &&
        command.content == null && command.percent == null
      PlatformAction.ROUTINE_RUN -> !command.argument.isNullOrBlank()
      // TIMER_DISMISS: phrases saved before 1.51.0 keep working; the picker offers «Cancelar el temporizador».
      PlatformAction.DND_ON, PlatformAction.DND_OFF, PlatformAction.BATTERY, PlatformAction.ROUTINE_LIST,
      PlatformAction.ALARM_SNOOZE, PlatformAction.TIMER_DISMISS, PlatformAction.CALENDAR_AGENDA,
      PlatformAction.DIALER_OPEN, PlatformAction.FILES_BROWSE, PlatformAction.RECORDER_OPEN,
      PlatformAction.DISPLAY_SETTINGS, PlatformAction.ACCESSIBILITY_SETTINGS, PlatformAction.NOTIFICATION_LIST,
      PlatformAction.BRIGHTNESS, PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN ->
        command.argument == null && command.content == null
      // Today's or tomorrow's forecast for the place in use; a phrase never carries a place.
      PlatformAction.WEATHER_FORECAST -> command.argument in setOf(WeatherIntentParser.TODAY, WeatherIntentParser.TOMORROW) &&
        command.content == null && command.percent == null
      else -> false
    }
    else -> false
  }

  /**
   * Every registered capability that is not offered here, with the reason. Keys: a [PhoneCommand] type
   * («type:Dial»), a [PlatformAction] («platform:CALL_DIRECT»), an [InstinctCapabilities] id («instinct:open_resource»)
   * or a [LocalIntentRegistry] id («intent:wifi_on»). The catalogue test fails when a new capability is neither
   * offered nor listed here, and when a listed one becomes offered.
   */
  val excluded: Map<String, String> = linkedMapOf(
    // Command types
    "type:Dial" to "Llamar siempre se pide completo: el destinatario se revisa cada vez.",
    "type:CalendarEvent" to "Un evento nuevo lleva fecha y hora fijas: se pide completo para no repetir el mismo día.",
    "type:SavePlace" to "Guardar la dirección de casa o del trabajo es un ajuste que se pide completo, una vez.",
    "type:Notes" to "Lo que se anota o se tacha cambia cada vez: se pide completo.",
    "type:Reminder" to "Un recordatorio lleva su texto y su momento: se pide completo.",
    // Platform actions
    "platform:CALL_DIRECT" to "Una llamada directa se pide completa y con confirmación.",
    "platform:MESSAGE_SEND" to "Un mensaje siempre se pide completo: destinatario y texto se revisan cada vez.",
    "platform:MESSAGE_REPLY" to "Una respuesta lleva su texto: se pide completa cada vez.",
    "platform:CAPTURE_PHOTO" to "Sacar una foto directamente se pide completo; una frase puede abrir la cámara.",
    "platform:CAPTURE_VIDEO" to "Grabar un video directamente se pide completo; una frase puede abrir la cámara.",
    "platform:CAPTURE_AUDIO" to "Grabar audio directamente se pide completo; una frase puede abrir la grabadora.",
    "platform:FILE_OPEN" to "Los archivos se eligen con el selector de Android en cada pedido.",
    "platform:FILE_SEARCH" to "Los archivos se eligen con el selector de Android en cada pedido.",
    "platform:FILE_SHARE" to "Compartir un archivo se pide completo y con selección de Android.",
    "platform:FILE_RENAME" to "Cambiar un archivo se pide completo y con confirmación.",
    "platform:FILE_COPY" to "Cambiar un archivo se pide completo y con confirmación.",
    "platform:FILE_MOVE" to "Cambiar un archivo se pide completo y con confirmación.",
    "platform:FILE_DELETE" to "Borrar un archivo se pide completo y con confirmación.",
    "platform:CALENDAR_UPDATE" to "Cambiar un evento se pide completo y con confirmación.",
    "platform:CALENDAR_DELETE" to "Borrar un evento se pide completo y con confirmación.",
    "platform:ROUTINE_IMPORT" to "Importar reemplaza rutinas después de revisar un archivo: se pide completo.",
    "platform:ALARM_DISMISS" to "Descarta una alarma elegida por su etiqueta en ese momento: se pide completo.",
    "platform:TIMER_DISMISS" to "Reemplazada por «Cancelar el temporizador»; las frases guardadas con ella siguen funcionando.",
    "platform:CONTACT_SEARCH" to "Lee tus contactos por un nombre dicho en cada pedido.",
    "platform:CONTACT_PHONES" to "Lee los teléfonos de un contacto dicho en cada pedido.",
    "platform:APP_SETTINGS" to "Abre los permisos de otra app: se pide completo para revisar cuál.",
    "platform:TEXT_SHARE" to "Comparte un texto con otra app: se pide completo.",
    "platform:NOTIFICATION_OPEN" to "Actúa sobre una notificación concreta de ese momento.",
    "platform:NOTIFICATION_DISMISS" to "Actúa sobre una notificación concreta de ese momento.",
    "platform:WEATHER_LOCATION" to "Cambia la ubicación del clima o el modo viaje, a veces hasta un día: se pide completo.",
    "platform:CAPABILITY_HEALTH" to "El diagnóstico de Insto tiene su propio flujo en el panel.",
    // Structured capabilities of the agent (Instinct) and their phone equivalents
    "instinct:volume" to "Del agente; en una frase: «Poner el volumen en un porcentaje».",
    "instinct:torch" to "Del agente; en una frase: «Encender la linterna» o «Apagar la linterna».",
    "instinct:silent_on" to "Del agente; en una frase: «Modo silencio».",
    "instinct:silent_off" to "Del agente; en una frase: «Activar el sonido».",
    "instinct:vibrate_on" to "Del agente; en una frase: «Modo vibración».",
    "instinct:dnd_on" to "Del agente; en una frase: «Activar No molestar».",
    "instinct:dnd_off" to "Del agente; en una frase: «Desactivar No molestar».",
    "instinct:media" to "Del agente; en una frase: las acciones de «Música y video».",
    "instinct:clock_timer" to "Del agente; en una frase: «Poner un temporizador».",
    "instinct:clock_alarm" to "Del agente; en una frase: «Poner una alarma».",
    "instinct:youtube" to "Del agente; en una frase: «Buscar en YouTube».",
    "instinct:spotify" to "Del agente; en una frase: «Buscar en Spotify».",
    "instinct:open_app" to "Del agente, por paquete; en una frase: «Abrir una app».",
    "instinct:execute_app_shortcut" to "Del agente, con un permiso remoto; en una frase: «Ejecutar un acceso directo de una app».",
    "instinct:calendar_query" to "Del agente, con fechas fijas y calendarios habilitados para él.",
    "instinct:calendar_create" to "Del agente: crear eventos se pide completo.",
    "instinct:calendar_update" to "Del agente: cambiar eventos se pide completo.",
    "instinct:calendar_cancel" to "Del agente: borrar eventos se pide completo.",
    "instinct:insto_timer" to "Del agente, con identificador propio; en una frase: «Poner un temporizador».",
    "instinct:insto_alarm" to "Del agente, para un momento fijo: no se repite con una frase.",
    "instinct:insto_clock_cancel" to "Del agente, sobre una alarma o temporizador concreto suyo.",
    "instinct:open_resource" to "Del agente: abre un enlace en el teléfono que el agente eligió.",
  ) + intentExclusions

  /** Local intents that are not phone actions here (not implemented, diagnosis, or always asked in full). */
  private val intentExclusions: Map<String, String>
    get() = linkedMapOf(
      "intent:alarm_update" to "No implementada: Android no deja modificar una alarma existente.",
      "intent:timer_update" to "Sumarle tiempo a un temporizador depende de cuál esté corriendo: se pide completo.",
      "intent:shortcut_run" to "No implementada: los accesos directos se ofrecen como «Ejecutar un acceso directo de una app».",
      "intent:recorder_stop" to "No implementada: Insto no controla la sesión de grabación. Se ofrece abrir la grabadora.",
      "intent:call_direct" to "Una llamada directa se pide completa y con confirmación.",
      "intent:dial" to "Llamar siempre se pide completo: el destinatario se revisa cada vez.",
      "intent:calendar" to "Un evento nuevo lleva fecha y hora fijas: se pide completo.",
      "intent:calendar_update" to "Cambiar un evento se pide completo y con confirmación.",
      "intent:calendar_delete" to "Borrar un evento se pide completo y con confirmación.",
      "intent:place_save" to "Guardar la dirección de casa o del trabajo se pide completo, una vez.",
      "intent:wifi_on" to "No implementada: Android no deja a las apps activar el Wi-Fi.",
      "intent:wifi_off" to "No implementada: Android no deja a las apps desactivar el Wi-Fi.",
      "intent:bluetooth_on" to "No implementada: Android no deja a las apps activar el Bluetooth.",
      "intent:bluetooth_off" to "No implementada: Android no deja a las apps desactivar el Bluetooth.",
      "intent:message_send" to "Un mensaje siempre se pide completo: destinatario y texto se revisan cada vez.",
      "intent:file_open" to "Los archivos se eligen con el selector de Android en cada pedido.",
      "intent:file_search" to "Los archivos se eligen con el selector de Android en cada pedido.",
      "intent:file_share" to "Compartir un archivo se pide completo y con selección de Android.",
      "intent:file_rename" to "Cambiar un archivo se pide completo y con confirmación.",
      "intent:file_copy" to "Cambiar un archivo se pide completo y con confirmación.",
      "intent:file_move" to "Cambiar un archivo se pide completo y con confirmación.",
      "intent:file_delete" to "Borrar un archivo se pide completo y con confirmación.",
      "intent:camera_capture" to "Sacar una foto directamente se pide completo; una frase puede abrir la cámara.",
      "intent:camera_record" to "Grabar un video directamente se pide completo; una frase puede abrir la cámara.",
      "intent:recorder_start" to "Grabar audio directamente se pide completo; una frase puede abrir la grabadora.",
      "intent:routine_import" to "Importar reemplaza rutinas después de revisar un archivo: se pide completo.",
      "intent:weather_location" to "Cambia la ubicación del clima o el modo viaje: se pide completo.",
      "intent:alarm_dismiss" to "Descarta una alarma elegida por su etiqueta en ese momento: se pide completo.",
      "intent:contact_search" to "Lee tus contactos por un nombre dicho en cada pedido.",
      "intent:contact_phones" to "Lee los teléfonos de un contacto dicho en cada pedido.",
      "intent:app_settings" to "Abre los permisos de otra app: se pide completo para revisar cuál.",
      "intent:text_share" to "Comparte un texto con otra app: se pide completo.",
      "intent:notification_open" to "Actúa sobre una notificación concreta de ese momento.",
      "intent:notification_dismiss" to "Actúa sobre una notificación concreta de ese momento.",
    ) + CapabilityHealthCommand.entries.associate { "intent:health_${it.name.lowercase(java.util.Locale.ROOT)}" to
      "El diagnóstico de Insto tiene su propio flujo en el panel." }

  /** The classification keys [command] covers: its type, its platform action and its Instinct id. */
  internal fun keysOf(command: PhoneCommand): Set<String> = buildSet {
    if (command is PhoneCommand.Platform) {
      if (command.action == PlatformAction.INSTINCT_CAPABILITY) add("instinct:${command.argument}") else add("platform:${command.action.name}")
    } else add("type:${command::class.java.simpleName}")
    LocalIntentRegistry.default.definitions.filter { runCatching { it.accepts(command) }.getOrDefault(false) }.forEach { add("intent:${it.id}") }
  }
}
