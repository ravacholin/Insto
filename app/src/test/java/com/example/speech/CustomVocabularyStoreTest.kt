package com.example.speech

import java.io.File
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomVocabularyStoreTest {
  private val dir = kotlin.io.path.createTempDirectory().toFile()
  private val file = File(dir, CustomVocabularyStore.FILE)
  private val seeds = listOf("Insto", "Shizuku", "poné")

  @After fun cleanUp() { dir.deleteRecursively() }

  @Test fun aNewDictionaryStartsWithTheSuggestedTermsActive() {
    val dictionary = CustomVocabularyStore(file, seeds).load()
    assertTrue(dictionary.enabled)
    assertEquals(seeds, dictionary.promptTerms)
  }

  @Test fun deletingEveryTermDoesNotBringTheSuggestionsBack() {
    val store = CustomVocabularyStore(file, seeds)
    seeds.forEach(store::remove)
    assertEquals(emptyList<String>(), CustomVocabularyStore(file, seeds).read())
  }

  @Test fun theOldFileKeepsItsWordsFirstAndGetsTheSuggestions() {
    file.writeText("""["Jésica","Insto"]""")
    val dictionary = CustomVocabularyStore(file, seeds).load()
    assertEquals(listOf("Jésica", "Insto", "Shizuku", "poné"), dictionary.terms.map { it.text })
    assertTrue(dictionary.terms.all { it.enabled })
  }

  @Test fun pausedTermsAndTheWholeSwitchLeaveThePromptButStayListed() {
    val store = CustomVocabularyStore(file, seeds)
    store.setTermEnabled("shizuku", false)
    assertEquals(listOf("Insto", "poné"), store.load().promptTerms)
    assertEquals(seeds, store.read())
    store.setEnabled(false)
    assertEquals(emptyList<String>(), store.load().promptTerms)
    // Reopened from disk: the same state.
    val again = CustomVocabularyStore(file, seeds).load()
    assertFalse(again.enabled)
    assertFalse(again.terms.first { it.text == "Shizuku" }.enabled)
  }

  @Test fun addingAvoidsDuplicatesAndRenamingKeepsThePause() {
    val store = CustomVocabularyStore(file, seeds)
    assertTrue(store.add("Niágara"))
    assertFalse(store.add("NIAGARA"))
    store.setTermEnabled("Niágara", false)
    assertTrue(store.rename("Niágara", "Niagara Launcher"))
    assertFalse(store.rename("Niagara Launcher", "insto"))
    assertEquals(CustomVocabularyStore.Term("Niagara Launcher", enabled = false), store.load().terms.first())
  }

  @Test fun restoringTurnsEverythingOnAndBringsBackSuggestionsWithoutDeletingWords() {
    val store = CustomVocabularyStore(file, seeds)
    store.add("Flowbox")
    store.remove("poné")
    store.setTermEnabled("Insto", false)
    store.setTermEnabled("Flowbox", false)
    store.setEnabled(false)
    store.restoreDefaults()
    val dictionary = store.load()
    assertTrue(dictionary.enabled)
    assertEquals(listOf("Flowbox", "Insto", "Shizuku", "poné"), dictionary.terms.map { it.text })
    assertEquals(listOf("Insto", "Shizuku", "poné"), dictionary.promptTerms)
  }

  @Test fun replacingFromABackupKeepsPausedTermsPaused() {
    val store = CustomVocabularyStore(file, seeds)
    store.setTermEnabled("Shizuku", false)
    store.replace(listOf("Shizuku", "Cosme"))
    assertEquals(listOf("Cosme"), store.load().promptTerms)
    assertEquals(listOf("Shizuku", "Cosme"), store.read())
  }
}
