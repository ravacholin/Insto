package com.example.phone

import java.util.Calendar
import java.util.Locale

/** A local wall-clock time. The caller decides on which date to use it. */
internal sealed interface ClockTime {
  data class Exact(val hour: Int, val minute: Int) : ClockTime {
    fun canonical(): String = "%02d:%02d".format(Locale.ROOT, hour, minute)

    /** Reject unavailable and repeated local times instead of letting Calendar pick an instant. */
    fun onDate(day: Calendar): Long? {
      val target = (day.clone() as Calendar).apply {
        isLenient = false
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
        set(Calendar.SECOND, 0)
        set(Calendar.MILLISECOND, 0)
      }
      val instant = runCatching { target.timeInMillis }.getOrNull() ?: return null
      val zone = target.timeZone
      val offset = zone.getOffset(instant)
      for (distance in listOf(-129_600_000L, 129_600_000L)) {
        val other = zone.getOffset(instant + distance)
        val alternative = instant + offset - other
        if (other != offset && zone.getOffset(alternative) == other) return null
      }
      return instant
    }
  }
  data object Ambiguous : ClockTime
  data object Invalid : ClockTime

  companion object {
    private const val PERIOD = "(?:[ap](?:\\.\\s*|\\s*)m\\.?|de la (?:manana|tarde|noche|madrugada)|del mediodia|horas)"
    private const val COLON_MINUTE = "[0-9]{1,2}"
    private const val DOT_MINUTE = "[0-9]{2}"
    /** «8 y 10», «20 y 15»: digits, unless they count something else («a las 8 y 10 minutos de…»). */
    private const val DIGIT_MINUTE = "[0-9]{1,2}(?![a-z0-9:%/]|\\.[0-9]| (?:segundos?|minutos?|dias?|puntos?|por ciento|%)| horas? \\S)"
    private const val SPOKEN_MINUTE = "(?:$DIGIT_MINUTE|media|cuarto|(?!que\\b)[a-z]+(?: y (?!que\\b)[a-z]+)?)"
    /** «Menos cuarto», «menos diez»: only these amounts, so «a las 8 menos los sábados» still reads «las 8». */
    private const val BEFORE_MINUTE = "(?:cuarto|un[oa]?|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce|trece|catorce|quince|" +
      "dieci[a-z]+|veinte|veinti[a-z]+|[0-9]{1,2})(?![a-z0-9:])"
    private const val HOUR = "(?:[0-9]+|[a-z]+)"
    const val PATTERN = "$HOUR(?::$COLON_MINUTE|\\.$DOT_MINUTE| y $SPOKEN_MINUTE| menos $BEFORE_MINUTE)?(?: ?$PERIOD)?"
    /** Groups: 1 hour, 2 and 3 numeric minutes, 4 spoken minutes with their «y» or «menos», 5 period. */
    private val time = Regex("^($HOUR)(?::($COLON_MINUTE)|\\.($DOT_MINUTE)| (y $SPOKEN_MINUTE|menos $BEFORE_MINUTE))?(?: ?($PERIOD))?$")
    /** The two times with a name of their own; they take no minutes and no period. */
    private val named = mapOf("mediodia" to Exact(12, 0), "medianoche" to Exact(0, 0))
    /**
     * A time inside free text («reunión a las 15 con Juan»): only words that name an hour or its minutes, so the text
     * after it is never read as part of it. No capturing groups.
     */
    private const val HOUR_WORD = "(?:una|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|once|doce|trece|catorce|quince|" +
      "dieciseis|diecisiete|dieciocho|diecinueve|veinte|veintiuna|veintidos|veintitres)"
    private const val MINUTE_WORD = "(?:media|cuarto|cinco|diez|quince|veinte|veinticinco|(?:treinta|cuarenta|cincuenta)(?: y cinco)?)"
    const val EMBEDDED = "(?:(?:[0-9]{1,2}|$HOUR_WORD)(?::[0-9]{2}|\\.[0-9]{2}| y (?:$DIGIT_MINUTE|$MINUTE_WORD)| menos $BEFORE_MINUTE)?" +
      "(?: ?$PERIOD)?|mediodia|medianoche)(?![a-z0-9:]|\\.[0-9])"
    private val replyPrefix = Regex("^(?:mejor )?(?:(?:(?:a |para )?las? )|(?:al |a |para el )(?=mediodia|medianoche))?")
    private val numericTime = Regex("^[0-9]+[:.]")
    private val period = Regex(PERIOD)

    /**
     * The hour and minute as the clock shows them, before any period: «8 y media» is 8:30 and «8 menos cuarto» is 7:45.
     * On the 12-hour dial «1 menos cuarto» is 12:45; only «13», «0» and the like keep the 24-hour one.
     */
    fun shown(text: String): Pair<Int, Int>? {
      val (hourText, colonMinute, dotMinute, spoken) = time.matchEntire(text)?.destructured ?: return null
      val hour = PhoneCommandParser.number(hourText) ?: return null
      val minute = when (val amount = spoken.substringAfter(' ', "")) {
        "media" -> 30
        "cuarto" -> 15
        "" -> colonMinute.ifEmpty { dotMinute }.toIntOrNull() ?: 0
        else -> PhoneCommandParser.number(amount) ?: return null
      }
      if (hour !in 0..23 || minute !in 0..59) return null
      if (!spoken.startsWith("menos ")) return hour to minute
      if (minute == 0) return null
      return (when (hour) { 0 -> 23; 1 -> 12; else -> hour - 1 }) to 60 - minute
    }

    fun parse(text: String): ClockTime {
      named[text]?.let { return it }
      val match = time.matchEntire(text) ?: return Invalid
      val periodText = match.groupValues[5]
      val numericMinute = match.groupValues[2].ifEmpty { match.groupValues[3] }
      // The period says the half of the day of the result: «12 menos cuarto de la noche» is 23:45.
      val (hour, minute) = shown(text) ?: return Invalid
      val meridiem = compactPeriod(periodText)
      if (meridiem in listOf("", "horas")) {
        // «13 menos cuarto» is said on the 24-hour dial: its 12:45 is not ambiguous.
        val spokenHour = PhoneCommandParser.number(match.groupValues[1]) ?: hour
        return if (meridiem.isEmpty() && numericMinute.isEmpty() && hour in 1..12 && spokenHour in 1..12) Ambiguous else Exact(hour, minute)
      }
      if (hour !in 1..12 || PhoneCommandParser.number(match.groupValues[1]) !in 1..12) return Invalid
      // «Las doce del mediodía», «la una del mediodía»: around noon only.
      if (meridiem == "del mediodia") return when (hour) {
        11, 12 -> Exact(hour, minute)
        in 1..3 -> Exact(hour + 12, minute)
        else -> Invalid
      }
      val adjusted = when (meridiem) {
        "am", "de la manana", "de la madrugada" -> hour % 12
        "de la noche" -> if (hour == 12) 0 else hour + 12
        else -> hour % 12 + 12
      }
      return Exact(adjusted, minute)
    }

    fun reply(text: String): String {
      val folded = FoldedRequest.of(text).text.trimEnd('.', '!', '?', ' ')
      return folded.replaceFirst(replyPrefix, "")
    }

    fun isPeriod(text: String): Boolean = text != "horas" && period.matches(text)

    fun isClockReply(text: String): Boolean = isPeriod(text) || numericTime.containsMatchIn(text) || parse(text) != Invalid

    fun shape(text: String): Boolean = time.matches(text)

    fun replacePeriod(original: String, replacement: String): String {
      val previous = time.matchEntire(original)?.groups?.get(5) ?: return "$original $replacement"
      return original.substring(0, previous.range.first).trimEnd() + " " + replacement
    }

    fun periodOf(text: String): String? = time.matchEntire(text)?.groups?.get(5)?.value

    fun compactPeriod(text: String): String = if (text.startsWith("de")) text else text.replace(".", "").replace(" ", "")
  }
}
