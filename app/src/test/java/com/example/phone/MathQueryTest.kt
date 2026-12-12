package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MathQueryTest {
  private fun value(text: String): String =
    (MathQuery.parse(text) as? MathQuery.Result.Value)?.value ?: error("no value for «$text»: ${MathQuery.parse(text)}")

  @Test fun typedOperations() {
    assertEquals("4", value("2+2"))
    assertEquals("60", value("15*4"))
    assertEquals("33,333333333", value("100/3"))
    assertEquals("1.024", value("2^10"))
    assertEquals("14", value("(3+4)*2"))
    assertEquals("14", value("2 + 3 × 4"))
    assertEquals("−5", value("5 - 10"))
    assertEquals("37,5", value("12,5 * 3"))
    assertEquals("2.000", value("1.500 + 500"))
    assertEquals("12", value("√144"))
    assertEquals("100", value("25x4"))
    assertEquals("4", value("8 ÷ 2"))
  }

  @Test fun spokenOperations() {
    assertEquals("100", value("¿Cuánto es 25 por 4?"))
    assertEquals("8", value("cuanto son 3 más 5"))
    assertEquals("17,142857143", value("Calculá 120 dividido 7"))
    assertEquals("4", value("8 entre 2"))
    assertEquals("4", value("dos más dos"))
    assertEquals("1.234", value("mil doscientos treinta y cuatro por uno"))
    assertEquals("12", value("raíz cuadrada de 144"))
    assertEquals("3", value("raiz cubica de 27"))
    assertEquals("81", value("9 al cuadrado"))
    assertEquals("1.024", value("2 elevado a la 10"))
    assertEquals("32", value("2 a la quinta"))
    assertEquals("345", value("el 15 % de 2300"))
    assertEquals("345", value("15 por ciento de 2300"))
    assertEquals("2.530", value("2300 más el 10 %"))
    assertEquals("7", value("tres coma cinco por dos"))
    assertEquals("6.000.000", value("tres millones por dos"))
  }

  @Test fun expressionAndSpeech() {
    val result = MathQuery.parse("cuánto es 25 por 4") as MathQuery.Result.Value
    assertEquals("25 × 4", result.expression)
    assertEquals("25 por 4 es 100", result.spoken)
  }

  @Test fun undefinedResults() {
    assertTrue(MathQuery.parse("5 dividido 0") is MathQuery.Result.Undefined)
    assertTrue(MathQuery.parse("raíz de -4") is MathQuery.Result.Undefined)
  }

  @Test fun ordersWithNumbersAreNotCalculations() {
    listOf(
      "poné un timer de 5 minutos", "subí el volumen al 50 %", "llamá a Ana", "alarma a las 7", "5", "menos cinco",
      "por favor", "más", "abrí spotify", "bajá el brillo al 20 por ciento", "poné una alarma a las 8 y media",
      "decile a Juan que llego en 10", "entre 2 y 3", "",
    ).forEach { assertNull(it, MathQuery.parse(it)) }
  }

  @Test fun formatsTheArgentineWay() {
    assertEquals("1.234.567,5", MathQuery.format(1234567.5))
    assertEquals("0,1", MathQuery.format(0.1 + 0.2 - 0.2))
    assertEquals("0,3", MathQuery.format(0.1 + 0.2))
    assertEquals("1 × 10^20", MathQuery.format(1e20))
  }
}
