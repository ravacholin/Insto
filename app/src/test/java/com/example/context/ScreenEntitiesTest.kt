package com.example.context

import com.example.context.ScreenEntity.Kind
import org.junit.Assert.*
import org.junit.Test

class ScreenEntitiesTest {
  private fun of(text: String, kind: Kind) = ScreenEntities.extract(text).filter { it.kind == kind }

  @Test fun phonesAreDialableAndAmountsOrDatesAreNot() {
    val phones = of("Llamanos al +54 9 11 5555-1234 o al (011) 4321-0000. Total \$ 1.250.000. Vence 05-12-2026.", Kind.PHONE)
    assertEquals(listOf("+5491155551234", "01143210000"), phones.map { it.value })
    assertEquals("+54 9 11 5555-1234", phones.first().display)
    assertTrue(of("Código 1234 y piso 3", Kind.PHONE).isEmpty())
  }

  @Test fun urlsAndEmailsDoNotOverlap() {
    val entities = ScreenEntities.extract("Escribí a ventas@tienda.com.ar o entrá a www.tienda.com.ar/ofertas. Más en https://x.org/a?b=1).")
    assertEquals(listOf("ventas@tienda.com.ar"), entities.filter { it.kind == Kind.EMAIL }.map { it.value })
    assertEquals(listOf("https://www.tienda.com.ar/ofertas", "https://x.org/a?b=1"),
      entities.filter { it.kind == Kind.URL }.map { it.value })
  }

  @Test fun datesUseTheCalendarParserSyntaxWithTheirTime() {
    val dates = of("Turno: viernes 5 de diciembre a las 18:30. Pago antes del 10/12/2026. Receta 1/2 taza.", Kind.DATE)
    assertEquals(listOf("5 de diciembre", "10/12/2026"), dates.map { it.value })
    assertEquals("18:30", dates[0].time)
    assertNull(dates[1].time)
    assertTrue(dates[0].display.startsWith("viernes 5 de diciembre"))
    assertEquals("17 horas", of("Reunión el 3 de marzo 17 hs", Kind.DATE).single().time)
    assertTrue("Impossible dates are dropped", of("el 31/02/2027", Kind.DATE).isEmpty())
    assertEquals("Two-digit years become 20yy", "4/1/2027", of("el 4/1/27", Kind.DATE).single().value)
  }

  @Test fun cbuNeedsItsCheckDigitsOrAKeywordAndAliasNeedsItsKeyword() {
    val valid = validCbu()
    assertTrue(ScreenEntities.validCbu(valid))
    assertEquals(listOf(valid), of("Transferí a $valid", Kind.CBU).map { it.value })
    val wrong = valid.dropLast(1) + ((valid.last() - '0' + 1) % 10)
    assertTrue(of("Número $wrong", Kind.CBU).isEmpty())
    assertEquals(listOf(wrong), of("CVU: $wrong", Kind.CBU).map { it.value })
    assertEquals(listOf("casa.perro.luna"), of("Alias: CASA.PERRO.LUNA", Kind.ALIAS).map { it.value })
    assertTrue(of("Visitá casa.perro.luna", Kind.ALIAS).isEmpty())
  }

  @Test fun noDuplicatesAndAtMostEight() {
    val text = (1..12).joinToString("\n") { "Tel 11 4000-00${it.toString().padStart(2, '0')}" } + "\nTel 11 4000-0001"
    val phones = ScreenEntities.extract(text)
    assertEquals(ScreenEntities.MAX, phones.size)
    assertEquals(phones.size, phones.map { it.value }.distinct().size)
  }

  @Test fun phonesComeFirstWhenThereAreMany() {
    val urls = (1..10).joinToString(" ") { "https://site$it.com" }
    val entities = ScreenEntities.extract("$urls Llamá al 11 5555-1234")
    assertEquals(Kind.PHONE, entities.first().kind)
    assertEquals(ScreenEntities.MAX, entities.size)
  }

  /** A CBU built with the same check-digit rule the extractor validates. */
  private fun validCbu(): String {
    fun withCheck(body: String, weights: IntArray): String {
      val sum = body.indices.sumOf { (body[it] - '0') * weights[it % weights.size] }
      return body + (10 - sum % 10) % 10
    }
    return withCheck("2850590", intArrayOf(7, 1, 3, 9, 7, 1, 3)) +
      withCheck("4009041813520", intArrayOf(3, 9, 7, 1, 3, 9, 7, 1, 3, 9, 7, 1, 3))
  }
}
