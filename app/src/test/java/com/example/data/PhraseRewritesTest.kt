package com.example.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Reemplazar por un texto»: the whole phrase becomes the person's text, one step, never looked up. JVM only. */
class PhraseRewritesTest {
  private val rules = listOf(PhraseRewrites.Rule("poné lo de siempre", "reproducí Radiohead en Spotify"))

  @Test fun `the whole phrase is replaced, accents capitals and punctuation aside`() {
    assertEquals("reproducí Radiohead en Spotify", PhraseRewrites.rewrite(rules, "Pone lo de siempre."))
    assertNull(PhraseRewrites.rewrite(rules, "poné lo de siempre en la tele"))
    assertNull(PhraseRewrites.rewrite(rules, "  "))
  }

  @Test fun `any text is accepted as the replacement, without looking for a command`() {
    val check = PhraseRewrites.check("luz chiquita", "cualquier cosa que todavía no existe", rules)
    assertTrue(check is PhraseRewrites.Check.Valid)
  }

  @Test fun `what cannot be a replacement`() {
    fun invalid(from: String, to: String) =
      assertTrue("$from → $to", PhraseRewrites.check(from, to, rules) is PhraseRewrites.Check.Invalid)
    invalid("", "algo")
    invalid("algo", " ")
    invalid("Sí", "prendé la linterna")
    invalid("hola", "Hola!")
    invalid("dale música", "poné lo de siempre") // a chain
    invalid("reproducí Radiohead en Spotify", "otra cosa") // the target of another rule
  }

  @Test fun `saving the same phrase replaces it, and editing may keep its text`() {
    val check = PhraseRewrites.check("Poné lo de siempre", "poné jazz", rules)
    check as PhraseRewrites.Check.Valid
    assertTrue(check.replaces)
    val saved = PhraseRewrites.put(rules, check.rule)
    assertEquals(listOf("poné jazz"), saved.map { it.to })
    val edited = PhraseRewrites.check("lo de siempre", "poné jazz", saved, editing = "Poné lo de siempre")
    edited as PhraseRewrites.Check.Valid
    assertEquals(listOf("lo de siempre"), PhraseRewrites.put(saved, edited.rule, "Poné lo de siempre").map { it.from })
    assertEquals(emptyList<PhraseRewrites.Rule>(), PhraseRewrites.remove(saved, "pone lo de siempre"))
  }

  @Test fun `stored text round trips and damage reads as nothing`() {
    assertEquals(rules, PhraseRewrites.decode(PhraseRewrites.encode(rules)))
    assertEquals(emptyList<PhraseRewrites.Rule>(), PhraseRewrites.decode("{no es json"))
    assertEquals(emptyList<PhraseRewrites.Rule>(), PhraseRewrites.decode(null))
  }
}
