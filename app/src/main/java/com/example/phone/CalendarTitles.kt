package com.example.phone

/**
 * Whether an event of the phone's calendar is the one a person names on the panel (1.97.0). «La clase de Juliana» finds
 * «Clase con Juliana»: every significant word asked for has to be in the title, whole, in any order. The Dot does not
 * use it: its orders name an event by its id ([InstinctCalendarActions]). Pure.
 */
internal object CalendarTitles {
  /** Words that only join the others. */
  private val joining = setOf("de", "con", "del", "la", "el", "las", "los")
  private val separators = Regex("[^\\p{L}\\p{N}]+")

  /** [requested] as said, inside the title. */
  fun literal(title: String, requested: String): Boolean {
    val filter = PhoneCommandParser.normalize(requested)
    return filter.isNotBlank() && Regex("(?:^|[^\\p{L}\\p{N}])${Regex.escape(filter)}(?:$|[^\\p{L}\\p{N}])")
      .containsMatchIn(PhoneCommandParser.normalize(title))
  }

  fun matches(title: String, requested: String): Boolean {
    if (literal(title, requested)) return true
    val wanted = words(requested) - joining
    return wanted.isNotEmpty() && words(title).containsAll(wanted)
  }

  private fun words(text: String): Set<String> =
    PhoneCommandParser.normalize(text).split(separators).filterTo(HashSet()) { it.isNotEmpty() }
}
