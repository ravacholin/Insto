package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.62.0: [CompoundChainPolicy.label] takes Platform labels from [CompoundChainPolicy.platformLabel]; the texts stay. */
class CompoundChainLabelTest {
  private fun label(action: PlatformAction, argument: String? = null, percent: Int? = null) =
    CompoundChainPolicy.label(PhoneCommand.Platform(action, argument, percent))

  @Test fun platformLabelsKeepTheirText() {
    assertEquals("No molestar", label(PlatformAction.DND_ON))
    assertEquals("Sin No molestar", label(PlatformAction.DND_OFF))
    assertEquals("Silencio", label(PlatformAction.SILENT_ON))
    assertEquals("Sonido", label(PlatformAction.SILENT_OFF))
    assertEquals("Vibrar", label(PlatformAction.VIBRATE_ON))
    assertEquals("Brillo 40 %", label(PlatformAction.BRIGHTNESS, percent = 40))
    assertEquals("Batería", label(PlatformAction.BATTERY))
    assertEquals("Agenda", label(PlatformAction.CALENDAR_AGENDA))
    assertEquals("Pronóstico de mañana", label(PlatformAction.WEATHER_FORECAST, "tomorrow"))
    assertEquals("Sensación térmica", label(PlatformAction.WEATHER_TEMPERATURE, "feels_like"))
    assertEquals("Lluvia", label(PlatformAction.WEATHER_RAIN))
  }

  @Test fun everyPlatformLabelMatchesThePlatformLabel() {
    PlatformAction.entries.forEach { action ->
      val command = PhoneCommand.Platform(action)
      CompoundChainPolicy.platformLabel(command)?.let { assertEquals(action.name, it, CompoundChainPolicy.label(command)) }
    }
  }

  @Test fun otherStepsKeepTheirText() {
    assertEquals("Alarma 7:05", CompoundChainPolicy.label(PhoneCommand.Alarm(7, 5)))
    assertEquals("Temporizador 1 h 30 min", CompoundChainPolicy.label(PhoneCommand.Timer(5400)))
  }
}
