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

  sealed interface Address {
    data object Agent : Address
    data class Panel(val text: String, val constrained: Boolean = false) : Address
  }

  fun address(text: String, keywords: String): Address {
    if (!goesToInstinct(text, keywords)) return Address.Panel(text)
    val constrained = constraint(text, keywords) ?: return Address.Agent
    return Address.Panel(constrained, constrained = true)
  }

  private val word = Regex("[\\p{L}\\p{N}\\p{M}]+")
  private val addressSeparators = setOf(',', ':', ';', '.', '!', '¡', '—')

  /**
   * A keyword can name the agent in an instruction to cancel or forbid an action. Keep routing such requests locally,
   * including a bare address at either end of the phrase. The original text of every allowed delivery is preserved.
   */
  private fun constraint(text: String, keywords: String): String? {
    fun constrained(body: String) = RequestSafetyPolicy.cancelsPending(body) ||
      RequestSafetyPolicy.prohibitionRefusal(body) != null || RequestSafetyPolicy.withoutProhibitions(body) != null
    val addresses = aliases(keywords)
    val clauses = RequestSafetyPolicy.clauses(text)
    val requestClauses = clauses.filterNot { fold(it) in addresses }
    if (requestClauses.size < clauses.size) {
      val body = requestClauses.joinToString(", ")
      if (constrained(body)) return body
    }
    val tokens = word.findAll(text).toList()
    for (alias in addresses.sortedByDescending(String::length)) {
      val parts = alias.split(' ')
      if (tokens.size <= parts.size) continue
      val head = tokens.take(parts.size)
      val tail = tokens.takeLast(parts.size)
      fun matches(words: List<MatchResult>) = words.map { fold(it.value) } == parts
      if (text.take(head.first().range.first).all { it.isWhitespace() || it == '¡' } && matches(head)) {
        val body = text.substring(head.last().range.last + 1).trimStart { it.isWhitespace() || it in addressSeparators }
        if (constrained(body)) return body
      }
      if (matches(tail) && text.substring(tail.last().range.last + 1).all { it.isWhitespace() || it in addressSeparators }) {
        val body = text.substring(0, tail.first().range.first).trimEnd { it.isWhitespace() || it in addressSeparators }
        if (constrained(body)) return body
      }
    }
    return text.takeIf(::constrained)
  }

  fun weather(text: String, read: (WeatherQuery) -> String): PhoneCommand.Platform? {
    val phrase = fold(text)
    return WeatherQuery.entries.singleOrNull { phrase in aliases(read(it)) }?.command
  }
}
