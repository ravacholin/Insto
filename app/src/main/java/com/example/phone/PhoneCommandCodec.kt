package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/** Shared disk and provider boundary. Reject coercion, unknown fields and out-of-range values. */
object PhoneCommandCodec {
 /** 1.113.0: only the text of a WhatsApp message or reply; every other field stays at 2000. */
 const val MAX_MESSAGE_CHARS = 20_000

 fun encode(c: PhoneCommand): JSONObject {
  fun obj(type: String, vararg fields: Pair<String, Any?>) = JSONObject().put("type", type).apply { fields.forEach { (k,v) -> if (v != null) put(k,v) } }
  return when(c) {
   is PhoneCommand.Platform -> obj("platform", "action" to c.action.name, "argument" to c.argument, "percent" to c.percent, "content" to c.content)
   is PhoneCommand.Timer -> obj("timer", "seconds" to c.seconds, "label" to c.label)
   is PhoneCommand.Alarm -> obj("alarm", "hour" to c.hour, "minute" to c.minute, "days" to JSONArray(c.days), "label" to c.label, "date" to c.date)
   is PhoneCommand.Volume -> obj("volume", "operation" to c.operation.name, "percent" to c.percent, "points" to c.points.takeIf { it > 0 })
   is PhoneCommand.Torch -> obj("torch", "enabled" to c.enabled)
   is PhoneCommand.OpenApp -> obj("open_app", "name" to c.name)
   is PhoneCommand.Navigate -> obj("navigate", "destination" to c.destination, "mode" to c.mode.name)
   is PhoneCommand.MapSearch -> obj("maps", "query" to c.query)
   is PhoneCommand.Dial -> obj("dial", "target" to c.target)
   is PhoneCommand.CalendarEvent -> obj("calendar", "title" to c.title, "beginMillis" to c.beginMillis, "endMillis" to c.endMillis, "description" to c.description,
    // Only when it repeats: a single event keeps the shape stored before 1.97.0.
    "days" to c.days.takeIf { it.isNotEmpty() }?.let { JSONArray(it) }, "allDay" to c.allDay.takeIf { it })
   is PhoneCommand.Camera -> obj("camera", "video" to c.video)
   is PhoneCommand.YouTubeSearch -> obj("youtube", "query" to c.query)
   is PhoneCommand.SpotifySearch -> obj("spotify", "query" to c.query)
   // Only what differs from AUTO is written: an AUTO request keeps the shape stored before 1.50.0.
   is PhoneCommand.MusicSearch -> obj("music", "query" to c.query, "app" to c.app?.name,
    "kind" to c.kind.takeIf { it != MusicKind.AUTO }?.name, "artist" to c.artist, "title" to c.title, "album" to c.album)
   is PhoneCommand.Stopwatch -> obj("stopwatch", "operation" to c.operation.name)
   is PhoneCommand.TimerControl -> obj("timer_control", "operation" to c.operation.name, "label" to c.label.ifEmpty { null },
    "seconds" to c.seconds.takeIf { it > 0 }, "id" to c.id.ifEmpty { null })
   is PhoneCommand.ClockList -> obj("clock_list", "alarms" to c.alarms)
   is PhoneCommand.Settings -> obj("settings", "kind" to c.kind)
   is PhoneCommand.SavePlace -> obj("save_place", "alias" to c.alias, "address" to c.address)
   is PhoneCommand.Media -> obj("media", "operation" to c.operation.name, "packageName" to c.packageName, "seconds" to c.seconds.takeIf { it > 0 })
   is PhoneCommand.Scene -> obj("scene", "name" to c.name, "seconds" to c.seconds.takeIf { it > 0 }, "end" to c.end.takeIf { it }, "until" to c.until?.json())
   is PhoneCommand.Route -> obj("route", "destination" to c.destination, "mode" to c.mode?.name, "rememberAs" to c.rememberAs)
   // Only what was said: the card's choices (number, edited text, chained steps) live in memory and are never stored.
   is PhoneCommand.Arrival -> obj("arrival", "contact" to c.contact, "destination" to c.destination, "mode" to c.mode?.name)
   is PhoneCommand.TemporaryMode -> obj("temporary_mode", "kind" to c.kind.name, "seconds" to c.seconds, "percent" to c.percent, "approximate" to c.approximate, "deadlineMillis" to c.deadlineMillis, "until" to c.until?.json())
   PhoneCommand.EndMode -> obj("end_mode")
   is PhoneCommand.Notes -> StoreCommands.encode(c)
   is PhoneCommand.Reminder -> StoreCommands.encode(c)
  }
 }
 fun decode(o: JSONObject): PhoneCommand {
  fun fields(vararg names: String) { require(o.keys().asSequence().toSet().all { it == "type" || it in names }) { "Campos no admitidos" } }
  fun str(k: String, default: String? = null, max: Int = 2000): String {
   val v = if (o.has(k)) o.get(k) else default
   require(v is String && v.length <= max && (v.isNotBlank() || k == "label")) { "Texto inválido: $k" }; return v
  }
  fun num(k: String, default: Long? = null): Long {
   val v = if (o.has(k)) o.get(k) else default
   require(v is Number && v.toDouble().isFinite() && v.toDouble() == v.toLong().toDouble()) { "Número inválido: $k" }; return v.toLong()
  }
  fun integer(k: String, range: IntRange, default: Int? = null): Int {
   val v = num(k, default?.toLong()); require(v in range.first.toLong()..range.last.toLong()); return v.toInt()
  }
  fun bool(k: String, default: Boolean? = null): Boolean { val v = if(o.has(k)) o.get(k) else default; require(v is Boolean); return v }
  fun weekdays(): List<Int> {
    require(!o.has("days") || o.get("days") is JSONArray)
    val days = o.optJSONArray("days") ?: JSONArray()
    require(days.length() <= 7)
    return (0 until days.length()).map {
      require(days.get(it) is Number)
      val n = days.getInt(it)
      require(n in 1..7 && days.getDouble(it) == n.toDouble())
      n
    }.distinct()
  }
  return when(str("type")) {
   "platform" -> {
    fields("action","argument","percent","content")
    val action = PlatformAction.valueOf(str("action"))
    if (action == PlatformAction.CAPABILITY_HEALTH) {
      fields("action", "argument")
      return CapabilityHealthCommand.valueOf(str("argument")).command
    }
    if (action == PlatformAction.INSTINCT_CAPABILITY) {
      require(!o.has("percent"))
      return PhoneCommand.Platform(action, str("argument"), content = o.get("content").let {
        require(it is String && it.toByteArray(Charsets.UTF_8).size <= 8192)
        it
      }).also { InstinctCapabilities.platform(it) }
    }
    val argument = if(o.has("argument")) str("argument") else null
    val message = action == PlatformAction.MESSAGE_SEND || action == PlatformAction.MESSAGE_REPLY
    val content = if(o.has("content")) str("content", max = if (message) MAX_MESSAGE_CHARS else 2000) else null
    val percent = if(o.has("percent")) integer("percent",0..100) else null
    // 1.90.0: a relative brightness carries its signed points and no percentage; a level stays as it was.
    if (action == PlatformAction.BRIGHTNESS && percent == null)
      return PhoneCommand.Platform(action, argument, content = content).also { require(RelativeBrightness.points(it) != null) }
    require((percent != null) == (action == PlatformAction.BRIGHTNESS))
    if (action == PlatformAction.EXECUTE_APP_SHORTCUT) {
      require(argument != null && ShortcutResolver.token.matches(argument) &&
        (content == null || content.toLongOrNull()?.let { it >= 0 && it.toString() == content } == true))
      return PhoneCommand.Platform(action, argument, content = content)
    }
    if (action == PlatformAction.WEATHER_LOCATION) {
      WeatherIntentParser.validateLocation(argument, content)
      return PhoneCommand.Platform(action, argument, content = content)
    }
    val targetActions = setOf(
      PlatformAction.CALL_DIRECT, PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.ROUTINE_RUN,
      PlatformAction.CALENDAR_QUERY, PlatformAction.CALENDAR_UPDATE, PlatformAction.CALENDAR_DELETE,
      PlatformAction.FILE_OPEN, PlatformAction.FILE_SEARCH, PlatformAction.FILE_SHARE, PlatformAction.FILE_RENAME,
      PlatformAction.FILE_COPY, PlatformAction.FILE_MOVE, PlatformAction.FILE_DELETE, PlatformAction.ALARM_DISMISS,
      PlatformAction.WEATHER_FORECAST, PlatformAction.CONTACT_SEARCH, PlatformAction.CONTACT_PHONES, PlatformAction.APP_SETTINGS,
      PlatformAction.NOTIFICATION_OPEN, PlatformAction.NOTIFICATION_DISMISS,
    )
    if (action == PlatformAction.WEATHER_TEMPERATURE) require(argument == null || argument == WeatherIntentParser.FEELS_LIKE)
    // 1.50.0: rain hour by hour and the SMN warnings travel as the rain query's argument.
    if (action == PlatformAction.WEATHER_RAIN) require(WeatherIntentParser.validRainArgument(argument))
    if (action == PlatformAction.WEATHER_FORECAST) require(com.example.phone.weather.ForecastDay.of(argument) != null)
    val optionalTargets = setOf(
      PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.FILE_OPEN, PlatformAction.FILE_SEARCH,
      PlatformAction.FILE_SHARE, PlatformAction.FILE_COPY, PlatformAction.FILE_MOVE, PlatformAction.FILE_DELETE,
    )
    require(if (action in optionalTargets) true else (argument != null) == (action in targetActions))
    val requiredContent = setOf(PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.TEXT_SHARE, PlatformAction.FILE_RENAME)
    val weatherQueries = setOf(PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST)
    val optionalContent = CalendarSelection.actions + weatherQueries
    if (action in weatherQueries && content != null)
      require(WeatherIntentParser.validPlace(content))
    require(if (action in requiredContent) content != null else action in optionalContent || content == null)
    if (action == PlatformAction.FILE_RENAME)
      require(content !in setOf(".", "..") && content!!.none { it == '/' || it == '\\' || it.code < 32 })
    if (action == PlatformAction.CALL_DIRECT) require(PhoneNumbers.canonical(argument!!) == argument)
    // WhatsApp also accepts one contact name, or a name and text still to split; both become a number before the confirmation.
    if (action == PlatformAction.MESSAGE_SEND) require(
      PhoneNumbers.canonical(argument!!) == argument || ExtendedLocalIntents.whatsappRecipient(argument) == argument ||
        ExtendedLocalIntents.isUnsplitWhatsApp(PhoneCommand.Platform(action, argument, content = content)))
    // 1.79.0: a reply goes to a person as said, never to a number or to a name still to split.
    if (action == PlatformAction.MESSAGE_REPLY) require(ExtendedLocalIntents.whatsappRecipient(argument!!) == argument &&
      content!!.isNotBlank())
    PhoneCommand.Platform(action, argument, percent, content).also { command ->
      if (action in CalendarSelection.actions) CalendarSelection.decode(command)
    }
   }
   "timer" -> {
    fields("seconds", "label")
    PhoneCommand.Timer(integer("seconds", 1..Int.MAX_VALUE), str("label", ""))
   }
   "alarm" -> {
    fields("hour", "minute", "days", "label", "date")
    val date = if (o.has("date")) str("date").also { value ->
      require(Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}").matches(value))
      require(java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.ROOT).apply { isLenient = false }.parse(value) != null)
    } else null
    require(date == null || !o.has("days") || o.getJSONArray("days").length() == 0)
    PhoneCommand.Alarm(integer("hour", 0..23), integer("minute", 0..59), weekdays(), str("label", ""), date)
   }
   "volume" -> {
    fields("operation", "percent", "points")
    val op = VolumeOp.valueOf(str("operation"))
    require(op != VolumeOp.SET || o.has("percent"))
    // 1.90.0: only a relative change carries points; a record without them keeps meaning one step.
    require(op != VolumeOp.SET || !o.has("points"))
    PhoneCommand.Volume(op, integer("percent", 0..100, 0), if (o.has("points")) integer("points", 1..100) else 0)
   }
   "torch" -> { fields("enabled"); PhoneCommand.Torch(bool("enabled")) }
   "open_app" -> { fields("name"); PhoneCommand.OpenApp(str("name")) }
   "navigate" -> {
    fields("destination", "mode")
    PhoneCommand.Navigate(str("destination"), TravelMode.valueOf(str("mode", "DRIVING")))
   }
   "maps" -> { fields("query"); PhoneCommand.MapSearch(str("query")) }
   "dial" -> { fields("target"); PhoneCommand.Dial(str("target")) }
   "calendar" -> {
    fields("title", "beginMillis", "endMillis", "description", "days", "allDay")
    val begin = num("beginMillis")
    val end = num("endMillis")
    require(begin > 0 && end > begin && end - begin <= Int.MAX_VALUE.toLong() * 1000)
    val days = EventRepetition.sorted(weekdays())
    val allDay = bool("allDay", false)
    // Whole days are the calendar's UTC midnights, and none of them repeats.
    require(!allDay || days.isEmpty() && AllDay.whole(begin, end))
    PhoneCommand.CalendarEvent(str("title"), begin, end, if (o.has("description")) str("description") else null, days, allDay)
   }
   "camera" -> { fields("video"); PhoneCommand.Camera(bool("video",false)) }
   "youtube" -> { fields("query"); PhoneCommand.YouTubeSearch(str("query")) }
   "spotify" -> { fields("query"); PhoneCommand.SpotifySearch(str("query")) }
   "music" -> {
    fields("query", "app", "kind", "artist", "title", "album")
    fun optional(k: String) = if (o.has(k)) str(k) else null
    val kind = MusicKind.valueOf(str("kind", MusicKind.AUTO.name))
    val artist = optional("artist"); val title = optional("title"); val album = optional("album")
    // Each kind carries the field it names, and nothing it cannot use.
    require(when (kind) {
     MusicKind.AUTO, MusicKind.PLAYLIST -> artist == null && title == null && album == null
     MusicKind.ARTIST -> artist != null && title == null && album == null
     MusicKind.TRACK -> title != null
     MusicKind.ALBUM -> album != null && title == null
    }) { "Campos de música inconsistentes" }
    PhoneCommand.MusicSearch(str("query"), if (o.has("app")) MediaApp.valueOf(str("app")) else null, kind, artist, title, album)
   }
   "stopwatch" -> { fields("operation"); PhoneCommand.Stopwatch(StopwatchOp.valueOf(str("operation"))) }
   "timer_control" -> {
    fields("operation", "label", "seconds", "id")
    val operation = TimerOp.valueOf(str("operation"))
    val seconds = if (o.has("seconds")) integer("seconds", 1..com.example.clock.LocalTimers.MAX_SECONDS) else 0
    require((operation == TimerOp.ADD) == (seconds > 0))
    PhoneCommand.TimerControl(operation, str("label", ""), seconds, if (o.has("id")) str("id") else "")
   }
   "clock_list" -> { fields("alarms"); PhoneCommand.ClockList(bool("alarms")) }
   "settings" -> {
    fields("kind")
    val k = str("kind")
    require(k in listOf("wifi", "bluetooth", "internet", "conectividad", "ajustes"))
    PhoneCommand.Settings(k)
   }
   "save_place" -> {
    fields("alias", "address")
    val a = str("alias")
    require(a in listOf("casa", "trabajo"))
    PhoneCommand.SavePlace(a, str("address"))
   }
   "media" -> {
    fields("operation", "packageName", "seconds")
    val pkg = if (o.has("packageName")) str("packageName") else null
    require(pkg == null || Regex("[a-zA-Z][a-zA-Z0-9_.]+").matches(pkg))
    val op = MediaOp.valueOf(str("operation"))
    val seek = op == MediaOp.SEEK_FORWARD || op == MediaOp.SEEK_BACK
    val seconds = if (seek) integer("seconds", 1..3600) else integer("seconds", 0..0, 0)
    PhoneCommand.Media(op, pkg, seconds)
   }
   "scene" -> {
    fields("name", "seconds", "end", "until")
    val end = bool("end", false)
    val seconds = integer("seconds", 0..86400, 0)
    require(!end || seconds == 0)
    val until = if (o.has("until")) UntilCondition.of(o.getJSONObject("until")) else null
    require(until == null || !end && seconds == 0)
    PhoneCommand.Scene(str("name").also { require(it.length <= 60) }, seconds, end, until)
   }
   "route" -> {
    fields("destination", "mode", "rememberAs")
    PhoneCommand.Route(str("destination").also { require(it.length <= 300) },
      if (o.has("mode")) TravelMode.valueOf(str("mode")) else null,
      if (o.has("rememberAs")) str("rememberAs").also { require(it.length <= 120) } else null)
   }
   "arrival" -> {
    fields("contact", "destination", "mode")
    PhoneCommand.Arrival(str("contact").also { require(it.length <= 120) },
      if (o.has("destination")) str("destination").also { require(it.length <= 300) } else null,
      if (o.has("mode")) TravelMode.valueOf(str("mode")) else null)
   }
   "temporary_mode" -> {
    fields("kind", "seconds", "percent", "approximate", "deadlineMillis", "until")
    val kind = ModeKind.valueOf(str("kind"))
    require(kind != ModeKind.MEDIA_VOLUME || o.has("percent"))
    PhoneCommand.TemporaryMode(kind, integer("seconds", 1..86400), integer("percent", 0..100, 0), bool("approximate", false),
      if (o.has("deadlineMillis")) num("deadlineMillis").also { require(it > 0) } else null,
      if (o.has("until")) UntilCondition.of(o.getJSONObject("until")) else null)
   }
   "end_mode" -> { fields(); PhoneCommand.EndMode }
   "notes" -> StoreCommands.decodeNotes(o)
   "reminder" -> StoreCommands.decodeReminder(o)
   else -> throw IllegalArgumentException("Capacidad no admitida")
  }
 }
 /** «los martes a las 18:00». */
 internal fun eventRepetition(event: PhoneCommand.CalendarEvent, zone: java.util.TimeZone = java.util.TimeZone.getDefault()): String =
  TimeReminderText.repetition(event.days.toSet()) + " a las " +
   java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).apply { timeZone = zone }.format(java.util.Date(event.beginMillis))
 fun summary(command: PhoneCommand): String = when(command) {
  is PhoneCommand.Platform -> {
    val brightness = RelativeBrightness.points(command)
    if (brightness != null) (if (brightness > 0) "Subir" else "Bajar") + " el brillo ${kotlin.math.abs(brightness)} puntos"
    else if (command.action == PlatformAction.EXECUTE_APP_SHORTCUT) "Abrir acceso directo"
    else if (command.action == PlatformAction.WEATHER_LOCATION) WeatherIntentParser.locationSummary(command)
    else if (command.action == PlatformAction.INSTINCT_CAPABILITY)
      TeachableActions.omniremoteSummary(command)?.let { "OmniRemote: $it" } ?: command.argument ?: "acción local" else {
      val calendar = if (command.action in CalendarSelection.actions) CalendarSelection.decode(command) else null
      val content = if (calendar == null) command.content else listOfNotNull(
        calendar.from,
        calendar.until?.let { "hasta $it (excluido)" },
        listOfNotNull(calendar.at, calendar.orAt).takeIf { it.isNotEmpty() }?.joinToString(" o "),
        "por la tarde".takeIf { calendar.afternoon },
        "próximos eventos".takeIf { calendar.next },
        calendar.newDate?.let { "nueva fecha $it" },
        calendar.newTime?.let { "nueva hora $it" },
        calendar.legacyBegin?.let { java.text.DateFormat.getDateTimeInstance().format(java.util.Date(it)) },
        calendar.durationSeconds?.let { "duración $it s" },
      ).joinToString(" · ").takeIf(String::isNotEmpty)
      (LocalIntentRegistry.default.definitions.firstOrNull { it.accepts(command) }?.description ?: "Acción del dispositivo") +
        (listOfNotNull(if (calendar == null) command.argument else calendar.title,command.percent?.let {"$it%"},content).takeIf {it.isNotEmpty()}?.joinToString(prefix=" · ",separator=" · ") ?: "")
    }
  }
  is PhoneCommand.CalendarEvent -> if (command.allDay)
    "${command.title.replaceFirstChar(Char::titlecase)} · ${AllDay.shown(command)}" + (command.description?.let { " · $it" } ?: "")
  else if (command.days.isNotEmpty()) "Calendario: ${command.title} · ${eventRepetition(command)} · " +
    "empieza el ${UserReminderParser.day(command.beginMillis)} · ${(command.endMillis-command.beginMillis)/60000} min" + (command.description?.let { " · $it" } ?: "")
  else "Calendario: ${command.title} · ${java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,java.text.DateFormat.SHORT).format(java.util.Date(command.beginMillis))} · ${(command.endMillis-command.beginMillis)/60000} min" + (command.description?.let { " · $it" } ?: "")
  is PhoneCommand.Timer -> "Temporizador: ${command.seconds / 60} min ${command.seconds % 60} s ${command.label}"
  is PhoneCommand.Media -> {
    val operation = when (command.operation) {
      MediaOp.PLAY -> "continuar"
      MediaOp.PAUSE -> "pausar"
      MediaOp.STOP -> "parar"
      MediaOp.NEXT -> "siguiente"
      MediaOp.PREVIOUS -> "anterior"
      MediaOp.STATUS -> "consultar"
      MediaOp.SEEK_FORWARD -> "adelantar ${command.seconds} s"
      MediaOp.SEEK_BACK -> "atrasar ${command.seconds} s"
      MediaOp.RESUME_LAST -> "poner lo que estaba escuchando"
    }
    val app = command.packageName?.let { pkg -> MediaApp.entries.firstOrNull { it.packageName == pkg }?.label ?: pkg }
    "Multimedia: $operation" + (app?.let { " en $it" } ?: "")
  }
  is PhoneCommand.TemporaryMode -> "${when(command.kind) {ModeKind.MEDIA_VOLUME -> "Volumen multimedia al ${command.percent}%"; ModeKind.SILENT -> "Silenciar llamadas y notificaciones"; ModeKind.DND -> "No molestar"}} ${command.until?.let { "hasta que ${UntilText.condition(it)}" } ?: command.deadlineMillis?.let {
    "hasta " + java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it))
  } ?: "durante ${command.seconds / 60} min"} · restauración ${if(command.approximate) "aproximada" else "programada"}"
  is PhoneCommand.OpenApp -> "Abrir ${command.name}"
  is PhoneCommand.Navigate -> "Ruta a ${command.destination} · ${when(command.mode){TravelMode.DRIVING->"en auto";TravelMode.WALKING->"a pie";TravelMode.BICYCLING->"en bicicleta";TravelMode.TRANSIT->"en transporte público"}}"
  is PhoneCommand.Volume -> "Volumen multimedia: ${when(command.operation){VolumeOp.UP->if(command.points>0) "subir ${command.points} puntos" else "subir un paso";VolumeOp.DOWN->if(command.points>0) "bajar ${command.points} puntos" else "bajar un paso";VolumeOp.SET->"${command.percent}%"}}"
  is PhoneCommand.Torch -> if(command.enabled) "Encender linterna" else "Apagar linterna"
  is PhoneCommand.Alarm -> "Alarma: %02d:%02d".format(command.hour,command.minute) + (command.date?.let {" · $it"} ?: "") + if(command.days.isNotEmpty()) " · ${command.days.joinToString {listOf("", "domingo", "lunes", "martes", "miércoles", "jueves", "viernes", "sábado").getOrElse(it){"día inválido"}}}" else ""
  is PhoneCommand.ClockList -> if(command.alarms) "Mostrar alarmas" else "Mostrar temporizadores"
  is PhoneCommand.TimerControl -> "Temporizador: ${when (command.operation) {
    TimerOp.PAUSE -> "pausar"; TimerOp.RESUME -> "reanudar"; TimerOp.CANCEL -> "cancelar"; TimerOp.STATUS -> "consultar"
    TimerOp.ADD -> "sumar ${com.example.clock.ClockSpeech.duration(command.seconds * 1000L)}"
  }}" + (command.label.ifBlank { null }?.let { " · $it" } ?: "")
  is PhoneCommand.Stopwatch -> "Cronómetro: ${when(command.operation){StopwatchOp.START->"iniciar";StopwatchOp.PAUSE->"pausar";StopwatchOp.RESUME->"continuar";StopwatchOp.RESET->"reiniciar";StopwatchOp.STATUS->"mostrar"}}"
  is PhoneCommand.MapSearch -> "Buscar en Maps: ${command.query}"
  is PhoneCommand.SavePlace -> "Guardar ${command.alias}: ${command.address}"
  is PhoneCommand.Dial -> "Preparar llamada a ${command.target}"
  is PhoneCommand.Camera -> if(command.video) "Abrir cámara de video" else "Abrir cámara de fotos"
  is PhoneCommand.YouTubeSearch -> "Buscar en YouTube: ${command.query}"
  is PhoneCommand.SpotifySearch -> "Buscar en Spotify: ${command.query}"
  // A playback request, never «buscar»: a search is SpotifySearch or YouTubeSearch.
  is PhoneCommand.MusicSearch -> "Reproducir ${MusicRequestText.what(command)}" + (command.app?.let { " en ${it.label}" } ?: "")
  is PhoneCommand.Settings -> "Abrir ajustes de ${command.kind}"
  PhoneCommand.EndMode -> "Terminar modo temporal y restaurar ahora"
  is PhoneCommand.Notes -> StoreCommands.summary(command)
  is PhoneCommand.Reminder -> StoreCommands.summary(command)
  is PhoneCommand.Scene -> if (command.end) "Terminar ${SceneText.title(command.name)} y restaurar"
    else SceneText.title(command.name) + (command.until?.let { " hasta que ${UntilText.condition(it)}" }
      ?: if (command.seconds > 0) " por ${CompoundChainPolicy.duration(command.seconds)}" else "")
  is PhoneCommand.Route -> "Cuánto tardo a ${command.destination}" + (command.mode?.let { " · ${RouteText.mode(it)}" } ?: "")
  is PhoneCommand.Arrival -> "Avisarle a ${command.shown ?: RouteText.place(command.contact)} cuándo llego" +
    (command.destination?.let { " · a $it" } ?: "") + (command.mode?.let { " · ${RouteText.mode(it)}" } ?: "")
 }
}
