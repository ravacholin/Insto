package com.example.speech

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceSessionPolicy
import com.example.phone.DurableFiles
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.113.0: nothing dictated is lost ([DictationStore] and what [DictationController] does with it). */
@OptIn(ExperimentalCoroutinesApi::class)
class DictationStoreTest {
  @get:Rule val folder = TemporaryFolder()
  private var wall = 1_000L * 24 * 60 * 60 * 1000
  private lateinit var directory: File
  private val list get() = File(directory, DictationStore.FILE)
  private val audios get() = File(directory, DictationStore.AUDIO).listFiles().orEmpty().toList()

  @Before fun setUp() { directory = folder.newFolder("no_backup") }
  @After fun tearDown() { DurableFiles.beforeCommit = null }

  /** Every phrase has voice; its recording holds its number, so what is transcribed is told apart. */
  private inner class Capture : FloatingAudioCapture {
    var state = VoiceSessionPolicy.State.LISTENING
    var running = false
    var phrases = 0
    override val snapshot get() = FloatingVoiceCapture.Snapshot(state = state)
    override fun start(): Result<Unit> { running = true; state = VoiceSessionPolicy.State.LISTENING; return Result.success(Unit) }
    override fun takeFinalization(): () -> RecordedAudio? {
      if (!running) return { null }
      running = false
      val number = phrases++
      return { RecordedAudio(File(folder.root, "phrase$number.m4a").apply { writeText("$number"); setLastModified(wall) }, "audio/mp4") }
    }
    override fun finish() = takeFinalization()()
    override fun cancel() { running = false }
  }

  private fun TestScope.store(max: Long = DictationStore.MAX_AUDIO_BYTES) =
    DictationStore(directory, backgroundScope, StandardTestDispatcher(testScheduler), { wall }, max)

  private fun TestScope.controller(capture: Capture, store: DictationStore, screen: CoroutineScope = backgroundScope,
    rewriter: (suspend (String, String) -> DictationRewriter.Outcome)? = null, transcribe: suspend (String) -> String) =
    DictationController(screen, capture, { transcribe(it.readText()) }, StandardTestDispatcher(testScheduler), pollMillis = 10,
      rewriter = rewriter, store = store, today = { wall++ })

  private fun TestScope.settle() { testScheduler.advanceTimeBy(1_000); runCurrent() }
  private fun TestScope.pause(capture: Capture) { capture.state = VoiceSessionPolicy.State.SEND; testScheduler.advanceTimeBy(30); runCurrent() }
  private fun TestScope.dictate(dictation: DictationController, capture: Capture, pauses: Int = 0) {
    assertTrue(dictation.start())
    repeat(pauses) { pause(capture) }
    dictation.stop()
    settle()
  }

  @Test fun aNewDictationKeepsTheFinishedOneAndClosingKeepsItToo() = runTest {
    val store = store(); val capture = Capture()
    val dictation = controller(capture, store) { "texto $it" }
    dictate(dictation, capture)
    assertTrue(dictation.start(replyTo = "Juan"))
    assertTrue(dictation.state.value.keptPrevious)
    dictation.stop(); settle()
    dictation.close(); settle()
    assertEquals(DictationController.Phase.OFF, dictation.state.value.phase)
    val again = store().also { it.load() }; runCurrent()
    assertEquals(listOf("texto 1" to "Juan", "texto 0" to null), again.records.value.map { it.text to it.replyTo })
    assertTrue(again.records.value.all { it.status == DictationRecord.Status.DONE })
    assertTrue(audios.isEmpty())
  }

  @Test fun discardingErasesTextRecordingsAndCopies() = runTest {
    val store = store(); val capture = Capture()
    val dictation = controller(capture, store) { if (it == "0") "un secreto" else throw IOException() }
    dictation.start()
    pause(capture); pause(capture)
    assertEquals(1, audios.size)
    dictation.discard(); settle()
    assertTrue(store.records.value.isEmpty())
    assertTrue(audios.isEmpty())
    assertTrue(directory.walk().filter { it.isFile }.none { "secreto" in it.readText() })
    assertFalse(capture.running)
  }

  @Test fun aFailedPhraseKeepsItsRecordingAndRetryPutsItInItsPlaceOnce() = runTest {
    val store = store(); val capture = Capture()
    var online = false; var calls = 0
    val dictation = controller(capture, store) { calls++; if (it == "1" && !online) throw IOException("Sin conexión.") else "p$it" }
    dictate(dictation, capture, pauses = 2)
    assertEquals("p0 p2", dictation.state.value.text)
    assertEquals(1, dictation.state.value.failed)
    assertEquals(1, audios.size)
    assertTrue(dictation.retry()); settle()
    assertEquals("it stays kept after failing again", 1, audios.size)
    assertEquals("Sin conexión.", dictation.state.value.error)
    online = true; calls = 0
    assertTrue(dictation.retry())
    assertFalse("a second touch adds nothing", dictation.retry())
    settle()
    assertEquals(1, calls)
    assertEquals("p0 p1 p2", dictation.state.value.text)
    assertEquals(0, dictation.state.value.failed)
    assertNull(dictation.state.value.error)
    assertTrue(audios.isEmpty())
    assertEquals("p0 p1 p2", store.records.value.single().text)
  }

  @Test fun recoveredTextGoesToTheEndOfAnEditedOneAndUndoKeepsIt() = runTest {
    val store = store(); val capture = Capture()
    var online = false
    val dictation = controller(capture, store) { if (it == "0" && !online) throw IOException() else "p$it" }
    dictate(dictation, capture, pauses = 1)
    assertTrue(dictation.edit("Editado."))
    online = true
    dictation.retry(); settle()
    assertEquals("Editado.\n\np0", dictation.state.value.text)
    assertTrue(dictation.state.value.appended)
    dictation.undo()
    assertEquals("p1\n\np0", dictation.state.value.text)
  }

  @Test fun aLateRetryCompletesItsOwnDictationAndNotTheOneOnScreen() = runTest {
    val store = store(); val capture = Capture()
    val late = CompletableDeferred<String>(); var failing = true
    val dictation = controller(capture, store) { if (it != "0") "otro" else if (failing) throw IOException() else late.await() }
    dictate(dictation, capture)
    val first = dictation.state.value.id!!
    failing = false
    dictation.retry(); runCurrent()
    dictate(dictation, capture)
    late.complete("tarde"); settle()
    assertEquals("otro", dictation.state.value.text)
    assertEquals("tarde", store.records.value.single { it.id == first }.text)
    assertTrue(audios.isEmpty())
  }

  @Test fun theScreenDestroyedClosesTheMicrophoneAndKeepsThePhraseInProgress() = runTest {
    val store = store(); val capture = Capture()
    val screen = CoroutineScope(StandardTestDispatcher(testScheduler) + Job())
    val dictation = controller(capture, store, screen) { if (it == "0") "listo" else CompletableDeferred<String>().await() }
    dictation.start()
    pause(capture); pause(capture)
    screen.cancel() // As ViewModel.clear, before onCleared.
    dictation.close()
    assertFalse(capture.running)
    settle()
    val record = store.records.value.single()
    assertEquals("listo", record.text)
    assertEquals(listOf(1, 2), record.waiting)
    assertEquals(DictationRecord.Status.INTERRUPTED, record.status)
    assertEquals(2, audios.size)
  }

  @Test fun aDeadProcessLeavesTheDictationToBeOpenedAndRetriedAndSaysSoOnce() = runTest {
    val capture = Capture()
    val before = controller(capture, store()) { if (it == "0") "antes" else CompletableDeferred<String>().await() }
    before.start(replyTo = "Ana")
    pause(capture); pause(capture)
    // The process dies here: nothing else of [before] runs on the new store's list.
    val store = store().also { it.load() }; runCurrent()
    val cut = store.records.value.single()
    assertTrue(cut.announce)
    assertEquals(DictationRecord.Status.INTERRUPTED, cut.status)
    val after = controller(Capture(), store) { "recuperado" }
    assertTrue(after.open(cut.id)); runCurrent()
    assertEquals("antes" to "Ana", after.state.value.run { text to replyTo })
    after.retry(); settle()
    assertEquals("antes recuperado", after.state.value.text)
    val again = store().also { it.load() }; runCurrent()
    assertFalse(again.records.value.single().announce)
  }

  @Test fun aFullDiskKeepsTheTextOnScreenAndDoesNotStartAnother() = runTest {
    val store = store(); val capture = Capture()
    val dictation = controller(capture, store) { "p$it" }
    dictation.start()
    pause(capture)
    DurableFiles.beforeCommit = { throw IOException("ENOSPC") }
    dictation.stop(); settle()
    assertEquals("p0 p1", dictation.state.value.text)
    assertTrue(dictation.state.value.unsaved)
    assertEquals("its recording is the only durable thing there is", 1, audios.size)
    assertFalse(dictation.start())
    assertEquals(DictationController.NOT_SAVED, dictation.state.value.error)
    assertEquals("p0 p1", dictation.state.value.text)
    DurableFiles.beforeCommit = null
    assertFalse(dictation.start()); settle()
    assertFalse(dictation.state.value.unsaved)
    assertTrue(dictation.start())
    assertTrue(store.records.value.any { it.text == "p0 p1" })
  }

  @Test fun aDamagedRecordDoesNotTakeTheOthers() = runTest {
    val store = store(); val capture = Capture()
    val dictation = controller(capture, store) { "p$it" }
    dictate(dictation, capture); dictate(dictation, capture)
    val broken = org.json.JSONArray(list.readText()).apply { getJSONObject(0).put("status", "?") }
    list.writeText(broken.toString())
    val again = store().also { it.load() }; runCurrent()
    assertEquals(listOf("p0"), again.records.value.map { it.text })
    assertTrue(DurableFiles.copiesOf(list).isNotEmpty())
    list.writeText("[{\"text\":\"a medio escri")
    val last = store().also { it.load() }; runCurrent()
    assertNotEquals("the previous copy is used", 0, last.records.value.size)
  }

  @Test fun limitsOfNumberAgeAndSizeNeverTouchTheOneOnScreen() = runTest {
    val store = store(max = 2); val capture = Capture()
    val dictation = controller(capture, store) { throw IOException() }
    dictate(dictation, capture, pauses = 3)
    assertEquals("the one on screen keeps every recording", 4, audios.size)
    val first = dictation.state.value.id!!
    dictate(dictation, capture)
    val old = store.records.value.single { it.id == first }
    assertEquals(3, old.lost)
    assertEquals(2, audios.size)
    wall += DictationStore.MAX_AUDIO_AGE_MS + 60_000
    dictation.close()
    store.load(); runCurrent()
    assertTrue(audios.isEmpty())
    assertEquals(2, store.records.value.size)
    val many = controller(capture, store) { "p$it" }
    repeat(DictationStore.MAX_DICTATIONS + 3) { dictate(many, capture) }
    assertEquals(DictationStore.MAX_DICTATIONS, store.records.value.size)
    wall += DictationStore.MAX_AGE_MS + 60_000
    store.load(); runCurrent()
    assertEquals(listOf(many.state.value.id), store.records.value.map { it.id })
  }

  @Test fun aDeletedOneComesBackWithItsRecordings() = runTest {
    val store = store(); val capture = Capture()
    val dictation = controller(capture, store) { if (it == "0") "uno" else throw IOException() }
    dictate(dictation, capture, pauses = 1)
    val id = dictation.state.value.id!!
    dictation.close()
    store.remove(id); runCurrent()
    assertTrue(store.records.value.isEmpty())
    store.restore(); runCurrent()
    assertEquals(listOf(1), store.records.value.single().waiting)
    assertEquals(1, audios.size)
    store.remove(id); store.forget(); runCurrent()
    assertTrue(audios.isEmpty())
    dictate(dictation, capture); dictation.close()
    store.removeAll(); runCurrent()
    assertTrue(store.records.value.isEmpty())
    assertTrue(directory.walk().filter { it.isFile }.none { "uno" in it.readText() })
  }

  @Test fun errorsOfADamagedListNeverQuoteTheText() {
    var seen: Throwable? = null
    val text = "[{\"text\":\"un secreto"
    list.writeText(text)
    runTest { store().load(); runCurrent() }
    // org.json quotes its whole input in the message; the store's own decoder never lets it through.
    try { org.json.JSONArray(text) } catch (e: Exception) { seen = e }
    assertTrue(seen != null)
    val decode = DictationStore.Companion::class.java.getDeclaredMethod("decode", String::class.java).apply { isAccessible = true }
    val error = runCatching { decode.invoke(DictationStore.Companion, text) }.exceptionOrNull()!!
    assertFalse("secreto" in error.stackTraceToString())
  }
}
