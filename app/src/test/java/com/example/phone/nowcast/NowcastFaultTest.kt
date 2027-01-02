package com.example.phone.nowcast

import com.example.phone.FakeHttp
import com.example.phone.ProviderHttp
import com.example.phone.weather.WeatherPoint
import com.sun.net.httpserver.HttpServer
import java.net.ConnectException
import java.net.InetSocketAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.SSLHandshakeException
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Interceptor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.125.0: each failure keeps its real cause, apart from the [NowcastError] the rules look at. JVM only. */
class NowcastFaultTest {
  private val here = WeatherPoint(-34.604, -58.38)
  private fun failed(budget: Long = 7_000, transport: Interceptor) = runBlocking { RainbowNowcast({ "clave" }, transport).forecast(here, budget) } as NowcastReply.Failed
  private fun thrown(error: Exception) = failed { throw error }.let { it.error to it.fault!!.cause }
  private fun answered(code: Int, body: String = "", vararg headers: Pair<String, String>) = failed(transport = FakeHttp { FakeHttp.Reply(code, body, headers.toMap()) })

  @Test fun `what failed on the way keeps its cause, and the rules see the same error as always`() {
    assertEquals(NowcastError.NETWORK to NowcastCause.DNS, thrown(UnknownHostException("x")))
    assertEquals(NowcastError.NETWORK to NowcastCause.CONNECT, thrown(ConnectException("x")))
    assertEquals(NowcastError.NETWORK to NowcastCause.TLS, thrown(SSLHandshakeException("x")))
    assertEquals(NowcastError.NETWORK to NowcastCause.REQUEST_TIMEOUT, thrown(SocketTimeoutException("x")))
    assertEquals(NowcastError.NETWORK to NowcastCause.DROPPED, thrown(java.io.IOException("unexpected end of stream")))
  }

  @Test fun `an answer that is no forecast keeps its status`() {
    assertEquals(NowcastFault(NowcastCause.HTTP, 429) to 7_200_000L, answered(429, "", "Retry-After" to "7200").let { it.fault to it.retryAfterMillis })
    assertEquals(NowcastFault(NowcastCause.HTTP, 503) to NowcastError.SERVER, answered(503).let { it.fault to it.error })
    assertEquals(NowcastFault(NowcastCause.INVALID) to NowcastError.MALFORMED, answered(200, "<html>").let { it.fault to it.error })
    assertEquals("error del servidor 503", NowcastFault(NowcastCause.HTTP, 503).text)
  }

  @Test fun `a read ends before whoever waits for it, and no call lasts more than before`() {
    for (budget in listOf(RainNowcastScheduler.ASK_MILLIS, RainNowcastScheduler.AROUND_MILLIS, 6_000L)) {
      val http = FakeHttp.json(503, "")
      failed(budget, http)
      assertTrue("$budget: ${http.last.readMillis}", http.last.readMillis < budget)
      assertTrue(http.last.connectMillis <= minOf(budget, 5_000))
      assertTrue(RainbowNowcast.limits(budget).callMillis <= 8_000)
    }
    val http = FakeHttp.json(200, "{}")
    runBlocking { RainbowNowcast({ "clave" }, http).snapshot() }
    assertTrue(http.last.readMillis < RainbowNowcast.SNAPSHOT_MILLIS)
  }

  @Test fun `a mute reused connection is told apart from a slow one, also when it is cut from outside`() {
    val asked = AtomicInteger()
    val mute = CountDownLatch(1)
    val threads = Executors.newCachedThreadPool()
    val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    server.executor = threads
    server.createContext("/") { exchange ->
      if (asked.incrementAndGet() > 1) mute.await()
      exchange.use { it.sendResponseHeaders(200, 2); it.responseBody.write("{}".toByteArray()) }
    }
    server.start()
    suspend fun ask(exchange: ProviderHttp.Exchange, read: Int) = withContext(exchange) {
      ProviderHttp.bounded("GET", "http://127.0.0.1:${server.address.port}/", emptyMap(), null, ProviderHttp.Limits(1_000, 1_000, read, 2_000), 100) }
    try {
      runBlocking {
        ProviderHttp.dropIdleConnections()
        ask(ProviderHttp.Exchange(), 1_000)
        val reused = ProviderHttp.Exchange()
        val error = runCatching { ask(reused, 200) }.exceptionOrNull()!!
        assertEquals(NowcastCause.STALE_CONNECTION, NowcastFault.of(error, reused).cause)
        // That one is not used again: this is a new one, and who waits leaves first.
        val fresh = ProviderHttp.Exchange()
        assertEquals(null, withTimeoutOrNull(300) { ask(fresh, 1_500) })
        assertEquals(NowcastFault(NowcastCause.REQUEST_TIMEOUT, phase = NowcastFault.Phase.ANSWER), NowcastFault.cut(fresh))
      }
    } finally {
      mute.countDown()
      server.stop(0)
      threads.shutdownNow()
    }
  }

  @Test fun `the network explains only what it can explain`() {
    val dns = NowcastFault(NowcastCause.DNS, phase = NowcastFault.Phase.DNS)
    assertEquals(dns.copy(cause = NowcastCause.OFFLINE, seen = NowcastCause.DNS), dns.on(connected = false, validated = false))
    assertEquals(NowcastCause.UNVALIDATED, dns.on(connected = true, validated = false).cause)
    assertEquals(dns, dns.on(connected = true, validated = true))
    assertEquals(dns, dns.on(null, null))
    val http = NowcastFault(NowcastCause.HTTP, 500)
    assertEquals(http, http.on(connected = false, validated = false))
    assertEquals(dns, NowcastFault.of(org.json.JSONObject(dns.json().toString())))
  }
}
