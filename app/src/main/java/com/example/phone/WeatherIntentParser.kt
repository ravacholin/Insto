package com.example.phone

/**
 * Anchored grammar for the two SMN queries. A sentence that only mentions rain or temperature is not a query:
 * «lluvia de ideas», «escribí un cuento sobre la lluvia» or «explicame qué es la sensación térmica» return null.
 * Place names are resolved by the weather service. Past, future-day and forecast-extreme queries are out of scope.
 */
object WeatherIntentParser {
  const val FEELS_LIKE = "feels_like"
  const val TEMPERATURE_SCOPE = "Solo puedo consultar la medición actual del SMN."
  const val RAIN_SCOPE = "Solo puedo consultar el pronóstico del SMN para las próximas horas."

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
  private val named = Regex("^(?:en|para) ([a-z][a-z ,'-]{0,99})$")
  private val travel = Regex("^(?:activa|activar|prende|inicia) (?:el )?modo viaje(?: (?:hasta (?:el )?([a-z]+)|durante (.+)))?$")
  internal val weekdays = listOf("domingo", "lunes", "martes", "miercoles", "jueves", "viernes", "sabado")

  private fun control(s: String): PhoneRoute? {
    val operation = when (s) {
      "actualiza mi ubicacion", "actualizar mi ubicacion", "actualiza mi ubicacion para el clima" -> "refresh"
      "usa mi ubicacion actual para el clima", "usar mi ubicacion actual para el clima" -> "adaptive"
      "volve a mi ubicacion habitual", "volver a mi ubicacion habitual" -> "habitual"
      "desactiva el modo viaje", "desactivar el modo viaje", "termina el modo viaje" -> "end"
      "que ubicacion estas usando para el clima", "que ubicacion usas para el clima" -> "status"
      else -> null
    }
    if (operation != null) return PhoneRoute.Local(locationCommand(operation))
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

  internal fun validPlace(place: String): Boolean = named.matches("en $place")

  private fun qualify(place: String, text: String): String {
    val province = PhoneCommandParser.normalize(text.substringAfterLast(',', ""))
    return if (province.isNotBlank() && place.endsWith(" $province")) place.removeSuffix(" $province") + ", " + province
    else place
  }

  private val allowedTail = Regex("^(?:$NOW|(?:en|para) las proximas horas|(?:en|para) un rato)$")
  private val otherDay = Regex("\\b(?:manana|pasado|ayer|anoche|anteayer|lunes|martes|miercoles|jueves|viernes|sabado|domingo|semana|fin de semana|finde|mes|ano|enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|octubre|noviembre|diciembre|[0-9]+(?:/[0-9]+)?|esta tarde|esta noche|a la tarde|a la noche|mas tarde|mediodia)\\b")
  private val otherPlace = Regex("^(?:en|para) (?!las proximas|un rato)[a-z].*$")
  private val units = Regex("\\b(?:grados|fahrenheit|celsius|centigrados|kelvin)\\b")
  private val past = Regex("^(?:que|cual fue la|cuanta) temperatura (?:hubo|hizo|habia|hacia|tuvimos)\\b|^(?:llovio|cuanto llovio)\\b|^cuantos grados (?:hubo|hizo|hacia)\\b")
  private val extremes = Regex("^(?:(?:cual (?:es|sera) la|que|la) )?(?:temperatura (?:maxima|minima)(?: (?:de |para )?(?:hoy|manana|pasado manana))?|(?:maxima|minima) (?:de |para )?(?:hoy|manana|pasado manana))$")

  /** Null when the sentence is not an SMN query. */
  fun parse(text: String): PhoneRoute? {
    val raw = body(text) ?: return null
    control(raw)?.let { return it }
    val s = here.replace(raw, "").replace(spaces, " ").trim()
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
          otherDay.containsMatchIn(tail) -> PhoneRoute.Unsupported(scope, reason = RejectionReason.OUT_OF_SCOPE)
          otherPlace.matches(tail.replace(leadingNow, "")) && !units.containsMatchIn(tail) -> {
            val place = named.matchEntire(tail.replace(leadingNow, "").replace(trailingNow, "").replace(nearFuture, ""))
              ?.groupValues?.get(1)
            if (place == null) PhoneRoute.Unsupported(scope, reason = RejectionReason.OUT_OF_SCOPE)
            else PhoneRoute.Local(command.copy(content = qualify(place, text)))
          }
          else -> null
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
