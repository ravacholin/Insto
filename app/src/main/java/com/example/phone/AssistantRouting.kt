package com.example.phone

internal object AssistantRouting {
  const val INSTINCT = "instinct_keywords"
  const val DEFAULT_INSTINCT = "fidelo"

  enum class WeatherQuery(val label: String, val command: PhoneCommand.Platform) {
    TEMPERATURE("Temperatura actual", PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE)),
    FEELS_LIKE("Sensación térmica", PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE)),
    RAIN("Probabilidad de lluvia", PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)),
  }

  private val separators = Regex("[^\\p{L}\\p{N}\\p{M}]+")

  private fun fold(text: String): String = PhoneCommandParser.normalize(text.replace(separators, " "))

  fun aliases(value: String): List<String> = value.lineSequence().map(::fold).filter(String::isNotBlank).toList()

  fun goesToInstinct(text: String, keywords: String): Boolean {
    val words = " ${fold(text)} "
    return aliases(keywords).any { " $it " in words }
  }

  fun weather(text: String, read: (WeatherQuery) -> String): PhoneCommand.Platform? {
    val phrase = fold(text)
    return WeatherQuery.entries.singleOrNull { phrase in aliases(read(it)) }?.command
  }
}
