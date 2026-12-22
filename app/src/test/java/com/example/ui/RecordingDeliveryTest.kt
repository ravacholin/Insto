package com.example.ui

import com.example.phone.AgentDelivery
import com.example.phone.AgentDeliveryRace
import com.example.phone.DotOutbox
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The orb's recording on its way to the agent: what a cancellation and a failed transcription leave behind. */
@OptIn(ExperimentalCoroutinesApi::class)
class RecordingDeliveryTest {
  @get:Rule val folder = TemporaryFolder()
  private val recording: File by lazy { folder.newFile("audio.m4a").apply { writeText("voz") } }
  /** What the outbox kept, as «texto: …» or «audio: contents». */
  private val queue = ArrayList<String>()
  private var sent = 0

  /** The real wait of the panel and the orb, over a queue that takes [saving] ms to store. */
  private suspend fun TestScope.enqueue(what: () -> String, saving: Long): AgentDelivery =
    AgentDeliveryRace.run("Dot", backgroundScope, 8_000, store = { queue += what(); delay(saving); "id" },
      attempt = { delay(1_000); DotOutbox.Attempt.Sent }, drop = { queue.clear() }, sent = { sent++ })

  private suspend fun TestScope.deliver(saving: Long = 0, transcribe: suspend (File) -> String?) = RecordingDelivery.run(recording, transcribe,
    sendText = { enqueue({ "texto: $it" }, saving) }, sendAudio = { enqueue({ "audio: ${it.readText()}" }, saving) })

  @Test fun `cancelar durante la transcripcion no encola nada y borra el audio`() = runTest {
    val job = async { deliver { awaitCancellation() } }
    runCurrent()
    job.cancel()
    testScheduler.advanceTimeBy(60_000)
    assertTrue(job.isCancelled)
    assertEquals(emptyList<String>(), queue)
    assertFalse(recording.exists())
  }

  @Test fun `una transcripcion que ignora la cancelacion tampoco encola`() = runTest {
    val answer = CompletableDeferred<String?>()
    val job = async { deliver { withContext(NonCancellable) { answer.await() } } }
    runCurrent()
    job.cancel()
    answer.complete("hola")
    testScheduler.advanceTimeBy(60_000)
    assertEquals(emptyList<String>(), queue)
    assertFalse(recording.exists())
  }

  @Test fun `una falla real manda el audio una sola vez`() = runTest {
    assertEquals(AgentDelivery.Sent("Dot"), deliver { throw IOException("sin red") })
    assertEquals(listOf("audio: voz"), queue)
    assertFalse(recording.exists())
  }

  @Test fun `una transcripcion que vence su propio plazo tambien manda el audio`() = runTest {
    deliver { withTimeout(500) { awaitCancellation() } }
    assertEquals(listOf("audio: voz"), queue)
  }

  @Test fun `con texto manda el texto y no el audio`() = runTest {
    deliver { " traé pan " }
    assertEquals(listOf("texto: traé pan"), queue)
  }

  @Test fun `cerrar despues de la aceptacion no pierde el envio`() = runTest {
    val job = async { deliver { "hola" } }
    testScheduler.advanceTimeBy(100)
    job.cancel()
    testScheduler.advanceTimeBy(60_000)
    assertTrue(job.isCancelled)
    assertEquals(listOf("texto: hola"), queue)
    assertEquals(1, sent)
    assertFalse(recording.exists())
  }

  @Test fun `cerrar mientras se guarda tampoco lo pierde`() = runTest {
    val job = async { deliver(saving = 300) { throw IOException("sin red") } }
    testScheduler.advanceTimeBy(100)
    job.cancel()
    testScheduler.advanceTimeBy(60_000)
    assertEquals(listOf("audio: voz"), queue)
    assertFalse(recording.exists())
  }

  @Test fun `cancelar mientras se cierra la grabacion borra el archivo`() = runTest {
    val job = async {
      RecordingDelivery.finished<File>(stop = { keep -> withContext(NonCancellable) { delay(500); keep(recording) }; delay(1) },
        discard = { it.delete() })
    }
    testScheduler.advanceTimeBy(100)
    job.cancel()
    testScheduler.advanceTimeBy(1_000)
    assertTrue(job.isCancelled)
    assertFalse(recording.exists())
  }
}
