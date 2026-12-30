package com.example.phone

import java.util.Calendar
import org.json.JSONObject

/**
 * The types [CapabilityCatalog.contractSpecs] adds, turned into the commands Insto already runs. The codec validates the
 * result, so a value out of range is refused exactly as for any other command.
 */
internal object ContractCommands {
  /** Platform actions without parameters. */
  val plainActions = listOf(
    PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON, PlatformAction.DND_ON, PlatformAction.DND_OFF,
    PlatformAction.BATTERY, PlatformAction.CALENDAR_AGENDA, PlatformAction.NOTIFICATION_LIST, PlatformAction.ALARM_SNOOZE,
    PlatformAction.TIMER_DISMISS, PlatformAction.ROUTINE_LIST, PlatformAction.ROUTINE_IMPORT, PlatformAction.DIALER_OPEN,
    PlatformAction.FILES_BROWSE, PlatformAction.RECORDER_OPEN, PlatformAction.ACCESSIBILITY_SETTINGS, PlatformAction.DISPLAY_SETTINGS,
    PlatformAction.CAPTURE_PHOTO, PlatformAction.CAPTURE_VIDEO, PlatformAction.CAPTURE_AUDIO)

  /** One said name or text, and the action that takes it as its argument. */
  private val named = mapOf(
    "call_direct" to ("number" to PlatformAction.CALL_DIRECT), "routine_run" to ("name" to PlatformAction.ROUTINE_RUN),
    "contact_search" to ("name" to PlatformAction.CONTACT_SEARCH), "contact_phones" to ("name" to PlatformAction.CONTACT_PHONES),
    "app_settings" to ("name" to PlatformAction.APP_SETTINGS), "alarm_dismiss" to ("label" to PlatformAction.ALARM_DISMISS),
    "notification_open" to ("name" to PlatformAction.NOTIFICATION_OPEN), "notification_dismiss" to ("name" to PlatformAction.NOTIFICATION_DISMISS),
    "weather_location" to ("operation" to PlatformAction.WEATHER_LOCATION))

  val types: Set<String> = named.keys + setOf("brightness", "message", "message_reply", "reminder", "reminder_when", "reminder_event", "reminder_list",
    "reminder_delete", "note", "notes_read", "list_add", "list_check", "list_remove", "list_read", "list_clear", "lists_show", "weather",
    "route_time", "arrival", "scene", "save_place", "text_share", "file", "file_rename")

  private fun usable(condition: Boolean, message: String) { if (!condition) throw UnusableDatum(message) }

  /** Null when a datum still has to be asked; throws with a message for the person when the datum cannot be. */
  fun build(type: String, o: JSONObject, now: Calendar): PhoneCommand? {
    fun text(name: String): String? = if (o.has(name)) o.getString(name).trim() else null
    fun mode() = text("mode")?.let(TravelMode::valueOf)
    fun items() = o.getJSONArray("items").let { a -> List(a.length()) { NotesBook.clean(a.getString(it), NotesBook.MAX_ITEM_CHARS) } }
    named[type]?.let { (field, action) ->
      val value = text(field)!!
      return PhoneCommand.Platform(action, if (action == PlatformAction.CALL_DIRECT) PhoneNumbers.canonical(value)
        ?: throw UnusableDatum("Ese número no es válido.") else value)
    }
    return when (type) {
      "brightness" -> when (text("operation")) {
        "SET" -> PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = o.getInt("percent"))
        else -> RelativeBrightness.command(up = text("operation") == "UP")
      }
      "message", "message_reply" -> {
        val said = text("contact")!!
        val contact = PhoneNumbers.canonical(said) ?: ExtendedLocalIntents.whatsappRecipient(said)
        usable(contact != null, "No entendí a quién va el mensaje. Decime un contacto o un número.")
        PhoneCommand.Platform(if (type == "message") PlatformAction.MESSAGE_SEND else PlatformAction.MESSAGE_REPLY, contact, content = text("content"))
      }
      "reminder" -> reminder(o, now)
      "reminder_when" -> {
        val order = ReminderOrder.When(clean(text("text")!!), text("condition")!!, o.optBoolean("repeat"), o.optInt("forDays", UserReminderParser.DEFAULT_DAYS))
        usable(StoreCommands.stateDraft(order) != null, UserReminderParser.UNCLEAR)
        PhoneCommand.Reminder(order)
      }
      "reminder_event" -> PhoneCommand.Reminder(ReminderOrder.Event(text("text")?.let(::clean).orEmpty(), text("event")!!.take(EventAnchor.MAX_TITLE),
        text("kind") == "END", o.optInt("minutes").let { if (text("operation") == "AFTER") it else -it }, text("date")?.let { ContractDates.date(it).toString() }))
      "reminder_list" -> PhoneCommand.Reminder(ReminderOrder.Show)
      "reminder_delete" -> PhoneCommand.Reminder(ReminderOrder.Delete(text("query")!!))
      "note" -> PhoneCommand.Notes(NotesCommand.AddNote(NotesBook.cleanSpoken(text("text")!!)))
      "notes_read" -> PhoneCommand.Notes(NotesCommand.ReadNotes)
      "lists_show" -> PhoneCommand.Notes(NotesCommand.Lists)
      "list_add" -> PhoneCommand.Notes(NotesCommand.Add(text("list"), items()))
      "list_check" -> PhoneCommand.Notes(NotesCommand.Check(text("list"), items()))
      "list_remove" -> PhoneCommand.Notes(NotesCommand.Remove(text("list"), items()))
      "list_read" -> PhoneCommand.Notes(NotesCommand.Read(text("list")))
      "list_clear" -> PhoneCommand.Notes(NotesCommand.Clear(text("list")))
      "weather" -> {
        val place = text("place")?.lowercase(java.util.Locale.ROOT)
        usable(place == null || WeatherIntentParser.validPlace(PhoneCommandParser.normalize(place)) || WeatherIntentParser.validPlace(place),
          "No reconozco ese lugar para el clima. Decime la localidad y la provincia.")
        val said = place?.takeIf(WeatherIntentParser::validPlace) ?: place?.let(PhoneCommandParser::normalize)
        when (text("query")) {
          "NOW" -> PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, content = said)
          "FEELS_LIKE" -> PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParser.FEELS_LIKE, content = said)
          "RAIN" -> PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, content = said)
          "TODAY" -> WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY, said)
          "TOMORROW" -> WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW, said)
          "WEEKEND" -> WeatherIntentParser.forecastCommand(com.example.phone.weather.ForecastDay.WEEKEND.argument, said)
          else -> {
            val date = ContractDates.date(text("date")!!)
            val day = WeatherDays.at((now.clone() as Calendar).apply { set(date.year, date.monthValue - 1, date.dayOfMonth) }, now)
            WeatherIntentParser.forecastCommand((day as? WeatherDays.Day.At ?: throw UnusableDatum(WeatherDays.TOO_FAR)).argument, said)
          }
        }
      }
      "route_time" -> PhoneCommand.Route(text("destination")!!, mode())
      "arrival" -> PhoneCommand.Arrival(text("contact")!!, text("destination"), mode())
      "scene" -> PhoneCommand.Scene(text("name")!!, if (o.optBoolean("end")) 0 else o.optInt("seconds"), o.optBoolean("end"))
      "save_place" -> PhoneCommand.SavePlace(text("alias")!!, text("address")!!)
      "text_share" -> PhoneCommand.Platform(PlatformAction.TEXT_SHARE, content = text("text"))
      "file" -> PhoneCommand.Platform(PlatformAction.valueOf("FILE_" + text("operation")), text("name"))
      "file_rename" -> PhoneCommand.Platform(PlatformAction.FILE_RENAME, text("name"), content = text("newName"))
      else -> error("Tipo no admitido")
    }
  }

  private fun clean(text: String) = NotesBook.clean(text, UserReminderParser.MAX_TEXT)

  /** Without a day, the next time the clock shows that hour; the card says which day it is. */
  private fun reminder(o: JSONObject, now: Calendar): PhoneCommand? {
    val read = ReminderRhythm.clocks(spokenHours(o))
    if (ClockTime.Invalid in read) throw UnusableDatum("La hora del recordatorio no es válida. Usá, por ejemplo, 17:30.")
    if (ClockTime.Ambiguous in read) return null
    val hours = read.filterIsInstance<ClockTime.Exact>().distinct()
    val days = o.optJSONArray("days")?.let { a -> List(a.length()) { a.getInt(it) } }.orEmpty().distinct()
    val monthDay = if (o.has("monthDay")) o.getInt("monthDay") else null
    usable(monthDay == null || days.isEmpty(), "Un recordatorio se repite por día del mes o por días de la semana, no las dos cosas. No guardé nada.")
    val text = clean(o.getString("text"))
    val date = if (o.has("date")) ContractDates.date(o.getString("date")) else null
    val times = hours.takeIf { it.size > 1 }?.map { it.canonical() }.orEmpty()
    // The day of the first notice is only kept for several hours a day («desde las 8 de la noche»): see [StoreCommands.timeDraft].
    if (days.isNotEmpty() || monthDay != null) return PhoneCommand.Reminder(ReminderOrder.At(text, date?.toString().takeIf { times.isNotEmpty() && monthDay == null },
      hours.first().hour, hours.first().minute, days, monthDay, times))
    val zone = now.timeZone.toZoneId()
    val today = java.time.Instant.ofEpochMilli(now.timeInMillis).atZone(zone).toLocalDate()
    fun instant(on: java.time.LocalDate, time: ClockTime.Exact) = on.atTime(time.hour, time.minute).atZone(zone).toInstant().toEpochMilli()
    val all = hours.map { time -> (date ?: if (instant(today, time) > now.timeInMillis) today else today.plusDays(1)) to time }.sortedBy { (on, time) -> instant(on, time) }
    usable(all.all { (on, time) -> instant(on, time) > now.timeInMillis }, "Ese horario ya pasó. Indicá una fecha y hora futuras para el recordatorio.")
    return all.first().let { (on, time) -> PhoneCommand.Reminder(ReminderOrder.At(text, on.toString(), time.hour, time.minute, times = if (times.isEmpty()) times else all.map { it.second.canonical() })) }
  }

  /** All the hours of a reminder as they were said, the first one first. */
  fun spokenHours(o: JSONObject): List<String> = listOf(o.getString("time")).plus(o.optJSONArray("times")?.let { a -> List(a.length()) { a.getString(it) } }.orEmpty()).map(ClockTime::reply)
}

/** A datum that was understood but cannot be used (a date that does not exist or already passed): [message] is for the person. */
internal class UnusableDatum(message: String) : IllegalArgumentException(message)

/** The contract writes every date as yyyy-MM-dd; the calendar draft takes dd/MM/yyyy. */
internal object ContractDates {
  fun date(iso: String): java.time.LocalDate = runCatching { java.time.LocalDate.parse(iso) }.getOrNull()
    ?: throw UnusableDatum("Esa fecha no existe. Decime el día y el mes.")
  fun forCalendar(iso: String): String = date(iso).let { "%02d/%02d/%04d".format(java.util.Locale.ROOT, it.dayOfMonth, it.monthValue, it.year) }
}
