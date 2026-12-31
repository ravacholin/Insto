package com.example.phone

import java.text.Normalizer
import java.util.Calendar
import java.util.Locale

/**
 * «Poné una alarma a las 7 y activá No molestar» (1.39.0): a request of two or three complete orders joined by «y»,
 * «y después», «y también», «y además», «después» or «luego» (with or without a comma), resolved on the phone.
 *
 * It is a chain only when EVERY part, on its own, is a local order ([PhoneRoute.Local]) that a chain admits
 * ([CompoundChainPolicy.allowed]). Anything else (a part not understood, ambiguous, asking for a datum, for Instinct,
 * or a forbidden step) leaves the whole request on today's path, AI included. Pure: the caller passes how one part
 * is read ([parse]), so nothing here touches Android, the network or a model.
 */
data class CompoundRequest(val parts: List<String>, val commands: List<PhoneCommand>)

object CompoundRequestParser {
  const val MAX_PARTS = 3

  /**
   * The connectors, on the folded text (lowercase, no accents, same length as the original). The longest alternatives
   * first, so «y después» is one connector and not «y» followed by «después».
   */
  private val connector = Regex("\\s*,?\\s+(?:y\\s+(?:despues|tambien|ademas|luego)|y|despues|luego)(?:\\s*,)?\\s+")
  private val quotes = Regex("\"[^\"]*\"|“[^”]*”|«[^»]*»")
  private val courtesy = Regex("^(?:(?:che|dale|bueno|a ver|por favor|porfa)\\s+)+")
  private val word = Regex("^(?:me\\s+)?([a-z]+)")
  /** Imperatives [PhoneCommandParser.canonicalVerb] does not fold and that start an order of the catalog. */
  private val extraVerbs = setOf(
    "baja", "bajale", "bajame", "subile", "subime", "silencia", "silenciame", "abri", "abrime", "abre", "busca", "buscame",
    "reproduci", "reproduce", "mostra", "mostrame", "despertame", "llevame", "navega", "pasa", "pasame", "avanza", "volve",
    "pone", "poneme", "prendeme", "apagame", "encendeme", "mutea", "callate", "anda", "abrir", "buscar", "mostrar",
    "silenciar", "bajar", "subir", "reproducir", "llevar", "navegar", "sacame", "saca", "toma", "graba", "agenda",
    // Notas y listas (1.40.0): «anotá pan y poné un timer de diez minutos».
    "anota", "anotame", "agrega", "agregame", "suma", "sumame", "tacha", "tachame",
  )

  /**
   * Splits [text] where a connector is followed by an order verb. Null when it is not 2 to [MAX_PARTS] parts, when a
   * part is empty, or when the request is a question. Connectors inside quotes never split. «Las 8 y media», «cuarenta
   * y cinco», «lunes y miércoles», «hora y cuarto» or «Simon y Garfunkel» are not followed by a verb, so they stay.
   */
  fun split(text: String): List<String>? {
    val trimmed = text.trim().trimEnd('.', '!')
    if (trimmed.isEmpty() || '?' in trimmed || '¿' in trimmed) return null
    val folded = fold(trimmed)
    val masked = quotes.replace(folded) { "_".repeat(it.value.length) }
    val boundaries = connector.findAll(masked).filter { match -> startsOrder(masked.substring(match.range.last + 1)) }.toList()
    if (boundaries.isEmpty() || boundaries.size > MAX_PARTS - 1) return null
    val parts = ArrayList<String>()
    var start = 0
    for (boundary in boundaries) {
      parts += trimmed.substring(start, boundary.range.first).trim().trim(',').trim()
      start = boundary.range.last + 1
    }
    parts += trimmed.substring(start).trim().trim(',').trim()
    return parts.takeIf { list -> list.size in 2..MAX_PARTS && list.none { it.isBlank() } }
  }

  /** Whether [rest] starts with an order verb, after «che», «dale» or «por favor». */
  internal fun startsOrder(rest: String): Boolean {
    val body = rest.trimStart().replace(courtesy, "")
    val head = word.find(body)?.groupValues?.get(1) ?: return false
    return PhoneCommandParser.canonicalVerb(head) != null || head in extraVerbs
  }

  /**
   * The chain in [text], or null when it is not one. The whole text first passes [RequestSafetyPolicy] (prohibitions,
   * conditions, hypotheses, questions are never split); each part must also pass it, be read by [parse] as a local
   * order, be admitted in a chain, and pass [SemanticCommandGuard] against its own words. [parse] answers a part's
   * route and whether it came from a learned phrase (then its payload need not be in the words).
   */
  suspend fun parse(text: String, now: Calendar, parse: suspend (String) -> Pair<PhoneRoute, Boolean>): CompoundRequest? {
    if (RequestSafetyPolicy.isGeneralRequest(text) || RequestSafetyPolicy.refusal(text) != null) return null
    val parts = split(text) ?: return null
    val commands = ArrayList<PhoneCommand>()
    for (part in parts) {
      if (RequestSafetyPolicy.isGeneralRequest(part) || RequestSafetyPolicy.refusal(part) != null) return null
      val (route, learned) = parse(part)
      val command = (route as? PhoneRoute.Local)?.command ?: return null
      if (!CompoundChainPolicy.allowed(command)) return null
      if (SemanticCommandGuard.check(part, listOf(command), now, grounded = !learned) != SemanticCommandGuard.Verdict.Accepted) return null
      commands += command
    }
    // The same order twice is not a chain of different steps: today's path asks or interprets it.
    if (commands.distinct().size != commands.size) return null
    return CompoundRequest(parts, commands)
  }

  /** Lowercase without accents, one character per character, so indices still point into the original. */
  internal fun fold(text: String): String = buildString(text.length) {
    for (c in text) {
      val base = Normalizer.normalize(c.toString(), Normalizer.Form.NFD).firstOrNull() ?: c
      append(base.lowercaseChar())
    }
  }
}

/** What a chain may hold, what makes it ask once, and how its steps read on the card. Pure. */
object CompoundChainPolicy {
  /**
   * The steps a chain admits: settings, the Clock, media, opening an app or a route, a search, a calendar draft. Never
   * a call, a message, a file, deleting or changing an event, a routine, an import, Instinct, a shortcut (each launch
   * asks), a read that answers on its own card (weather, agenda) or the stopwatch (it may need Accessibility).
   */
  fun allowed(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Alarm, is PhoneCommand.Timer, is PhoneCommand.Volume, is PhoneCommand.Torch, is PhoneCommand.TemporaryMode,
    PhoneCommand.EndMode, is PhoneCommand.Media, is PhoneCommand.OpenApp, is PhoneCommand.Navigate, is PhoneCommand.MapSearch,
    is PhoneCommand.YouTubeSearch, is PhoneCommand.SpotifySearch, is PhoneCommand.MusicSearch, is PhoneCommand.CalendarEvent,
    is PhoneCommand.Settings, is PhoneCommand.Camera, is PhoneCommand.ClockList, is PhoneCommand.Scene -> true
    // «Avisale a Laura que llego y llevame…» (1.46.0): the message waits on its card; the other steps run once it is sent.
    is PhoneCommand.Arrival -> true
    // 1.48.0: a routine saved with «guardá eso como…» joins a chain by its name; [com.example.ui.ChainCoordinator] puts
    // its steps in its place, and refuses any other routine.
    is PhoneCommand.Platform -> if (command.action == PlatformAction.ROUTINE_RUN)
      command.argument?.let { RoutineDemonstration.key(it) in RoutineVoice.names } == true
      else command.action in setOf(PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON,
      PlatformAction.DND_ON, PlatformAction.DND_OFF, PlatformAction.BRIGHTNESS)
    // A route answers on its own card (1.45.0); «llevame» is a Navigate.
    // 1.51.0: changing or asking about an existing timer answers on its own; it is no step of a chain.
    is PhoneCommand.Dial, is PhoneCommand.SavePlace, is PhoneCommand.Stopwatch, is PhoneCommand.Route, is PhoneCommand.TimerControl,
    // Notes and reminders join a sequence through [com.example.ui.NotesPanel] or a reviewed plan.
    is PhoneCommand.Notes, is PhoneCommand.Reminder -> false
  }

  /**
   * Whether [command] would ask for a confirmation on its own: a temporary mode, an alarm without a date for a time
   * that already passed today, or a calendar event (its draft is reviewed). One such step makes the whole chain ask
   * once, with the list of steps.
   */
  fun needsConfirmation(command: PhoneCommand, now: Calendar): Boolean = when (command) {
    is PhoneCommand.TemporaryMode, is PhoneCommand.CalendarEvent -> true
    is PhoneCommand.Alarm -> command.date == null && command.days.isEmpty() &&
      command.hour * 60 + command.minute <= now.get(Calendar.HOUR_OF_DAY) * 60 + now.get(Calendar.MINUTE)
    else -> false
  }

  /** Every step can be run again by «otra vez». */
  fun repeatable(commands: List<PhoneCommand>): Boolean = commands.isNotEmpty() && commands.all(ActionRepeatPolicy::repeatable)

  /** How a step ended, for the card. */
  enum class Mark(val symbol: String) { DONE("✓"), HANDED("✓"), UNCERTAIN("?"), FAILED("✗"), SKIPPED("–") }

  /** «Alarma 7:00 ✓ · No molestar 1 h ✓». */
  fun line(steps: List<Pair<PhoneCommand, Mark>>): String =
    steps.joinToString(" · ") { (command, mark) -> "${label(command)} ${mark.symbol}" }

  /** «Alarma 7:00 · No molestar 1 h»: the steps before they run, for the confirmation. */
  fun preview(commands: List<PhoneCommand>): String = commands.joinToString(" · ", transform = ::label)

  /** A short name for a step. */
  fun label(command: PhoneCommand): String = when (command) {
    is PhoneCommand.Alarm -> "Alarma ${command.hour}:%02d".format(Locale.ROOT, command.minute)
    is PhoneCommand.Timer -> "Temporizador ${duration(command.seconds)}"
    is PhoneCommand.TemporaryMode -> when (command.kind) {
      ModeKind.DND -> "No molestar"
      ModeKind.SILENT -> "Silencio"
      ModeKind.MEDIA_VOLUME -> "Volumen ${command.percent} %"
    } + (command.until?.let { " hasta que " + UntilText.condition(it) } ?: command.deadlineMillis?.let { " hasta las " + clock(it) }
      ?: " ${duration(command.seconds)}")
    PhoneCommand.EndMode -> "Fin del modo temporal"
    is PhoneCommand.Volume -> when (command.operation) {
      VolumeOp.SET -> "Volumen ${command.percent} %"
      VolumeOp.UP -> if (command.points > 0) "Volumen +${command.points}" else "Más volumen"
      VolumeOp.DOWN -> if (command.points > 0) "Volumen −${command.points}" else "Menos volumen"
    }
    is PhoneCommand.Torch -> if (command.enabled) "Linterna" else "Linterna apagada"
    // 1.62.0: one source for the Platform labels, [platformLabel]; the catalogue's summary only when it has none.
    is PhoneCommand.Platform -> platformLabel(command) ?: summary(command)
    is PhoneCommand.Media -> when (command.operation) {
      MediaOp.PLAY -> "Música"
      MediaOp.PAUSE -> "Pausa"
      MediaOp.STOP -> "Música detenida"
      MediaOp.NEXT -> "Siguiente"
      MediaOp.PREVIOUS -> "Anterior"
      MediaOp.STATUS -> "Qué suena"
      MediaOp.SEEK_FORWARD -> "Adelantar ${duration(command.seconds)}"
      MediaOp.SEEK_BACK -> "Atrasar ${duration(command.seconds)}"
      MediaOp.RESUME_LAST -> "Lo que escuchabas"
    }
    is PhoneCommand.Scene -> (if (command.end) "Fin de " else "") + SceneText.title(command.name) +
      (command.until?.let { " hasta que " + UntilText.condition(it) } ?: if (command.seconds > 0) " ${duration(command.seconds)}" else "")
    is PhoneCommand.OpenApp -> command.name.replaceFirstChar { it.titlecase(Locale.ROOT) }
    // The days it repeats on are never what a short name leaves out.
    is PhoneCommand.CalendarEvent -> if (command.allDay) "${command.title.take(30).replaceFirstChar(Char::titlecase)} · ${AllDay.shown(command)}"
      else if (command.days.isEmpty()) summary(command)
      else "${command.title.take(30)} · ${PhoneCommandCodec.eventRepetition(command)}"
    else -> summary(command)
  }

  /**
   * The short name of a [PhoneCommand.Platform] action that has one (one to three words), or null: the caller then
   * falls back to the catalogue's summary, which is a description, not a label.
   */
  fun platformLabel(command: PhoneCommand.Platform): String? = when (command.action) {
    PlatformAction.DND_ON -> "No molestar"
    PlatformAction.DND_OFF -> "Sin No molestar"
    PlatformAction.SILENT_ON -> "Silencio"
    PlatformAction.SILENT_OFF -> "Sonido"
    PlatformAction.VIBRATE_ON -> "Vibrar"
    PlatformAction.BRIGHTNESS -> RelativeBrightness.points(command)?.let { if (it > 0) "Más brillo" else "Menos brillo" }
      ?: "Brillo ${command.percent ?: 0} %"
    PlatformAction.BATTERY -> "Batería"
    PlatformAction.CALENDAR_AGENDA -> "Agenda"
    PlatformAction.WEATHER_FORECAST -> when (command.argument) {
      "today" -> "Pronóstico de hoy"
      "tomorrow" -> "Pronóstico de mañana"
      else -> com.example.phone.weather.ForecastDay.of(command.argument)?.let { "Pronóstico ${it.of}" } ?: "Pronóstico"
    }
    PlatformAction.WEATHER_TEMPERATURE -> if (command.argument == "feels_like") "Sensación térmica" else "Temperatura"
    PlatformAction.WEATHER_RAIN -> when (command.argument?.let { if (WeatherIntentParser.rainHere(it)) it.substringBefore(':') else it }) {
      "start", WeatherIntentParser.START_HERE -> "Cuándo llueve"
      "stop", WeatherIntentParser.STOP_HERE -> "Cuándo para"
      "amount" -> "Cuánto llueve"
      "laundry" -> "Tender la ropa"
      "hourly" -> "Lluvia por hora"
      "alerts" -> "Alertas"
      "storms" -> "Tormentas"
      else -> if (command.argument?.startsWith("tomorrow") == true) "Lluvia de mañana" else "Lluvia"
    }
    else -> null
  }

  private fun summary(command: PhoneCommand): String =
    runCatching { PhoneCommandCodec.summary(command) }.getOrDefault("Acción").trim().take(40).ifBlank { "Acción" }

  /** «1 h», «1 h 30 min», «45 min», «30 s». */
  fun duration(seconds: Int): String {
    val hours = seconds / 3600
    val minutes = seconds % 3600 / 60
    val rest = seconds % 60
    return when {
      hours > 0 && minutes > 0 -> "$hours h $minutes min"
      hours > 0 -> "$hours h"
      minutes > 0 -> "$minutes min"
      else -> "$rest s"
    }
  }

  private fun clock(millis: Long): String = Calendar.getInstance().apply { timeInMillis = millis }
    .let { "${it.get(Calendar.HOUR_OF_DAY)}:%02d".format(Locale.ROOT, it.get(Calendar.MINUTE)) }
}
