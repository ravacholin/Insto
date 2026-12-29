package com.example.phone

/**
 * Words that say when, never where (1.106.0): «el sábado», «la noche», «año nuevo», «dentro de tres días». The weather
 * grammar used to take whatever followed «en» or «para» as a locality. Text folded by [PhoneCommandParser.normalize].
 * A town named after a date («25 de Mayo», «9 de Julio», «Villa Mayo», «Santo Domingo») is still a place.
 */
internal object WeatherMoments {
  private const val WEEKDAY = "(?:lunes|martes|miercoles|jueves|viernes|sabados?|domingos?)"
  private const val MONTH = "(?:enero|febrero|marzo|abril|mayo|junio|julio|agosto|septiembre|setiembre|octubre|noviembre|diciembre)"
  private const val PART = "(?:manana|mananita|madrugada|mediodia|medio dia|siesta|tarde|tardecita|tarde noche|noche|nochecita|medianoche|trasnoche|amanecer|atardecer|anochecer)"
  private const val HOLIDAY = "(?:feriados?|ano nuevo|fin de ano|fiestas|navidad(?:es)?|nochebuena|noche buena|noche vieja|reyes|carnaval(?:es)?|pascuas?|semana santa|viernes santo|vacaciones|verano|otono|invierno|primavera)"
  private const val COUNT = "(?:[0-9]+|un|una|unos|unas|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|quince|veinte|varios|varias|pocos|pocas)"
  private const val UNIT = "(?:minutos?|horas?|ratos?|ratito|dias?|semanas?|quincenas?|mes(?:es)?|anos?)"
  private const val CORE = "(?:hoy|ahora|manana|pasado(?: manana)?|ayer|anteayer|anoche|despues|luego|mas (?:tarde|adelante|temprano)|temprano|" +
    "$WEEKDAY|$PART|finde(?:s)?|fin(?:es)? de semana|$HOLIDAY|$MONTH|$UNIT|$COUNT $UNIT|(?:[0-9]{1,2}|primero) de $MONTH|[0-9]{1,2}(?:/[0-9]{1,2})?|dentro de .+)"
  private const val BEFORE = "(?:(?:el|la|los|las|este|esta|estos|estas|todo|toda|todos|todas|proxim[oa]s?|mism[oa]|dia|al|del|de|a|por|en|para|durante) )*"
  private const val JOINED = "(?:que|proxim[oa]s?|siguientes?|a|al|por|de|del|en|para|y|o|largo|temprano|entrante|santo)"

  private val moment = Regex("^$BEFORE$CORE(?: $JOINED\\b.*)?$")
  /** «El sábado rosario»: with its article, a weekday is a day whatever follows. */
  private val articleDay = Regex("^(?:el|este|los) $WEEKDAY\\b.*$")
  /** A date that also names a town: only «en 25 de Mayo», never «el 25 de mayo». */
  private val datedTown = Regex("^[0-9]{1,2} de $MONTH(?: (?!$JOINED\\b).+)?$")
  private val ending = Regex("^.+ (?:(?:el|la|este|esta|los|las|para|durante|proximo) $CORE|hoy|ahora|manana|pasado(?: manana)?|ayer|anteayer|anoche|" +
    "lunes|martes|miercoles|jueves|viernes|sabado|(?<!santo )domingo|finde|fin de semana)$")
  private val dangling = Regex("^(?:.* )?(?:el|la|los|las|este|esta|por|a|al|de|del|en|para|todo|toda|durante)$")

  /** Whether [words], said after «en» or «para», is or carries a day, a part of it, a holiday or a period. */
  fun isMoment(words: String): Boolean {
    val said = words.replace(",", " ").replace(Regex(" +"), " ").trim()
    if (ending.matches(said) || dangling.matches(said)) return true
    return !datedTown.matches(said) && (moment.matches(said) || articleDay.matches(said))
  }

  /** «Para 25 de mayo» is the date; «en 25 de Mayo», the town. */
  fun isDate(words: String): Boolean = datedTown.matches(words)
}
