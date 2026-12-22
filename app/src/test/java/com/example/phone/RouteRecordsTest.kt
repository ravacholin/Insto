package com.example.phone

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel's line of access to the record of routed requests: order, a panel that closes meanwhile, late reports. */
@OptIn(ExperimentalCoroutinesApi::class)
class RouteRecordsTest {
  private class Memory : RoutedRequests.Storage {
    var value: String? = null
    var failing = false
    override fun read() = value
    override fun write(value: String) { if (failing) throw java.io.IOException("disk full"); this.value = value }
  }

  private var now = 1_800_000_000_000L
  private val storage = Memory()
  private val log = RoutedRequests(storage) { now }

  /** The process's line, apart from the panel's scope. */
  private fun TestScope.records() =
    RouteRecords({ log }, CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler).limitedParallelism(1)))

  private fun entry(id: String, state: RouteState = RouteState.QUEUED, createdAt: Long = now) =
    RoutedRequest.of(id, "pedido $id", Destination.DOT, DestinationBasis.EXPLICIT, createdAt, state)

  @Test fun whatIsAskedForRunsInOrder() = runTest {
    val records = records()
    val first = entry("a")
    records.post { record(first) }
    records.post { update("a", RouteState.DELIVERED) }
    // The new request ended the context when it was made, not when the line got to it.
    val at = now
    records.post { endContext(at) }
    now += 1
    val second = entry("b")
    records.post { record(second) }
    assertNull("Nothing ran on the caller's thread", storage.value)
    assertEquals(listOf("a" to RouteState.DELIVERED, "b" to RouteState.QUEUED), records.await { list().map { it.id to it.state } })
    assertEquals("b", records.await { context() }?.id)
  }

  @Test fun aPanelThatClosesWhileItIsStoredLosesNoRecordAndSendsNothing() = runTest {
    val records = records()
    val panel = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
    var sent = false
    val delivery = panel.launch {
      records.runWhile({ true }, { update("a", RouteState.FAILED, failure = "No salió del teléfono.") }) { record(entry("a")) }
      sent = true
    }
    // One step: the write is asked for, and the panel closes before it runs.
    panel.launch { delivery.cancel() }
    runCurrent()
    assertFalse(sent)
    assertEquals(RouteState.FAILED, log.get("a")!!.state)
    assertEquals("No salió del teléfono.", log.get("a")!!.failure)
  }

  @Test fun aRequestReplacedMeanwhileGetsNoResult() = runTest {
    val records = records()
    var current = true
    records.post { current = false }
    assertNull(records.runWhile({ current }, { update("a", RouteState.FAILED) }) { record(entry("a")); "a" })
    runCurrent()
    assertEquals(RouteState.FAILED, log.get("a")!!.state)
  }

  @Test fun aLateReportOfAnEarlierAttemptMovesNothing() = runTest {
    val records = records()
    records.post { record(entry("a", RouteState.FAILED)) }
    val attempt = records.await { reattempt("a", Destination.DOT, DestinationBasis.NONE, "Lo elegiste en la tarjeta.") }
    records.post { update("a", RouteState.DELIVERED, attempt = 0) }
    assertEquals(RouteState.QUEUED, records.await { get("a") }!!.state)
    records.post { update("a", RouteState.DELIVERED, attempt = attempt) }
    assertEquals(RouteState.DELIVERED, records.await { get("a") }!!.state)
  }

  @Test fun aFailedWriteStopsWhoeverWaitsAndNotTheRest() = runTest {
    val records = records()
    storage.failing = true
    records.post { record(entry("a")) }
    assertTrue(runCatching { records.await { record(entry("b")) } }.exceptionOrNull() is java.io.IOException)
    storage.failing = false
    assertEquals(listOf("c"), records.await { record(entry("c")); list().map { it.id } })
  }
}
