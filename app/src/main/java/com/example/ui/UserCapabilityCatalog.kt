package com.example.ui

import com.example.phone.MediaOp
import com.example.phone.ModeKind
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction

/**
 * «¿Qué podés hacer?» (1.44.0): what Insto knows how to do, declared in one place, like [SettingsIndex]. Every
 * capability has a title, two or three real example phrases, what it needs (if anything) and the local path that reads
 * those phrases ([Path]); a JVM test passes every example through that path, so the catalog does not lie when the
 * parser changes. Examples marked [Path.AI] or [Path.INSTINCT] are the only ones left out of that test, explicitly.
 *
 * Not to be confused with [com.example.phone.CapabilityCatalog], the semantic catalogue the model reads.
 */
object UserCapabilityCatalog {
  /** What a capability needs that may be missing on this phone. */
  enum class Requirement(val label: String) {
    CALENDAR("permiso de calendario"),
    CONTACTS("permiso de contactos"),
    LOCATION("permiso de ubicación"),
    ACCESSIBILITY("la Accesibilidad de Insto"),
    NOTIFICATION_ACCESS("acceso a notificaciones"),
    AI_KEY("clave de Groq o Gemini"),
    NETWORK("conexión a Internet"),
    /** Another app: OmniRemote installed, with its devices registered there. Checked without asking it anything. */
    OMNIREMOTE("OmniRemote instalado, con tus dispositivos registrados"),
  }

  /** The local path that reads a capability's examples. */
  enum class Path {
    /** [com.example.phone.PhoneCommandParser]: a local command that [Capability.accepts]. */
    COMMAND,
    NOTES,
    /** «Agregá también café» right after a list was shown. */
    NOTES_AFTER_LIST,
    REMINDER,
    BRIEFING,
    NICKNAME,
    CHAIN,
    /** «¿Y mañana?» after a weather answer. */
    FOLLOW_UP_WEATHER,
    /** «Mejor a las 8» after an alarm. */
    CORRECTION,
    REPEAT,
    SETTINGS,
    PHRASES,
    CATALOG,
    NOW,
    /** 1.45.0: a scene by its name; the test gives it one («clase»), the panel shows the person's own. */
    SCENE,
    /** 1.48.0: «guardá eso como…», read by [com.example.phone.RoutineVoice.request]. */
    ROUTINE,
    /** 1.58.0: a holiday question, read by [com.example.phone.HolidayQuestion.parse]. */
    HOLIDAYS,
    /** 1.79.0: «respondele a X», read by [com.example.phone.WhatsAppReplyParser] (with its setting on). */
    REPLY,
    /** 1.79.0: where a finished dictation goes, read by [com.example.speech.DictationVoice]. */
    DICTATION,
    /** An order for a device registered in OmniRemote, read by [com.example.phone.OmniremoteCommands.parse]. */
    OMNIREMOTE,
    /** Goes to the model: excluded from the parser test. */
    AI,
    /** Goes to Instinct: excluded from the parser test. */
    INSTINCT,
  }

  data class Capability(
    val title: String,
    val examples: List<String>,
    val requirement: Requirement? = null,
    val path: Path = Path.COMMAND,
    /** For [Path.COMMAND]: the command the examples must become. */
    val accepts: (PhoneCommand) -> Boolean = { true },
  )

  data class Category(val key: String, val title: String, val keywords: String, val capabilities: List<Capability>)

  /**
   * 1.45.0: the examples with the person's own data, where the capability has some: their scenes, their saved places
   * and the trips to them. The fixed examples otherwise.
   */
  fun examples(capability: Capability, scenes: List<String>, places: List<String>): List<String> = when {
    capability.path == Path.SCENE && scenes.isNotEmpty() -> com.example.phone.SceneText.title(scenes.first()).let { title ->
      listOf(title, "$title por dos horas", "Terminá ${title.lowercase()}")
    }
    capability.title == "Cuánto tardo" && places.isNotEmpty() ->
      places.take(2).map { "¿Cuánto tardo ${if (it == "trabajo") "al trabajo" else "a $it"}?" } + capability.examples.last()
    else -> capability.examples
  }

  private fun platform(vararg actions: PlatformAction): (PhoneCommand) -> Boolean = { it is PhoneCommand.Platform && it.action in actions }

  val categories: List<Category> = listOf(
    Category("alarms", "Alarmas y temporizadores", "alarma alarmas despertador temporizador temporizadores timer timers cronometro reloj", listOf(
      Capability("Alarmas", listOf("Poné una alarma a las 7 de la mañana", "Despertame a las siete y media de la mañana"),
        accepts = { it is PhoneCommand.Alarm }),
      Capability("Temporizadores", listOf("Poné un timer de diez minutos", "Temporizador de una hora y treinta minutos"),
        accepts = { it is PhoneCommand.Timer }),
      // 1.51.0: the timers are Insto's own, so each one can be paused, extended or cancelled by its name.
      Capability("Manejar un temporizador", listOf("Pausá el timer de la pasta", "Sumale dos minutos al timer", "Cancelá el timer de los huevos"),
        accepts = { it is PhoneCommand.TimerControl }),
      Capability("Ver y posponer alarmas", listOf("Mostrame las alarmas", "Posponé la alarma"),
        accepts = { it is PhoneCommand.ClockList || it is PhoneCommand.Platform && it.action == PlatformAction.ALARM_SNOOZE }),
      Capability("Cronómetro", listOf("Iniciá el cronómetro", "Pausá el cronómetro"),
        accepts = { it is PhoneCommand.Stopwatch && it.operation != com.example.phone.StopwatchOp.STATUS }),
      Capability("Consultar el cronómetro", listOf("¿Cuánto lleva el cronómetro?", "Mostrame el cronómetro"),
        accepts = { it is PhoneCommand.Stopwatch && it.operation == com.example.phone.StopwatchOp.STATUS }),
      Capability("Lo que dejé corriendo", listOf("¿Qué tengo puesto?", "¿Qué está corriendo?"), path = Path.NOW),
      // 1.52.0; 1.60.0: the same things, as ongoing notifications with their buttons.
      Capability("Notificaciones en curso", listOf("Abrí los ajustes de las notificaciones en curso"), path = Path.SETTINGS),
    )),
    Category("messages", "Mensajes y llamadas", "mensajes mensaje whatsapp llamadas llamar llamada telefono marcador", listOf(
      Capability("Llamadas", listOf("Llamá a Ana", "Llamá a mamá"), Requirement.CONTACTS,
        accepts = { it is PhoneCommand.Dial || it is PhoneCommand.Platform && it.action == PlatformAction.CALL_DIRECT }),
      Capability("Marcador", listOf("Abrí el marcador"), accepts = platform(PlatformAction.DIALER_OPEN)),
      // 1.46.0: a draft with the time of arrival, reviewed on its card; nothing is sent without «Enviar».
      Capability("Avisar cuándo llegás", listOf("Avisale a Laura que llego", "Mandale a Juan a qué hora llego en colectivo",
        "Decile a mamá que estoy llegando a casa"), Requirement.LOCATION, accepts = { it is PhoneCommand.Arrival }),
      // 1.79.0: from the person's live notification when «Responder WhatsApp desde Insto» is on; else WhatsApp as always.
      Capability("Responder un WhatsApp", listOf("Respondele a Juan que sí, que llego a las 8", "Contestale a mamá",
        "Decile a Juan que llego tarde"), Requirement.NOTIFICATION_ACCESS, Path.REPLY),
      // 1.79.0: with a finished dictation on the panel.
      Capability("Mandar o guardar un dictado", listOf("Mandáselo a Juan", "Guardalo como nota", "Mandáselo al Dot"),
        path = Path.DICTATION),
      Capability("Mensajes a tu agente por Slack", listOf("Dot, ayudame a estudiar"), path = Path.INSTINCT),
    )),
    Category("media", "Música y multimedia", "musica cancion canciones multimedia youtube spotify volumen reproducir pausar adelantar atrasar sonando escuchando", listOf(
      Capability("Buscar música", listOf("Poné música de Soda Stereo", "Buscá jazz en YouTube"),
        accepts = { it is PhoneCommand.MusicSearch || it is PhoneCommand.YouTubeSearch || it is PhoneCommand.SpotifySearch }),
      Capability("Controlar lo que suena", listOf("Pausá la música", "Siguiente canción", "Adelantá treinta segundos"), Requirement.NOTIFICATION_ACCESS,
        accepts = { it is PhoneCommand.Media && it.operation in setOf(MediaOp.PAUSE, MediaOp.NEXT, MediaOp.PLAY, MediaOp.PREVIOUS,
          MediaOp.SEEK_FORWARD, MediaOp.SEEK_BACK) }),
      Capability("Qué suena y lo de antes", listOf("¿Qué está sonando?", "Poné lo que estaba escuchando"), Requirement.NOTIFICATION_ACCESS,
        accepts = { it is PhoneCommand.Media && it.operation in setOf(MediaOp.STATUS, MediaOp.RESUME_LAST) }),
      Capability("Volumen", listOf("Poné el volumen al cincuenta por ciento", "Subí el volumen"), accepts = { it is PhoneCommand.Volume }),
      Capability("Seguir o parar lo que sonaba", listOf("Pará la música", "Poné lo que estaba escuchando"), Requirement.NOTIFICATION_ACCESS,
        accepts = { it is PhoneCommand.Media && it.operation in setOf(MediaOp.STOP, MediaOp.PLAY, MediaOp.RESUME_LAST) }),
      Capability("Música para el momento", listOf("Poné algo tranquilo para concentrarme"), Requirement.AI_KEY, Path.AI),
    )),
    Category("agenda", "Agenda", "agenda calendario eventos reunion reuniones turno dia feriado feriados finde largo", listOf(
      Capability("Consultar la agenda", listOf("¿Qué tengo mañana?", "¿Qué tengo hoy?", "¿Cuáles son mis próximos eventos?"), Requirement.CALENDAR,
        accepts = platform(PlatformAction.CALENDAR_QUERY, PlatformAction.CALENDAR_AGENDA)),
      Capability("Agendar", listOf("Agendá reunión mañana a las 17:00 durante una hora"), Requirement.CALENDAR,
        accepts = { it is PhoneCommand.CalendarEvent }),
      // 1.114.0
      Capability("Eventos de todo el día", listOf("Agendá feria mañana todo el día", "Agendá rodaje del 10 al 14 de enero"), Requirement.CALENDAR,
        accepts = { it is PhoneCommand.CalendarEvent }),
      Capability("Resumen del día", listOf("¿Cómo viene el día?", "¿Cómo viene mañana?"), path = Path.BRIEFING),
      // 1.58.0: the list of ArgentinaDatos, kept on the phone.
      Capability("Feriados", listOf("¿Cuándo es el próximo feriado?", "¿Mañana es feriado?", "¿El lunes es feriado?"),
        Requirement.NETWORK, Path.HOLIDAYS),
      Capability("Fines de semana largos", listOf("¿Cuál es el próximo fin de semana largo?", "¿Cuántos feriados quedan este año?"),
        Requirement.NETWORK, Path.HOLIDAYS),
    )),
    Category("weather", "Clima", "clima tiempo lluvia llueve temperatura pronostico smn", listOf(
      Capability("Temperatura y lluvia", listOf("¿Qué temperatura hace?", "¿Llueve mañana?", "¿Cuál es la sensación térmica?"),
        Requirement.NETWORK, accepts = platform(PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST)),
      Capability("Pronóstico", listOf("Pronóstico del tiempo para mañana", "¿Cómo va a estar el clima mañana?",
        "¿Cómo va a estar mañana en Basavilbaso?"), Requirement.NETWORK,
        accepts = platform(PlatformAction.WEATHER_FORECAST, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_TEMPERATURE)),
      // 1.50.0: rain hour by hour (Open-Meteo), the laundry and the SMN's short-term warnings.
      Capability("Lluvia hora por hora", listOf("¿A qué hora empieza a llover?", "¿Cuándo para de llover?",
        "¿Va a llover en las próximas dos horas?"), Requirement.NETWORK, accepts = platform(PlatformAction.WEATHER_RAIN)),
      // 1.111.0: minute by minute with Rainbow's key, and Open-Meteo after that.
      Capability("Si está por llover", listOf("¿Está por llover?", "¿Falta mucho para que llueva?", "¿En cuánto para de llover?"),
        Requirement.NETWORK, accepts = platform(PlatformAction.WEATHER_RAIN)),
      Capability("Cuánto y cuándo llueve", listOf("¿Llueve esta noche?", "¿Cuánto va a llover?", "Mostrame el pronóstico por hora"),
        Requirement.NETWORK, accepts = platform(PlatformAction.WEATHER_RAIN)),
      Capability("¿Puedo tender la ropa?", listOf("¿Puedo tender la ropa?"), Requirement.NETWORK, accepts = platform(PlatformAction.WEATHER_RAIN)),
      Capability("Alertas del SMN", listOf("¿Hay alerta?", "¿Hay tormentas?"), Requirement.NETWORK, accepts = platform(PlatformAction.WEATHER_RAIN)),
      // 1.107.0
      Capability("Lluvia inminente", listOf("Abrí los ajustes de lluvia inminente"), Requirement.NETWORK, Path.SETTINGS),
      // 1.46.0: a notice in the morning, turned on in Ajustes; nothing to say.
      Capability("Aviso de lluvia", listOf("Abrí los ajustes del aviso de lluvia", "Abrí los ajustes de sugerencias proactivas"), Requirement.NETWORK,
        Path.SETTINGS),
    )),
    Category("notes", "Notas y listas", "notas nota listas lista super compras anotar tachar", listOf(
      Capability("Listas", listOf("Anotá leche en la lista del súper", "¿Qué hay en la lista del súper?", "Sacá la leche de la lista"),
        path = Path.NOTES),
      Capability("Notas sueltas", listOf("Anotá: llamar al contador", "¿Qué anoté?"), path = Path.NOTES),
    )),
    Category("reminders", "Recordatorios", "recordatorios recordatorio recordame avisame desbloquee cargador auriculares", listOf(
      // 1.94.0
      Capability("A una hora", listOf("Recordame a las 8 de la noche sacar la basura", "Recordame el lunes a las 9 de la mañana pagar el alquiler",
        "Recordame todos los días a las 9 de la mañana tomar agua"), path = Path.REMINDER),
      // 1.114.0
      Capability("Cada mes o varias veces por día", listOf("Recordame el 5 de cada mes a las 10 de la mañana pagar el alquiler",
        "Recordame todos los días a las 9 y a las 21 tomar la pastilla", "Recordame cada 2 horas de 9 a 21 tomar agua"), path = Path.REMINDER),
      // 1.106.0
      Capability("Antes o después de un evento", listOf("Recordame mandar la tarea 15 minutos antes de la clase con Juliana",
        "Avisame cuando termine la reunión con Juan"), Requirement.CALENDAR, Path.REMINDER),
      Capability("Cuando pasa algo en el teléfono", listOf("Recordame sacar la ropa cuando desbloquee el teléfono",
        "Recordame llamar a Juan cuando enchufe el cargador"), Requirement.NOTIFICATION_ACCESS, Path.REMINDER),
      Capability("Ver y borrar", listOf("¿Qué recordatorios tengo?"), path = Path.REMINDER),
    )),
    Category("places", "Lugares", "lugares lugar casa trabajo llegar salir ubicacion", listOf(
      Capability("Al llegar o salir", listOf("Recordame regar las plantas cuando llegue a casa", "Recordame comprar pan cuando salga del trabajo"),
        Requirement.LOCATION, Path.REMINDER),
      Capability("Ir a tus lugares", listOf("Llevame a casa", "Llevame al trabajo"), accepts = { it is PhoneCommand.Navigate }),
    )),
    Category("contacts", "Contactos y apodos", "contactos contacto apodos apodo mama papa elegido", listOf(
      Capability("Apodos", listOf("Guardá a Juan Pérez como el contador", "Mamá es María López"), Requirement.CONTACTS, Path.NICKNAME),
      Capability("Buscar un contacto", listOf("Buscá el contacto José Pérez"), Requirement.CONTACTS,
        accepts = platform(PlatformAction.CONTACT_SEARCH, PlatformAction.CONTACT_PHONES)),
    )),
    Category("modes", "Modos del teléfono", "modos modo silencio no molestar linterna vibrar wifi bluetooth escenas escena clase rodaje hasta que", listOf(
      Capability("Escenas", listOf("Modo clase", "Modo clase por dos horas", "Terminá modo clase"), path = Path.SCENE),
      // 1.46.0: proposed with a notice when you arrive somewhere or an event starts; never run by itself.
      Capability("Sugerir escenas", listOf("Configurá las escenas", "Abrí los ajustes de sugerencias proactivas"), path = Path.SETTINGS),
      Capability("Silencio por un rato", listOf("Silenciá el teléfono durante una hora", "No molestar por 30 minutos"),
        accepts = { it is PhoneCommand.TemporaryMode && it.kind in setOf(ModeKind.SILENT, ModeKind.DND) }),
      // 1.48.0: ends when an event ends, when you arrive or leave, or when you take off the headphones; 4 h at most.
      Capability("Modos hasta que pase algo", listOf("No molestar hasta que llegue a casa", "Silenciá el teléfono hasta que salga del trabajo",
        "No molestar hasta que me saque los auriculares"), accepts = { it is PhoneCommand.TemporaryMode && it.until != null }),
      Capability("No molestar", listOf("Activá No molestar", "Desactivá No molestar"), accepts = platform(PlatformAction.DND_ON, PlatformAction.DND_OFF)),
      Capability("Silencio y vibración", listOf("Poné el teléfono en silencio", "Poné el teléfono en vibrar"),
        accepts = platform(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON)),
      Capability("Linterna", listOf("Prendé la linterna", "Apagá la linterna"), accepts = { it is PhoneCommand.Torch }),
      Capability("Brillo de la pantalla", listOf("Poné el brillo al 40 por ciento"), accepts = platform(PlatformAction.BRIGHTNESS)),
    )),
    Category("navigation", "Navegación", "navegacion llevame mapa mapas ir como llego cerca cuanto tardo colectivo caminando bici auto", listOf(
      Capability("Cuánto tardo", listOf("¿Cuánto tardo a casa?", "¿Cuánto tardo en colectivo a Plaza de Mayo?"), Requirement.LOCATION,
        accepts = { it is PhoneCommand.Route }),
      Capability("Llevame", listOf("Llevame a Plaza de Mayo", "Llevame a pie a Retiro"), accepts = { it is PhoneCommand.Navigate }),
      Capability("Buscar cerca", listOf("Buscá farmacias cerca"), accepts = { it is PhoneCommand.MapSearch }),
    )),
    Category("apps", "Apps y accesos directos", "apps app aplicaciones abrir accesos directos atajos ajustes camara", listOf(
      Capability("Abrir apps", listOf("Abrí Spotify", "Abrí la cámara para grabar"),
        accepts = { it is PhoneCommand.OpenApp || it is PhoneCommand.Camera }),
      Capability("Ajustes del teléfono", listOf("Activá el wifi", "Abrí ajustes de pantalla", "Abrí accesibilidad"),
        accepts = { it is PhoneCommand.Settings ||
          it is PhoneCommand.Platform && it.action in setOf(PlatformAction.DISPLAY_SETTINGS, PlatformAction.ACCESSIBILITY_SETTINGS) }),
      Capability("Batería, archivos y grabadora", listOf("¿Cuánta batería tengo?", "Abrí la grabadora", "Abrí mis archivos"),
        accepts = platform(PlatformAction.BATTERY, PlatformAction.RECORDER_OPEN, PlatformAction.FILES_BROWSE)),
      Capability("Leer tus notificaciones", listOf("Leé mis notificaciones"), Requirement.NOTIFICATION_ACCESS,
        accepts = platform(PlatformAction.NOTIFICATION_LIST)),
      Capability("Ajustes de Insto", listOf("Abrí los ajustes del clima", "Configurá los lugares"), path = Path.SETTINGS),
      Capability("Frases con tus palabras", listOf("Cuando diga buenas noches, activá No molestar", "Mostrame las frases aprendidas"),
        path = Path.PHRASES),
      Capability("Qué puede hacer Insto", listOf("¿Qué podés hacer?", "¿Qué podés hacer con las listas?"), path = Path.CATALOG),
    )),
    Category("chains", "Pedidos encadenados", "encadenados cadena varios pedidos juntos y despues rutina rutinas guardar", listOf(
      Capability("Varias cosas de una vez", listOf("Poné una alarma a las 7 de la mañana y activá No molestar",
        "Prendé la linterna y poné un timer de cinco minutos"), path = Path.CHAIN),
      Capability("Repetir", listOf("Otra vez", "Lo mismo que ayer"), path = Path.REPEAT),
      Capability("Guardar lo que hiciste como rutina", listOf("Guardá eso como modo cine", "Guardá lo que hice como llegué"), path = Path.ROUTINE),
    )),
    Category("followups", "Seguimientos", "seguimientos seguimiento y manana mejor correccion corregir tambien", listOf(
      Capability("Después del clima", listOf("¿Y mañana?", "¿Y en Rosario?"), path = Path.FOLLOW_UP_WEATHER),
      Capability("Después de una lista", listOf("Agregá también café"), path = Path.NOTES_AFTER_LIST),
      Capability("Corregir lo último", listOf("Mejor a las 8", "No, mejor a las 7:30"), path = Path.CORRECTION),
    )),
    // OmniRemote's own catalogue decides which device offers what; a Mac's «apagar» only sleeps its display.
    Category("devices", "Otros dispositivos (OmniRemote)",
      "omniremote dispositivos dispositivo tele tv televisor television mac imac compu computadora samsung google android", listOf(
      Capability("Prender o apagar la tele", listOf("Prendé la tele", "Apagá la tele del living"), Requirement.OMNIREMOTE, Path.OMNIREMOTE),
      Capability("Volumen y silencio", listOf("Poné el volumen de la tele al 20 %", "Subile el volumen a la tele", "Silenciá la tele"),
        Requirement.OMNIREMOTE, Path.OMNIREMOTE),
      Capability("Música en la Mac: Spotify y YouTube", listOf("Pausá Spotify en la Mac", "Siguiente canción en la Mac",
        "¿Qué está sonando en la Mac?"), Requirement.OMNIREMOTE, Path.OMNIREMOTE),
      Capability("Abrir un enlace en la Mac", listOf("Abrí https://www.youtube.com en la Mac"), Requirement.OMNIREMOTE, Path.OMNIREMOTE),
      Capability("Dormir la pantalla de la Mac", listOf("Apagá la pantalla de la Mac"), Requirement.OMNIREMOTE, Path.OMNIREMOTE),
      Capability("Consultar un dispositivo", listOf("¿Está silenciada la tele?", "¿A qué volumen está la tele?", "¿Está conectada la Mac?"),
        Requirement.OMNIREMOTE, Path.OMNIREMOTE),
    )),
    Category("instinct", "Agente", "instinct agente dot slack consulta preguntas chat", listOf(
      Capability("Preguntas y pedidos largos", listOf("Instinct, resumime las noticias de hoy", "Explicame cómo funciona la fotosíntesis"),
        path = Path.INSTINCT),
    )),
  )

  fun category(key: String): Category? = categories.firstOrNull { it.key == key }

  data class Hit(val category: Category, val capability: Capability)

  /** Every word of [query] in part, ignoring accents and capitals, like Ajustes' search. */
  fun search(query: String): List<Hit> {
    val words = SettingsIndex.normalized(query).split(' ').filter { it.length >= 2 }
    if (words.isEmpty()) return emptyList()
    return categories.flatMap { c ->
      c.capabilities.filter { cap ->
        val hay = SettingsIndex.normalized("${c.title} ${c.keywords} ${cap.title} ${cap.examples.joinToString(" ")} ${cap.requirement?.label.orEmpty()}")
          .split(' ')
        words.all { w -> hay.any { it.contains(w) } }
      }.map { Hit(c, it) }
    }
  }

  // ---- «¿Qué podés hacer?», «ayuda», «¿qué podés hacer con las alarmas?» ----

  /** What a spoken question asks: the whole catalog ([categoryKey] null) or one category, opened. */
  data class Ask(val categoryKey: String?)

  private val whole = Regex("^(?:che |insto |insto,? )?(?:que podes hacer|que sabes hacer|ayuda|que puedo pedirte|que puedo pedir)$")
  private val about = Regex("^(?:che |insto )?(?:que podes hacer|que sabes hacer|que puedo pedirte) (?:con|sobre|de) (?:las |los |la |el |mis |tus )?(.{2,40})$")

  /** Only the exact phrases: «ayudame a estudiar…» is not this and goes where it went. */
  fun parseVoice(text: String): Ask? {
    val n = SettingsIndex.normalized(text)
    if (whole.matches(n)) return Ask(null)
    val subject = about.matchEntire(n)?.groupValues?.get(1)?.trim() ?: return null
    return bestCategory(subject)?.let { Ask(it.key) }
  }

  /** The category [subject] names, by its keywords («alarmas», «listas», «el clima»); one or none. */
  fun bestCategory(subject: String): Category? {
    val words = SettingsIndex.normalized(subject).split(' ').filter { it.length >= 3 }
    if (words.isEmpty()) return null
    // Exact words first: «la tele» names the TV, not «teléfono»; prefixes only break what exact words leave tied.
    val scored = categories.map { c ->
      val hay = SettingsIndex.normalized("${c.title} ${c.keywords}").split(' ')
      Triple(c, words.count { w -> w in hay },
        words.count { w -> hay.any { it == w || it.length >= 4 && w.length >= 4 && (it.startsWith(w) || w.startsWith(it)) } })
    }.filter { it.third > 0 }
    val exact = scored.maxOfOrNull { it.second } ?: return null
    val tied = scored.filter { it.second == exact }
    val best = tied.maxOf { it.third }
    return tied.filter { it.third == best }.singleOrNull()?.first
  }

  /** What is read aloud: the categories' names, or the first three examples of the one asked about. */
  fun spoken(ask: Ask): String {
    val category = ask.categoryKey?.let(::category)
    if (category == null) return "Puedo ayudarte con: " + categories.joinToString(", ") { it.title.lowercase() } + "."
    val examples = category.capabilities.filter { it.path != Path.INSTINCT }.flatMap { it.examples }.take(3)
    return "${category.title}. Por ejemplo: " + examples.joinToString("; ") + "."
  }
}
