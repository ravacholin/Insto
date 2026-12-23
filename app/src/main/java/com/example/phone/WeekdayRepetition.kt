package com.example.phone

/**
 * The days an alarm repeats on, as they are said: «todos los días», «de lunes a viernes», «los días de semana», «los
 * lunes y miércoles», «los fines de semana». One reading for the grammar and for [SemanticCommandGuard]. «El sábado»
 * names one day and is never read here. Works on normalized text. Pure.
 */
internal object WeekdayRepetition {
  /** The Reloj's numbers: 1 is Sunday. */
  private val numbers = mapOf("domingo" to 1, "domingos" to 1, "lunes" to 2, "martes" to 3, "miercoles" to 4,
    "jueves" to 5, "viernes" to 6, "sabado" to 7, "sabados" to 7)
  const val WEEKDAY = "(?:domingos?|lunes|martes|miercoles|jueves|viernes|sabados?)"
  private const val RANGE = "(?:(?:todos )?los dias )?(?:de )?$WEEKDAY a $WEEKDAY"
  private const val WORKDAYS = "(?:todos )?los dias de semana|entre semana"
  private const val WEEKENDS = "(?:todos )?los fines de semana|cada fin de semana"
  private const val DAILY = "todos los dias(?: de la semana)?|cada dia"
  private const val NAMED = "(?:(?:todos )?los|cada) $WEEKDAY(?:(?:,? y (?:los )?|, ?| )$WEEKDAY)*"
  /** Without capturing groups, so it can be embedded. The longer forms come first. */
  const val PATTERN = "(?:$RANGE|$WORKDAYS|$WEEKENDS|$DAILY|$NAMED)(?![a-z0-9])"

  private val whole = Regex(PATTERN)
  /** «Lunes, miércoles y viernes», without «los»: a repetition only for an event ([inEvent]). */
  private const val LISTED = "$WEEKDAY(?:(?:,? y (?:los )?|, ?)$WEEKDAY)+(?![a-z0-9])"
  private val listed = Regex(LISTED)
  private val event = Regex("(?<![a-z0-9])(?:$PATTERN|$LISTED)")
  /** «El lunes y martes» are dates; «menos los domingos» is an exception. */
  private val notRepeated = Regex("(?:^| )(?:el|este|proximo|menos|salvo|excepto) $")
  private val range = Regex("($WEEKDAY) a ($WEEKDAY)$")
  private val name = Regex("\\b$WEEKDAY\\b")

  /** The first repetition of an event in [text]. */
  fun inEvent(text: String): MatchResult? =
    event.findAll(text).firstOrNull { !notRepeated.containsMatchIn(text.substring(0, it.range.first)) }

  /** The days of a whole repetition; null when [text] is not one. */
  fun days(text: String): Set<Int>? {
    if (!whole.matches(text) && !listed.matches(text)) return null
    range.find(text)?.let { match ->
      val first = numbers.getValue(match.groupValues[1])
      val last = numbers.getValue(match.groupValues[2])
      return generateSequence(first) { it % 7 + 1 }.take((last - first + 7) % 7 + 1).toSet()
    }
    return when {
      "fin" in text.split(' ') || "fines" in text.split(' ') -> setOf(7, 1)
      text.endsWith(" de semana") || text == "entre semana" -> (2..6).toSet()
      "dia" in text.split(' ') || "dias" in text.split(' ') -> (1..7).toSet()
      else -> name.findAll(text).map { numbers.getValue(it.value) }.toSet()
    }
  }
}
