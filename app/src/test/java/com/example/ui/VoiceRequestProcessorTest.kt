package com.example.ui

import com.example.audio.FloatingAudioCapture
import com.example.audio.FloatingVoiceCapture
import com.example.audio.RecordedAudio
import com.example.audio.VoiceLatency
import com.example.phone.HealthCode
import com.example.phone.LocalCounters
import com.example.session.SessionState
import com.example.speech.AudioTranscriber
import com.example.speech.FallbackAudioTranscriber
import com.example.speech.LiveTranscriptionController
import com.example.speech.LocalTranscriber
import com.example.speech.LocalTranscription
import com.example.speech.TranscriptionException
import com.example.speech.TranscriptionSource
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [VoiceRequestProcessor] with a fake capture and a fake remote recognizer: no Android, no network. What the view
 * model does with each outcome is covered by the voice flow tests (Robolectric).
 */
@OptIn(ExperimentalCoroutinesApi::class)
class VoiceRequestProcessorTest {
  private val files = mutableListOf<File>()
  @After fun cleanUp() { files.forEach(File::delete); LocalCounters.drain() }

  private fun recording(): RecordedAudio =
    RecordedAudio(File.createTempFile("voice-request", ".m4a").apply { writeBytes(ByteArray(8_000)); files += this }, "audio/mp4")

  private class Capture(var finish: () -> RecordedAudio? = { null }) : FloatingAudioCapture {
    override var snapshot = FloatingVoiceCapture.Snapshot(lastSpeechMs = 1_200)
    override fun start(): Result<Unit> = Result.success(Unit)
    override fun finish(): RecordedAudio? = finish.invoke()
    override fun cancel() = Unit
  }

  private class Remote(var answer: suspend (File) -> String) : AudioTranscriber {
    var calls = 0
    override suspend fun transcribe(file: File): String { calls++; return answer(file) }
  }

  private object NoLocal : LocalTranscriber {
    override fun isReady() = false
    override suspend fun transcribe(file: File): LocalTranscription = error("not installed")
  }

  private inner class Setup(scope: TestScope, val remote: Remote = Remote { "poné un timer de cinco minutos" }) {
    val capture = Capture()
    val session = FloatingSessionController(capture, StandardTestDispatcher(scope.testScheduler))
    val live = LiveTranscriptionController({ null }, { scope.testScheduler.currentTime })
    val state = MutableStateFlow(FloatingAssistantState(voiceLatency = VoiceLatency()))
    val observed = mutableListOf<HealthCode>()
    val processor = VoiceRequestProcessor(session, live,
      FallbackAudioTranscriber(remote, NoLocal, enabled = { false }, network = { com.example.phone.NetworkAccess.VALIDATED }),
      PanelLatencies({ error("the store is not read while transcribing") }, state), state,
      { scope.testScheduler.currentTime }, { false }, { { code: HealthCode -> observed += code } })

    fun request(generation: Long = session.lifecycle.begin(SessionState.TRANSCRIBING),
      speculation: FloatingSessionController.Speculation? = null) =
      VoiceRequestProcessor.Request(generation, speculation, null, false, VoiceLatency(), 0, null, null)
  }

  @Test fun `a finished capture is retained and transcribed by the chain`() = runTest {
    val setup = Setup(this)
    val audio = recording()
    setup.capture.finish = { audio }
    val request = setup.request()
    val ready = setup.processor.finish(request) as VoiceRequestProcessor.Finished.Ready
    assertSame(audio, ready.audio)
    assertFalse(ready.reusedAudio)
    assertSame("Retained for a retry until the router is done with it", audio, setup.session.pendingAudio)
    val outcome = setup.processor.transcribe(request, ready) as VoiceRequestProcessor.Outcome.Text
    assertEquals("poné un timer de cinco minutos", outcome.text)
    assertEquals(TranscriptionSource.GROQ, outcome.remoteSource)
    assertNull(outcome.local)
    assertFalse(outcome.reusedTranscript)
    assertFalse(setup.session.transcribing)
    assertTrue("The recording is the router's, not deleted here", audio.file.exists())
    assertEquals(listOf(HealthCode.VERIFIED), setup.observed)
    assertTrue(setup.state.value.voiceLatency?.transcriptionMs != null)
  }

  @Test fun `a request replaced while the capture finishes leaves no file behind`() = runTest {
    val setup = Setup(this)
    val audio = recording()
    val request = setup.request()
    setup.capture.finish = { setup.session.lifecycle.begin(SessionState.CAPTURING); audio }
    assertEquals(VoiceRequestProcessor.Finished.Stale, setup.processor.finish(request))
    assertFalse(audio.file.exists())
    assertNull(setup.session.pendingAudio)
  }

  @Test fun `no recording and a paused panel end before any transcription`() = runTest {
    val setup = Setup(this)
    assertEquals(VoiceRequestProcessor.Finished.Missing, setup.processor.finish(setup.request()))
    val audio = recording()
    setup.capture.finish = { audio }
    setup.session.paused = true
    assertEquals(VoiceRequestProcessor.Finished.Paused, setup.processor.finish(setup.request()))
    assertSame("Paused: the audio waits for a retry", audio, setup.session.pendingAudio)
    assertEquals(0, setup.remote.calls)
  }

  @Test fun `a retained transcript is reused without asking any recognizer`() = runTest {
    val setup = Setup(this)
    val audio = recording()
    setup.session.pendingAudio = audio
    setup.session.pendingTranscript = "llamá a Ana"
    val request = setup.request()
    val ready = setup.processor.finish(request) as VoiceRequestProcessor.Finished.Ready
    assertTrue(ready.reusedAudio)
    val outcome = setup.processor.transcribe(request, ready) as VoiceRequestProcessor.Outcome.Text
    assertEquals("llamá a Ana", outcome.text)
    assertTrue(outcome.reusedTranscript)
    assertEquals(0, setup.remote.calls)
    assertTrue("A retry reports nothing again", setup.observed.isEmpty())
  }

  @Test fun `an early transcription of the same utterance replaces the final upload`() = runTest {
    val setup = Setup(this)
    val audio = recording()
    setup.capture.finish = { audio }
    val generation = setup.session.lifecycle.begin(SessionState.CAPTURING)
    setup.session.speculate(this, generation, recording().file, 1_200) { "abrí Spotify" }
    val request = setup.request(generation, setup.session.takeSpeculation(generation))
    val ready = setup.processor.finish(request) as VoiceRequestProcessor.Finished.Ready
    val outcome = setup.processor.transcribe(request, ready) as VoiceRequestProcessor.Outcome.Text
    assertEquals("abrí Spotify", outcome.text)
    assertEquals(0, setup.remote.calls)
    assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.SPECULATION_USED])
  }

  @Test fun `a doubtful transcript fails as doubtful and counts as a working provider`() = runTest {
    val setup = Setup(this, Remote { throw TranscriptionException.doubtful() })
    val audio = recording()
    setup.session.pendingAudio = audio
    val request = setup.request()
    val outcome = setup.processor.transcribe(request,
      setup.processor.finish(request) as VoiceRequestProcessor.Finished.Ready) as VoiceRequestProcessor.Outcome.Failed
    assertTrue(outcome.transcriptionError?.doubtful == true)
    assertEquals(listOf(HealthCode.VERIFIED), setup.observed)
    assertEquals(1L, LocalCounters.peek()[LocalCounters.Key.TRANSCRIPTION_DOUBTFUL])
    assertFalse(setup.session.transcribing)
    assertTrue("The audio is kept: it is never sent on its own", audio.file.exists())
  }

  @Test fun `a failed transcription is reported and handed back with the audio kept`() = runTest {
    val setup = Setup(this, Remote { throw TranscriptionException("Groq no respondió") })
    val audio = recording()
    setup.session.pendingAudio = audio
    val request = setup.request()
    val outcome = setup.processor.transcribe(request,
      setup.processor.finish(request) as VoiceRequestProcessor.Finished.Ready) as VoiceRequestProcessor.Outcome.Failed
    assertFalse(outcome.transcriptionError?.doubtful == true)
    assertFalse(outcome.fallbackActive)
    assertEquals(listOf(HealthCode.INTERPRETATION), setup.observed)
    assertSame(audio, setup.session.pendingAudio)
  }

  @Test fun `a cancelled request is interrupted and a replaced one is abandoned`() = runTest {
    val answer = CompletableDeferred<String>()
    val setup = Setup(this, Remote { answer.await() })
    setup.session.pendingAudio = recording()
    val first = setup.request()
    val ready = setup.processor.finish(first) as VoiceRequestProcessor.Finished.Ready
    var interrupted: VoiceRequestProcessor.Outcome? = null
    val job = launch { interrupted = setup.processor.transcribe(first, ready) }
    advanceUntilIdle()
    assertTrue(setup.session.transcribing)
    job.cancel()
    advanceUntilIdle()
    assertEquals(VoiceRequestProcessor.Outcome.Interrupted, interrupted)
    assertFalse(setup.session.transcribing)

    val second = setup.request()
    val replaced = async { setup.processor.transcribe(second, ready) }
    advanceUntilIdle()
    setup.session.lifecycle.begin(SessionState.CAPTURING)
    answer.complete("demasiado tarde")
    assertEquals(VoiceRequestProcessor.Outcome.Abandoned, replaced.await())
    assertTrue("The newer request owns the flag now", setup.session.transcribing)
  }
}
