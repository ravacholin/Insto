package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.68.0: the Dot's text as Insto shows it and reads it aloud. JVM only. */
class DotRichTextTest {
  private val names: (String) -> String? = { mapOf("U0DOT" to "Dot", "U0ANA" to "Ana").get(it) }
  private fun shown(raw: String) = DotRichText.of(raw, names)?.plain()

  @Test fun `entities, links and mentions are undone as for the orders`() {
    assertEquals("Hola @Ana, mirá a & b <ya> en la web", shown("Hola <@U0ANA>, mirá a &amp; b &lt;ya&gt; en <https://example.com|la web>"))
    assertEquals("Te paso https://example.com/x", shown("Te paso <https://example.com/x>"))
    assertEquals("@alguien y @Juan", shown("<@U0XYZ> y <@U0JUA|Juan>"))
    assertEquals("Aviso a @here en #general", shown("Aviso a <!here> en <#C0GEN|general>"))
  }

  @Test fun `the insto lines go and a last line says what else came`() {
    val raw = "Listo, te pongo la alarma.\n#insto poner una alarma a las 7\n`#insto prender la linterna`"
    assertEquals("Listo, te pongo la alarma.\nTambién: poner una alarma a las 7 · prender la linterna", shown(raw))
    val rich = DotRichText.of(raw, names)!!
    assertTrue(rich.blocks.last() is DotRich.Block.Also)
    // An order inside a fence is still an order, never shown as code.
    assertEquals("Hecho.\nTambién: ver estado", shown("Hecho.\n```\n#insto ver estado\n```"))
  }

  @Test fun `a message with nothing but orders shows nothing`() {
    assertNull(shown("#insto poner el volumen al 30 por ciento"))
    assertNull(shown("```\n#insto ver estado\n```\n\n"))
    assertNull(shown("   "))
  }

  @Test fun `bold, italic, strike, code, lists and links become spans`() {
    val rich = DotRichText.of("*Hoy*: _tranqui_ y ~nada~ con `code` y **más**\n• uno\n2. dos\n```\nval x = 1\n```\nMirá [esto](https://e.com)", names)!!
    val first = rich.blocks[0] as DotRich.Block.Text
    assertTrue(first.spans.first { it.text == "Hoy" }.bold)
    assertTrue(first.spans.first { it.text == "tranqui" }.italic)
    assertTrue(first.spans.first { it.text == "nada" }.strike)
    assertTrue(first.spans.first { it.text == "code" }.code)
    assertTrue(first.spans.first { it.text == "más" }.bold)
    assertEquals("•", (rich.blocks[1] as DotRich.Block.Text).marker)
    assertEquals("2.", (rich.blocks[2] as DotRich.Block.Text).marker)
    assertEquals("val x = 1", (rich.blocks[3] as DotRich.Block.Code).text)
    assertEquals("https://e.com", (rich.blocks[4] as DotRich.Block.Text).spans.last().url)
    // Underscores inside a word are not italics.
    assertEquals(listOf("mi_archivo_largo"), DotRichText.spans("mi_archivo_largo").map { it.text })
  }

  @Test fun `the card keeps about 12 lines and never cuts a word`() {
    val long = (1..80).joinToString(" ") { "palabra$it" }
    val (clipped, all) = DotRichText.clip(DotRichText.of(long, names)!!, maxLines = 3, perLine = 30)
    assertFalse(all)
    val text = clipped.plain()
    assertTrue(text.endsWith("…"))
    val words = text.removeSuffix("…").split(" ")
    assertTrue("every word whole: $text", words.all { Regex("palabra\\d+").matches(it) })
    assertTrue(text.length <= 3 * 30)
    val short = DotRichText.of("corto", names)!!
    assertEquals(short to true, DotRichText.clip(short))
  }

  @Test fun `speech reads at most 3 sentences or 350 characters, without links, code nor the extra line`() {
    val rich = DotRichText.of("Uno. Dos. Tres. Cuatro.\n#insto ver estado", names)!!
    assertEquals("Uno. Dos. Tres. ${DotRichText.REST}", DotRichText.speech(rich))
    assertEquals("Hola.", DotRichText.speech(DotRichText.of("Hola.\n#insto ver estado", names)!!))
    assertEquals("Mirá la guía.", DotRichText.speech(DotRichText.of("Mirá <https://e.com|la guía>.", names)!!))
    assertEquals("Te dejo.", DotRichText.speech(DotRichText.of("Te dejo <https://e.com/x>.", names)!!))
    assertEquals("Así: ${DotRichText.REST}", DotRichText.speech(DotRichText.of("Así:\n```\nval x = 1\n```", names)!!))
    val long = (1..120).joinToString(" ") { "palabra" }
    val spoken = DotRichText.speech(DotRichText.of(long, names)!!)!!
    assertTrue(spoken.endsWith(DotRichText.REST))
    val body = spoken.removeSuffix(" ${DotRichText.REST}")
    assertTrue(body.length <= DotRichText.SPEECH_CHARS + 1)
    assertTrue(body.removeSuffix("…").split(" ").all { it == "palabra" })
    assertNull(DotRichText.speech(DotRichText.of("```\nsolo código\n```", names)!!))
  }
}
