package com.example.phone

import java.util.Calendar
import org.json.JSONObject

/**
 * Which actions an answer card offers, from the data it shows. Pure and deterministic: no AI, no lookups, and only
 * commands the panel already runs (weather and agenda queries, opening the calendar, preparing an event in the calendar
 * app, Omniremote's own capabilities). Never more than [MAX] on a card.
 */
object InfoActions {
  const val MAX = 3

  /**
   * The weather card of [asked]: refresh the same query from the source, switch between temperature and rain, or
   * between today's and tomorrow's forecast.
   */
  fun weather(asked: PhoneCommand.Platform): List<InfoAction> = when (asked.action) {
    PlatformAction.WEATHER_TEMPERATURE -> listOf(
      InfoAction.Run("Actualizar", asked, refreshWeather = true),
      InfoAction.Run("¿Llueve?", PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, content = asked.content)),
    )
    // 1.50.0: the classic rain card offers the hour-by-hour table; the hourly and warning cards keep it short.
    PlatformAction.WEATHER_RAIN -> listOfNotNull(
      InfoAction.Run("Actualizar", asked, refreshWeather = true),
      InfoAction.Run("Por hora", asked.copy(argument = "hourly")).takeIf { asked.argument == null },
      InfoAction.Run("Temperatura", PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, content = asked.content))
        .takeIf { asked.argument != "alerts" && asked.argument != "storms" },
    )
    // The other day first, for the same place, then the same forecast from the source again.
    PlatformAction.WEATHER_FORECAST -> listOf(
      if (asked.argument == WeatherIntentParser.TOMORROW) InfoAction.Run("Hoy", asked.copy(argument = WeatherIntentParser.TODAY))
      else InfoAction.Run("Mañana", asked.copy(argument = WeatherIntentParser.TOMORROW)),
      InfoAction.Run("Actualizar", asked, refreshWeather = true),
    )
    else -> emptyList()
  }

  /** The launcher name of the SMN's own app («SMN: Tiempo y Pronóstico»), matched like «abrí SMN». */
  const val SMN_APP = "SMN"

  /**
   * Touching the datum of a weather card hands it to the SMN app installed on the phone, through the same local
   * «abrí la app» order (its lock and not-installed checks apply). Null for anything that is not weather.
   */
  fun weatherApp(asked: PhoneCommand.Platform): InfoAction? = when (asked.action) {
    PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST ->
      InfoAction.Run("Abrir la app del SMN", PhoneCommand.OpenApp(SMN_APP))
    else -> null
  }

  /**
   * The agenda card of [selection]. For one whole day: the day before, the day after, and a new event on that day
   * (handed to the calendar app with the date already set; never a day already past). Otherwise, open the calendar.
   */
  internal fun agenda(selection: CalendarSelection, now: Calendar): List<InfoAction> {
    val day = singleDay(selection) ?: return listOf(InfoAction.Run("Abrir calendario", PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA)))
    val date = runCatching { CalendarSelection.day(day, now) }.getOrNull()
      ?: return listOf(InfoAction.Run("Abrir calendario", PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA)))
    fun shifted(days: Int) = CalendarSelection.iso((date.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, days) })
    return listOfNotNull(
      InfoAction.Run("Día anterior", CalendarSelection(from = shifted(-1)).command(PlatformAction.CALENDAR_QUERY)),
      InfoAction.Run("Día siguiente", CalendarSelection(from = shifted(1)).command(PlatformAction.CALENDAR_QUERY)),
      newEvent(date, now)?.let { InfoAction.Run("Agregar evento", it) },
    )
  }

  /** The day of a selection that is exactly one whole day and nothing else; null otherwise. */
  internal fun singleDay(selection: CalendarSelection): String? {
    val from = selection.from ?: return null
    if (selection.title != null || selection.at != null || selection.afternoon || selection.next) return null
    if (selection.until != null) {
      val begin = runCatching { CalendarSelection.day(from, Calendar.getInstance()) }.getOrNull() ?: return null
      val next = CalendarSelection.iso((begin.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) })
      if (selection.until != next) return null
    }
    return from
  }

  /**
   * An event on [day] for the calendar app to open with the date set: 9:00, or the next whole hour if that already
   * passed today; one hour long. Null for a day already over.
   */
  internal fun newEvent(day: Calendar, now: Calendar): PhoneCommand.CalendarEvent? {
    val begin = (day.clone() as Calendar).apply {
      set(Calendar.HOUR_OF_DAY, 9); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }
    if (begin.timeInMillis <= now.timeInMillis) {
      begin.timeInMillis = now.timeInMillis
      begin.set(Calendar.MINUTE, 0); begin.set(Calendar.SECOND, 0); begin.set(Calendar.MILLISECOND, 0)
      begin.add(Calendar.HOUR_OF_DAY, 1)
    }
    val sameDay = begin.get(Calendar.YEAR) == day.get(Calendar.YEAR) && begin.get(Calendar.DAY_OF_YEAR) == day.get(Calendar.DAY_OF_YEAR)
    if (!sameDay) return null
    return PhoneCommand.CalendarEvent(NEW_EVENT_TITLE, begin.timeInMillis, begin.timeInMillis + 3_600_000L)
  }

  const val NEW_EVENT_TITLE = "Nuevo evento"

  /** A row of the agenda: the event itself, by the id the calendar gave it. */
  fun event(id: Long, begin: Long, end: Long): InfoAction = InfoAction.OpenEvent("Abrir evento", id, begin, end)

  /**
   * After an Omniremote order on a device: the opposite of what was just asked (not a state Insto read: Omniremote may
   * not report it), muting when the device has that control, and its controls in the Omniremote app. Only controls
   * the device declared ([controls]); without its metadata, only the app ([appPackage], null when it is not installed).
   */
  internal fun omniremote(command: PhoneCommand, controls: Set<OmniremoteAdapter.Control>?, appPackage: String?): List<InfoAction> {
    val platform = command as? PhoneCommand.Platform ?: return emptyList()
    if (platform.action != PlatformAction.INSTINCT_CAPABILITY) return emptyList()
    val params = runCatching { JSONObject(platform.content.orEmpty()) }.getOrNull() ?: return emptyList()
    val device = params.optString("device").takeIf { it.isNotBlank() } ?: return emptyList()
    fun run(label: String, capability: String, field: String, value: Any) =
      runCatching { InfoAction.Run(label, InstinctCapabilities.command(capability, JSONObject().put("device", device).put(field, value))) }.getOrNull()
    val has = controls.orEmpty()
    val actions = listOfNotNull(
      if (platform.argument == "omniremote_power" && OmniremoteAdapter.Control.POWER in has) {
        val on = params.optBoolean("on")
        run(if (on) "Apagar" else "Encender", "omniremote_power", "on", !on)
      } else null,
      if (OmniremoteAdapter.Control.MUTE in has) {
        val muted = platform.argument == "omniremote_mute" && params.optBoolean("muted")
        run(if (muted) "Quitar silencio" else "Silenciar", "omniremote_mute", "muted", !muted)
      } else null,
      if (platform.argument == "omniremote_volume" && OmniremoteAdapter.Control.VOLUME in has) {
        val percent = params.optInt("percent")
        run("Volumen −10 %", "omniremote_volume", "percent", (percent - 10).coerceIn(0, 100)).takeIf { percent > 0 }
      } else null,
    ).take(MAX - 1)
    // OpenApp by package, as the panel's app choice does: the executor opens exactly that app or says it is missing.
    return actions + listOfNotNull(appPackage?.let { InfoAction.Run("Controles", PhoneCommand.OpenApp(it)) })
  }
}
