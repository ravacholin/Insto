package com.example.phone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class WeatherIntentTest {
  private val parser = PhoneCommandParser()
  private val temperature = PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE))
  private val feelsLike = PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE))
  private val rain = PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN))

  @Test fun frasesDeTemperaturaSonLocales() {
    for (text in listOf("temperatura", "¿Qué temperatura hace?", "qué temperatura hace ahora", "Cuál es la temperatura",
      "¿Cuántos grados hace?", "¿cómo está la temperatura?", "Decime la temperatura", "dime la temperatura, por favor",
      "¿Podés decirme qué temperatura hace?", "¿me podrías decir cuántos grados hay?", "Por favor, ¿qué temperatura hace?",
      "¿Qué temperatura hay acá?", "quiero saber la temperatura",
      "che, ¿cuántos grados hace hoy?", "¿me decís la temperatura?", "Temperatura actual")) {
      assertEquals(text, temperature, parser.parse(text))
    }
  }

  @Test fun sensacionTermicaLlevaSuArgumento() {
    for (text in listOf("sensación térmica", "¿Cuál es la sensación térmica?", "decime la sensación térmica", "¿qué sensación térmica hay?",
      "cuál es la sensación térmica aquí")) {
      assertEquals(text, feelsLike, parser.parse(text))
    }
  }

  @Test fun frasesDeLluviaSonLocales() {
    for (text in listOf("lluvia", "¿Va a llover?", "va a llover hoy", "¿Qué probabilidad de lluvia hay?", "probabilidad de lluvia",
      "¿Hay pronóstico de lluvia?", "¿va a llover en las próximas horas?", "¿Qué chances de lluvia hay?", "Decime si va a llover",
      "¿Cómo viene la lluvia para las próximas horas?", "¿podés decirme si va a llover?", "¿sabés si va a llover?",
      "va a llover o no", "¿Llueve?", "probabilidad de precipitaciones", "¿va a llover acá?", "necesito saber si va a llover")) {
      assertEquals(text, rain, parser.parse(text))
    }
  }

  @Test fun menciones_explicaciones_negaciones_y_otros_pedidos_no_activan() {
    for (text in listOf("lluvia de ideas", "explicame qué es la sensación térmica", "escribí un cuento sobre la lluvia",
      "no consultes la temperatura", "quiero cambiar el formato de temperatura", "si llueve", "temperatura de fusión del hierro",
      "qué calor hace", "la temperatura del agua", "prendé la linterna si va a llover")) {
      val route = parser.parse(text)
      assertFalse(text, route is PhoneRoute.Local)
      assertFalse(text, route is PhoneRoute.Unsupported && route.message.contains("SMN"))
    }
  }

  @Test fun otroDiaOPasadoSeExplicaSinCambiarLaConsulta() {
    for (text in listOf("qué temperatura hubo ayer", "¿va a llover el sábado a la tarde?", "probabilidad de lluvia mañana", "probabilidad de lluvia para el fin de semana", "¿cuál es la temperatura máxima de hoy?",
      "temperatura mínima", "¿llovió ayer?")) {
      val route = parser.parse(text)
      assertTrue("$text -> $route", route is PhoneRoute.Unsupported && !route.recoverable && route.message.contains("SMN"))
    }
    assertEquals(WeatherIntentParser.RAIN_SCOPE, (parser.parse("probabilidad de lluvia el sábado") as PhoneRoute.Unsupported).message)
    // The scope notices point at the forecast instead of contradicting it.
    assertTrue(WeatherIntentParser.RAIN_SCOPE.contains("pronóstico de ese día"))
    assertTrue(WeatherIntentParser.TEMPERATURE_SCOPE.contains("pronóstico de ese día"))
  }

  @Test fun pronosticoDeHoyYDeManana() {
    fun forecast(day: String, place: String? = null) =
      PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_FORECAST, day, content = place))
    val today = forecast(WeatherIntentParser.TODAY)
    val tomorrow = forecast(WeatherIntentParser.TOMORROW)
    for ((text, expected) in listOf(
      "pronóstico de hoy" to today, "Pronóstico de mañana" to tomorrow, "el pronóstico para mañana" to tomorrow,
      "clima" to today, "el clima" to today, "Clima de hoy" to today, "¿Cómo está el clima?" to today, "clima ahora" to today,
      "el clima de mañana" to tomorrow, "clima mañana" to tomorrow, "clima en Rosario" to forecast(WeatherIntentParser.TODAY, "rosario"),
      "pronóstico" to today, "¿Qué tiempo hace hoy?" to today, "qué tiempo hace mañana" to tomorrow,
      "¿Cómo va a estar el tiempo mañana?" to tomorrow, "¿Va a llover mañana?" to tomorrow, "decime si va a llover mañana" to tomorrow,
      "¿Qué tiempo va a hacer mañana?" to tomorrow,
      "¿Qué tiempo hace mañana en Rosario, Santa Fe?" to forecast(WeatherIntentParser.TOMORROW, "rosario, santa fe"),
      "pronóstico de hoy en Córdoba" to forecast(WeatherIntentParser.TODAY, "cordoba"),
      "¿va a llover mañana en Mendoza?" to forecast(WeatherIntentParser.TOMORROW, "mendoza"),
      "¿Qué tiempo hace mañana en Buenos Aires?" to forecast(WeatherIntentParser.TOMORROW, "capital federal"),
    )) assertEquals(text, expected, parser.parse(text))
    // Rain today keeps its six-hour window.
    assertEquals(rain, parser.parse("¿va a llover hoy?"))
    assertEquals(WeatherIntentParser.FORECAST_SCOPE, (parser.parse("¿qué tiempo hizo ayer?") as? PhoneRoute.Unsupported ?: parser.parse("pronóstico de la semana") as PhoneRoute.Unsupported).message)
  }

  @Test fun lluviaHoraPorHoraYAlertasSonLocales() {
    fun rain(argument: String, place: String? = null) =
      PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument, content = place))
    for ((text, expected) in listOf(
      "¿A qué hora empieza a llover?" to rain("start"), "¿cuándo empieza a llover en Rosario?" to rain("start", "rosario"),
      "¿Cuándo para de llover?" to rain("stop"), "¿hasta qué hora llueve?" to rain("stop"),
      "¿Va a llover en las próximas dos horas?" to rain("next:2"), "¿llueve en la próxima hora?" to rain("next:1"),
      "¿Llueve esta tarde?" to rain("afternoon"), "¿va a llover esta noche?" to rain("night"),
      "¿Llueve mañana a la mañana?" to rain("tomorrow_morning"), "¿Cuánto va a llover?" to rain("amount"),
      "¿Puedo tender la ropa?" to rain("laundry"), "Mostrame el pronóstico por hora" to rain("hourly"),
      "¿Hay alerta?" to rain("alerts"), "¿hay alguna alerta meteorológica en Córdoba?" to rain("alerts", "cordoba"),
      "¿Hay tormentas?" to rain("storms"),
    )) {
      assertEquals(text, expected, parser.parse(text))
      val command = (expected.command as PhoneCommand.Platform)
      assertEquals(text, command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    }
    // The classic questions keep their meaning.
    assertEquals(rain, parser.parse("¿va a llover hoy?"))
    assertEquals(PhoneRoute.Local(WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW, "basavilbaso")),
      parser.parse("¿Cómo va a estar mañana en Basavilbaso?"))
    for (text in listOf("¿cómo va a estar mañana la reunión?", "tendé la ropa", "alerta de ideas", "hay ropa para lavar")) {
      val command = ((parser.parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Platform)?.action
      assertFalse(text, command == PlatformAction.WEATHER_RAIN || command == PlatformAction.WEATHER_FORECAST)
    }
  }

  /** 1.111.0. */
  @Test fun estaPorLloverYCuantoFaltaSonLocales() {
    fun rain(argument: String, place: String? = null) =
      PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument, content = place))
    for ((text, expected) in listOf(
      "¿Está por llover?" to rain("start"), "¿en cuánto llueve?" to rain("start"), "¿en cuánto empieza a llover?" to rain("start"),
      "¿en cuánto tiempo llueve?" to rain("start"), "¿cuánto falta para que llueva?" to rain("start"),
      "¿falta mucho para que llueva?" to rain("start"), "¿cuánto falta para la lluvia?" to rain("start"),
      "¿está por llover en Rosario?" to rain("start", "rosario"), "decime si está por llover, por favor" to rain("start"),
      "¿falta mucho para que llueva acá?" to rain("start"), "¿en cuánto llueve en casa?" to rain("start", "casa"),
      "¿en cuánto para de llover?" to rain("stop"), "¿cuánto falta para que pare de llover?" to rain("stop"),
      "¿cuánto falta para que pare de llover en Mendoza?" to rain("stop", "mendoza"),
    )) assertEquals(text, expected, parser.parse(text))
    for (text in listOf("cuando llueva, avisame", "si está por llover, poné una alarma", "escribí que está por llover", "en cuanto llueva avisame",
      "está por llover, cerrá las ventanas", "¿falta mucho para que pare?", "¿cuánto falta para que termine la clase?", "¿está por llover el sábado?")) {
      val command = (parser.parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Platform
      assertFalse("$text -> $command", command?.action == PlatformAction.WEATHER_RAIN)
    }
  }

  /** 1.114.1. */
  @Test fun lluevePronto() {
    fun rain(place: String? = null) = PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "start", content = place))
    for ((text, expected) in listOf(
      "llueve pronto?" to rain(), "¿Va a llover pronto?" to rain(), "¿va a llover ya?" to rain(), "¿llueve en breve?" to rain(),
      "¿llueve dentro de poco?" to rain(), "¿se larga a llover en cualquier momento?" to rain(), "¿pronto va a llover?" to rain(),
      "¿llueve pronto en Rosario?" to rain("rosario"), "¿llueve en Rosario pronto?" to rain("rosario"), "decime si llueve pronto" to rain(),
    )) assertEquals(text, expected, parser.parse(text))
    for (text in listOf("si llueve pronto, avisame", "llueve pronto, cerrá las ventanas", "escribí que llueve pronto")) {
      val command = (parser.parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Platform
      assertFalse("$text -> $command", command?.action == PlatformAction.WEATHER_RAIN)
    }
  }

  /** What the rain notice opens: it can be run and kept, and nobody can say it, teach it or have it suggested. */
  @Test fun laPreguntaDelAvisoEsInterna() {
    for (argument in listOf(WeatherIntentParser.START_HERE, WeatherIntentParser.STOP_HERE)) {
      val command = PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, argument)
      assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
      assertNull(TeachableActions.actionFor(command))
      assertFalse(HabitSuggestions.eligible(command))
    }
  }

  @Test fun unDiaOUnMomentoNuncaEsUnaLocalidad() {
    val weather = setOf(PlatformAction.WEATHER_FORECAST, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_TEMPERATURE)
    for (text in listOf("clima para el sábado", "pronóstico para el finde", "clima para esta noche", "clima en la noche",
      "clima para año nuevo", "clima para pasado mañana", "clima en la mañana", "clima para la semana que viene", "clima para mañana a la noche",
      "clima mañana en la noche", "clima en Rosario esta mañana", "clima para navidad", "clima en enero", "clima para el feriado",
      "clima para las próximas horas", "clima para dentro de tres días", "clima en Rosario el sábado a la noche",
      "¿cómo va a estar mañana en la tarde?", "qué temperatura hace en la noche", "temperatura para la tarde", "¿llueve para navidad?",
      "¿va a llover en la semana?", "¿cuándo llueve en la semana?", "¿cuánto va a llover en el finde?", "¿hay tormentas en la noche?")) {
      val command = (parser.parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Platform
      if (command?.action in weather) assertNull("$text -> $command", command?.content)
    }
    for (moment in listOf("el sabado", "la noche", "ano nuevo", "pasado", "rosario el sabado", "rosario esta")) assertFalse(moment, WeatherIntentParser.validPlace(moment))
  }

  /** Tuesday 29 December 2026, 10:00. */
  private val tuesday = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("America/Argentina/Buenos_Aires")).apply { clear(); set(2026, 11, 29, 10, 0) }
  private fun on(days: Int) = PhoneCommandParser { (tuesday.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_MONTH, days) } }

  @Test fun cualquierDiaCercanoYElFinde() {
    fun forecast(day: String, place: String? = null) = PhoneRoute.Local(WeatherIntentParser.forecastCommand(day, place))
    for ((text, expected) in listOf(
      "clima el sábado" to forecast("2027-01-02"), "clima para el jueves 31" to forecast("2026-12-31"),
      "pronóstico para pasado mañana" to forecast("2026-12-31"), "clima el finde" to forecast("weekend"),
      "pronóstico para el fin de semana" to forecast("weekend"), "clima el viernes en Mar del Plata" to forecast("2027-01-01", "mar del plata"),
      "clima en Mar del Plata el viernes" to forecast("2027-01-01", "mar del plata"), "¿qué tiempo hace el domingo?" to forecast("2027-01-03"),
      "¿Va a llover el sábado?" to forecast("2027-01-02"), "¿va a llover el finde en Rosario, Santa Fe?" to forecast("weekend", "rosario, santa fe"),
      "¿cómo va a estar el sábado?" to forecast("2027-01-02"), "clima el 2 de enero" to forecast("2027-01-02"), "clima para el 31" to forecast("2026-12-31"),
      "clima el 1/1" to forecast("2027-01-01"), "clima para el martes que viene" to forecast("2027-01-05"),
      // The same names as always for today and tomorrow.
      "clima el martes" to forecast("today"), "clima el miércoles" to forecast("tomorrow"), "clima en 25 de Mayo el sábado" to forecast("2027-01-02", "25 de mayo"),
    )) {
      assertEquals(text, expected, on(0).parse(text))
      assertEquals(text, expected.command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(expected.command)))
      assertEquals(text, SemanticCommandGuard.Verdict.Accepted, SemanticCommandGuard.check(text, listOf(expected.command), tuesday))
    }
    // Said on a Saturday or a Sunday it is this one.
    assertEquals(forecast("weekend"), on(4).parse("clima el finde"))
    assertEquals(PhoneRoute.Unsupported(WeatherDays.OTHER_WEEKEND, reason = RejectionReason.OUT_OF_SCOPE), on(4).parse("clima el finde que viene"))
    // Too far, or a day that contradicts itself: said, never another day.
    assertEquals(WeatherDays.TOO_FAR, (on(0).parse("clima el 15 de enero") as PhoneRoute.Unsupported).message)
    assertTrue((on(0).parse("clima el viernes 31") as PhoneRoute.Unsupported).message.contains("es jueves, no viernes"))
    assertTrue(on(0).parse("¿cómo va a estar el 15 de enero?") !is PhoneRoute.Local)
    // The parts of a day and longer periods are not answered with a whole day.
    for (text in listOf("clima el sábado a la noche", "clima para la semana que viene", "clima para año nuevo"))
      assertFalse(text, on(0).parse(text) is PhoneRoute.Local)
  }

  @Test fun elDiaQueSePidioEsElQueSeResponde() {
    val asked = "¿qué tiempo hace el sábado?"
    for (wrong in listOf("today", "tomorrow", "2027-01-03", "weekend"))
      assertTrue(wrong, SemanticCommandGuard.check(asked, listOf(WeatherIntentParser.forecastCommand(wrong)), tuesday) is SemanticCommandGuard.Verdict.Rejected)
    fun model(json: String) = CommandDraft("s1", org.json.JSONObject(json))
    assertEquals(WeatherIntentParser.forecastCommand("2027-01-02", "rosario"),
      model("""{"type":"weather","query":"DAY","date":"2027-01-02","place":"Rosario"}""").complete(tuesday))
    assertEquals(WeatherIntentParser.forecastCommand("tomorrow"), model("""{"type":"weather","query":"DAY","date":"2026-12-30"}""").complete(tuesday))
    assertEquals(WeatherIntentParser.forecastCommand("weekend"), model("""{"type":"weather","query":"WEEKEND"}""").complete(tuesday))
    assertEquals(setOf("date"), model("""{"type":"weather","query":"DAY"}""").missing())
    assertTrue(runCatching { model("""{"type":"weather","query":"DAY","date":"2027-01-20"}""").complete(tuesday) }.exceptionOrNull() is UnusableDatum)
    assertTrue(runCatching { model("""{"type":"weather","query":"TODAY","place":"el sábado"}""").complete(tuesday) }.exceptionOrNull() is UnusableDatum)
    for (invalid in listOf("2027-02-30", "saturday", "2027-1-2"))
      assertTrue(invalid, runCatching { PhoneCommandCodec.decode(PhoneCommandCodec.encode(WeatherIntentParser.forecastCommand(invalid))) }.isFailure)
  }

  @Test fun losPueblosConNombreDeFechaSiguenSiendoLugares() {
    fun forecast(day: String, place: String) = PhoneRoute.Local(WeatherIntentParser.forecastCommand(day, place))
    for ((text, expected) in listOf(
      "Clima en Mar del Plata mañana" to forecast(WeatherIntentParser.TOMORROW, "mar del plata"),
      "clima en 25 de Mayo" to forecast(WeatherIntentParser.TODAY, "25 de mayo"),
      "clima en 9 de Julio, Buenos Aires" to forecast(WeatherIntentParser.TODAY, "9 de julio, buenos aires"),
      "clima en Santo Domingo" to forecast(WeatherIntentParser.TODAY, "santo domingo"),
      "clima en Villa Mayo mañana" to forecast(WeatherIntentParser.TOMORROW, "villa mayo"),
      "clima en Rosario, Santa Fe" to forecast(WeatherIntentParser.TODAY, "rosario, santa fe"),
      "¿Qué temperatura hace en 25 de Mayo?" to PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, content = "25 de mayo")),
      "¿va a llover en Villa Mayo?" to PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, content = "villa mayo")),
      // The habitual locality, whatever the mode.
      "clima en casa" to forecast(WeatherIntentParser.TODAY, WeatherIntentParser.HOME),
      "clima en mi casa mañana" to forecast(WeatherIntentParser.TOMORROW, WeatherIntentParser.HOME),
      "¿qué temperatura hace en casa?" to PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, content = WeatherIntentParser.HOME)),
    )) {
      assertEquals(text, expected, parser.parse(text))
      assertEquals(text, expected.command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(expected.command)))
    }
  }

  @Test fun mananaSueltoNoEsUnaConsultaDelClima() {
    for (text in listOf("mañana a las 8 poneme una alarma", "lluvia de ideas", "mañana", "poneme una alarma mañana a las 8",
      "clima laboral de mañana", "el clima es lindo", "qué tiempo hace", "recordame mañana el pronóstico", "el tiempo pasa volando", "¿cuánto tiempo falta para mañana?")) {
      val route = parser.parse(text)
      val command = (route as? PhoneRoute.Local)?.command as? PhoneCommand.Platform
      assertFalse(text, command?.action == PlatformAction.WEATHER_FORECAST)
      assertFalse("$text -> $route", route is PhoneRoute.Unsupported && route.message == WeatherIntentParser.FORECAST_SCOPE)
    }
  }

  @Test fun guardarLaLocalidadHabitualPorVoz() {
    assertEquals(PhoneRoute.Local(WeatherIntentParser.locationCommand("save_home", "cordoba, cordoba")),
      parser.parse("Guardá Córdoba, Córdoba como localidad habitual del clima"))
    assertEquals(PhoneRoute.Local(WeatherIntentParser.locationCommand("save_home", "rosario")),
      parser.parse("usá Rosario como mi ubicación habitual"))
  }

  @Test fun lasPreguntasIndirectasNoSonCondiciones() {
    assertNull(RequestSafetyPolicy.rejection("decime si va a llover"))
    assertNull(RequestSafetyPolicy.rejection("¿Qué temperatura hace?"))
    assertNotNull(RequestSafetyPolicy.rejection("prendé la linterna si va a llover"))
    assertNotNull(RequestSafetyPolicy.rejection("no consultes la temperatura"))
  }

  @Test fun elCoordinadorRespondeLocalSinGeminiNiGroqNiInstinct() = runBlocking {
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("Gemini Decisions must not be called") }),
      StructuredCommandExtractor { error("No extraction expected") })
    for ((text, expected) in listOf("¿Qué temperatura hace?" to temperature.command, "Decime si va a llover" to rain.command,
      "¿Cuál es la sensación térmica?" to feelsLike.command)) {
      val result = coordinator.interpret(InterpretationRequest(text), parser.parse(text))
      assertEquals(text, InterpretationResult.Direct(expected), result)
    }
    val rejected = coordinator.interpret(InterpretationRequest("probabilidad de lluvia el sábado"), parser.parse("probabilidad de lluvia el sábado"))
    assertEquals(InterpretationResult.Rejected(WeatherIntentParser.RAIN_SCOPE, RejectionReason.OUT_OF_SCOPE), rejected)
  }

  @Test fun registroCodecYCatalogo() {
    val registry = LocalIntentRegistry.default
    val ids = setOf("weather_temperature", "weather_rain", "weather_location")
    assertTrue(registry.definitions.map { it.id }.containsAll(ids))
    assertTrue(registry.definitions.filter { it.id in ids }.all { it.category == IntentCategory.WEATHER && !it.decisions })
    assertTrue("Local-only: never offered to Gemini Decisions", ids.none { it in CapabilityCatalog.choices })
    assertEquals(temperature, registry.resolve("weather_temperature", "qué temperatura hace"))
    assertEquals(rain, registry.resolve("weather_rain", "decime si va a llover"))
    for (command in listOf(temperature.command, feelsLike.command, rain.command)) {
      assertEquals(command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
    }
    for (invalid in listOf(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, "Córdoba"),
      PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "4864"), PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, content = "1234"))) {
      assertTrue(invalid.toString(), runCatching { PhoneCommandCodec.decode(PhoneCommandCodec.encode(invalid)) }.isFailure)
    }
    assertTrue(PhoneCommandCodec.summary(rain.command).contains("SMN"))
  }

  @Test fun lasLocalidadesExplicitasViajanConLaConsulta() {
    assertEquals(PhoneRoute.Local((temperature.command as PhoneCommand.Platform).copy(content = "capital federal")),
      parser.parse("¿Qué temperatura hace en Buenos Aires?"))
    assertEquals(PhoneRoute.Local((temperature.command as PhoneCommand.Platform).copy(content = "cordoba")),
      parser.parse("¿Qué temperatura hace en Córdoba?"))
    assertEquals(PhoneRoute.Local((rain.command as PhoneCommand.Platform).copy(content = "rosario, santa fe")),
      parser.parse("¿Va a llover en Rosario, Santa Fe?"))
  }

  @Test fun controlesViajanPorInstoEInstinctSinInterpretacionRemota() = runBlocking {
    val coordinator = GeminiCoordinator(HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions inesperado") }),
      StructuredCommandExtractor { error("Extractor inesperado") })
    val examples = mapOf(
      "¿Qué temperatura hace acá?" to temperature.command,
      "Actualizá mi ubicación" to WeatherIntentParser.locationCommand("refresh"),
      "Activá el modo viaje" to WeatherIntentParser.locationCommand("travel"),
      "Activá el modo viaje hasta el martes" to WeatherIntentParser.locationCommand("travel", "martes"),
      "Activá el modo viaje durante dos horas" to WeatherIntentParser.locationCommand("travel", "7200"),
      "Usá mi ubicación actual para el clima" to WeatherIntentParser.locationCommand("adaptive"),
      "Volvé a mi ubicación habitual" to WeatherIntentParser.locationCommand("habitual"),
      "Desactivá el modo viaje" to WeatherIntentParser.locationCommand("end"),
      "¿Qué ubicación estás usando para el clima?" to WeatherIntentParser.locationCommand("status"),
    )
    for ((text, command) in examples) {
      val local = parser.parse(text)
      assertEquals(text, PhoneRoute.Local(command), local)
      assertEquals(text, command, PhoneCommandCodec.decode(PhoneCommandCodec.encode(command)))
      assertEquals(text, InterpretationResult.Direct(command), coordinator.interpret(InterpretationRequest(text), local))
      assertEquals(text, command, (InstinctProposalValidator.check(text, parser) as? ProposalCheck.Valid)?.command)
      assertFalse(LockScreenPolicy.runsLocked(command))
    }
    assertEquals(PhoneRoute.Local(PhoneCommand.Torch(true)), parser.parse("Prendé la linterna"))
    assertFalse(WeatherIntentParser.isQuery("Activá el modo viaje"))
  }

  @Test fun quedanFueraDeSecuenciasYRutinas() {
    assertTrue(runCatching { WorkflowRunner().prepare(listOf(rain.command)) }.isFailure)
    assertTrue(runCatching { WorkflowRunner().prepare(listOf(PhoneCommand.Torch(true), temperature.command)) }.isFailure)
    val routine = """[{"name":"Mañana","commands":[{"type":"platform","action":"WEATHER_RAIN"}]}]"""
    assertTrue(runCatching { ConfiguredRoutineStore.decode(routine) }.isFailure)
    assertTrue(WorkflowRunner.isWeatherQuery(temperature.command))
    assertFalse(WorkflowRunner.isWeatherQuery(PhoneCommand.Platform(PlatformAction.BATTERY)))
  }
}
