package com.example.phone.weather

import com.example.phone.InfoAction
import com.example.phone.InfoAnswer
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import java.math.BigDecimal
import java.math.RoundingMode

/**
 * 1.105.0: today's weather card and tomorrow's. The temperature, the feels-like, today's forecast and «clima» all show
 * today's, with the same place, the same sources and the same numbers as Insto Main's cover; tomorrow has its own, laid
 * out the same way. The rain keeps its card, for the same place. What was asked only decides the sentence that is said ([InfoAnswer.spoken]). Pure: it
 * lays out the readings [DeviceWeatherQueries] already has, nothing is asked or derived here.
 *
 * Degrees are whole everywhere it is drawn (as on the cover); the published value stays in the source line and in the
 * sentence.
 */
internal object WeatherCard {
  /** The readings of one place. [now] is always the plain temperature; [rain] only when no forecast carries it. */
  data class Parts(
    val now: SmnWeatherReply? = null,
    val today: SmnWeatherReply? = null,
    val tomorrow: SmnWeatherReply? = null,
    val rain: SmnWeatherReply? = null,
  )

  /** The general questions this card answers. The rain, the laundry and the warnings keep their own answer. */
  fun covers(command: PhoneCommand.Platform): Boolean = when (command.action) {
    PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_FORECAST -> true
    else -> false
  }

  /** A reading of this moment: neither a saved one nor a failure. */
  fun usable(reply: SmnWeatherReply?): Boolean =
    reply != null && reply.answered && reply.source != null && reply.source != WeatherSource.SAVED && reply.source != WeatherSource.NONE

  /** Whether the six-hour rain has to be asked apart: today's forecast has no probability of its own (the model). */
  fun needsRain(today: SmnWeatherReply?): Boolean {
    val day = today?.takeIf(::usable)?.forecast ?: return true
    return day.rainPercent == null && day.slots.none { it.probability != RainProbability.Missing }
  }

  /**
   * [asked]'s card with everything in [parts]; what is missing is left out, never filled in. When the question itself
   * had no current answer, [reply] is returned as it is: a saved reading or a failure keeps saying so.
   */
  fun build(asked: PhoneCommand.Platform, reply: SmnWeatherReply, parts: Parts): SmnWeatherReply {
    if (!usable(reply)) return reply
    val now = parts.now?.takeIf { usable(it) && it.reading != null }
    val today = parts.today?.takeIf(::usable)?.takeIf { it.forecast != null }
    val tomorrow = parts.tomorrow?.takeIf(::usable)?.takeIf { it.forecast != null }
    val display = if (asked.action == PlatformAction.WEATHER_FORECAST && asked.argument == WeatherIntentParser.TOMORROW)
      tomorrow?.let { tomorrowFirst(asked, it, now, today) } else todayFirst(asked, now, today, tomorrow, parts.rain?.takeIf(::usable))
    display ?: return reply
    val spoken = if (asked.action == PlatformAction.WEATHER_FORECAST && asked.argument == WeatherIntentParser.TODAY && now != null)
      "Ahora hay ${published(now.reading!!.celsius)} grados. ${reply.text}" else reply.text
    // Where it was asked, with the station of the measurement shown.
    val location = if (display.kind == InfoAnswer.Kind.FORECAST) reply.display?.weatherLocation?.copy(observationAge = null)
      else now?.display?.weatherLocation ?: reply.display?.weatherLocation
    return reply.copy(text = spoken, display = display.copy(spoken = spoken, weatherLocation = location))
  }

  private fun todayFirst(asked: PhoneCommand.Platform, now: SmnWeatherReply?, today: SmnWeatherReply?, tomorrow: SmnWeatherReply?,
    rain: SmnWeatherReply?): InfoAnswer? {
    val day = today?.forecast
    val reading = now?.reading
    if (reading == null && day == null) return null
    val place = now?.place ?: today?.place ?: day?.place
    val (warnings, extras) = extras(today ?: rain)
    // The station's own sky goes under the number; Open-Meteo's keeps its row, with its name and hour.
    val sky = now?.display?.rows?.firstOrNull { it.lead == SKY }?.text
    val rows = buildList {
      addAll(warnings)
      if (reading == null) add(InfoAnswer.Row("Ahora", "sin medición"))
      reading?.feelsCelsius?.let { add(InfoAnswer.Row("Sensación térmica", degrees(it))) }
      now?.display?.rows?.filter { it.lead == null }?.let(::addAll)
      if (reading == null) day?.let(::rainText)?.let { add(InfoAnswer.Row("Lluvia", it)) }
      if (reading != null) day?.let { add(InfoAnswer.Row("Hoy", dayText(it, sky = reading.description == null))) }
      day?.slots?.forEach { add(InfoAnswer.Row(thisPart(it.period), slotText(it))) }
      if (needsRain(today) && day?.let(::rainText) == null) rain?.display?.headline?.let { add(InfoAnswer.Row("Lluvia", it, rain.display.caption)) }
      addAll(extras)
      tomorrow?.forecast?.let { add(InfoAnswer.Row("Mañana", dayText(it), action = other(asked, WeatherIntentParser.TOMORROW))) }
    }
    return InfoAnswer(InfoAnswer.Kind.TEMPERATURE, "Clima",
      if (reading != null) degrees(reading.celsius) else day?.let(::range),
      if (reading != null && sky == null) place?.let { "en $it" }
      else listOfNotNull(sky ?: "hoy", place).joinToString(" · "),
      rows, source(now, today ?: tomorrow), "",
      weatherCondition = if (warnings.isNotEmpty()) InfoAnswer.WeatherCondition.THUNDERSTORM
        else now?.display?.weatherCondition ?: today?.display?.weatherCondition,
      weatherAtNight = now?.display?.weatherAtNight == true)
  }

  private fun tomorrowFirst(asked: PhoneCommand.Platform, tomorrow: SmnWeatherReply, now: SmnWeatherReply?,
    today: SmnWeatherReply?): InfoAnswer? {
    val day = tomorrow.forecast ?: return null
    val (warnings, extras) = extras(tomorrow)
    val rows = buildList {
      addAll(warnings)
      day.description?.takeIf { day.slots.isEmpty() }?.let { add(InfoAnswer.Row(SKY, it)) }
      rainText(day)?.let { add(InfoAnswer.Row("Lluvia", it)) }
      day.slots.forEach { add(InfoAnswer.Row("A la ${SmnWeatherText.partOfDay(it.period)}", slotText(it))) }
      addAll(extras)
      now?.reading?.let { add(InfoAnswer.Row("Ahora", degrees(it.celsius), action = other(asked, WeatherIntentParser.TODAY))) }
      today?.forecast?.let { add(InfoAnswer.Row("Hoy", dayText(it), action = other(asked, WeatherIntentParser.TODAY))) }
    }
    return InfoAnswer(InfoAnswer.Kind.FORECAST, "Clima de mañana", range(day),
      listOfNotNull(SmnWeatherText.dayName(day.date), tomorrow.place ?: day.place).joinToString(" · "), rows, source(null, tomorrow), "",
      weatherCondition = tomorrow.display?.weatherCondition)
  }

  /** The same card on the other day, for the same place. */
  private fun other(asked: PhoneCommand.Platform, day: String) =
    InfoAction.Run(if (day == WeatherIntentParser.TOMORROW) "Ver mañana" else "Ver hoy", WeatherIntentParser.forecastCommand(day, asked.content.takeIf { asked.action != PlatformAction.WEATHER_LOCATION }))

  /** The SMN's warning goes first; the rain by the hour and the wind, after the day. */
  private fun extras(reply: SmnWeatherReply?) = reply?.extras.orEmpty().partition { it.lead == WARNING }

  /** «18–30 °C · Algo nublado · lluvia hasta 40 %»: a day in one line, the same words on the cover, «Mi día» and the card. */
  fun dayText(day: DayForecast, sky: Boolean = true): String =
    listOfNotNull(range(day), day.description?.takeIf { sky }, rainText(day)?.let { if (day.rainPercent != null) "lluvia $it" else it })
      .joinToString(" · ").ifEmpty { "sin datos publicados" }

  private fun rainText(day: DayForecast): String? = day.rainPercent?.let { "hasta ${InfoAnswer.percent(it)}" }
    ?: day.rainMillimetres?.takeIf { it.signum() > 0 }?.let(SmnWeatherText::millimetres)

  private fun range(day: DayForecast): String? = when {
    day.minCelsius != null && day.maxCelsius != null -> span(day.minCelsius, day.maxCelsius)
    day.maxCelsius != null -> "máx. ${degrees(day.maxCelsius)}"
    day.minCelsius != null -> "mín. ${degrees(day.minCelsius)}"
    else -> null
  }

  private fun slotText(slot: DaySlot): String = listOfNotNull(
    (slot.minCelsius ?: slot.maxCelsius)?.let { span(it, slot.maxCelsius ?: it) },
    slot.description,
    when (val p = slot.probability) {
      is RainProbability.Range -> "lluvia ${InfoAnswer.percentRange(p.min, p.max)}"
      is RainProbability.Exact -> "lluvia ${InfoAnswer.percent(p.value)}"
      RainProbability.Missing -> null
    },
    slot.rainMillimetres?.takeIf { it.signum() > 0 }?.let(SmnWeatherText::millimetres),
  ).joinToString(" · ").ifEmpty { "sin datos publicados" }

  private fun span(min: BigDecimal, max: BigDecimal): String =
    if (whole(min) == whole(max)) degrees(max) else InfoAnswer.celsius("${whole(min)}–${whole(max)}")

  private fun thisPart(period: SmnPeriod) = "Esta ${SmnWeatherText.partOfDay(period)}"

  private fun whole(value: BigDecimal): String = value.setScale(0, RoundingMode.HALF_UP).toPlainString()
  private fun degrees(value: BigDecimal): String = InfoAnswer.celsius(whole(value))
  private fun published(value: BigDecimal): String = value.toPlainString().replace('.', ',')

  /** «SMN · medición de las 14:00 (27,6 °C) · pronóstico: Modelo del SMN»: every source on the card, always named. */
  fun source(now: SmnWeatherReply?, forecast: SmnWeatherReply?): String? = listOfNotNull(
    now?.display?.source?.let { it + now.reading?.let { reading -> " (${InfoAnswer.celsius(published(reading.celsius))})" }.orEmpty() },
    forecast?.source?.let { "pronóstico: ${it.label}" },
  ).joinToString(" · ").replaceFirstChar(Char::uppercase).ifEmpty { null }

  const val WARNING = "Aviso del SMN"
  private const val SKY = "Estado del tiempo"
}
