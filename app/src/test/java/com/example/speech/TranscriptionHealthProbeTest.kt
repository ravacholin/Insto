package com.example.speech

import com.example.phone.HealthCode
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The active tests of the Centro de salud for Gemini Transcribe 1 and Live 1: an answer from the model (text or empty)
 * verifies it, only the provider's own failures fail it. A scripted socket plays Live; time is virtual.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class TranscriptionHealthProbeTest {
  private val file = File("unused.m4a")

  private fun transcriber(block: () -> String) = object : AudioTranscriber {
    override suspend fun transcribe(file: File): String = block()
  }

  @Test fun theBundledSampleIsAShortUtteranceInCaptureFrames() {
    val asset = listOf(File("src/main/assets"), File("app/src/main/assets")).first { it.isDirectory }
      .resolve(TranscriptionHealthProbe.SAMPLE_ASSET)
    val samples = TranscriptionHealthProbe.samples(asset.readBytes())
    // 16 kHz mono: between one and five seconds, with voice in it (not silence).
    assertTrue(samples.size in 16_000..80_000)
    assertTrue(samples.count { kotlin.math.abs(it.toInt()) > 1_000 } > 1_000)
    val frames = TranscriptionHealthProbe.frames(samples)
    assertTrue(frames.dropLast(1).all { it.size == 320 })
    assertEquals(samples.size, frames.sumOf { it.size })
    // Little-endian, as the capture and Live send it.
    assertEquals(listOf<Short>(0x0201, -2), TranscriptionHealthProbe.samples(byteArrayOf(1, 2, -2, -1, 9)).toList())
  }

  @Test fun transcribeOneIsVerifiedByAnyAnswerAndFailsOnlyWithTheProvidersFailure() = runTest {
    assertEquals(HealthCode.VERIFIED, TranscriptionHealthProbe.transcribe(transcriber { "avisame en diez minutos" }, file))
    // Silence for the model: it answered, so it works.
    assertEquals(HealthCode.VERIFIED, TranscriptionHealthProbe.transcribe(transcriber { throw TranscriptionException.doubtful() }, file))
    assertEquals(HealthCode.CREDENTIAL_REJECTED, TranscriptionHealthProbe.transcribe(transcriber {
      throw TranscriptionException("clave", false, HealthCode.CREDENTIAL_REJECTED)
    }, file))
    assertEquals(HealthCode.RESPONSE, TranscriptionHealthProbe.transcribe(transcriber { error("roto") }, file))
  }

  @Test fun liveOutcomesMapToTheProvidersCode() {
    val timings = LiveTimings()
    assertEquals(HealthCode.VERIFIED, TranscriptionHealthProbe.code(LiveOutcome.Text("hola", timings)))
    assertEquals(HealthCode.VERIFIED, TranscriptionHealthProbe.code(LiveOutcome.Empty(timings)))
    assertEquals(HealthCode.CREDENTIAL_REJECTED, TranscriptionHealthProbe.code(LiveOutcome.Failed(LiveFailure.AUTH, timings)))
    assertEquals(HealthCode.MODEL, TranscriptionHealthProbe.code(LiveOutcome.Failed(LiveFailure.UNAVAILABLE, timings)))
    assertEquals(HealthCode.TIMEOUT, TranscriptionHealthProbe.code(LiveOutcome.Failed(LiveFailure.FINAL_TIMEOUT, timings)))
    assertEquals(HealthCode.CREDENTIAL_MISSING, TranscriptionHealthProbe.code(LiveOutcome.Failed(LiveFailure.NO_KEY, timings)))
    assertEquals(HealthCode.OFFLINE, TranscriptionHealthProbe.code(LiveOutcome.Failed(LiveFailure.OFFLINE, timings)))
  }

  /** A Live server that opens at once, completes the setup and, after `activityEnd`, answers [final] (if any). */
  private class ScriptedLive(private val final: String?) : LiveSocketFactory {
    val sent = mutableListOf<String>()
    override fun open(url: String, listener: LiveSocketListener): LiveSocket {
      val socket = object : LiveSocket {
        override fun send(text: String): Boolean {
          sent += text
          when {
            "\"setup\"" in text -> listener.onMessage("""{"setupComplete":{}}""")
            "activityEnd" in text && final != null ->
              listener.onMessage("""{"serverContent":{"inputTranscription":{"text":"$final"},"turnComplete":true}}""")
          }
          return true
        }
        override fun queueSize() = 0L
        override fun close(code: Int, reason: String?) = Unit
        override fun cancel() = Unit
      }
      listener.onOpen()
      return socket
    }
  }

  @Test fun liveIsVerifiedWhenTheModelGivesTheFinalOfTheWholeUtterance() = runTest {
    val server = ScriptedLive("avisame en diez minutos")
    val samples = ShortArray(16_000) { (it % 200 - 100).toShort() }
    val code = TranscriptionHealthProbe.live(samples) { scope ->
      TranscriptionHealthProbe.liveSession(scope, { "clave" }, sockets = server, dispatcher = StandardTestDispatcher(testScheduler))
    }
    assertEquals(HealthCode.VERIFIED, code)
    assertTrue(server.sent.first().contains("gemini-transcribe-live-1"))
    assertTrue(server.sent.any { "activityStart" in it } && server.sent.last().contains("activityEnd"))
  }

  @Test fun liveWithoutAFinalWithinTheLimitIsATimeout() = runTest {
    val code = TranscriptionHealthProbe.live(ShortArray(3_200)) { scope ->
      TranscriptionHealthProbe.liveSession(scope, { "clave" }, sockets = ScriptedLive(null),
        dispatcher = StandardTestDispatcher(testScheduler))
    }
    assertEquals(HealthCode.TIMEOUT, code)
  }
}
