package com.example.ui

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.speech.DictationController
import com.example.speech.DictationRecord
import com.example.speech.DictationRecord.Fragment
import com.example.speech.DictationRecord.Phrase
import com.example.speech.DictationRecord.Status
import com.example.speech.DictationStore
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class RecentDictationsTest {
  @get:Rule val folder = TemporaryFolder()

  private object NoMicrophone : FloatingAudioCapture {
    override val snapshot = FloatingVoiceCapture.Snapshot()
    override fun start(): Result<Unit> = error("The microphone never opens by itself")
    override fun finish() = null
    override fun cancel() = Unit
  }

  @Test fun aCutDictationIsAnnouncedOnceOpensOnTheCardAndDeletingCanBeUndone() = runTest {
    val done = DictationRecord("a1", 2_000, "ya\nterminado", listOf(Fragment(0, Phrase.DONE, "ya\nterminado")), status = Status.DONE)
    val cut = DictationRecord("b2", 1_000, "a medias", listOf(Fragment(0, Phrase.DONE, "a medias"), Fragment(1, Phrase.LOST)))
    File(folder.root, DictationStore.FILE).writeText(JSONArray(listOf(done.encode(), cut.encode())).toString())
    val io = StandardTestDispatcher(testScheduler)
    fun recent(): RecentDictations {
      val store = DictationStore(folder.root, backgroundScope, io, now = { 5_000 }).also { it.load() }
      return RecentDictations(store, DictationController(backgroundScope, NoMicrophone, { "" }, io, store = store), backgroundScope)
    }
    val recent = recent(); runCurrent()
    val listed = recent.listed.first()
    assertEquals(listOf(null, "Sin terminar · Incompleto"), listed.map(RecentDictations::mark))
    assertEquals("ya terminado", RecentDictations.words(listed.first()))
    assertEquals("b2", recent.recovered.value?.id)
    recent.announced("b2"); runCurrent()
    recent().let { again -> runCurrent(); assertNull(again.recovered.value) }

    assertTrue(recent.open("b2")); runCurrent()
    assertNull(recent.recovered.value)
    assertEquals(listOf("a1"), recent.listed.first().map { it.id })
    recent.delete("a1"); runCurrent()
    assertTrue(recent.undoable.value)
    recent.restore(); runCurrent()
    assertEquals(listOf("a1"), recent.listed.first().map { it.id })
  }
}
