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

  @Test fun anAgentAddressDoesNotOverrideProhibitionsOrCancellations() {
    val keywords = "fidelo\nequipo técnico"
    fun address(text: String) = AssistantRouting.address(text, keywords)
    fun constrained(text: String) = AssistantRouting.Address.Panel(text, constrained = true)
    assertEquals(constrained("no me molestes"), address("FÍDELO no me molestes"))
    assertEquals(constrained("No lo hagas"), address("No lo hagas, EQUIPO—TÉCNICO"))
    assertEquals(constrained("No, no bajes el volumen"), address("No, Fidelo, no bajes el volumen"))
    assertEquals(constrained("no abras Spotify, abrí YouTube"), address("Fidelo, no abras Spotify, abrí YouTube"))
    assertEquals(AssistantRouting.Address.Agent, address("Fidelo, explicame por qué no abre Spotify"))
    assertEquals(AssistantRouting.Address.Agent, address("Activá No molestar, Fidelo"))
    assertEquals(AssistantRouting.Address.Agent, address("Fidelo, no me molestes durante una hora"))
    assertEquals(AssistantRouting.Address.Panel("¿Llueve?"), address("¿Llueve?"))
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

  @Test fun forecastAliasesTakePartInTheDuplicateCheck() {
    assertEquals(listOf("TEMPERATURE", "FEELS_LIKE", "RAIN", "FORECAST_TODAY", "FORECAST_TOMORROW"), WeatherQuery.entries.map { it.name })
    assertEquals("Pronóstico de mañana", WeatherQuery.FORECAST_TOMORROW.label)
    assertEquals(WeatherIntentParser.TOMORROW, WeatherQuery.FORECAST_TOMORROW.command.argument)
    assertFalse(AssistantRouting.duplicateAliases(listOf("termómetro", "", "paraguas", "el día", "mañana qué")))
    assertTrue(AssistantRouting.duplicateAliases(listOf("", "", "", "clima de hoy", "Clima de hoy")))
    assertTrue(AssistantRouting.duplicateAliases(listOf("paraguas", "", "", "", "PARAGUAS")))
    val aliases = mapOf(WeatherQuery.FORECAST_TODAY to "el día", WeatherQuery.FORECAST_TOMORROW to "mañana qué")
    assertEquals(WeatherQuery.FORECAST_TOMORROW.command, AssistantRouting.weather("¿Mañana qué?") { aliases[it].orEmpty() })
  }
}
