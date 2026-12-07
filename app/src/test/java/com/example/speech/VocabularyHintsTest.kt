package com.example.speech

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VocabularyHintsTest {
  @Test fun theDictionaryComesFirstThenTheOtherSourcesInOrder() {
    val prompt = VocabularyHints.build(
      routines = listOf("Arranque"),
      places = listOf("casa"),
      apps = listOf("VLC"),
      contacts = listOf("Inés"),
      includeContacts = true,
      custom = listOf("Shizuku", "poné"),
    )!!
    assertEquals("Shizuku, poné, Instinct, WhatsApp, Spotify, YouTube, linterna, cronómetro, temporizador, alarma, " +
      "No molestar, Arranque, casa, VLC, Inés", prompt)
  }

  @Test fun isAPlainListWithoutInstructions() {
    val prompt = VocabularyHints.build(custom = CustomVocabularyStore.SEEDS)!!
    assertTrue(prompt.startsWith("Insto, Instinct, Omniremote"))
    assertFalse(prompt.contains("Podés"))
    assertFalse(prompt.contains("."))
  }

  @Test fun theSuggestedDictionaryFitsGroqsLimitByAWideMargin() {
    val prompt = VocabularyHints.build(custom = CustomVocabularyStore.SEEDS)!!
    assertTrue(VocabularyHints.estimateTokens(prompt) <= VocabularyHints.MAX_TOKENS)
    assertTrue(VocabularyHints.MAX_TOKENS < VocabularyHints.GROQ_PROMPT_TOKENS)
    CustomVocabularyStore.SEEDS.forEach { assertTrue(it, prompt.contains(it)) }
  }

  @Test fun stopsAtTheFirstWholeTermThatDoesNotFitTheTokenBudget() {
    // Distinct names without digits: «Aplicación bc», «Aplicación bd»…
    val apps = (10..210).map { n -> "Aplicación " + n.toString().map { 'a' + (it - '0') }.joinToString("") }
    val prompt = VocabularyHints.build(apps = apps)!!
    assertTrue(VocabularyHints.estimateTokens(prompt) <= VocabularyHints.MAX_TOKENS)
    val kept = prompt.split(", ").size
    val next = VocabularyHints.build(apps = apps, maxTokens = Int.MAX_VALUE)!!.split(", ").take(kept + 1).joinToString(", ")
    assertTrue("The next whole term would pass the budget", VocabularyHints.estimateTokens(next) > VocabularyHints.MAX_TOKENS)
    // The highest priority terms are never the ones dropped.
    assertTrue(VocabularyHints.build(apps = apps, custom = listOf("Shizuku"))!!.startsWith("Shizuku, Instinct"))
  }

  @Test fun estimatesTokensPessimisticallyFromUtf8Bytes() {
    assertEquals(0, VocabularyHints.estimateTokens(""))
    assertEquals(1, VocabularyHints.estimateTokens("a"))
    assertEquals(2, VocabularyHints.estimateTokens("poné")) // 5 bytes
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
}
