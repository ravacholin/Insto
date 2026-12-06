package com.example.phone

/**
 * A duration only: labels and additional scheduling clauses are not accepted here.
 *
 * Reads normalized text (lowercase, no accents): «diez minutos», «una hora y veinte minutos», and the spoken
 * fractions «media hora», «hora y media», «dos horas y cuarto», «un cuarto de hora», «tres cuartos de hora»,
 * «un minuto y medio», «medio minuto». A clock time such as «las ocho y media» carries no unit, so it is never a
 * duration. Any text that is not part of a duration makes the whole reading null.
 */
internal object CommandDuration {
  private const val NUMBER = "(?!y\\b)[a-z0-9]+(?: y [a-z]+)?"

  /** One piece of a duration, without capturing groups so that it can be embedded in other patterns. */
  private const val PIECE = "(?:(?:$NUMBER )?horas? y (?:media|cuarto)|(?:$NUMBER )?minutos? y medio|" +
    "(?:una )?media hora|medio minuto|(?:un )?cuarto de hora|tres cuartos de hora|$NUMBER (?:horas?|minutos?|segundos?))"

  /** A whole spoken duration: one or more pieces, optionally joined by «y». No capturing groups. */
  const val PATTERN = "$PIECE(?:(?: y)? $PIECE)*"

  private val piece = Regex("\\b$PIECE(?![a-z0-9])")
  private val fraction = Regex("^(?:($NUMBER) )?(hora|minuto)s? y (media|cuarto|medio)$")
  private val quantity = Regex("^($NUMBER) (hora|minuto|segundo)s?$")
  private val fixed = mapOf(
    "media hora" to 1800L, "una media hora" to 1800L, "medio minuto" to 30L,
    "cuarto de hora" to 900L, "un cuarto de hora" to 900L, "tres cuartos de hora" to 2700L,
  )
  private val conjunction = Regex("\\by\\b")

  fun seconds(text: String): Int? {
    var total = 0L
    var end = 0
    var found = false
    for (match in piece.findAll(text)) {
      if (!separator(text.substring(end, match.range.first))) return null
      total += pieceSeconds(match.value) ?: return null
      if (total > Int.MAX_VALUE) return null
      end = match.range.last + 1
      found = true
    }
    return if (found && separator(text.substring(end)) && total >= 1) total.toInt() else null
  }

  private fun separator(gap: String) = gap.replace(conjunction, "").isBlank()

  private fun unit(name: String) = when (name) { "hora" -> 3600L; "minuto" -> 60L; else -> 1L }

  private fun pieceSeconds(value: String): Long? {
    fixed[value]?.let { return it }
    fraction.matchEntire(value)?.let { match ->
      val amount = match.groups[1]?.value?.let { PhoneCommandParser.number(it) ?: return null } ?: 1
      val unit = unit(match.groupValues[2])
      return amount * unit + if (match.groupValues[3] == "cuarto") unit / 4 else unit / 2
    }
    val match = quantity.matchEntire(value) ?: return null
    val amount = PhoneCommandParser.number(match.groupValues[1]) ?: return null
    return amount.toLong() * unit(match.groupValues[2])
  }
}
