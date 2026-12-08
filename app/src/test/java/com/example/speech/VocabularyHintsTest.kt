package com.example.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularyHintsTest {
  @Test fun preservesSourcePriorityAndOrder() {
    val prompt = VocabularyHints.build(
      routines = listOf("Arranque"),
      places = listOf("casa"),
      learnedPhrases = listOf("abrí el reproductor", "sacá una foto"),
      apps = listOf("VLC"),
      contacts = listOf("Inés"),
      includeContacts = true,
    )!!
    assertTrue(prompt.endsWith(
      "Instinct, WhatsApp, Spotify, YouTube, linterna, cronómetro, temporizador, alarma, No molestar, " +
        "Arranque, casa, abrí el reproductor, sacá una foto, VLC, Inés",
    ))
  }

  @Test fun stopsAtTheFirstWholeTermThatDoesNotFit() {
    val baseline = VocabularyHints.build()!!
    val fullTerm = "a".repeat(600 - baseline.length - 2)
    val prompt = VocabularyHints.build(routines = listOf(fullTerm, "Corte"), apps = listOf("VLC"))
    assertEquals(600, prompt?.length)
    assertEquals("$baseline, $fullTerm", prompt)
    assertEquals(baseline, VocabularyHints.build(routines = listOf(fullTerm + "a"), apps = listOf("VLC")))
  }

  @Test fun retainsTheFirstSpellingForNormalizedDuplicates() {
    val prompt = VocabularyHints.build(routines = listOf("SPOTÍFY", "Café"), apps = listOf("CAFE!", "VLC"))!!
    assertEquals(VocabularyHints.build(routines = listOf("Café"), apps = listOf("VLC")), prompt)
  }

  @Test fun sanitizesControlCharactersAndDiscardsTermsWithFiveDigits() {
    val prompt = VocabularyHints.build(routines = listOf(
      "Modo\r\nNoche\u0000", "Guardia 1234", "Guardia 12345", "11 23-4", "١٢٣٤٥", "\t\u0000",
    ))
    assertEquals(VocabularyHints.build(routines = listOf("Modo Noche", "Guardia 1234")), prompt)
  }

  @Test fun returnsNullWhenEveryTermIsFiltered() {
    assertNull(VocabularyHints.build(fixedTerms = listOf("\n", "12345", "...")))
  }

  @Test fun onlyIncludesContactsWhenEnabled() {
    val contacts = listOf("Inés", "Marcos")
    val defaultPrompt = VocabularyHints.build(contacts = contacts)!!
    assertFalse(defaultPrompt.contains("Inés"))
    assertFalse(defaultPrompt.contains("Marcos"))
    assertTrue(VocabularyHints.build(contacts = contacts, includeContacts = true)!!.endsWith(", Inés, Marcos"))
  }

  /** The same string as GOLDEN_PROMPT in scripts/voice/compare-whisper.py: the script measures what the app sends. */
  @Test fun buildsThe146PromptTheComparisonScriptUses() {
    assertEquals("Podés escuchar pedidos con estas palabras y nombres. Instinct, WhatsApp, Spotify, YouTube, linterna, " +
      "cronómetro, temporizador, alarma, No molestar, Jésica, Salir de casa, Casa, Trabajo, " +
      "prendé la luz del living, Calculadora, Mercado Pago",
      VocabularyHints.build(routines = listOf("Salir de casa"), places = listOf("Casa", "Trabajo"),
        learnedPhrases = listOf("prendé la luz del living"), apps = listOf("Calculadora", "Mercado Pago"),
        custom = listOf("Jésica")))
  }

  @Test fun theTokenGuardNeverShortensAnUsual600CharacterPrompt() {
    // A phone with many apps: the 600 characters fill up, as in 1.46.0 (≈200–215 real Whisper tokens).
    val apps = listOf("Ajustes", "Archivos", "Banco Galicia", "Calculadora", "Calendario", "Cámara", "Chrome", "Clima",
      "Contactos", "Cuenta DNI", "Drive", "Duolingo", "Facebook", "Fotos", "Gmail", "Google", "Grabadora", "Instagram",
      "Keep", "Mapas", "Mensajes", "Mercado Libre", "Mercado Pago", "Moovit", "Netflix", "Notion", "PedidosYa", "Rappi",
      "Reloj", "Slack", "Strava", "SUBE", "Teléfono", "Telegram", "Uber", "Ualá", "Waze", "Zoom", "Spotify", "YouTube",
      "WhatsApp", "Discord", "Outlook", "Teams", "Booking", "Airbnb", "Cabify", "Brubank", "Naranja X", "Personal")
    val prompt = VocabularyHints.build(places = listOf("Casa", "Trabajo"), learnedPhrases = listOf("apagá la linterna"),
      apps = apps, custom = listOf("Jésica", "Cosme"))!!
    // Cut by the 600 characters, as before, not by the tokens: the next app would not have fitted anyway.
    val next = apps.first { !prompt.contains(it) }
    assertTrue(prompt.length + 2 + next.length > 600)
    assertTrue(VocabularyHints.estimateTokens(prompt) <= VocabularyHints.GROQ_PROMPT_TOKENS)
  }

  @Test fun aPromptFarOverGroqsTokenLimitIsCut() {
    val heavy = (1..80).map { "Ñañañá$it" }
    val prompt = VocabularyHints.build(custom = heavy)!!
    assertTrue("cut by the tokens, well before 600 characters", prompt.length < 500)
    assertTrue(VocabularyHints.estimateTokens(prompt) <= VocabularyHints.GROQ_PROMPT_TOKENS)
    assertTrue(prompt.startsWith("Podés escuchar pedidos con estas palabras y nombres. Instinct,"))
  }
}
