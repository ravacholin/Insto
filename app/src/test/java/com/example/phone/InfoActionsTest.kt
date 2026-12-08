package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The actions an answer card offers: built from its data, typed, few. */
class InfoActionsTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private fun at(year: Int, month: Int, day: Int, hour: Int, minute: Int = 0) = Calendar.getInstance(zone).apply {
    clear(); set(year, month - 1, day, hour, minute)
  }

  @Test fun `weather cards refresh the same query and offer the other reading`() {
    val feels = PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, WeatherIntentParserFeelsLike)
    val temperature = InfoActions.weather(feels)
    assertEquals(listOf("Actualizar", "¿Llueve?"), temperature.map { it.label })
    assertEquals(InfoAction.Run("Actualizar", feels, refreshWeather = true), temperature[0])
    assertEquals(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN), (temperature[1] as InfoAction.Run).command)
    val rain = InfoActions.weather(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN))
    assertEquals(listOf("Actualizar", "Por hora", "Temperatura"), rain.map { it.label })
    assertTrue((rain[0] as InfoAction.Run).refreshWeather)
    // 1.50.0: the classic rain card offers the hour-by-hour table.
    assertEquals(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "hourly"), (rain[1] as InfoAction.Run).command)
    assertFalse((rain[2] as InfoAction.Run).refreshWeather)
    assertEquals(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE), (rain[2] as InfoAction.Run).command)
    // The hourly cards do not offer themselves again; the warning card only refreshes.
    assertEquals(listOf("Actualizar", "Temperatura"), InfoActions.weather(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "start")).map { it.label })
    assertEquals(listOf("Actualizar"), InfoActions.weather(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "alerts")).map { it.label })
    assertTrue(InfoActions.weather(PhoneCommand.Platform(PlatformAction.BATTERY)).isEmpty())
  }

  @Test fun `touching the weather datum opens the SMN app and nothing else does`() {
    val open = InfoAction.Run("Abrir la app del SMN", PhoneCommand.OpenApp(InfoActions.SMN_APP))
    assertEquals(open, InfoActions.weatherApp(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE)))
    assertEquals(open, InfoActions.weatherApp(PhoneCommand.Platform(PlatformAction.WEATHER_RAIN)))
    assertNull(InfoActions.weatherApp(PhoneCommand.Platform(PlatformAction.BATTERY)))
  }

  @Test fun `a one-day agenda goes to the neighbouring days and adds an event on that day`() {
    val now = at(2026, 12, 1, 8)
    val actions = InfoActions.agenda(CalendarSelection(from = "2026-12-01"), now)
    assertEquals(listOf("Día anterior", "Día siguiente", "Agregar evento"), actions.map { it.label })
    assertEquals(CalendarSelection(from = "2026-11-30"), CalendarSelection.decode((actions[0] as InfoAction.Run).command as PhoneCommand.Platform))
    assertEquals(CalendarSelection(from = "2026-12-02"), CalendarSelection.decode((actions[1] as InfoAction.Run).command as PhoneCommand.Platform))
    val event = (actions[2] as InfoAction.Run).command as PhoneCommand.CalendarEvent
    assertEquals(at(2026, 12, 1, 9).timeInMillis, event.beginMillis)
    assertEquals(3_600_000L, event.endMillis - event.beginMillis)
    assertTrue(actions.size <= InfoActions.MAX)
  }

  @Test fun `a new event never lands on a past hour or another day`() {
    val day = at(2026, 12, 1, 0)
    assertEquals("after 9, the next whole hour", at(2026, 12, 1, 16).timeInMillis,
      InfoActions.newEvent(day, at(2026, 12, 1, 15, 20))!!.beginMillis)
    assertNull("too late today", InfoActions.newEvent(day, at(2026, 12, 1, 23, 30)))
    assertNull("a day already past", InfoActions.newEvent(day, at(2026, 12, 3, 10)))
    assertNull("no event for a past day", InfoActions.agenda(CalendarSelection(from = "2026-11-20"), at(2026, 12, 1, 10))
      .firstOrNull { it.label == "Agregar evento" })
  }

  @Test fun `other agenda selections only open the calendar`() {
    for (selection in listOf(CalendarSelection(title = "dentista"), CalendarSelection(from = "2026-12-01", afternoon = true),
      CalendarSelection(from = "2026-12-01", until = "2026-12-08"), CalendarSelection(next = true, title = "x"))) {
      val actions = InfoActions.agenda(selection, at(2026, 12, 1, 8))
      assertEquals(selection.toString(), listOf(PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA)), actions.map { (it as InfoAction.Run).command })
    }
    assertEquals("2026-12-01", InfoActions.singleDay(CalendarSelection(from = "2026-12-01", until = "2026-12-02")))
  }

  @Test fun `an Omniremote card offers only the device's declared controls and never a read state`() {
    val power = InstinctCapabilities.command("omniremote_power", JSONObject().put("device", "omni:7").put("on", true))
    val all = setOf(OmniremoteAdapter.Control.POWER, OmniremoteAdapter.Control.MUTE, OmniremoteAdapter.Control.VOLUME)
    val actions = InfoActions.omniremote(power, all, "pkg")
    assertEquals(listOf("Apagar", "Silenciar", "Controles"), actions.map { it.label })
    val off = JSONObject((actions[0] as InfoAction.Run).command.let { it as PhoneCommand.Platform }.content!!)
    assertEquals("omni:7", off.getString("device")); assertEquals(false, off.getBoolean("on"))
    assertEquals("no metadata: only the app", listOf("Controles"), InfoActions.omniremote(power, null, "pkg").map { it.label })
    assertTrue("app missing and no metadata: nothing", InfoActions.omniremote(power, null, null).isEmpty())
    val muted = InstinctCapabilities.command("omniremote_mute", JSONObject().put("device", "omni:7").put("muted", true))
    assertEquals("Quitar silencio", InfoActions.omniremote(muted, all, null).first().label)
    assertTrue(InfoActions.omniremote(PhoneCommand.Torch(true), all, "pkg").isEmpty())
  }

  private companion object {
    val WeatherIntentParserFeelsLike = WeatherIntentParser.FEELS_LIKE
  }
}
