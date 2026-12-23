package com.example.phone

/**
 * The review of a plan of several phone steps before the person confirms it (docs/INTERPRETACION-HIBRIDA.md, «Planes»):
 * deterministic and always on. A plan must not promise something for later that no step can schedule («apagá el wifi y
 * prendé la linterna en diez minutos» would run both now), and must not undo, in a later step, what an earlier one did
 * (it would leave the phone as it was while saying it did two things). It never adds a step, executes anything or
 * relaxes a confirmation.
 */
internal object PlanReview {
  const val DEFERRED = "Todavía no puedo dejar pasos programados para más tarde. Decime qué hago ahora, o pedí una " +
    "alarma o un temporizador."
  const val UNDONE = "Un paso deshace lo que hace otro. ¿Qué querés que quede?"

  /** «en diez minutos», «dentro de una hora», «más tarde», «mañana», «esta noche», «a las 8». */
  private val deferred = Regex("\\b(?:(?:dentro de|en) (?:un|una|media|un par de|unos|unas|\\d+|dos|tres|cuatro|" +
    "cinco|diez|quince|veinte|treinta|cuarenta) ?(?:segundos?|minutos?|horas?)|mas tarde|en un rato|manana|esta noche|" +
    "a la noche|a las \\d{1,2})\\b")

  /** The steps that schedule or carry their own time: with one of them, a time word is theirs. */
  private fun schedules(command: PhoneCommand): Boolean = command is PhoneCommand.Alarm ||
    command is PhoneCommand.Timer || command is PhoneCommand.TimerControl || command is PhoneCommand.CalendarEvent ||
    command is PhoneCommand.TemporaryMode || command is PhoneCommand.Arrival || command is PhoneCommand.Scene ||
    command is PhoneCommand.Reminder || command is PhoneCommand.Notes

  /** What makes the plan contrary to the request, as a question for the person, or null. */
  fun problem(text: String, commands: List<PhoneCommand>): String? {
    if (commands.size < 2) return null
    val folded = PhoneCommandParser.normalize(RequestSafetyPolicy.withoutQuotedText(text))
    if (deferred.containsMatchIn(folded) && commands.none(::schedules)) return DEFERRED
    val torches = commands.filterIsInstance<PhoneCommand.Torch>()
    if (torches.map { it.enabled }.distinct().size > 1) return UNDONE
    return null
  }
}
