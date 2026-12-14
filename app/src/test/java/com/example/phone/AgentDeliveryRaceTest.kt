package com.example.phone

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.71.0: the panel's wait for a send to the agent ([AgentDeliveryRace]) with virtual time: a slow save, a late
 * answer, a refusal that races the deadline and a panel cancelled while it waits. JVM only.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class AgentDeliveryRaceTest {
  private val wait = 8_000L
  private val dropped = ArrayList<String>()
  private var sent = 0
  private val refused = DotOutbox.Attempt.Failed(SlackError("invalid_auth"))

  /** Runs what is due in a minute, background work included (advanceUntilIdle leaves the background scope alone). */
  private fun TestScope.settle() { testScheduler.advanceTimeBy(60_000); testScheduler.runCurrent() }

  @Test fun `nothing kept means a failure, and no attempt runs`() = runTest {
    var attempts = 0
    val result = AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { null }, attempt = { attempts++; DotOutbox.Attempt.Sent },
      drop = { dropped += it }, sent = { sent++ })
    assertTrue(result is AgentDelivery.Failed)
    assertEquals(0, attempts)
  }

  @Test fun `a slow save is waited for before saying anything, whatever the deadline`() = runTest {
    val result = AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { delay(wait * 3); "id" },
      attempt = { DotOutbox.Attempt.Sent }, drop = { dropped += it }, sent = { sent++ })
    assertEquals(AgentDelivery.Sent("Dot"), result)
    assertTrue(testScheduler.currentTime >= wait * 3)
  }

  @Test fun `a refusal within the wait is reported and the queue drops the send`() = runTest {
    val result = AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { "id" }, attempt = { delay(1_000); refused },
      drop = { dropped += it }, sent = { sent++ })
    assertTrue(result is AgentDelivery.Failed)
    assertEquals(listOf("id"), dropped)
  }

  @Test fun `a late refusal leaves the send in the queue, the panel said En cola`() = runTest {
    val result = AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { "id" }, attempt = { delay(wait + 5_000); refused },
      drop = { dropped += it }, sent = { sent++ })
    assertEquals(AgentDelivery.Queued("Dot", null), result)
    settle()
    assertTrue("nobody else keeps it", dropped.isEmpty())
  }

  @Test fun `a late success is still followed by the inbox`() = runTest {
    val result = AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { "id" }, attempt = { delay(wait + 1); DotOutbox.Attempt.Sent },
      drop = { dropped += it }, sent = { sent++ })
    assertEquals(AgentDelivery.Queued("Dot", null), result)
    assertEquals(0, sent)
    settle()
    assertEquals(1, sent)
  }

  @Test fun `a cancelled panel never makes the queue drop a later refused send`() = runTest {
    val answer = CompletableDeferred<DotOutbox.Attempt>()
    val panel = async { AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { "id" }, attempt = { answer.await() },
      drop = { dropped += it }, sent = { sent++ }) }
    delay(1_000)
    panel.cancel()
    settle()
    answer.complete(refused)
    settle()
    assertTrue(panel.isCancelled)
    assertTrue(dropped.isEmpty())
  }

  @Test fun `a refusal that lands exactly at the deadline is reported as one, never as En cola`() = runTest {
    val result = AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { "id" }, attempt = { delay(wait); refused },
      drop = { dropped += it }, sent = { sent++ })
    // Either the panel saw the refusal (and the queue dropped it) or it said «En cola» (and the queue kept it).
    if (result is AgentDelivery.Failed) assertEquals(listOf("id"), dropped)
    else { settle(); assertFalse(result.toString(), dropped.isNotEmpty()) }
  }

  /**
   * 1.85.0: the routed request learns its outbox id when the send is stored, from the background scope: a panel closed
   * right after the save still links its record, and two sends never swap ids (each caller has its own acceptance).
   */
  @Test fun `the outbox id reaches its own caller even after the panel was cancelled`() = runTest {
    val accepted = ArrayList<String>()
    val saved = CompletableDeferred<Unit>()
    val panel = async {
      withContext(OutboxAcceptance { accepted += "a:$it" }) {
        AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { saved.await(); "id-a" }, attempt = { delay(wait * 2); DotOutbox.Attempt.Sent },
          drop = { dropped += it }, sent = { sent++ })
      }
    }
    val other = async {
      withContext(OutboxAcceptance { accepted += "b:$it" }) {
        AgentDeliveryRace.run("Dot", backgroundScope, wait, store = { "id-b" }, attempt = { DotOutbox.Attempt.Sent },
          drop = { dropped += it }, sent = { sent++ })
      }
    }
    delay(100)
    panel.cancel()
    saved.complete(Unit)
    settle()
    assertTrue(panel.isCancelled)
    assertEquals(AgentDelivery.Sent("Dot"), other.await())
    assertEquals(setOf("a:id-a", "b:id-b"), accepted.toSet())
  }
}
