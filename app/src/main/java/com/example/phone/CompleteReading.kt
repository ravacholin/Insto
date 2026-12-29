package com.example.phone

import java.util.Calendar

/**
 * The one definition of a complete local reading (docs/INTERPRETACION-HIBRIDA.md, «Lectura completa»): a single order or
 * query, with all its data, and no word that means something left unused. Only such a reading ends a request on the phone
 * without a model. A free text (a list's name, a note, a title, a label, a message, a reminder) that holds another
 * order or the second half of a list of requests is not complete, nor is a name that swallowed a time.
 *
 * It judges what a grammar already read; it never reads anything itself nor fixes a phrase. In doubt, not complete.
 */
internal object CompleteReading {
  /** Whether [command] is all of what [text] asks. */
  fun of(text: String, command: PhoneCommand, now: Calendar): Boolean =
    CompoundRequestParser.split(text) == null && single(text, command, now)

  private fun single(text: String, command: PhoneCommand, now: Calendar): Boolean {
    if (RequestSafetyPolicy.refusal(text) != null) return false
    if (SemanticCommandGuard.check(text, listOf(command), now) != SemanticCommandGuard.Verdict.Accepted) return false
    return !hides(command) && !movesBack(command)
  }

  /** «Mové la clase del martes al miércoles», said on a Wednesday: a move to a day before the event's own is doubtful. */
  internal fun movesBack(command: PhoneCommand): Boolean = command is PhoneCommand.Platform && command.action == PlatformAction.CALENDAR_UPDATE &&
    runCatching { org.json.JSONObject(command.content!!).let { it.has("from") && it.has("newDate") && it.getString("newDate") < it.getString("from") } }.getOrDefault(false)

  /** Whether a text or a name of [command] swallowed another part of the request. */
  fun hides(command: PhoneCommand): Boolean = written(command).any { hidesAnotherPart(it) || namesAnotherThing(it) } ||
    names(command).any(::holdsMoment) || single(command).any(::joins)

  /** Whether a free [text] read by one of the panel's own grammars is only that text. */
  fun text(text: String): Boolean = !hidesAnotherPart(text)

  /**
   * A chain the phone reads: complete only when each part is. A part only a learned phrase reads is the person's own
   * reading; whether it takes part in the chain is [CompoundRequestParser]'s decision.
   */
  fun chain(text: String, now: Calendar): Boolean {
    val parts = CompoundRequestParser.split(text) ?: return false
    return parts.all { part ->
      when (val route = PhoneCommandParser { now.clone() as Calendar }.parse(part)) {
        is PhoneRoute.Local -> single(part, route.command, now)
        else -> NotesCommandParser.parse(part)?.let(::notes) ?: (route == PhoneRoute.Instinct)
      }
    }
  }

  fun notes(command: NotesCommand): Boolean = when (command) {
    is NotesCommand.Add -> list(command.list) && command.items.all(::item)
    is NotesCommand.Check -> list(command.list) && command.items.all(::item)
    is NotesCommand.Remove -> list(command.list) && command.items.all(::item)
    is NotesCommand.Read -> list(command.list)
    is NotesCommand.Clear -> list(command.list)
    is NotesCommand.AddNote -> !hidesAnotherPart(command.text)
    NotesCommand.Lists, NotesCommand.ReadNotes -> true
  }

  fun reminder(draft: ReminderDraft): Boolean = !hidesAnotherPart(draft.text) && !holdsMoment(draft.text)

  private fun list(name: String?) = name == null || !joins(name) && !holdsMoment(name)
  /** The connectors are already gone from an item: one that starts as an order is another request. */
  private fun item(text: String) = !hidesAnotherPart(text) && !holdsMoment(text) && !anotherPart(CompoundRequestParser.fold(text))

  /** The texts and names of [command], as the person said them. */
  private fun written(command: PhoneCommand): List<String> = names(command) + when (command) {
    is PhoneCommand.Platform -> if (InstinctCapabilities.isOmniremote(command)) emptyList() else listOfNotNull(command.content.takeUnless { command.action in CalendarSelection.actions })
    is PhoneCommand.CalendarEvent -> listOfNotNull(command.title, command.description)
    is PhoneCommand.YouTubeSearch -> listOf(command.query)
    is PhoneCommand.SpotifySearch -> listOf(command.query)
    is PhoneCommand.MusicSearch -> listOf(command.query)
    is PhoneCommand.MapSearch -> listOf(command.query)
    is PhoneCommand.Reminder -> when (val order = command.order) {
      is ReminderOrder.At -> listOf(order.text); is ReminderOrder.When -> listOf(order.text); is ReminderOrder.Event -> listOf(order.text, order.event); else -> emptyList()
    }
    else -> emptyList()
  }

  /** The texts that are only a name: a time inside one was a datum of the request. */
  private fun names(command: PhoneCommand): List<String> = when (command) {
    is PhoneCommand.Timer -> listOf(command.label)
    is PhoneCommand.Alarm -> listOf(command.label)
    is PhoneCommand.OpenApp -> listOf(command.name)
    is PhoneCommand.Dial -> listOf(command.target)
    is PhoneCommand.Navigate -> listOf(command.destination)
    is PhoneCommand.Route -> listOf(command.destination)
    is PhoneCommand.Arrival -> listOfNotNull(command.contact, command.destination)
    is PhoneCommand.Scene -> listOf(command.name)
    is PhoneCommand.Platform -> if (command.action in named) listOfNotNull(command.argument) else emptyList()
    else -> emptyList()
  }.filter(String::isNotBlank)

  /** The names of one thing: «súper y necesito luz» may be two requests, whatever the second one says. Not a corner («Corrientes y Callao»). */
  private fun single(command: PhoneCommand): List<String> = when (command) {
    is PhoneCommand.Timer -> listOf(command.label)
    is PhoneCommand.Alarm -> listOf(command.label)
    is PhoneCommand.OpenApp -> listOf(command.name)
    is PhoneCommand.Dial -> listOf(command.target)
    is PhoneCommand.Scene -> listOf(command.name)
    is PhoneCommand.Notes -> StoreCommands.list(command.command)?.let(::listOf).orEmpty()
    else -> emptyList()
  }

  private fun joins(name: String) = joint.containsMatchIn(CompoundRequestParser.fold(name))

  private val named = setOf(PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.ROUTINE_RUN,
    PlatformAction.CONTACT_SEARCH, PlatformAction.CONTACT_PHONES, PlatformAction.APP_SETTINGS)

  private val joint = Regex("\\s*[,;.]\\s+(?:(?:y|e)\\s+)?(?:(?:despues|luego|tambien|ademas)\\s+)?|\\s+(?:y|e)\\s+(?:(?:despues|luego|tambien|ademas)\\s+)?|\\s+(?:despues|luego|ademas)\\s+")
  /** What starts the second half of a list of requests: «otro de 20», «en 20 que saque», «a las 9 la otra». */
  private val secondHalf = Regex("^(?:(?:el |la )?otr[oa]s?\\b|(?:en|dentro de) (?:un|una|[0-9]+|${CommandDuration.PATTERN})\\b|a las? [a-z0-9]+|" +
    "(?:me )?(?:record|acord|avis|hac)[a-z]*\\b|que (?:me |le |les )?(?:record|avis)[a-z]*\\b)")

  /** An event titled «un recordatorio para pagar…»: what the person asked for ended up as the words of something else. */
  private val thing = Regex("^(?:(?:un|una|el|la|mi|otro|otra) )?(?:recordatorio|alarma|temporizador|timer|cronometro|nota|lista|mensaje|evento)\\b")
  private fun namesAnotherThing(text: String) = thing.containsMatchIn(CompoundRequestParser.fold(text))

  private fun hidesAnotherPart(text: String): Boolean =
    CompoundRequestParser.fold(text).split(joint).drop(1).any(::anotherPart)

  private fun anotherPart(part: String): Boolean = part.trim().let {
    it.isNotEmpty() && (secondHalf.containsMatchIn(it) || CompoundRequestParser.startsOrder(it) || RequestSafetyPolicy.startsAction(it))
  }

  private fun holdsMoment(text: String): Boolean = PhoneCommandParser.normalizeForClock(text).let { said ->
    SemanticCommandGuard.durations(said).isNotEmpty() || SemanticCommandGuard.times(said).isNotEmpty() || SemanticCommandGuard.days(said).isNotEmpty()
  }
}
