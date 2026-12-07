package com.example.speech

import com.example.backup.CustomVocabularySection
import java.io.File
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CustomVocabularyStoreTest {
  private val dir = kotlin.io.path.createTempDirectory().toFile()
  private val file = File(dir, CustomVocabularyStore.FILE)
  private val seeds = listOf("Insto", "Shizuku", "poné")
  private fun store() = CustomVocabularyStore(file, seeds)
  private fun suggestion(text: String, enabled: Boolean = false) = CustomVocabularyStore.Term(text, enabled, suggested = true)

  @After fun cleanUp() { dir.deleteRecursively() }

  @Test fun aNewDictionaryIsEmptyAndSendsNothing() {
    val dictionary = store().load()
    assertTrue(dictionary.enabled)
    assertEquals(emptyList<String>(), dictionary.promptTerms)
    assertFalse(file.exists())
  }

  @Test fun the144FileIsReadAsItWasWithoutSuggestions() {
    file.writeText("""["Jésica","Insto"]""")
    val dictionary = store().load()
    assertEquals(listOf("Jésica", "Insto"), dictionary.promptTerms)
    assertTrue(dictionary.terms.none { it.suggested })
  }

  @Test fun aFileOf177KeepsEveryWordAndPausesOnlyTheTrailingSuggestions() {
    // #177: a word the person added later went first, the suggestions were appended at the end.
    file.writeText("""{"enabled":true,"terms":[{"text":"Bravo"},{"text":"poné"},{"text":"Jésica"},""" +
      """{"text":"Insto"},{"text":"Shizuku","off":true},{"text":"poné"}]}""")
    val dictionary = store().load()
    assertEquals(listOf("Bravo", "poné", "Jésica", "Insto", "Shizuku"), dictionary.terms.map { it.text })
    // «poné» before «Jésica» was put there by the person: it stays active and theirs.
    assertEquals(listOf("Bravo", "poné", "Jésica"), dictionary.promptTerms)
    assertEquals(listOf(suggestion("Insto"), suggestion("Shizuku")), dictionary.terms.takeLast(2))
    assertEquals(2, dictionary.pausedSuggestions)
    // Nothing was written by reading; the first change writes version 2 and the recovery stays.
    store().add("Café")
    assertEquals(CustomVocabularyStore.VERSION, JSONObject(file.readText()).getInt("version"))
    assertEquals(listOf("Café", "Bravo", "poné", "Jésica"), store().load().promptTerms)
  }

  @Test fun aWholeFileOfSuggestionsIsKeptButNotSent() {
    file.writeText("""{"enabled":true,"terms":[{"text":"Insto"},{"text":"Shizuku"},{"text":"poné"}]}""")
    val dictionary = store().load()
    assertEquals(seeds, dictionary.terms.map { it.text })
    assertEquals(emptyList<String>(), dictionary.promptTerms)
  }

  @Test fun suggestionsAreOptionalAndOnlySentOnceSwitchedOn() {
    val store = store()
    store.add("Jésica")
    assertTrue(store.addSuggestions())
    assertFalse(store.addSuggestions())
    assertEquals(listOf("Jésica"), store.load().promptTerms)
    store.setTermEnabled("Shizuku", true)
    assertEquals(listOf("Jésica", "Shizuku"), store.load().promptTerms)
    assertTrue(store.load().terms.first { it.text == "Shizuku" }.suggested)
  }

  @Test fun teachingASuggestionMakesItTheirsAndActive() {
    val store = store()
    store.addSuggestions()
    assertTrue(store.add("shizuku"))
    assertEquals(CustomVocabularyStore.Term("Shizuku"), store.load().terms.first { it.text == "Shizuku" })
    assertFalse(store.add("Shizuku"))
  }

  @Test fun pausedTermsAndTheWholeSwitchLeaveThePromptButStayListed() {
    val store = store()
    listOf("poné", "Shizuku", "Insto").forEach { store.add(it) }
    store.setTermEnabled("shizuku", false)
    assertEquals(listOf("Insto", "poné"), store.load().promptTerms)
    store.setEnabled(false)
    assertEquals(emptyList<String>(), store.load().promptTerms)
    val again = store().load()
    assertFalse(again.enabled)
    assertFalse(again.terms.first { it.text == "Shizuku" }.enabled)
    assertEquals(3, again.terms.size)
  }

  @Test fun addingAvoidsDuplicatesAndRenamingKeepsThePause() {
    val store = store()
    store.add("Insto")
    assertTrue(store.add("Niágara"))
    assertFalse(store.add("NIAGARA"))
    store.setTermEnabled("Niágara", false)
    assertTrue(store.rename("Niágara", "Niagara Launcher"))
    assertFalse(store.rename("Niagara Launcher", "insto"))
    assertEquals(CustomVocabularyStore.Term("Niagara Launcher", enabled = false), store.load().terms.first())
  }

  @Test fun restoringDefaultsPausesSuggestionsAndNeverTouchesTheirWords() {
    val store = store()
    store.add("Flowbox")
    store.setTermEnabled("Flowbox", false)
    store.addSuggestions()
    store.setTermEnabled("Insto", true)
    store.setEnabled(false)
    store.restoreDefaults()
    val dictionary = store.load()
    assertTrue(dictionary.enabled)
    assertEquals(listOf("Flowbox", "Insto", "Shizuku", "poné"), dictionary.terms.map { it.text })
    assertEquals(emptyList<String>(), dictionary.promptTerms)
    assertFalse(dictionary.terms.first().enabled)
  }

  @Test fun thePromptGetsAtMostTheSixtyTermsOf146() {
    val store = store()
    (1..80).forEach { store.add("Palabra$it") }
    assertEquals(80, store.load().terms.size)
    assertEquals(CustomVocabularyStore.MAX_PROMPT_WORDS, store.load().promptTerms.size)
    assertEquals("Palabra80", store.load().promptTerms.first())
  }

  @Test fun everyChangeIsPublishedSoThePromptCacheIsRebuilt() {
    val store = store()
    store.add("Jésica")
    store.setTermEnabled("Jésica", false)
    assertEquals(false, CustomVocabularyStore.updates.value?.terms?.single()?.enabled)
    store.setEnabled(false)
    assertEquals(false, CustomVocabularyStore.updates.value?.enabled)
  }

  @Test fun aBackupKeepsPausesAndSuggestions() = runBlocking {
    val store = store()
    store.add("Jésica")
    store.add("Cosme")
    store.setTermEnabled("Cosme", false)
    store.addSuggestions()
    val before = store.load()
    val exported = CustomVocabularySection(store).export()!!
    file.delete()
    val section = CustomVocabularySection(store())
    section.prepare(exported, com.example.backup.RestoreMode.MERGE, com.example.backup.RestoreOptions()).commit()
    assertEquals(before, store().load())
    assertEquals(listOf("Jésica"), store().load().promptTerms)
  }

  @Test fun aBackupOf177BringsItsSuggestionsPaused() = runBlocking {
    val old = JSONObject("""{"words":["Jésica","Insto","Shizuku"]}""")
    CustomVocabularySection(store()).prepare(old, com.example.backup.RestoreMode.MERGE,
      com.example.backup.RestoreOptions()).commit()
    val dictionary = store().load()
    assertEquals(listOf("Jésica", "Insto", "Shizuku"), dictionary.terms.map { it.text })
    assertEquals(listOf("Jésica"), dictionary.promptTerms)
  }

  @Test fun undoingARestorePutsTheDictionaryBackExactly() = runBlocking {
    val store = store()
    store.add("Cosme")
    store.setTermEnabled("Cosme", false)
    val change = CustomVocabularySection(store).prepare(JSONObject("""{"words":["Jésica"]}"""),
      com.example.backup.RestoreMode.MERGE, com.example.backup.RestoreOptions())
    val before = store.load()
    val undo = change.snapshot()
    change.commit()
    undo.restore()
    assertEquals(before, store.load())
  }
}
