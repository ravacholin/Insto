package com.example.phone

import java.util.Calendar

/**
 * Anchored grammar for the SMN queries: current temperature, rain in the next hours and the forecast for today,
 * tomorrow, one of the next seven days or the weekend ([WeatherDays]). A sentence that only mentions rain, temperature or tomorrow is not a query: «lluvia de ideas», «escribí un
 * cuento sobre la lluvia» or «mañana a las 8 poneme una alarma» return null. Place names are resolved by the weather
 * service. The past and days further away are out of scope.
 */
object WeatherIntentParser {
  const val FEELS_LIKE = "feels_like"
  const val TODAY = "today"
  const val TOMORROW = "tomorrow"
  /** «En casa»: the habitual locality, whatever the location mode says. */
  const val HOME = "casa"
  const val TEMPERATURE_SCOPE = "La temperatura es la medición actual del SMN. Para otro momento, pedí el pronóstico de ese día."
  const val RAIN_SCOPE = "La probabilidad de lluvia del SMN es para las próximas horas. Para un día completo, pedí el pronóstico de ese día."
  const val FORECAST_SCOPE = "Puedo consultar el pronóstico de hoy, el de los próximos 7 días y el del fin de semana."

  // «si» only after a reporting verb: «decime si va a llover» asks; «si llueve» is a condition.
  private const val HEAD = "(?:(?:decime|decirme|me decis|decis|contame|sabes|saber|fijate|consulta|consultar|averigua|averiguame|mostra|mostrame|ver)\\s+(?:si\\s+)?)?"
  private const val NOW = "(?:ahora|ahora mismo|en este momento|hoy|actual|actualmente)"
  private const val PLACE = "(?:(?:en|para|de) (?:la )?(?:ciudad (?:autonoma )?(?:de )?)?(?:buenos aires|capital federal|capital|caba|la ciudad))"

  private val feelsLike = Regex("^(?:(?:la|cual es la|que|cuanto da la|cuanto es la) )?sensacion termica(?: (?:hay|hace|tenemos|es))?$")
  private val temperature = Regex(
    "^(?:(?:la )?temperatura(?: (?:actual|de ahora))?|" +
      "(?:que|cual es la|cuanta|cuanto de) temperatura(?: (?:hace|hay|tenemos|es|marca))?|" +
      "(?:a )?cuantos grados (?:hace|hay|tenemos|estamos|marca)|" +
      "como esta la temperatura)$")
  private val rain = Regex(
    "^(?:(?:la )?lluvia|" +
      "(?:va a llover|llueve|llovera|hay lluvia|vamos a tener lluvia)|" +
      "(?:(?:que|cual es la|hay) )?(?:probabilidad|probabilidades|chances?|posibilidad(?:es)?) de (?:lluvia|lluvias|precipitaciones?|que llueva)(?: (?:hay|tenemos))?|" +
      "(?:hay )?(?:pronostico|anuncio) de lluvia|" +
      "como viene (?:la lluvia|el tema de la lluvia))$")
  private val here = Regex("(?<![a-z])(?:aca|aqui|donde estoy)(?![a-z])")
  private val spaces = Regex(" +")
  private val trailingNow = Regex(" $NOW$")
  private val leadingNow = Regex("^$NOW ")
  private val nearFuture = Regex(" (?:en|para) las proximas horas$")
  private val capitalTail = Regex(
    "^(?:$PLACE|$PLACE $NOW|$NOW $PLACE|$PLACE (?:en|para) las proximas horas|en las proximas horas $PLACE)$"
  )
  /** A place's words. «25 de Mayo» and «9 de Julio» are towns too. */
  private const val PLACE_WORDS = "(?:[0-9]{1,2} de )?[a-z][a-z ,'-]{0,99}"
  private val placeWords = Regex("^$PLACE_WORDS$")
  private val house = Regex("^(?:mi )?casa$")
  // Forecast: «pronóstico de mañana», «qué tiempo hace hoy en Rosario», «cómo va a estar el tiempo mañana».
  // 1.105.0: «clima», «el clima de mañana», «clima en Rosario» and «¿cómo está el clima?»: the same card, on the phone.
  private val forecastHead = Regex("^(?:(?:el )?(?:pronostico(?: del (?:tiempo|clima))?|clima)|" +
    "(?:que|como) tiempo (?:hace|hara|habra|va a hacer|va a estar|tenemos|vamos a tener)|" +
    "como (?:esta|estara|va a estar|viene) el (?:tiempo|clima))(?: (.+))?$")
  private val bareClima = Regex("^(?:el )?clima\\b")
  private val clima = Regex("^(?:(?:el )?clima|como (?:esta|viene) el clima)\\b")
  private val climaNow = Regex("^(?:de )?(?:ahora|ahora mismo|actual|en este momento)$")
  private val otherDayAlone = Regex("^(?:(?:de|del|para|para el|el|este) )?(?:pasado manana|lunes|martes|miercoles|jueves|viernes|sabado|domingo|finde|fin de semana|semana)$")
  // «¿Va a llover mañana?» or «el sábado» is that day's forecast; the parts of the day keep the rain scope.
  private val rainTomorrowHead = Regex("^(?:va a llover|llueve|llovera|hay lluvia|vamos a tener lluvia) (.+)$")
  private val dayFirst = Regex("^${WeatherDays.LINKED}(?: (.+))?$")
  private val dayLast = Regex("^(.+?) ${WeatherDays.LINKED}$")
  private val placed = Regex("^(en|para) (.+)$")
  private val saveHome = Regex("^(?:guarda|guardar|usa|usar|pone|poner|configura|configurar|defini|definir) (?:a )?($PLACE_WORDS?) " +
    "como (?:mi |la )?(?:localidad|ubicacion) habitual(?: (?:del|para el) clima)?$")
  private val travel = Regex("^(?:activa|activar|prende|inicia) (?:el )?modo viaje(?: (?:hasta (?:el )?([a-z]+)|durante (.+)))?$")
  internal val weekdays = listOf("domingo", "lunes", "martes", "miercoles", "jueves", "viernes", "sabado")

  private fun control(s: String, text: String): PhoneRoute? {
    val operation = when (s) {
      "actualiza mi ubicacion", "actualizar mi ubicacion", "actualiza mi ubicacion para el clima" -> "refresh"
      "usa mi ubicacion actual para el clima", "usar mi ubicacion actual para el clima" -> "adaptive"
      "volve a mi ubicacion habitual", "volver a mi ubicacion habitual" -> "habitual"
      "desactiva el modo viaje", "desactivar el modo viaje", "termina el modo viaje" -> "end"
      "que ubicacion estas usando para el clima", "que ubicacion usas para el clima" -> "status"
      else -> null
    }
    if (operation != null) return PhoneRoute.Local(locationCommand(operation))
    saveHome.matchEntire(s)?.let { return PhoneRoute.Local(locationCommand("save_home", qualify(it.groupValues[1], text))) }
    val match = travel.matchEntire(s) ?: return null
    val day = match.groupValues[1]
    val duration = match.groupValues[2]
    val deadline = when {
      day in weekdays -> day
      day.isNotEmpty() -> return PhoneRoute.Unsupported("Indicá un día de la semana para terminar el modo Viaje.")
      duration.isNotEmpty() -> CommandDuration.seconds(duration)?.takeIf { it in 60..2_592_000 }?.toString()
        ?: return PhoneRoute.Unsupported("Indicá una duración de entre un minuto y 30 días.")
      else -> null
    }
    return PhoneRoute.Local(locationCommand("travel", deadline))
  }

  fun locationCommand(operation: String, duration: String? = null) =
    PhoneCommand.Platform(PlatformAction.WEATHER_LOCATION, operation, content = duration)

  internal fun locationSummary(command: PhoneCommand.Platform): String = when (command.argument) {
    "refresh" -> "Actualizar ubicación meteorológica"
    "adaptive" -> "Usar modo Adaptativo"
    "habitual" -> "Volver a la ubicación habitual"
    "travel" -> "Activar modo Viaje" + (command.content?.let {
      it.toIntOrNull()?.let { seconds -> " por ${seconds / 60} min" } ?: " hasta el $it"
    } ?: "")
    "end" -> "Desactivar modo Viaje"
    "save_home" -> "Guardar localidad habitual · ${command.content}"
    else -> "Consultar ubicación meteorológica"
  }

  internal fun validateLocation(operation: String?, duration: String?) {
    require(operation in setOf("refresh", "adaptive", "habitual", "end", "travel", "status", "save_home"))
    if (operation == "save_home") require(duration != null && validPlace(duration))
    else require(duration == null || operation == "travel" &&
      (duration in weekdays || duration.toIntOrNull()?.let { it in 60..2_592_000 } == true))
  }

  /** A day or a part of it is never a place, whoever proposes it: the grammar, a follow-up, the model or a saved command. */
  internal fun validPlace(place: String): Boolean = placeWords.matches(place) && !WeatherMoments.isMoment(place)

  /** The content for the place in [said] («en Rosario, Santa Fe»); null when what follows is not a place. */
  private fun placeIn(said: String, text: String): String? {
    val (preposition, words) = placed.matchEntire(said)?.destructured ?: return null
    if (preposition == "para" && WeatherMoments.isDate(words)) return null
    return content(words, text)
  }

  private fun content(words: String, text: String): String? = when {
    !validPlace(words) || units.containsMatchIn(words) -> null
    house.matches(words) -> HOME
    else -> qualify(words, text).let { if (capitalTail.matches("en $it")) "capital federal" else it }
  }

  /** What follows a forecast head: a day as it was said, a place, or both in any order. */
  private class Tail(val day: String?, val place: String?)

  private fun tail(said: String, text: String): Tail? {
    dayFirst.matchEntire(said)?.destructured?.let { (day, rest) ->
      if (rest.isEmpty()) return Tail(day, null)
      return placeIn(rest, text)?.let { Tail(day, it) }
    }
    placeIn(said, text)?.let { return Tail(null, it) }
    val (before, day) = dayLast.matchEntire(said)?.destructured ?: return null
    return placeIn(before, text)?.let { Tail(day, it) }
  }

  /**
   * Puts back the comma the normalization removed: «rosario santa fe» from «Rosario, Santa Fe» is «rosario, santa fe».
   * The words after the last comma of [text] may go on past the place («…, Córdoba como localidad habitual»).
   */
  private fun qualify(place: String, text: String): String {
    val words = PhoneCommandParser.normalize(text.substringAfterLast(',', "")).split(' ').filter(String::isNotEmpty)
    for (count in words.size downTo 1) {
      val province = words.take(count).joinToString(" ")
      if (place.endsWith(" $province")) return place.removeSuffix(" $province") + ", " + province
    }
    return place
  }

  // 1.50.0: «¿cómo va a estar mañana en Basavilbaso?»: without «el tiempo», only a day (and a place) may follow.
  private val bareHead = Regex("^como (?:va a estar|estara) (.+)$")

  /** The forecast of one day or of the weekend, with or without a place; null when the sentence is not one. */
  private fun forecast(s: String, text: String, now: Calendar): PhoneRoute? {
    // Without «el tiempo» it may be about anything: a day the forecast does not reach is not even answered.
    bareHead.matchEntire(s)?.let { tail(it.groupValues[1], text) }
      ?.let { return PhoneRoute.Local(forecastCommand((WeatherDays.resolve(it.day ?: return null, now) as? WeatherDays.Day.At ?: return null).argument, it.place)) }
    val head = forecastHead.matchEntire(s)
    val rainy = if (head == null) rainTomorrowHead.matchEntire(s) else null
    val said = head?.groupValues?.get(1) ?: rainy?.groupValues?.get(1) ?: return null
    if (head != null && said.isEmpty()) {
      // «Pronóstico» alone is today's; «qué tiempo hace» alone is left to the general route.
      return if (s.contains("pronostico") || clima.matches(s)) PhoneRoute.Local(forecastCommand(TODAY)) else null
    }
    val tail = tail(said, text)
    if (tail == null) {
      if (rainy != null) return null
      // «clima laboral de mañana» is not about the weather: after «clima», only a day alone keeps the scope notice.
      if (clima.containsMatchIn(s) && climaNow.matches(said)) return PhoneRoute.Local(forecastCommand(TODAY))
      if (bareClima.containsMatchIn(s) && !otherDayAlone.matches(said)) return null
      return if (otherDay.containsMatchIn(said)) PhoneRoute.Unsupported(FORECAST_SCOPE, reason = RejectionReason.OUT_OF_SCOPE) else null
    }
    val day = tail.day?.let { WeatherDays.resolve(it, now) }
    // Rain alone keeps its six-hour window today; only another day makes it a forecast.
    if (rainy != null && (day == null || day == WeatherDays.Day.At(TODAY))) return null
    if (head != null && tail.day == null && !s.startsWith("pronostico") && !s.startsWith("el pronostico") && !clima.containsMatchIn(s)) return null
    return when (day) {
      null -> PhoneRoute.Local(forecastCommand(TODAY, tail.place))
      is WeatherDays.Day.At -> PhoneRoute.Local(forecastCommand(day.argument, tail.place))
      is WeatherDays.Day.Not -> PhoneRoute.Unsupported(day.message, reason = RejectionReason.OUT_OF_SCOPE)
    }
  }

  fun forecastCommand(day: String, place: String? = null) =
    PhoneCommand.Platform(PlatformAction.WEATHER_FORECAST, day, content = place)

  private val allowedTail = Regex("^(?:$NOW|(?:en|para) las proximas horas|(?:en|para) un rato)$")
  private val otherDay = Regex("\\b(?:manana|pasado|ayer|anoche|anteayer|lunes|martes|miercoles|jueves|viernes|sabado|domingo|semana|fin de semana|finde|mes|ano|enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|noviembre|diciembre|[0-9]+(?:/[0-9]+)?|esta tarde|esta noche|a la tarde|a la noche|mas tarde|mediodia)\\b")
  private val otherPlace = Regex("^(?:en|para) (?!las proximas|un rato)[a-z].*$")
  private val units = Regex("\\b(?:grados|fahrenheit|celsius|centigrados|kelvin)\\b")
  private val past = Regex("^(?:que|cual fue la|cuanta) temperatura (?:hubo|hizo|habia|hacia|tuvimos)\\b|^(?:llovio|cuanto llovio)\\b|^cuantos grados (?:hubo|hizo|hacia)\\b")
  private val extremes = Regex("^(?:(?:cual (?:es|sera) la|que|la) )?(?:temperatura (?:maxima|minima)(?: (?:de |para )?(?:hoy|manana|pasado manana))?|(?:maxima|minima) (?:de |para )?(?:hoy|manana|pasado manana))$")

  // ---- 1.50.0: rain hour by hour, the SMN warnings and the laundry --------------------------------------------------

  /** Arguments of [PlatformAction.WEATHER_RAIN] beyond the classic six-hour question. */
  private val hourlyArguments = setOf("start", "stop", "amount", "laundry", "hourly", "alerts", "storms") +
    listOf("morning", "afternoon", "night").flatMap { listOf(it, "tomorrow_$it") }
  /** 1.111.0: «start» and «stop» where the phone is, whatever the weather mode: only the rain notice asks them. */
  const val START_HERE = "start_here"
  const val STOP_HERE = "stop_here"
  /** 1.118.0: also the notice they come from («start_here:1735500000000»), which says about where. Never the place itself. */
  private val hereArgument = Regex("(${START_HERE}|${STOP_HERE})(?::([0-9]{1,18}))?")
  fun rainHere(argument: String?): Boolean = argument != null && hereArgument.matches(argument)
  fun rainNotice(argument: String?): Long? = argument?.let(hereArgument::matchEntire)?.groupValues?.get(2)?.toLongOrNull()
  fun startHere(notice: Long?): String = if (notice == null) START_HERE else "$START_HERE:$notice"
  /** [argument], of [rainHere], asking when it stops. */
  fun stopHere(argument: String): String = STOP_HERE + argument.substring(argument.substringBefore(':').length)
  private val nextHours = Regex("next:([0-9]{1,2})")

  internal fun validRainArgument(argument: String?): Boolean = argument == null || argument in hourlyArguments || rainHere(argument) ||
    nextHours.matchEntire(argument)?.groupValues?.get(1)?.toInt()?.let { it in 1..12 } == true

  private const val RAIN_VERB = "(?:va a llover|llueve|llovera|hay lluvia|vamos a tener lluvia|hay probabilidad de lluvia|hay chances de lluvia)"
  private const val PLACE_TAIL = "(?: (?:en|para) ($PLACE_WORDS?))?"
  private val startRain = Regex("^(?:a que hora|cuando|para cuando) (?:(?:empieza|comienza|arranca|se larga|va a empezar|va a comenzar|va a arrancar) a llover|va a llover|llueve|llovera|se larga la lluvia|empieza la lluvia|llega la lluvia)$PLACE_TAIL(?: hoy)?$")
  // 1.111.0. «Para» ends one of these questions, so here a place only comes after «en».
  private const val IN_PLACE = "(?: en ($PLACE_WORDS?))?"
  private const val HOW_LONG = "(?:(?:cuanto|cuanto tiempo) falta|falta mucho|falta poco)"
  private val soonRain = Regex("^(?:esta por llover|en cuanto(?: tiempo)? (?:llueve|(?:empieza|comienza|arranca) (?:a llover|la lluvia)|va a (?:llover|empezar a llover))|" +
    "$HOW_LONG para (?:que (?:llueva|empiece a llover|empiece la lluvia)|la lluvia))$IN_PLACE$")
  // 1.114.1: «¿llueve pronto?», «¿va a llover en breve en Rosario?», «¿llueve en Rosario pronto?», «¿pronto llueve?».
  private const val SOON = "(?:pronto|ya|enseguida|en seguida|dentro de poco|en breve|en cualquier momento)"
  private const val SOON_VERB = "(?:va a (?:llover|empezar a llover|largarse a llover)|llueve|llovera|hay lluvia|empieza a llover|se larga(?: a llover)?|viene (?:la )?lluvia|se viene la lluvia)"
  private val shortlyRain = Regex("^$SOON_VERB $SOON$IN_PLACE$")
  private val shortlyRainAt = Regex("^$SOON_VERB en ($PLACE_WORDS?) $SOON$")
  private val shortlyFirst = Regex("^$SOON $SOON_VERB$IN_PLACE$")
  private val soonDry = Regex("^(?:en cuanto(?: tiempo)? (?:para|deja|va a parar|va a dejar) de llover|" +
    "$HOW_LONG para que (?:(?:pare|deje|termine) de llover|(?:pare|termine|se vaya) la lluvia))$IN_PLACE$")
  private val untilDry = Regex("^(?:y )?$HOW_LONG para que (?:pare|termine)$")

  /** «¿Falta mucho para que pare?»: about the rain only after an answer about it ([FollowUpResolver]). */
  internal fun asksWhenItStops(text: String): Boolean = body(text)?.let(untilDry::matches) == true
  private val stopRain = Regex("^(?:(?:a que hora|cuando|para cuando) (?:para|deja|va a parar|va a dejar|termina|va a terminar) de llover|" +
    "(?:a que hora|cuando) (?:para|termina|se va) la lluvia|hasta (?:que hora|cuando) (?:llueve|va a llover|sigue lloviendo|sigue la lluvia|dura la lluvia))$PLACE_TAIL$")
  private val amountRain = Regex("^(?:cuanto (?:va a llover|llueve|llovera)|cuantos milimetros (?:van a caer|va a llover|caen|se esperan|llueve)|" +
    "cuanta lluvia (?:va a caer|cae|se espera))$PLACE_TAIL(?: hoy)?$")
  private val laundry = Regex("^(?:(?:puedo|podre|se puede|conviene|da para|es buen dia para) (?:tender|colgar|secar afuera) la ropa|tiendo la ropa)(?: (?:hoy|ahora|afuera))?$PLACE_TAIL$")
  private val table = Regex("^(?:(?:el )?pronostico (?:por hora|hora por hora|horario)|(?:la )?lluvia (?:por hora|hora por hora)|como viene (?:la lluvia )?hora por hora)$PLACE_TAIL$")
  private val alerts = Regex("^(?:hay (?:alguna |algun )?(?:alerta|alertas|aviso|avisos)(?: (?:meteorologic[oa]s?|del smn|a corto plazo|del tiempo|por el clima))?|" +
    "(?:que|cuales) (?:alertas|avisos) (?:hay|tiene el smn)|(?:las )?alertas del smn|hay alerta meteorologica)$PLACE_TAIL$")
  private val storms = Regex("^(?:hay (?:alguna )?tormentas?|va a haber (?:una )?tormentas?|viene (?:una )?tormenta|se viene (?:una )?tormenta|" +
    "hay (?:alerta|aviso|alertas|avisos) (?:de|por) tormentas?)(?: (?:hoy|ahora))?$PLACE_TAIL$")
  private val partRain = Regex("^$RAIN_VERB (esta manana|esta tarde|esta noche|a la tarde|a la noche|manana (?:a la|por la) (?:manana|tarde|noche)|manana temprano)$PLACE_TAIL$")
  private val nextRain = Regex("^$RAIN_VERB (?:en|para) (?:la proxima hora|las proximas (dos|tres|cuatro|2|3|4|[5-9]|1[0-2]) horas)$PLACE_TAIL$")
  private val counts = mapOf("dos" to 2, "tres" to 3, "cuatro" to 4)

  /** «¿A qué hora empieza a llover?», «¿llueve esta tarde?», «¿hay alerta?»…; null when the sentence is none of them. */
  private fun hourly(s: String, text: String): PhoneRoute? {
    fun local(argument: String, place: String?): PhoneRoute? {
      val content = place?.takeIf { it.isNotEmpty() }?.let { content(it, text) ?: return null }
      return PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument, content = content))
    }
    for ((grammar, argument) in listOf(startRain to "start", stopRain to "stop", soonRain to "start", shortlyRain to "start",
      shortlyRainAt to "start", shortlyFirst to "start", soonDry to "stop", amountRain to "amount", laundry to "laundry",
      table to "hourly", storms to "storms", alerts to "alerts")) {
      grammar.matchEntire(s)?.let { return local(argument, it.groupValues[1]) }
    }
    partRain.matchEntire(s)?.let { m ->
      val words = m.groupValues[1]
      val argument = when {
        words == "esta manana" -> "morning"
        words == "manana temprano" -> "tomorrow_morning"
        words.startsWith("manana") -> "tomorrow_" + when { words.endsWith("manana") -> "morning"; words.endsWith("tarde") -> "afternoon"; else -> "night" }
        words.endsWith("tarde") -> "afternoon"
        else -> "night"
      }
      return local(argument, m.groupValues[2])
    }
    nextRain.matchEntire(s)?.let { m ->
      val count = m.groupValues[1].let { counts[it] ?: it.toIntOrNull() ?: 1 }
      return local("next:$count", m.groupValues[2])
    }
    return null
  }

  /** Null when the sentence is not an SMN query. [now] is what «el sábado» is counted from. */
  fun parse(text: String, now: Calendar = Calendar.getInstance()): PhoneRoute? {
    val raw = body(text) ?: return null
    control(raw, text)?.let { return it }
    val s = here.replace(raw, "").replace(spaces, " ").trim()
    hourly(s, text)?.let { return it }
    forecast(s, text, now)?.let { return it }
    if (past.containsMatchIn(s)) return PhoneRoute.Unsupported(TEMPERATURE_SCOPE, reason = RejectionReason.OUT_OF_SCOPE)
    if (extremes.matches(s)) return PhoneRoute.Unsupported(TEMPERATURE_SCOPE, reason = RejectionReason.OUT_OF_SCOPE)
    for ((grammar, command) in listOf(
      feelsLike to PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, FEELS_LIKE),
      temperature to PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE),
      rain to PhoneCommand.Platform(PlatformAction.WEATHER_RAIN),
    )) {
      val scope = if (command.action == PlatformAction.WEATHER_RAIN) RAIN_SCOPE else TEMPERATURE_SCOPE
      if (grammar.matches(s)) return PhoneRoute.Local(command)
      // The longest matching head decides; the rest must be a supported time or place, or an explicit other one.
      val words = s.split(' ')
      for (cut in words.size - 1 downTo 1) {
        val head = words.subList(0, cut).joinToString(" ")
        if (!grammar.matches(head)) continue
        val tail = words.subList(cut, words.size).joinToString(" ")
        return when {
          capitalTail.matches(tail) -> PhoneRoute.Local(command.copy(content = "capital federal"))
          allowedTail.matches(tail) -> PhoneRoute.Local(command)
          else -> {
            val said = tail.replace(leadingNow, "")
            // A place first: «25 de Mayo» and «Villa Mayo» carry a month's name and are not another day.
            placeIn(said.replace(trailingNow, "").replace(nearFuture, ""), text)?.let { return PhoneRoute.Local(command.copy(content = it)) }
            if (otherDay.containsMatchIn(tail) || otherPlace.matches(said) && !units.containsMatchIn(tail))
              PhoneRoute.Unsupported(scope, reason = RejectionReason.OUT_OF_SCOPE) else null
          }
        }
      }
    }
    return null
  }

  /** True for a complete SMN query sentence (even «decime si va a llover», which is not a condition). */
  fun isQuery(text: String): Boolean {
    val command = (parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Platform ?: return false
    return command.action != PlatformAction.WEATHER_LOCATION || command.argument == "status"
  }

  /** Folded sentence without courtesy, request wrapper, interjection or reporting verb; null if empty. */
  private fun body(text: String): String? {
    if (text.length > 300) return null
    var s = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text))
    s = s.replace(Regex("^(?:(?:che|bueno|a ver|ok|hola|dale)\\s+)+"), "")
    s = PhoneCommandParser.canonicalRequest(s)
    s = s.replace(Regex("^$HEAD"), "")
    s = s.replace(Regex("\\s+(?:por favor|porfa)$"), "").removeSuffix(" o no").trim()
    return s.takeIf { it.isNotEmpty() }
  }
}
