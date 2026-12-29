package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Sugerencias según tus hábitos» (1.39.0): which candidates, from a simulated journal. JVM only. */
class HabitSuggestionsTest {
  private val zone = TimeZone.getTimeZone("UTC")
  /** December 2026: the 7th is a Monday. */
  private fun at(day: Int, hour: Int, minute: Int = 0) =
    Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, day, hour, minute) }.timeInMillis
  private var n = 0
  private fun entry(command: PhoneCommand, at: Long, verdict: OutcomeVerdict = OutcomeVerdict.VERIFIED) =
    PanelHistory.Entry("e${n++}", command, PanelHistoryPolicy.name(command), at, verdict)
  private fun now(at: Long, nextAlarm: Long? = null, modes: Set<ModeKind> = emptySet(), muted: Set<String> = emptySet(),
    event: HabitSuggestions.Event? = null, briefing: Set<String> = emptySet()) =
    HabitSuggestions.Now(at, zone, nextAlarm, modes, event, briefing, muted)

  private val weekdayMornings = listOf(1, 2, 3, 4).map { at(it, 7, 10 + it) }

  @Test fun `three different days near this hour make a habit`() {
    val entries = weekdayMornings.map { entry(PhoneCommand.Timer(600), it) }
    val chips = HabitSuggestions.suggest(entries, now(at(7, 7, 30)))
    assertEquals(listOf("timer:600"), chips.map { it.key })
    assertEquals(HabitSuggestions.Kind.HABIT, chips.single().kind)
  }

  @Test fun `two days, another hour or the weekend are not enough`() {
    assertTrue(HabitSuggestions.suggest(weekdayMornings.take(2).map { entry(PhoneCommand.Timer(600), it) }, now(at(7, 7, 30))).isEmpty())
    assertTrue(HabitSuggestions.suggest(weekdayMornings.map { entry(PhoneCommand.Timer(600), it) }, now(at(7, 10))).isEmpty())
    // Sunday the 6th: weekdays do not count for a weekend.
    assertTrue(HabitSuggestions.suggest(weekdayMornings.map { entry(PhoneCommand.Timer(600), it) }, now(at(6, 7, 30))).isEmpty())
  }

  @Test fun `the same day three times is one day`() {
    val entries = listOf(at(4, 7), at(4, 7, 10), at(4, 7, 20)).map { entry(PhoneCommand.Torch(true), it) }
    assertTrue(HabitSuggestions.suggest(entries, now(at(7, 7, 30))).isEmpty())
  }

  @Test fun `volumes within ten points are one order`() {
    val entries = listOf(25, 30, 35).mapIndexed { i, v -> entry(PhoneCommand.Volume(VolumeOp.SET, v), weekdayMornings[i]) }
    assertEquals(1, HabitSuggestions.suggest(entries, now(at(7, 7, 30))).size)
    assertTrue(HabitSuggestions.equivalent(PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 50),
      PhoneCommand.Platform(PlatformAction.BRIGHTNESS, percent = 60)))
    assertFalse(HabitSuggestions.equivalent(PhoneCommand.Volume(VolumeOp.SET, 20), PhoneCommand.Volume(VolumeOp.SET, 40)))
  }

  @Test fun `calls, files, deletes and Instinct never, nor a last run that failed`() {
    listOf(PhoneCommand.Dial("Ana"), PhoneCommand.Platform(PlatformAction.FILES_BROWSE), PhoneCommand.Platform(PlatformAction.CALENDAR_DELETE),
      PhoneCommand.Platform(PlatformAction.INSTINCT_CAPABILITY), PhoneCommand.Platform(PlatformAction.DIALER_OPEN))
      .forEach { assertFalse(it.toString(), HabitSuggestions.eligible(it)) }
    val entries = weekdayMornings.map { entry(PhoneCommand.Timer(600), it) }.toMutableList()
    entries += entry(PhoneCommand.Timer(600), at(5, 7, 15), OutcomeVerdict.NOT_ACHIEVED)
    assertTrue(HabitSuggestions.suggest(entries, now(at(7, 7, 30))).isEmpty())
  }

  @Test fun `an alarm already set or a mode already on is not suggested`() {
    val alarms = weekdayMornings.map { entry(PhoneCommand.Alarm(8, 0), it) }
    assertEquals(1, HabitSuggestions.suggest(alarms, now(at(7, 7, 30))).size)
    assertTrue(HabitSuggestions.suggest(alarms, now(at(7, 7, 30), nextAlarm = at(8, 8))).isEmpty())
    val modes = weekdayMornings.map { entry(PhoneCommand.TemporaryMode(ModeKind.SILENT, 3600), it) }
    assertTrue(HabitSuggestions.suggest(modes, now(at(7, 7, 30), modes = setOf(ModeKind.SILENT))).isEmpty())
  }

  @Test fun `a meeting soon and the morning briefing come first, three at most, muted ones never`() {
    val event = HabitSuggestions.Event("Reunión", at(7, 7, 50), at(7, 9))
    val briefing = setOf("2026-12-02", "2026-12-03", "2026-12-04")
    val entries = listOf(PhoneCommand.Timer(600), PhoneCommand.Torch(true), PhoneCommand.Volume(VolumeOp.SET, 30))
      .flatMap { c -> weekdayMornings.map { entry(c, it) } }
    val chips = HabitSuggestions.suggest(entries, now(at(7, 7, 30), event = event, briefing = briefing))
    assertEquals(3, chips.size)
    assertEquals("No molestar hasta las 9:00", chips[0].label)
    assertEquals(HabitSuggestions.Kind.BRIEFING, chips[1].kind)
    val muted = HabitSuggestions.suggest(entries, now(at(7, 7, 30), muted = setOf("timer:600", "torch:true")))
    assertEquals(listOf("volume:set:30"), muted.map { it.key })
  }

  @Test fun `muted keys are only keys`() {
    assertEquals(setOf("timer:600", "alarm:0700"), HabitSuggestions.decodeMuted("timer:600|alarm:0700|Hola mundo"))
    assertTrue(HabitSuggestions.validMuted("timer:600|alarm:0700"))
    assertFalse(HabitSuggestions.validMuted("texto libre"))
    assertEquals(HabitSuggestions.slot(at(7, 7, 1)), HabitSuggestions.slot(at(7, 7, 14)))
  }
  private val forecastSummary = "Consultar el pronóstico de hoy, de uno de los próximos siete días o del fin de semana para la localidad en uso o una nombrada"

  @Test fun `a forecast habit gets its short label, not the catalogue's description`() {
    for ((day, label) in listOf("today" to "Pronóstico de hoy", "tomorrow" to "Pronóstico de mañana")) {
      val command = PhoneCommand.Platform(PlatformAction.WEATHER_FORECAST, day)
      val entries = weekdayMornings.map { PanelHistory.Entry("e${n++}", command, forecastSummary, it, OutcomeVerdict.VERIFIED) }
      assertEquals(listOf(label), HabitSuggestions.suggest(entries, now(at(7, 7, 30))).map { it.label })
    }
    assertEquals("Pronóstico", HabitSuggestions.label(PhoneCommand.Platform(PlatformAction.WEATHER_FORECAST), forecastSummary))
  }

  @Test fun `every eligible weather, battery and agenda action has a label of one to three words`() {
    listOf(PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE), PhoneCommand.Platform(PlatformAction.WEATHER_TEMPERATURE, "feels_like"),
      PhoneCommand.Platform(PlatformAction.WEATHER_RAIN), PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "laundry"),
      PhoneCommand.Platform(PlatformAction.WEATHER_RAIN, "tomorrow_morning"), PhoneCommand.Platform(PlatformAction.BATTERY),
      PhoneCommand.Platform(PlatformAction.CALENDAR_AGENDA)).forEach { command ->
      val label = HabitSuggestions.label(command, forecastSummary)
      assertTrue("$command: $label", label.split(' ').size in 1..3 && !label.endsWith("…"))
    }
  }

  @Test fun `no label cuts a word in half, and a long summary ends in an ellipsis`() {
    val summaries = listOf(forecastSummary, "Abrir la aplicación de notas con la lista del supermercado",
      "Reproducir la radio preferida en el parlante del living", "Una sola palabraextremadamentelargaquenoentraenningunchip y más")
    for (summary in summaries) {
      val label = HabitSuggestions.label(PhoneCommand.OpenApp("notas"), summary)
      assertTrue(label, label.endsWith("…"))
      val head = label.removeSuffix("…")
      assertTrue(label, summary.startsWith(head) && summary[head.length] in " ,;:.")
      assertTrue(label, head.length <= HabitSuggestions.LABEL_CHARS || ' ' !in head)
    }
    assertEquals("Consultar el pronóstico de hoy…", HabitSuggestions.shorten(forecastSummary))
    assertEquals("Abrir notas", HabitSuggestions.shorten("  Abrir   notas "))
  }

  @Test fun `two chips that read the same keep the better ranked one`() {
    // Two different orders whose labels only differ in case and accents: the one with more days stays.
    fun app(pkg: String, summary: String, at: Long) = PanelHistory.Entry("e${n++}", PhoneCommand.OpenApp("Mapas", pkg), summary, at,
      OutcomeVerdict.VERIFIED)
    val entries = weekdayMornings.map { app("b", "Abrir mapás", it) } +
      weekdayMornings.take(3).map { app("a", "Abrir Mapas", it + 60_000) } +
      weekdayMornings.take(3).map { entry(PhoneCommand.Timer(600), it + 120_000) }
    val chips = HabitSuggestions.suggest(entries, now(at(7, 7, 30)))
    assertEquals(listOf("Abrir mapás", "Temporizador 10 min"), chips.map { it.label })
    assertTrue(HabitSuggestions.sameLabel("Lluvia", "lluvia"))
    assertTrue(HabitSuggestions.sameLabel("Pronóstico", "Pronostico"))
    assertFalse(HabitSuggestions.sameLabel("Pronóstico", "Pronóstico de hoy"))
  }
}
