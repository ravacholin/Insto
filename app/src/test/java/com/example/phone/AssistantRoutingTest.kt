package com.example.phone

import com.example.phone.AssistantRouting.WeatherQuery
import org.junit.Assert.*
import org.junit.Test

class AssistantRoutingTest {
  @Test fun instinctMatchesWholeWordsAndPhrasesAnywhere() {
    val keywords = "fidelo\n equipo técnico "
    assertTrue(AssistantRouting.goesToInstinct("¿Temperatura, FÍDELO?", keywords))
    assertTrue(AssistantRouting.goesToInstinct("Avisale al equipo—técnico, por favor.", keywords))
    assertFalse(AssistantRouting.goesToInstinct("Superfidelo y fidelo2", keywords))
    assertFalse(AssistantRouting.goesToInstinct("Fidelo", ""))
  }

  @Test fun weatherAliasesMatchCompleteRequestsAndKeepTheirAction() {
    val aliases = mapOf(
      WeatherQuery.TEMPERATURE to "mis grados\nel termómetro",
      WeatherQuery.FEELS_LIKE to "clima real",
      WeatherQuery.RAIN to "paraguas",
    )
    fun match(text: String) = AssistantRouting.weather(text) { aliases[it].orEmpty() }

    assertEquals(WeatherQuery.TEMPERATURE.command, match("¿El TERMOMETRO?"))
    assertEquals(WeatherIntentParser.FEELS_LIKE, match("Clima real")?.argument)
    assertEquals(WeatherQuery.RAIN.command, match("¡Paraguas!"))
    assertNull(match("Comprá un paraguas"))
    assertNull(AssistantRouting.weather("clima") { "clima" })
  }
}
