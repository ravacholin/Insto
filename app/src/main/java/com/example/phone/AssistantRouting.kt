package com.example.phone

internal object AssistantRouting {
  const val INSTINCT = "instinct_keywords"
  const val DEFAULT_INSTINCT = "fidelo"

  enum class WeatherQuery(val label: String, val command: PhoneCommand.Platform) {
    TEMPERATURE("Temperatura actual", PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE)),
    FEELS_LIKE("Sensación térmica", PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE)),
    RAIN("Probabilidad de lluvia", PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)),
    FORECAST_TODAY("Pronóstico de hoy", WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY)),
    FORECAST_TOMORROW("Pronóstico de mañana", WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW)),
  }

  private val separators = Regex("[^\\p{L}\\p{N}\\p{M}]+")

  private fun fold(text: String): String = PhoneCommandParser.normalize(text.replace(separators, " "))

  fun aliases(value: String): List<String> = value.lineSequence().map(::fold).filter(String::isNotBlank).toList()

  /** True when an alias appears in two weather fields: each alias must lead to exactly one query. */
  fun duplicateAliases(values: List<String>): Boolean {
    val all = values.flatMap { aliases(it).distinct() }
    return all.distinct().size != all.size
  }

  fun goesToInstinct(text: String, keywords: String): Boolean {
    val words = " ${fold(text)} "
    return aliases(keywords).any { " $it " in words }
  }

  fun weather(text: String, read: (WeatherQuery) -> String): PhoneCommand.Platform? {
    val phrase = fold(text)
    return WeatherQuery.entries.singleOrNull { phrase in aliases(read(it)) }?.command
  }
}
