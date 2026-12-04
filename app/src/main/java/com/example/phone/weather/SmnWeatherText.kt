package com.example.phone.weather

import com.example.phone.InfoAnswer
import com.example.phone.InfoAnswer.WeatherCondition
import java.math.BigDecimal
import java.text.Normalizer
import java.util.Calendar
import java.util.Locale

/** Spanish answers. Only published values, with the SMN's own names and hours; never derived numbers. */
object SmnWeatherText {
  private fun number(value: BigDecimal) = value.toPlainString().replace('.', ',')
  internal fun clock(millis: Long): String = smnCalendar(millis).let {
    "%02d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE))
  }

  fun temperature(observation: SmnCurrentObservation, feelsLikeOnly: Boolean): String {
    val reading = temperatureReading(observation, feelsLikeOnly)
    return observation.description?.let { "$reading Estado del tiempo: ${it.trimEnd('.')}." } ?: reading
  }

  private fun temperatureReading(observation: SmnCurrentObservation, feelsLikeOnly: Boolean): String {
    val station = observation.stationName
    val at = clock(observation.observedAtMillis)
    val measured = "Según el SMN, en $station hay ${number(observation.temperatureCelsius)} grados (medición de las $at)."
    return when (val feels = observation.feelsLike) {
      is FeelsLike.Value -> if (feelsLikeOnly)
        "Según el SMN, la sensación térmica en $station es de ${number(feels.celsius)} grados (medición de las $at)."
        else "$measured La sensación térmica es de ${number(feels.celsius)}."
      FeelsLike.NotCalculated -> if (feelsLikeOnly)
        "El SMN no calcula la sensación térmica para $station en la medición de las $at."
        else measured
      FeelsLike.Missing -> {
        val missing = "El SMN no informa la sensación térmica para $station en este momento."
        if (feelsLikeOnly) missing else "$measured $missing"
      }
    }
  }

  fun staleObservation(station: String) =
    "La última medición del SMN para $station es de hace más de tres horas; no la informo como temperatura actual."
  fun missingStation(station: String) = "El último archivo del SMN no incluye una medición para $station."
  fun futureObservation(station: String) =
    "La medición del SMN para $station tiene una hora posterior a la actual; no la informo como temperatura actual."
  /** Only when the SMN and the backup source both failed. */
  const val temperatureFailure = "Ni el SMN ni Open-Meteo respondieron ahora. Probá de nuevo en unos minutos."
  const val rainFailure = temperatureFailure

  private const val FALLBACK = "Según Open-Meteo (el SMN no está respondiendo)"

  fun fallbackTemperature(weather: FallbackWeather, feelsLikeOnly: Boolean): String {
    val at = clock(weather.observedAtMillis)
    val feels = weather.feelsLikeCelsius
    if (feelsLikeOnly && feels != null)
      return "$FALLBACK, la sensación térmica en Buenos Aires es de ${number(feels)} grados (dato de las $at)."
    val measured = "$FALLBACK, en Buenos Aires hay ${number(weather.temperatureCelsius)} grados (dato de las $at)."
    return if (feels != null) "$measured La sensación térmica es de ${number(feels)}." else measured
  }

  fun fallbackRain(weather: FallbackWeather): String {
    val hours = weather.rain
    if (hours.isEmpty()) return "$FALLBACK, no hay probabilidad de lluvia publicada para Buenos Aires en las próximas horas."
    val values = hours.map { it.second }
    val min = values.min()
    val max = values.max()
    val span = "entre las ${clock(hours.first().first)} y las ${clock(hours.last().first)}"
    if (max == 0) return "$FALLBACK, en Buenos Aires $span la probabilidad de lluvia es de un cero por ciento."
    val peak = clock(hours.first { it.second == max }.first)
    val range = if (min == max) "es de ${percent(max)} por ciento" else "va de ${percent(min)} a ${percent(max)} por ciento"
    return "$FALLBACK, en Buenos Aires $span la probabilidad de lluvia $range; la más alta es a las $peak."
  }
  fun staleForecast(location: String) =
    "El pronóstico del SMN para $location no se actualizó en las últimas 24 horas; no lo informo."
  fun noRainProbability(location: String) =
    "El SMN no informa una probabilidad de precipitaciones para $location en las próximas horas."

  /** [periods] are the published blocks overlapping the window, at most two, in order. */
  fun rain(location: String, periods: List<SmnRainPeriod>, now: Long): String {
    require(periods.size <= 2)
    if (periods.isEmpty() || periods.all { it.probability == RainProbability.Missing }) return noRainProbability(location)
    val today = SmnDate.of(now)
    val first = periods.first()
    val name = "${fullName(first, today)} (${hours(first.period)})"
    val opening = when (val p = first.probability) {
      is RainProbability.Range -> "Según el SMN, en $location, para $name hay entre ${percent(p.min)} y ${percent(p.max)} por ciento de probabilidad de precipitaciones."
      is RainProbability.Exact -> if (p.value == 0)
        "En $location, para $name, el SMN indica un cero por ciento de probabilidad de precipitaciones."
        else "Según el SMN, en $location, para $name hay ${percent(p.value)} por ciento de probabilidad de precipitaciones."
      RainProbability.Missing -> "En $location, para $name, el SMN no informa una probabilidad de precipitaciones."
    }
    val second = periods.getOrNull(1) ?: return opening
    val secondName = "${shortName(second, today)} (${hours(second.period)})"
    val follow = when (val p = second.probability) {
      is RainProbability.Range -> "Para $secondName, entre ${percent(p.min)} y ${percent(p.max)} por ciento."
      is RainProbability.Exact -> "Para $secondName, ${percent(p.value)} por ciento."
      RainProbability.Missing -> "Para $secondName, el SMN no informa una probabilidad."
    }
    return "$opening $follow"
  }

  private fun percent(value: Int) = if (value == 0) "un cero" else "un $value"
  private fun hours(period: SmnPeriod) = "${period.startHour} a ${period.endHour}"
  private fun partOfDay(period: SmnPeriod) = when (period) {
    SmnPeriod.EARLY_MORNING -> "madrugada"
    SmnPeriod.MORNING -> "mañana"
    SmnPeriod.AFTERNOON -> "tarde"
    SmnPeriod.NIGHT -> "noche"
  }
  private fun relativeDay(date: SmnDate, today: SmnDate): Int? {
    val start = today.atHour(0) ?: return null
    val target = date.atHour(0) ?: return null
    return Math.round((target - start) / 86_400_000.0).toInt()
  }
  private fun fullName(period: SmnRainPeriod, today: SmnDate) = when (relativeDay(period.date, today)) {
    0 -> "esta ${partOfDay(period.period)}"
    1 -> "mañana a la ${partOfDay(period.period)}"
    else -> "el ${period.date.day}/${period.date.month} a la ${partOfDay(period.period)}"
  }
  private fun shortName(period: SmnRainPeriod, today: SmnDate) = when (relativeDay(period.date, today)) {
    0 -> "la ${partOfDay(period.period)}"
    else -> fullName(period, today)
  }
  // What the panel shows: the same published values as the sentences above, laid out as data. [InfoAnswer.spoken] is
  // always the sentence, word for word.

  fun temperatureAnswer(
    observation: SmnCurrentObservation,
    feelsLikeOnly: Boolean,
    backup: FallbackWeather? = null,
  ): InfoAnswer {
    val description = observation.description ?: backup?.description
    val backupAt = backup?.takeIf { observation.description == null && it.description != null }
      ?.let { clock(it.observedAtMillis) }
    val spoken = temperature(observation, feelsLikeOnly) + if (backupAt == null) "" else
      " Según Open-Meteo, el estado del tiempo a las $backupAt es $description."
    val caption = "en ${observation.stationName}"
    val source = "SMN · medición de las ${clock(observation.observedAtMillis)}"
    val temperature = InfoAnswer.celsius(number(observation.temperatureCelsius))
    val feels = observation.feelsLike
    val sky = description?.let {
      if (backupAt == null) InfoAnswer.Row("Estado del tiempo", it)
      else InfoAnswer.Row(null, "$it · Open-Meteo, $backupAt")
    }
    val condition = weatherCondition(description)
    val night = Daylight.isNight(observation.observedAtMillis)
    if (feelsLikeOnly) return when (feels) {
      is FeelsLike.Value -> InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Sensación térmica", InfoAnswer.celsius(number(feels.celsius)),
        caption, listOfNotNull(InfoAnswer.Row("Temperatura", temperature), sky), source, spoken, weatherCondition = condition,
        weatherAtNight = night)
      else -> InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Sensación térmica", null, caption,
        listOfNotNull(InfoAnswer.Row(null, temperatureReading(observation, true)), sky), source, spoken, weatherCondition = condition,
        weatherAtNight = night)
    }
    val feelsText = when (feels) {
      is FeelsLike.Value -> InfoAnswer.celsius(number(feels.celsius))
      FeelsLike.NotCalculated -> "no se calcula"
      FeelsLike.Missing -> "sin dato del SMN"
    }
    return InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Temperatura", temperature, caption,
      listOfNotNull(InfoAnswer.Row("Sensación térmica", feelsText), sky), source, spoken, weatherCondition = condition,
        weatherAtNight = night)
  }

  private val diacritics = Regex("\\p{M}+")

  private fun weatherCondition(description: String?): WeatherCondition? {
    if (description == null) return null
    val sky = Normalizer.normalize(description.lowercase(Locale.ROOT), Normalizer.Form.NFD)
      .replace(diacritics, "")
    return when {
      "tormenta" in sky || "actividad electrica" in sky -> WeatherCondition.THUNDERSTORM
      "nieve" in sky || "nevada" in sky -> WeatherCondition.SNOW
      listOf("lluv", "llovizna", "chaparron", "precipitacion").any { it in sky } -> WeatherCondition.RAIN
      listOf("niebla", "neblina", "bruma").any { it in sky } -> WeatherCondition.FOG
      listOf("viento", "ventoso", "rafaga").any { it in sky } -> WeatherCondition.WIND
      listOf("parcialmente nublado", "algo nublado", "ligeramente nublado", "poco nuboso", "parcialmente nuboso").any { it in sky } ->
        WeatherCondition.PARTLY_CLOUDY
      listOf("nublado", "nuboso", "cubierto").any { it in sky } -> WeatherCondition.CLOUDY
      "despejado" in sky || "soleado" in sky -> WeatherCondition.CLEAR
      else -> null
    }
  }

  fun fallbackTemperatureAnswer(weather: FallbackWeather, feelsLikeOnly: Boolean): InfoAnswer {
    val spoken = fallbackTemperature(weather, feelsLikeOnly) +
      (weather.description?.let { " Estado del tiempo: $it." } ?: "")
    val sky = weather.description?.let { InfoAnswer.Row("Estado del tiempo", it) }
    val condition = weatherCondition(weather.description)
    val night = Daylight.isNight(weather.observedAtMillis)
    val source = "Open-Meteo (el SMN no está respondiendo) · dato de las ${clock(weather.observedAtMillis)}"
    val temperature = InfoAnswer.celsius(number(weather.temperatureCelsius))
    val feels = weather.feelsLikeCelsius?.let { InfoAnswer.celsius(number(it)) }
    return if (feelsLikeOnly && feels != null)
      InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Sensación térmica", feels, "en Buenos Aires",
        listOfNotNull(InfoAnswer.Row("Temperatura", temperature), sky), source, spoken, weatherCondition = condition,
        weatherAtNight = night)
    else InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Temperatura", temperature, "en Buenos Aires",
      listOfNotNull(feels?.let { InfoAnswer.Row("Sensación térmica", it) }, sky), source, spoken, weatherCondition = condition,
        weatherAtNight = night)
  }

  fun rainAnswer(location: String, periods: List<SmnRainPeriod>, now: Long): InfoAnswer {
    val spoken = rain(location, periods, now)
    val source = "SMN · pronóstico para $location"
    if (periods.isEmpty() || periods.all { it.probability == RainProbability.Missing })
      return InfoAnswer(InfoAnswer.Kind.RAIN, "Probabilidad de lluvia", rows = listOf(InfoAnswer.Row(null, spoken)),
        source = source, spoken = spoken)
    val today = SmnDate.of(now)
    val first = periods.first()
    val big = headline(first.probability)
    // Without a number for the first block, every block goes to the rows: the caption never stands alone.
    val listed = if (big == null) periods else periods.drop(1)
    val rows = listed.map { InfoAnswer.Row(periodName(it, today), shown(it.probability)) }
    return InfoAnswer(InfoAnswer.Kind.RAIN, "Probabilidad de lluvia", big, big?.let { periodName(first, today) },
      rows, source, spoken)
  }

  fun fallbackRainAnswer(weather: FallbackWeather): InfoAnswer {
    val spoken = fallbackRain(weather)
    val source = "Open-Meteo (el SMN no está respondiendo) · Buenos Aires"
    val hours = weather.rain
    if (hours.isEmpty()) return InfoAnswer(InfoAnswer.Kind.RAIN, "Probabilidad de lluvia",
      rows = listOf(InfoAnswer.Row(null, spoken)), source = source, spoken = spoken)
    val values = hours.map { it.second }
    val min = values.min()
    val max = values.max()
    val caption = "entre las ${clock(hours.first().first)} y las ${clock(hours.last().first)}"
    val rows = if (max == 0 || min == max) emptyList()
      else listOf(InfoAnswer.Row("La más alta", "${InfoAnswer.percent(max)} a las ${clock(hours.first { it.second == max }.first)}"))
    return InfoAnswer(InfoAnswer.Kind.RAIN, "Probabilidad de lluvia", InfoAnswer.percentRange(min, max), caption, rows, source, spoken)
  }

  private fun headline(probability: RainProbability): String? = when (probability) {
    is RainProbability.Range -> InfoAnswer.percentRange(probability.min, probability.max)
    is RainProbability.Exact -> InfoAnswer.percent(probability.value)
    RainProbability.Missing -> null
  }
  private fun shown(probability: RainProbability) = headline(probability) ?: "sin dato del SMN"
  /** «esta tarde, de 12 a 18 h», «mañana a la mañana, de 6 a 12 h». */
  private fun periodName(period: SmnRainPeriod, today: SmnDate) =
    "${fullName(period, today)}, de ${period.period.startHour} a ${period.period.endHour} h"
}
