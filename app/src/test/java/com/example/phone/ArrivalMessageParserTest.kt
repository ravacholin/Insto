package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** «Avisale a X que llego» (1.46.0): read on the phone, before the rest of the grammar. */
class ArrivalMessageParserTest {
  private val parser = PhoneCommandParser()

  private fun arrival(text: String): PhoneCommand.Arrival? = (parser.parse(text) as? PhoneRoute.Local)?.command as? PhoneCommand.Arrival

  @Test fun `the phrases name the contact`() {
    listOf("Avisale a Laura que llego", "Avisale a Laura cuándo llego", "Mandale a Laura a qué hora llego",
      "Decile a Laura que estoy llegando", "Mandale un mensaje a Laura que ya salgo").forEach { text ->
      val command = arrival(text)
      assertEquals(text, "laura", command?.contact)
      assertNull(text, command?.destination)
      assertNull(text, command?.mode)
    }
    assertEquals("mama", arrival("decile a mamá que estoy llegando")?.contact)
  }

  @Test fun `arrival questions produce the same draft command`() {
    val expected = PhoneCommand.Arrival("laura", "el trabajo", TravelMode.BICYCLING)
    val phrases = listOf("cuándo llego", "cuando llego", "en cuanto llego", "con qué demora llego",
      "a qué hora llego", "cuánto tardo", "cuánto demoro", "cuánto me falta para llegar",
      "cuánto tiempo falta para llegar")
    for (phrase in phrases) {
      val request = "avisale a Laura $phrase al trabajo en bici"
      assertEquals(request, expected, arrival(request))
      assertNull(request, RequestSafetyPolicy.refusal(request))
    }
    assertNull(arrival("avisale a Laura con qué demora llego si llueve"))
    assertNull(arrival("no le avises a Laura en cuanto llego"))
  }

  @Test fun `a mode is read`() {
    assertEquals(TravelMode.TRANSIT, arrival("avisale a Laura que llego en colectivo")?.mode)
    assertEquals(TravelMode.WALKING, arrival("avisale a Laura que llego caminando")?.mode)
    assertEquals(TravelMode.DRIVING, arrival("avisale a Laura que llego en auto")?.mode)
    assertEquals(TravelMode.BICYCLING, arrival("avisale a Laura que llego en bici")?.mode)
  }

  @Test fun `a destination is read`() {
    assertEquals("casa", arrival("avisale a Laura que llego a casa")?.destination)
    assertEquals("el trabajo", arrival("avisale a Laura que llego al trabajo")?.destination)
    assertEquals("lo de juan", arrival("avisale a Juan que voy para lo de él")?.destination)
    assertEquals("lo de laura", arrival("avisale a Laura que llego a lo de Laura")?.destination)
    val both = arrival("avisale a Laura que llego en colectivo a Plaza de Mayo")
    assertEquals("plaza de mayo", both?.destination)
    assertEquals(TravelMode.TRANSIT, both?.mode)
  }

  @Test fun `negations and conditions never match`() {
    listOf("no le avises a Laura que llego", "nunca le avises a Laura que llego", "avisale a Laura que llego si llueve",
      "avisale a Laura cuando llegue", "si llego tarde avisale a Laura que llego", "avisale a Laura que no llego").forEach { text ->
      assertNull(text, arrival(text))
    }
  }

  @Test fun `other messages are not arrivals`() {
    listOf("mandale a Laura que compre pan", "avisale a Laura", "decile hola a Laura").forEach { text ->
      assertNull(text, arrival(text))
    }
  }

  @Test fun `it chains with a navigation`() {
    val parts = CompoundRequestParser.split("avisale a Laura que llego y llevame a lo de Laura")
    assertEquals(2, parts?.size)
    assertFalse(arrival(parts!!.first()) == null)
  }
}
