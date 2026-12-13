package com.example.speech

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.PcmTap
import com.example.audio.RecordedAudio
import com.example.audio.SpeculationListener
import com.example.audio.VoiceSessionPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class DictationControllerTest {
  private val files = mutableListOf<File>()

  @After fun cleanUp() { files.forEach { it.delete() } }

  /** A microphone whose state the test moves; [finish] hands over a new file per phrase. */
  private inner class Capture : FloatingAudioCapture {
    var state = VoiceSessionPolicy.State.LISTENING
    var error: String? = null
    var starts = 0
    var cancels = 0
    var failStart = false
    var running = false
    var nextHasSpeech = true
    override val snapshot get() = FloatingVoiceCapture.Snapshot(state = state, error = error)
    override fun start(): Result<Unit> {
      if (failStart) return Result.failure(IllegalStateException("mic"))
      starts++; running = true; state = VoiceSessionPolicy.State.LISTENING
      return Result.success(Unit)
    }
    override fun finish(): RecordedAudio? {
      running = false
      if (!nextHasSpeech) return null
      val file = File.createTempFile("dictation", ".m4a").also { files += it }
      return RecordedAudio(file, "audio/mp4")
    }
    override fun cancel() { cancels++; running = false }
    override fun setSpeculationListener(listener: SpeculationListener?) {}
    override fun setPcmTap(tap: PcmTap?) {}
  }

  /** The loop runs in the background scope, which advanceUntilIdle does not wait for: virtual time moves instead. */
  private fun TestScope.settle() { testScheduler.advanceTimeBy(1_000); runCurrent() }

  private fun TestScope.controller(capture: Capture, transcribe: suspend (File) -> String) =
    DictationController(backgroundScope, capture, transcribe, StandardTestDispatcher(testScheduler), pollMillis = 10)

  @Test fun phrasesAreJoinedInOrderAndTheMicrophoneReopens() = runTest {
    val capture = Capture()
    val first = CompletableDeferred<String>()
    val answers = ArrayDeque(listOf<suspend () -> String>({ first.await() }, { "y la segunda" }))
    val dictation = controller(capture) { answers.removeFirst().invoke() }

    assertTrue(dictation.start())
    capture.state = VoiceSessionPolicy.State.RECORDING
    runCurrent(); testScheduler.advanceTimeBy(20); runCurrent()
    assertTrue(dictation.state.value.hearing)
    capture.state = VoiceSessionPolicy.State.SEND
    testScheduler.advanceTimeBy(20); runCurrent()
    assertEquals(2, capture.starts)
    capture.state = VoiceSessionPolicy.State.SEND
    testScheduler.advanceTimeBy(20); runCurrent()
    assertEquals(3, capture.starts)
    // The second phrase arrives first; the text keeps the spoken order.
    assertEquals("y la segunda", dictation.state.value.text)
    assertEquals(1, dictation.state.value.pending)
    first.complete("La primera")
    runCurrent()
    assertEquals("La primera y la segunda", dictation.state.value.text)
    assertEquals(DictationController.Phase.LISTENING, dictation.state.value.phase)
  }

  @Test fun stopKeepsThePhraseInProgressAndEndsDone() = runTest {
    val capture = Capture()
    val dictation = controller(capture) { "hola mundo" }
    dictation.start()
    capture.state = VoiceSessionPolicy.State.RECORDING
    runCurrent()
    dictation.stop()
    assertEquals(DictationController.Phase.FINISHING, dictation.state.value.phase)
    settle()
    assertEquals(DictationController.Phase.DONE, dictation.state.value.phase)
    assertEquals("hola mundo", dictation.state.value.text)
    assertFalse(capture.running)
    assertFalse(dictation.active)
    // The audio of each phrase is deleted once transcribed.
    assertTrue(files.none { it.exists() })
  }

  @Test fun silenceOnlyReopensTheMicrophone() = runTest {
    val capture = Capture()
    var calls = 0
    val dictation = controller(capture) { calls++; "x" }
    dictation.start()
    capture.nextHasSpeech = false
    capture.state = VoiceSessionPolicy.State.IDLE
    testScheduler.advanceTimeBy(20); runCurrent()
    assertEquals(2, capture.starts)
    assertEquals(0, calls)
    assertEquals(DictationController.Phase.LISTENING, dictation.state.value.phase)
  }

  @Test fun aFailedPhraseIsCountedAndTheRestKept() = runTest {
    val capture = Capture()
    val answers = ArrayDeque(listOf<suspend () -> String>({ throw TranscriptionException("Sin conexión.") }, { "sigue" }))
    val dictation = controller(capture) { answers.removeFirst().invoke() }
    dictation.start()
    capture.state = VoiceSessionPolicy.State.SEND
    testScheduler.advanceTimeBy(20); runCurrent()
    capture.state = VoiceSessionPolicy.State.RECORDING
    runCurrent()
    dictation.stop()
    settle()
    val state = dictation.state.value
    assertEquals(DictationController.Phase.DONE, state.phase)
    assertEquals("sigue", state.text)
    assertEquals(1, state.failed)
    assertEquals("Sin conexión.", state.error)
  }

  @Test fun closeDiscardsEverythingAndLateTextChangesNothing() = runTest {
    val capture = Capture()
    val late = CompletableDeferred<String>()
    val dictation = controller(capture) { late.await() }
    dictation.start()
    capture.state = VoiceSessionPolicy.State.SEND
    testScheduler.advanceTimeBy(20); runCurrent()
    dictation.close()
    late.complete("tarde")
    settle()
    assertEquals(DictationController.State(), dictation.state.value)
    assertEquals(1, capture.cancels)
    // Closing when nothing is dictated never touches the panel's own capture.
    dictation.close()
    assertEquals(1, capture.cancels)
  }

  @Test fun aMicrophoneThatDoesNotOpenSaysSo() = runTest {
    val capture = Capture().apply { failStart = true }
    val dictation = controller(capture) { "x" }
    assertFalse(dictation.start())
    assertEquals(DictationController.MICROPHONE_UNAVAILABLE, dictation.state.value.error)
    assertFalse(dictation.active)
  }

  @Test fun aCaptureErrorEndsWithWhatWasSaid() = runTest {
    val capture = Capture()
    val dictation = controller(capture) { "antes del error" }
    dictation.start()
    capture.state = VoiceSessionPolicy.State.SEND
    testScheduler.advanceTimeBy(20); runCurrent()
    capture.nextHasSpeech = false
    capture.error = "Android silenció el micrófono."
    settle()
    val state = dictation.state.value
    assertEquals(DictationController.Phase.DONE, state.phase)
    assertEquals("antes del error", state.text)
    assertEquals("Android silenció el micrófono.", state.error)
  }

  /** A finished dictation with [said] as its text. */
  private fun TestScope.finished(
    said: String,
    rewriter: (suspend (String, String) -> DictationRewriter.Outcome)? = null,
  ): DictationController {
    val capture = Capture()
    val dictation = DictationController(backgroundScope, capture, { said }, StandardTestDispatcher(testScheduler),
      pollMillis = 10, rewriter = rewriter)
    dictation.start()
    capture.state = VoiceSessionPolicy.State.RECORDING
    runCurrent()
    dictation.stop()
    settle()
    assertEquals(DictationController.Phase.DONE, dictation.state.value.phase)
    return dictation
  }

  @Test fun anEditReplacesTheTextAndUndoRestoresIt() = runTest {
    val dictation = finished("hola mundo")
    assertTrue(dictation.edit("Hola, mundo."))
    assertEquals("Hola, mundo.", dictation.state.value.text)
    assertEquals("hola mundo", dictation.state.value.previous)
    dictation.undo()
    assertEquals("hola mundo", dictation.state.value.text)
    assertEquals(null, dictation.state.value.previous)
  }

  @Test fun nothingIsEditedWhileListening() = runTest {
    val capture = Capture()
    val dictation = controller(capture) { "x" }
    dictation.start()
    assertFalse(dictation.edit("otro"))
    assertFalse(dictation.rewrite("corregí"))
    assertEquals("", dictation.state.value.text)
  }

  @Test fun theAiAnswerReplacesTheTextOnce() = runTest {
    val asked = mutableListOf<Pair<String, String>>()
    val dictation = finished("eh hola este mundo") { text, instruction ->
      asked += text to instruction
      DictationRewriter.Outcome.Done("Hola, mundo.", "Gemini")
    }
    assertTrue(dictation.rewrite("sacale las muletillas"))
    assertTrue(dictation.state.value.rewriting)
    // A second touch while it works is ignored.
    assertFalse(dictation.rewrite("otra cosa"))
    settle()
    assertEquals(listOf("eh hola este mundo" to "sacale las muletillas"), asked)
    val state = dictation.state.value
    assertFalse(state.rewriting)
    assertEquals("Hola, mundo.", state.text)
    assertEquals("eh hola este mundo", state.previous)
    assertEquals(null, state.rewriteError)
  }

  @Test fun aFailedAiAnswerKeepsTheTextAndSaysWhy() = runTest {
    val dictation = finished("hola mundo") { _, _ -> DictationRewriter.Outcome.Failed("Sin conexión.") }
    dictation.rewrite("hacelo formal")
    settle()
    val state = dictation.state.value
    assertEquals("hola mundo", state.text)
    assertEquals("Sin conexión.", state.rewriteError)
    assertEquals(null, state.previous)
  }

  @Test fun closingDropsALateAiAnswer() = runTest {
    val answer = CompletableDeferred<DictationRewriter.Outcome>()
    val dictation = finished("hola mundo") { _, _ -> answer.await() }
    dictation.rewrite("hacelo formal")
    runCurrent()
    dictation.close()
    answer.complete(DictationRewriter.Outcome.Done("Tarde.", "Gemini"))
    settle()
    assertEquals(DictationController.State(), dictation.state.value)
  }

  @Test fun aDestinationGetsTheTextOnScreenAndTheLastOneGoesFirst() = runTest {
    val memory = DictationController.DestinationMemory.InMemory()
    val capture = Capture()
    val dictation = DictationController(backgroundScope, capture, { "hola mundo" }, StandardTestDispatcher(testScheduler),
      pollMillis = 10, destinations = memory)
    assertEquals(DictationController.Destination.DEFAULT, dictation.state.value.destinations)
    dictation.start()
    capture.state = VoiceSessionPolicy.State.RECORDING
    runCurrent()
    assertEquals("nothing goes while listening", null, dictation.choose(DictationController.Destination.NOTE))
    dictation.stop()
    settle()
    assertTrue(dictation.edit("Hola, mundo."))
    val delivery = dictation.choose(DictationController.Destination.NOTE)!!
    assertEquals("Hola, mundo.", delivery.text)
    assertTrue(dictation.isCurrent(delivery))
    assertEquals(DictationController.Destination.NOTE, memory.read())
    assertEquals(listOf(DictationController.Destination.NOTE, DictationController.Destination.SEND,
      DictationController.Destination.AGENT, DictationController.Destination.COPY), dictation.state.value.destinations)
    // Remembered across dictations.
    dictation.close()
    assertEquals(DictationController.Destination.NOTE, dictation.state.value.destinations.first())
    assertEquals(null, dictation.choose(DictationController.Destination.REPLY))
  }

  @Test fun aLateRewriteNeverChangesADestinationAlreadyChosen() = runTest {
    val answer = CompletableDeferred<DictationRewriter.Outcome>()
    val dictation = finished("hola mundo") { _, _ -> answer.await() }
    val send = dictation.choose(DictationController.Destination.SEND)!!
    assertEquals("hola mundo", send.text)
    assertTrue(dictation.rewrite("hacelo formal"))
    assertFalse("the chips are gone while «IA» works", dictation.state.value.choosable)
    assertEquals(null, dictation.choose(DictationController.Destination.SEND))
    answer.complete(DictationRewriter.Outcome.Done("Hola, mundo.", "Gemini"))
    settle()
    assertEquals("Hola, mundo.", dictation.state.value.text)
    assertEquals("what was chosen keeps its own text", "hola mundo", send.text)
    assertFalse("and it is no longer the text on screen", dictation.isCurrent(send))
    val again = dictation.choose(DictationController.Destination.SEND)!!
    assertEquals("Hola, mundo.", again.text)
    assertTrue(dictation.isCurrent(again))
    dictation.undo()
    assertFalse(dictation.isCurrent(again))
  }

  @Test fun aNewDictationInvalidatesASendInProgress() = runTest {
    val dictation = finished("hola mundo")
    val send = dictation.choose(DictationController.Destination.SEND)!!
    dictation.close()
    assertFalse(dictation.isCurrent(send))
  }

  @Test fun aReplyDictationOffersItsReplyFirst() = runTest {
    val capture = Capture()
    val dictation = controller(capture) { "sí, llego a las 8" }
    assertTrue(dictation.start(replyTo = "Juan"))
    assertEquals("Juan", dictation.state.value.replyTo)
    capture.state = VoiceSessionPolicy.State.RECORDING
    runCurrent()
    dictation.stop()
    settle()
    assertEquals(DictationController.Destination.REPLY, dictation.state.value.destinations.first())
    val reply = dictation.choose(DictationController.Destination.REPLY)!!
    assertEquals("Juan", reply.replyTo)
    assertEquals("sí, llego a las 8", reply.text)
  }
}
