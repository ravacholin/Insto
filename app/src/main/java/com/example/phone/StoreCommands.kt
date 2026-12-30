package com.example.phone

import android.content.Context
import java.time.LocalDate
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject

/** What an order about the person's reminders asks: the words said, never a stored reminder ([PhoneCommand.Reminder]). */
sealed interface ReminderOrder {
  /**
   * At a time. [date] is ISO and null only when it repeats: on [days] (1 is Sunday) or, 1.114.0, on [monthDay] of every
   * month (31 is the last day). [times] are all its hours («08:00»), in the order they were said, when it has several.
   */
  data class At(val text: String, val date: String?, val hour: Int, val minute: Int, val days: List<Int> = emptyList(),
    val monthDay: Int? = null, val times: List<String> = emptyList()) : ReminderOrder {
    val repeats: Boolean get() = days.isNotEmpty() || monthDay != null
  }
  /** By place or state: [condition] as [UserReminderParser.condition] reads it («llegue a casa»). */
  data class When(val text: String, val condition: String, val repeat: Boolean = false, val forDays: Int = UserReminderParser.DEFAULT_DAYS) : ReminderOrder
  /** 1.106.0: on an event of the calendar named by the person: [minutes] from its beginning or, [fromEnd], its end; negative before. */
  data class Event(val text: String, val event: String, val fromEnd: Boolean = false, val minutes: Int = 0, val date: String? = null) : ReminderOrder
  data object Show : ReminderOrder
  data class Delete(val query: String) : ReminderOrder
}

/**
 * Notes and reminders as commands: their stored form, their line in a plan and how a plan runs them, on the stores the
 * panel already uses ([NotesStore], [TimeReminders], [UserReminders]). On their own they keep the panel's own cards.
 */
internal object StoreCommands {
  fun encode(command: PhoneCommand.Notes): JSONObject {
    fun o(op: String, list: String? = null, items: List<String>? = null, text: String? = null) = JSONObject().put("type", "notes")
      .put("operation", op).apply {
        list?.let { put("list", it) }; items?.let { put("items", JSONArray(it)) }; text?.let { put("text", it) }
      }
    return when (val c = command.command) {
      is NotesCommand.Add -> o("add", c.list, c.items)
      is NotesCommand.Check -> o("check", c.list, c.items)
      is NotesCommand.Remove -> o("remove", c.list, c.items)
      is NotesCommand.Read -> o("read", c.list)
      is NotesCommand.Clear -> o("clear", c.list)
      is NotesCommand.AddNote -> o("note", text = c.text)
      NotesCommand.Lists -> o("lists")
      NotesCommand.ReadNotes -> o("read_notes")
    }
  }

  fun encode(command: PhoneCommand.Reminder): JSONObject = JSONObject().put("type", "reminder").apply {
    when (val c = command.order) {
      is ReminderOrder.At -> { put("operation", "at"); put("text", c.text); c.date?.let { put("date", it) }
        put("hour", c.hour); put("minute", c.minute); if (c.days.isNotEmpty()) put("days", JSONArray(c.days))
        c.monthDay?.let { put("monthDay", it) }; if (c.times.isNotEmpty()) put("times", JSONArray(c.times)) }
      is ReminderOrder.When -> { put("operation", "when"); put("text", c.text); put("condition", c.condition)
        put("repeat", c.repeat); put("forDays", c.forDays) }
      is ReminderOrder.Event -> { put("operation", "event"); put("text", c.text); put("event", c.event); put("fromEnd", c.fromEnd)
        put("minutes", c.minutes); c.date?.let { put("date", it) } }
      ReminderOrder.Show -> put("operation", "show")
      is ReminderOrder.Delete -> { put("operation", "delete"); put("query", c.query) }
    }
  }

  fun decodeNotes(o: JSONObject): PhoneCommand.Notes {
    only(o, "operation", "list", "items", "text")
    val list = if (o.has("list")) text(o, "list", 60).also { require(NotesLists.keyOf(it).isNotBlank()) } else null
    fun items(): List<String> = o.getJSONArray("items").let { a ->
      require(a.length() in 1..20)
      List(a.length()) { i -> (a.get(i) as String).also { require(it.isNotBlank() && it.length <= NotesBook.MAX_ITEM_CHARS) } }
    }
    return PhoneCommand.Notes(when (o.getString("operation")) {
      "add" -> NotesCommand.Add(list, items())
      "check" -> NotesCommand.Check(list, items())
      "remove" -> NotesCommand.Remove(list, items())
      "read" -> NotesCommand.Read(list)
      "clear" -> NotesCommand.Clear(list)
      "note" -> NotesCommand.AddNote(text(o, "text", NotesBook.MAX_NOTE_CHARS))
      "lists" -> NotesCommand.Lists
      "read_notes" -> NotesCommand.ReadNotes
      else -> throw IllegalArgumentException("Operación no admitida")
    })
  }

  fun decodeReminder(o: JSONObject): PhoneCommand.Reminder {
    only(o, "operation", "text", "date", "hour", "minute", "days", "condition", "repeat", "forDays", "query", "event", "fromEnd", "minutes", "monthDay", "times")
    return PhoneCommand.Reminder(when (o.getString("operation")) {
      "at" -> {
        val days = o.optJSONArray("days")?.let { a -> List(a.length()) { a.getInt(it) } }.orEmpty().distinct()
        require(days.all { it in 1..7 })
        val date = if (o.has("date")) LocalDate.parse(o.getString("date")).toString() else null
        val monthDay = if (o.has("monthDay")) o.getInt("monthDay").also { require(it in 1..31 && days.isEmpty()) } else null
        require(date != null || days.isNotEmpty() || monthDay != null)
        val hour = o.getInt("hour"); val minute = o.getInt("minute")
        require(hour in 0..23 && minute in 0..59)
        val times = o.optJSONArray("times")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()
        require(times.isEmpty() || times.size in 2..24 && times.toSet().size == times.size && ClockTime.Exact(hour, minute).canonical() in times &&
          times.all { (ClockTime.parse(it) as? ClockTime.Exact)?.canonical() == it })
        ReminderOrder.At(text(o, "text", UserReminderParser.MAX_TEXT), date, hour, minute, days, monthDay, times)
      }
      "when" -> ReminderOrder.When(text(o, "text", UserReminderParser.MAX_TEXT), text(o, "condition", 200), o.optBoolean("repeat"),
        o.optInt("forDays", UserReminderParser.DEFAULT_DAYS).also { require(it in 1..ContextRuleSpec.MAX_DAYS) }).also { requireNotNull(stateDraft(it)) }
      "event" -> ReminderOrder.Event(o.getString("text").also { require(it.length <= UserReminderParser.MAX_TEXT) }, text(o, "event", EventAnchor.MAX_TITLE),
        o.getBoolean("fromEnd"), o.getInt("minutes").also { require(it in -EventAnchor.MAX_MINUTES..EventAnchor.MAX_MINUTES) },
        if (o.has("date")) LocalDate.parse(o.getString("date")).toString() else null)
      "show" -> ReminderOrder.Show
      "delete" -> ReminderOrder.Delete(text(o, "query", UserReminderParser.MAX_TEXT))
      else -> throw IllegalArgumentException("Operación no admitida")
    })
  }

  private fun only(o: JSONObject, vararg names: String) =
    require(o.keys().asSequence().all { it == "type" || it in names }) { "Campos no admitidos" }

  private fun text(o: JSONObject, name: String, max: Int): String =
    (o.get(name) as String).also { require(it.isNotBlank() && it.length <= max) { "Texto inválido: $name" } }

  private fun hours(order: ReminderOrder.At): List<ClockTime.Exact> =
    order.times.map { ClockTime.parse(it) as ClockTime.Exact }.ifEmpty { listOf(ClockTime.Exact(order.hour, order.minute)) }

  /** The reminder at a time as the card and the store take it. */
  fun timeDraft(order: ReminderOrder.At, now: Calendar): TimeReminderDraft {
    val time = ClockTime.Exact(order.hour, order.minute)
    val hours = hours(order)
    if (!order.repeats) return TimeReminderDraft(order.text, LocalDate.parse(order.date), time, times = hours.takeIf { it.size > 1 }.orEmpty())
    val draft = ReminderRhythm.repeating(order.text, hours, order.days.toSet(), order.monthDay, now.timeInMillis, now.timeZone.toZoneId())
    // «Desde las 8 de la noche»: the first one was said.
    val first = order.date?.let(LocalDate::parse)?.let { draft.copy(date = it, time = time) }
    return first?.takeIf { it.reminders { "" }.single().instant(now.timeZone.toZoneId()) > now.timeInMillis } ?: draft
  }

  /** The reminder by state, or null when Insto does not know its condition. */
  fun stateDraft(order: ReminderOrder.When): UserReminderDraft? {
    val said = PhoneCommandParser.normalizeForClock(order.condition).trimEnd('.').removePrefix("cuando ").removePrefix("cada vez que ")
    val conditions = said.split(" y ").takeIf { it.size in 1..3 }?.map { UserReminderParser.condition(it.trim()) ?: return null } ?: return null
    if (conditions.distinctBy { it.signal }.size != conditions.size) return null
    return UserReminderDraft(order.text, conditions, order.repeat, order.forDays).takeIf { it.spec() != null }
  }

  /** The list [command] names, if any. */
  fun list(command: NotesCommand): String? = when (command) {
    is NotesCommand.Add -> command.list
    is NotesCommand.Check -> command.list
    is NotesCommand.Remove -> command.list
    is NotesCommand.Read -> command.list
    is NotesCommand.Clear -> command.list
    else -> null
  }

  /** The words of the person [command] carries. */
  fun texts(command: PhoneCommand): List<String> = when (command) {
    is PhoneCommand.Notes -> when (val c = command.command) {
      is NotesCommand.Add -> c.items + listOfNotNull(c.list)
      is NotesCommand.Check -> c.items + listOfNotNull(c.list)
      is NotesCommand.Remove -> c.items + listOfNotNull(c.list)
      is NotesCommand.Read -> listOfNotNull(c.list)
      is NotesCommand.Clear -> listOfNotNull(c.list)
      is NotesCommand.AddNote -> listOf(c.text)
      NotesCommand.Lists, NotesCommand.ReadNotes -> emptyList()
    }
    is PhoneCommand.Reminder -> when (val c = command.order) {
      is ReminderOrder.At -> listOf(c.text)
      is ReminderOrder.When -> listOf(c.text, c.condition)
      is ReminderOrder.Event -> listOf(c.text, c.event).filter(String::isNotEmpty)
      is ReminderOrder.Delete -> listOf(c.query)
      ReminderOrder.Show -> emptyList()
    }
    else -> emptyList()
  }

  fun summary(command: PhoneCommand.Notes): String {
    fun where(list: String?) = if (list == null) "la lista" else NotesLists.phrase(NotesLists.displayOf(list))
    return when (val c = command.command) {
      is NotesCommand.Add -> "Agregar ${NotesSpeech.enumerate(c.items)} a ${where(c.list)}"
      is NotesCommand.Check -> "Tachar ${NotesSpeech.enumerate(c.items)}"
      is NotesCommand.Remove -> "Sacar ${NotesSpeech.enumerate(c.items)} de ${where(c.list)}"
      is NotesCommand.Read -> "Leer ${where(c.list)}"
      is NotesCommand.Clear -> "Vaciar ${where(c.list)}"
      is NotesCommand.AddNote -> "Anotar: ${c.text}"
      NotesCommand.Lists -> "Mostrar tus listas"
      NotesCommand.ReadNotes -> "Leer tus notas"
    }
  }

  fun summary(command: PhoneCommand.Reminder): String = when (val c = command.order) {
    is ReminderOrder.At -> "Recordatorio: ${c.text} · " + if (c.monthDay != null || c.repeats && c.times.isNotEmpty()) TimeReminderText.rule(c.days.toSet(), c.monthDay, hours(c))
      else (if (c.days.isNotEmpty()) TimeReminderText.repetition(c.days.toSet())
        else LocalDate.parse(c.date).let { "%d/%d/%d".format(java.util.Locale.ROOT, it.dayOfMonth, it.monthValue, it.year) }) + " " +
        if (c.times.isEmpty()) "a las ${ClockTime.Exact(c.hour, c.minute).canonical()}" else TimeReminderText.hours(hours(c))
    is ReminderOrder.When -> "Recordatorio: ${c.text} · ${if (c.repeat) "cada vez que" else "la próxima vez que"} " +
      (stateDraft(c)?.let { UserReminderParser.describe(it.conditions) } ?: c.condition)
    is ReminderOrder.Event -> "Recordatorio: ${c.text.ifEmpty { c.event }} · " + EventReminders.describe(EventAnchor(0, 0, 0, 0, c.event, fromEnd = c.fromEnd, minutes = c.minutes))
    ReminderOrder.Show -> "Mostrar tus recordatorios"
    is ReminderOrder.Delete -> "Borrar el recordatorio de ${c.query}"
  }

  /** A step of a confirmed plan. Off the main thread, like every step's execution. */
  fun execute(context: Context, command: PhoneCommand.Notes): PhoneActionResult {
    val store = NotesStore.of(context)
    val now = System.currentTimeMillis()
    val c = command.command
    fun place(book: NotesBook, said: String?): Pair<String, String> {
      val key = if (said == null) book.currentListKey() else NotesLists.keyOf(said)
      return key to (book.list(key)?.name ?: if (said == null) NotesLists.DEFAULT_NAME else NotesLists.displayOf(said))
    }
    val said = when (c) {
      is NotesCommand.Add -> c.list; is NotesCommand.Check -> c.list; is NotesCommand.Remove -> c.list
      is NotesCommand.Read -> c.list; is NotesCommand.Clear -> c.list; else -> null
    }
    val read = store.read()
    when (c) {
      is NotesCommand.Read -> return place(read, said).let { (key, name) -> PhoneActionResult(NotesSpeech.list(read.list(key), name)) }
      NotesCommand.Lists -> return PhoneActionResult(NotesSpeech.lists(read))
      NotesCommand.ReadNotes -> return PhoneActionResult(NotesSpeech.notes(read.notes))
      else -> Unit
    }
    var name = ""
    val (_, change) = store.update { book ->
      val (key, shown) = place(book, said)
      name = shown
      book.apply(c, key, shown, now).let { it.book to it }
    }
    if (!change.full) LocalCounters.add(LocalCounters.Key.NOTES_CHANGED)
    return result(c, change, name)
  }

  /** What a step says it did: refused when nothing was done. */
  internal fun result(c: NotesCommand, change: NotesBook.Change, name: String): PhoneActionResult {
    val nothing = change.full || change.done.isEmpty() && (c is NotesCommand.Check || c is NotesCommand.Remove || c is NotesCommand.Add && change.skipped.isEmpty())
    return PhoneActionResult(NotesSpeech.change(c, change, change.list?.let { change.book.list(it)?.name } ?: name),
      outcome = if (nothing) PhoneActionOutcome.REJECTED else PhoneActionOutcome.COMPLETED)
  }

  fun execute(context: Context, command: PhoneCommand.Reminder): PhoneActionResult {
    val app = context.applicationContext
    val failure = when (val c = command.order) {
      is ReminderOrder.At -> TimeReminders.save(app, timeDraft(c, Calendar.getInstance()))
      is ReminderOrder.When -> stateDraft(c)?.let { UserReminders.save(app, it) } ?: if (stateDraft(c) == null) UserReminderParser.UNCLEAR else null
      // Its card shows the event and the exact hour before anything is saved; a plan cannot.
      is ReminderOrder.Event -> EventReminders.ALONE
      ReminderOrder.Show -> return PhoneActionResult(UserReminders.list(app))
      is ReminderOrder.Delete -> return UserReminders.delete(app, c.query).let { said ->
        PhoneActionResult(said, outcome = if (said.startsWith("Borré")) PhoneActionOutcome.COMPLETED else PhoneActionOutcome.REJECTED) }
    }
    return if (failure == null) PhoneActionResult("Guardé el recordatorio.") else PhoneActionResult(failure, outcome = PhoneActionOutcome.REJECTED)
  }
}
