package com.example.phone

import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.71.0: «¿Por qué?» correlated by ids, not by a process-wide «last request» ([ActionTrace.Request] handed to the
 * history's ticket). Concurrent requests, other sessions, tickets without a request and rows written before. JVM only.
 */
class ActionTraceCorrelationTest {
  private val timer = PhoneCommand.Timer(300, "pasta")

  @Test fun `each request has its own id and normalized phrase, and keeps the id when an AI resolves it`() {
    val a = ActionTrace.request("  Poné un TEMPORIZADOR de 5 minutos ", ActionTrace.Resolver.PHONE, session = 7)
    val b = ActionTrace.request("poné un temporizador de 5 minutos", ActionTrace.Resolver.PHONE, session = 7)
    assertNotEquals(a.id, b.id)
    assertEquals(a.trace.heard, b.trace.heard)
    assertEquals(a.id, a.trace.requestId)
    val ai = a.resolvedBy(ActionTrace.Resolver.AI)
    assertEquals(a.id, ai.trace.requestId)
    assertEquals(ActionTrace.Resolver.AI, ai.trace.resolver)
  }

  @Test fun `a ticket of another session never gets the request's trace`() {
    val request = ActionTrace.request("prendé la linterna", ActionTrace.Resolver.PHONE, session = 3)
    assertEquals(request.trace, request.forSession(3))
    assertNull(request.forSession(4))
    assertNull(PanelHistory.ticket(timer, trace = request.forSession(4))!!.trace)
  }

  @Test fun `a ticket issued without a request carries none, even right after another request`() {
    val request = ActionTrace.request("poné un temporizador", ActionTrace.Resolver.PHONE, session = 1)
    val own = PanelHistory.ticket(timer, trace = request.forSession(1))!!
    val other = PanelHistory.ticket(timer)!!
    assertEquals(request.id, own.requestId)
    assertNull("before 1.71.0 it claimed the last request's hint", other.trace)
  }

  @Test fun `the steps of a chain share their request and each is its own execution`() {
    val request = ActionTrace.request("linterna y temporizador", ActionTrace.Resolver.PHONE, session = 2)
    val steps = (0 until 3).map { PanelHistory.chainTicket(timer, "c1", it, 3, parent = null, trace = request.forSession(2))!! }
    assertEquals(setOf(request.id), steps.map { it.requestId }.toSet())
    assertEquals(3, steps.map { it.id }.toSet().size)
  }

  @Test fun `concurrent requests never cross their traces`() {
    val pool = Executors.newFixedThreadPool(8)
    val crossed = ConcurrentLinkedQueue<String>()
    val done = CountDownLatch(400)
    repeat(400) { n ->
      pool.execute {
        try {
          val request = ActionTrace.request("pedido $n", ActionTrace.Resolver.PHONE, session = n.toLong())
          val ticket = PanelHistory.ticket(timer, trace = request.forSession(n.toLong()))!!
          if (ticket.requestId != request.id || ticket.trace?.heard != "pedido $n") crossed += "$n"
        } finally { done.countDown() }
      }
    }
    assertTrue(done.await(20, TimeUnit.SECONDS))
    pool.shutdown()
    assertTrue("crossed: $crossed", crossed.isEmpty())
  }

  @Test fun `the trace file keeps the request id and still reads rows written before 1_71_0`() {
    val legacy = """[{"id":"panel-1:0","heard":"prende la linterna","by":"phone"},{"id":"panel-2:0","by":"repeat"},{"nada":1}]"""
    val read = ActionTrace.decode(legacy)
    assertEquals(ActionTrace.Trace("prende la linterna", ActionTrace.Resolver.PHONE), read["panel-1:0"])
    assertEquals(ActionTrace.Trace(null, ActionTrace.Resolver.REPEAT), read["panel-2:0"])
    assertEquals(2, read.size)
    val withId = linkedMapOf("panel-3:0" to ActionTrace.Trace("poné música", ActionTrace.Resolver.AI, "req-9"))
    assertEquals(withId, ActionTrace.decode(ActionTrace.encode(withId)))
  }
}
