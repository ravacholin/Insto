package com.example.ui.screens

import com.example.phone.DayBriefing
import com.example.phone.InfoAction
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.WeatherIntentParser
import com.example.ui.AssistPhase
import com.example.ui.NowStrip
import java.time.LocalDate
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Insto Main 1.66.0: what its day opens when touched, its instruments' words and its adaptive tokens. */
class InicioMainTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val date = LocalDate.of(2026, 12, 10)
  private fun at(hour: Int, minute: Int = 0) = date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()
  private val noon = at(12)

  private fun sources(vararg events: DayBriefing.Event, alarm: Long? = null) =
    DayBriefing.Sources(agenda = DayBriefing.Agenda.Events(events.toList()), nextAlarm = alarm)

  @Test fun aTouchOnLoProximoOpensThatEventOrTheAlarms() {
    val event = DayBriefing.Event(3, "Reunión", at(15), at(16))
    val entries = InicioAgenda.build(sources(event, alarm = at(22)), date, zone, noon)
    assertEquals(InfoAction.OpenEvent("Abrir evento", 3, at(15), at(16)), InicioAgenda.action(entries.first()))
    assertEquals(InicioLinks.alarms, InicioAgenda.action(entries.last()))
  }

  @Test fun agendaKeepsWhatIsLeftOfTodayAndOnlyShowsIt() {
    val past = DayBriefing.Event(1, "Desayuno", at(8), at(9))
    val current = DayBriefing.Event(2, "Clase", at(11), at(13))
    val next = DayBriefing.Event(3, "Reunión", at(15), at(16))
    val entries = InicioAgenda.build(sources(next, past, current), date, zone, noon)
    assertEquals(listOf(2L, 3L), entries.map { (it as InicioAgenda.Entry.Event).event.id })
    val first = entries.first() as InicioAgenda.Entry.Event
    assertTrue(first.current)
    assertEquals("ahora–13:00", first.time)
    assertEquals("Ahora, hasta las 13:00, Clase", first.spoken)
    assertEquals(InfoAction.OpenEvent("Abrir evento", 2, at(11), at(13)), InicioLinks.event(first.event))
  }

  @Test fun theAlarmIsNeverLeftOutForLaterEvents() {
    val events = (13..18).map { DayBriefing.Event(it.toLong(), "E$it", at(it), at(it, 30)) }.toTypedArray()
    val entries = InicioAgenda.build(sources(*events, alarm = at(22)), date, zone, noon)
    assertEquals(InicioAgenda.MAX, entries.size)
    val alarm = entries.last() as InicioAgenda.Entry.Alarm
    assertEquals("22:00", alarm.time)
    assertEquals("Alarma a las 22:00", alarm.spoken)
    assertEquals(4, InicioAgenda.hidden(sources(*events, alarm = at(22)), date, zone, noon))
  }

  @Test fun tomorrowsAlarmWithinADayIsSaidSo() {
    val alarm = InicioAgenda.build(sources(alarm = noon + 20 * 3_600_000L), date, zone, noon).single()
    assertEquals("Alarma de mañana", alarm.title)
    assertTrue(InicioAgenda.build(sources(alarm = noon + 30 * 3_600_000L), date, zone, noon).isEmpty())
    assertTrue(InicioAgenda.build(null, date, zone, noon).isEmpty())
  }

  @Test fun aTouchOnTheRuleOpensTheAlarmTheEventUnderItOrTheCalendar() {
    val event = DayBriefing.Event(7, "Turno", at(18), at(19))
    val x = InicioDayScale.fraction(at(18, 30), date, zone)
    val tolerance = 0.02f
    assertEquals(InicioLinks.event(event), InicioAgenda.pointed(x, date, zone, listOf(event), null, tolerance))
    val alarmX = InicioDayScale.fraction(at(7), date, zone)
    assertEquals(InicioLinks.alarms, InicioAgenda.pointed(alarmX, date, zone, listOf(event), at(7), tolerance))
    assertEquals(InicioLinks.calendar, InicioAgenda.pointed(0.1f, date, zone, listOf(event), null, tolerance))
    assertEquals(InfoAction.Run("Abrir calendario", PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA)), InicioLinks.calendar)
  }

  @Test fun theWeatherOpensInstosOwnSmnCardsNotTheSmnApp() {
    val links = listOf(InicioLinks.weather, InicioLinks.forecastToday, InicioLinks.forecastTomorrow)
    links.forEach { assertTrue(it.toString(), (it as InfoAction.Run).command !is PhoneCommand.OpenApp) }
    assertEquals(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE), (InicioLinks.weather as InfoAction.Run).command)
    assertEquals(WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY), (InicioLinks.forecastToday as InfoAction.Run).command)
    assertEquals(WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW), (InicioLinks.forecastTomorrow as InfoAction.Run).command)
  }

  @Test fun tuDiasWeatherButtonsOpenAFreshForecastCard() {
    val today = InicioLinks.refreshForecastToday as InfoAction.Run
    val tomorrow = InicioLinks.refreshForecastTomorrow as InfoAction.Run
    assertEquals(WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY), today.command)
    assertEquals(WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW), tomorrow.command)
    assertTrue(today.refreshWeather && tomorrow.refreshWeather)
  }

  @Test fun instrumentsSayWhatTheyAreAndWhatTouchingThemOpens() {
    val timer = NowStrip.Item("timer:1", NowStrip.Kind.TIMER, "Pasta", noon + 60_000L, totalMs = 120_000L)
    assertEquals("TEMPORIZADOR · PASTA", InicioNow.kicker(timer))
    assertEquals("Cancelar", InicioNow.control(timer))
    assertTrue(InicioNow.opens(NowStrip.Kind.TIMER))
    val mode = NowStrip.Item("mode:1", NowStrip.Kind.MODE, "No molestar", noon + 42 * 60_000L)
    assertEquals("hasta 12:42", InicioNow.reading(mode, zone))
    assertEquals("quedan 42 min", InicioNow.detail(mode, noon))
    assertEquals("Terminar", InicioNow.control(mode))
    assertTrue(!InicioNow.opens(NowStrip.Kind.MODE))
    assertNull(InicioLinks.forNow(NowStrip.Kind.MODE))
    assertEquals(InicioLinks.reminders, InicioLinks.forNow(NowStrip.Kind.PLACE_REMINDER))
  }

  @Test fun theComposerTellsEachMomentApart() {
    assertEquals(ComposerState.REST, ComposerState.of(null, typed = false, focused = false))
    assertEquals(ComposerState.TYPING, ComposerState.of(null, typed = false, focused = true))
    assertEquals(ComposerState.LISTENING, ComposerState.of(AssistPhase.RECORDING, typed = false, focused = false))
    assertEquals(ComposerState.TRANSCRIBING, ComposerState.of(AssistPhase.TRANSCRIBING, false, false))
    assertEquals(ComposerState.PROCESSING, ComposerState.of(AssistPhase.THINKING, false, false))
    assertEquals(ComposerState.CONFIRMING, ComposerState.of(AssistPhase.AWAITING_CONFIRMATION, false, false))
    assertEquals(ComposerState.EXECUTING, ComposerState.of(AssistPhase.EXECUTING, false, false))
    assertEquals(ComposerState.ERROR, ComposerState.of(AssistPhase.ERROR, false, false))
    assertTrue(ComposerState.LISTENING.capturing)
  }

  @Test fun tokensAdaptToTheScreenAndTheTextSize() {
    assertEquals(0f, inicioGutterFor(320).value)
    assertEquals(8f, inicioGutterFor(400).value)
    assertEquals(16f, inicioGutterFor(720).value)
    assertEquals(88f, inicioDayNumberSize(320, 1f).value, 0.01f)
    assertEquals(110f, inicioDayNumberSize(900, 1f).value, 0.01f)
    // At 200 % the number grows only up to 1.15×: 88 × 1.15 / 2 sp, scaled back by the system.
    assertEquals(88f * 1.15f / 2f, inicioDayNumberSize(320, 2f).value, 0.01f)
    assertEquals(2, InicioText.libraryColumns(400, 1f))
    assertEquals(1, InicioText.libraryColumns(400, 1.5f))
    assertEquals(1, InicioText.libraryColumns(320, 1f))
    assertEquals(3, InicioText.libraryColumns(700, 1f))
    assertEquals("1 ACCIÓN", InicioText.actions(1))
    assertEquals("3 ACCIONES", InicioText.actions(3))
  }
}
