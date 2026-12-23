package com.example.phone

import java.util.Calendar

/**
 * «Anotá pan y recordame mañana a las 9 de la mañana comprarlo» (1.97.0): a note and a reminder in one request. Each
 * part is read by its own grammar ([NotesCommandParser]; [TimedNoticeParser], [UserReminderParser] and
 * [TimeReminderParser]). When one is not understood nothing is saved, not even the other. What follows «anotá…:» is
 * literal and never read here. Pure.
 */
internal sealed interface NoteWithReminder {
  /** The note to save and the reminder to confirm. */
  data class Both(val note: NotesCommand, val reminder: ReminderDraft) : NoteWithReminder
  /** «… recordame en 10 minutos …» is one of Insto's timers, as always. */
  data class WithTimer(val note: NotesCommand, val timer: PhoneCommand.Timer) : NoteWithReminder
  data class Unclear(val message: String) : NoteWithReminder

  companion object {
    private val join = Regex("(?:[ ,]+y (?:despues |tambien |ademas )?|, ?)(?=(?:recordame|acordame|hace(?:me)? (?:acordar|recordar)(?:me)?)(?![a-z0-9]))")
    private val quoted = Regex("\"[^\"]*\"|“[^”]*”|«[^»]*»")
    private val order = Regex("^(?:anota|anotame|agrega|agregame|suma|sumame) ")

    fun parse(text: String, now: () -> Calendar = { Calendar.getInstance() }): NoteWithReminder? {
      if ('?' in text || '¿' in text) return null
      val source = text.trim()
      // What is quoted is literal: it keeps its place, not its words.
      val folded = quoted.replace(CompoundRequestParser.fold(source)) { "\"".repeat(it.value.length) }
      val between = join.findAll(folded).toList().singleOrNull() ?: return null
      val said = source.substring(0, between.range.first).trim()
      if (':' in said || !order.containsMatchIn(NotesCommandParser.normalized(said))) return null
      val note = NotesCommandParser.parse(said)?.takeIf { it is NotesCommand.Add || it is NotesCommand.AddNote }
        ?: return Unclear("No entendí qué anotar. No guardé nada; pedime la nota y el recordatorio por separado.")
      val rest = source.substring(between.range.last + 1)
      TimedNoticeParser.parse(FoldedRequest.of(rest))?.let { return WithTimer(note, it) }
      when (val state = UserReminderParser.parse(rest)) {
        is UserReminderRequest.Create -> return Both(note, state.draft)
        is UserReminderRequest.Unclear -> return Unclear("${state.message} $NOTHING")
        else -> Unit
      }
      return when (val timed = TimeReminderParser(now).parse(rest)) {
        is TimeReminderRequest.Create -> Both(note, timed.draft)
        is TimeReminderRequest.Ask -> Unclear("Al recordatorio le falta un dato: ${timed.question.prompt} $NOTHING")
        is TimeReminderRequest.Unclear -> Unclear("${timed.message} $NOTHING")
        else -> Unclear("No entendí el recordatorio. $NOTHING")
      }
    }

    private const val NOTHING = "Tampoco anoté nada: repetí el pedido completo."
  }
}
