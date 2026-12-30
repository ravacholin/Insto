package com.example.phone

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

/** 1.87.0: when the shared pool's idle connections are dropped, and that dropping them is what it does. JVM only. */
class DefaultNetworkChangeTest {
  @Test fun `only another network counts, once`() {
    var dropped = 0
    val change = DefaultNetworkChange { dropped++ }
    change.seen(1)
    change.seen(1)
    assertEquals(0, dropped)
    change.seen(2)
    change.seen(2)
    assertEquals(1, dropped)
    change.seen(1)
    assertEquals(2, dropped)
  }

  @Test fun `an idle connection is reused until it is dropped`() {
    val ports = CopyOnWriteArrayList<Int>()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.createContext("/") { exchange ->
      exchange.use { ports += it.remoteAddress.port; it.sendResponseHeaders(200, 2); it.responseBody.write("{}".toByteArray()) }
    }
    server.start()
    try {
      fun ask() = ProviderHttp.sharedBase().newCall(Request.Builder().url("http://127.0.0.1:${server.address.port}/").build())
        .execute().use { it.body!!.string() }
      ask(); ask()
      assertEquals(ports[0], ports[1])
      ProviderHttp.dropIdleConnections()
      ask()
      assertNotEquals(ports[1], ports[2])
    } finally { server.stop(0) }
  }

  /** 1.114.1: a bad Wi-Fi does not leave the provider suspended on mobile data; a quota does. */
  @Test fun `another network forgets outages and keeps a quota`() {
    var network = 0L
    val circuit = ProviderCircuit(2, 30_000, { 0 }, { network })
    repeat(2) { circuit.record(ProviderCircuit.Outcome.Failure) }
    assertEquals(null, circuit.acquire())
    network++
    val attempt = checkNotNull(circuit.acquire())
    assertEquals(false, attempt.probe)
    // Calls that left on the previous network and fail after the change do not count.
    network++
    repeat(2) { circuit.complete(attempt, ProviderCircuit.Outcome.Failure) }
    assertNotEquals(null, circuit.acquire())
    circuit.record(ProviderCircuit.Outcome.Open(60_000))
    network++
    assertEquals(null, circuit.acquire())
  }
}
