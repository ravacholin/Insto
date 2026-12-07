package com.example.ui

import com.example.speech.CustomVocabularyStore
import com.example.speech.VocabularyHints
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PhraseWordsTest {
  @Test
  fun `a touch finds the word and a correction changes only that word`() {
    val phrase = "Mandale a Yésica que llego tarde."
    val word = PhraseWords.at(phrase, 12)!!
    assertEquals("Yésica", word.text)
    assertEquals("Mandale a Jésica que llego tarde.", PhraseWords.replace(phrase, word, " Jésica "))
    assertNull(PhraseWords.at(phrase, 7))
    assertEquals(phrase, PhraseWords.replace(phrase, word, "  "))
  }

  @Test
  fun `taught words are kept once, cleaned, and restoring only adds`() {
    val dir = kotlin.io.path.createTempDirectory().toFile()
    try {
      val store = CustomVocabularyStore(File(dir, CustomVocabularyStore.FILE))
      assertTrue(store.add(" «Jésica», "))
      assertFalse(store.add("jesica"))
      assertTrue(store.add("Ñandubay"))
      assertEquals(listOf("Ñandubay", "Jésica"), store.read())
      assertEquals(listOf("Ñandubay", "Jésica", "Quilmes"), CustomVocabularyStore.merge(store.read(), listOf("JÉSICA", "Quilmes", "")))
      assertTrue(store.rename("Jésica", "Yésica"))
      store.remove("ñandubay")
      assertEquals(listOf("Yésica"), store.read())
    } finally {
      dir.deleteRecursively()
    }
  }

  @Test
  fun `the person's words go before the apps and within the limit`() {
    val prompt = VocabularyHints.build(apps = List(200) { "Aplicación $it" }, custom = listOf("Jésica"))!!
    assertTrue(prompt.contains("Jésica"))
    assertTrue(prompt.indexOf("Jésica") < prompt.indexOf("Aplicación 0"))
    assertTrue(prompt.length <= 600)
  }
}
