package com.example.phone

import com.example.speech.TranscriptionCircuitBreaker
import java.io.IOException
import java.net.ConnectException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** A host with several addresses, over real local sockets: 127.0.0.1 answers, the other loopback addresses do not. */
class AddressFallbackTest {
  private val healthy = InetAddress.getByName("127.0.0.1")
  /** Nothing listens there: the connection is refused at once. */
  private val closed = InetAddress.getByName("127.0.0.2")
  private val alsoClosed = InetAddress.getByName("127.0.0.3")
  /** A full backlog: the connection is never answered. */
  private val silent = InetAddress.getByName("127.0.0.4")

  private val opened = CopyOnWriteArrayList<AutoCloseable>()
  private val lookups = AtomicInteger()

  @Before fun setUp() { resolveTo(healthy) }

  @After fun tearDown() {
    PreferIpv4Dns.system = Dns.SYSTEM
    opened.forEach { runCatching { it.close() } }
  }

  private fun resolveTo(vararg addresses: InetAddress) {
    PreferIpv4Dns.system = object : Dns {
      override fun lookup(hostname: String): List<InetAddress> { lookups.incrementAndGet(); return addresses.toList() }
    }
  }

  /** Answers 200 after reading a whole request, or cuts the connection without a response. Counts whole requests. */
  private inner class Server(private val cut: Boolean = false, private val answer: String = OK) {
    val requests = AtomicInteger()
    private val socket = ServerSocket(0, 50, healthy).also { opened += it }
    val port = socket.localPort
    val url = "http://varias.example:$port/x"

    init {
      thread(isDaemon = true) {
        while (true) {
          val peer = try { socket.accept() } catch (_: IOException) { return@thread }
          opened += peer
          thread(isDaemon = true) { runCatching { serve(peer) } }
        }
      }
    }

    private fun serve(peer: Socket) {
      val input = peer.getInputStream().buffered()
      var length = 0
      while (true) {
        val line = generateSequence { input.read().takeIf { it >= 0 } }.takeWhile { it != '\n'.code }
          .map { it.toChar() }.joinToString("").trim()
        if (line.isEmpty()) break
        if (line.startsWith("Content-Length:", ignoreCase = true)) length = line.substringAfter(':').trim().toInt()
      }
      repeat(length) { input.read() }
      requests.incrementAndGet()
      if (!cut) peer.getOutputStream().write(answer.toByteArray())
      peer.close()
    }
  }

  private fun fillBacklog(port: Int) {
    opened += ServerSocket().apply { bind(InetSocketAddress(silent, port), 1) }
    repeat(8) {
      val socket = Socket().also { opened += it }
      runCatching { socket.connect(InetSocketAddress(silent, port), 50) }
    }
  }

  private suspend fun post(url: String, limits: ProviderHttp.Limits = ProviderHttp.Limits(2_000, 1_000, 1_000, 4_000)): Int =
    ProviderHttp.post(url, emptyMap(), "application/json", 2, limits, write = { it.write("{}".toByteArray()) }) { status, input ->
      input().use { it.readBytes() }
      status
    }

  private fun millis(started: Long) = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started)

  @Test fun unaDireccionCerradaSigueConLaSanaYEnviaUnaSolaVez() = runBlocking {
    val server = Server()
    resolveTo(closed, healthy)
    assertEquals(200, post(server.url))
    assertEquals(1, server.requests.get())
    assertEquals("The host is resolved once per call", 1, lookups.get())
  }

  @Test fun unaDireccionQueNoRespondeDejaTiempoParaLaSana() = runBlocking {
    val server = Server()
    fillBacklog(server.port)
    resolveTo(silent, healthy)
    val started = System.nanoTime()
    assertEquals(200, post(server.url))
    assertTrue("${millis(started)} ms", millis(started) in 500..1_900)
    assertEquals(1, server.requests.get())
  }

  @Test fun siFallanTodasHayUnSoloErrorDentroDelPlazo() = runBlocking {
    val port = Server().port
    fillBacklog(port)
    resolveTo(closed, silent, alsoClosed)
    val started = System.nanoTime()
    val error = runCatching { post("http://varias.example:$port/x", ProviderHttp.Limits(1_000, 1_000, 1_000, 4_000)) }.exceptionOrNull()
    assertEquals("$error", ProviderHttp.FailureKind.NETWORK, ProviderHttp.classify(error!!))
    assertEquals(HealthCode.CONNECT, ProviderHttp.networkHealth(error, ProviderHttp.Exchange()))
    assertTrue("${millis(started)} ms", millis(started) < 1_500)
  }

  /** The real breaker opens at the second failure in a row: two addresses down in one request are only the first. */
  @Test fun variasDireccionesCaidasCuentanComoUnaFallaDelCircuito() = runBlocking {
    val port = Server().port
    resolveTo(closed, alsoClosed)
    val circuit = TranscriptionCircuitBreaker(failureLimit = 2)
    suspend fun request() {
      val attempt = circuit.acquire(null)!!
      val error = runCatching { post("http://varias.example:$port/x") }.exceptionOrNull()!!
      // Coroutines rethrow a copy whose cause is the original error.
      assertEquals("Both addresses were tried", 1, generateSequence(error) { it.cause }.maxOf { e -> e.suppressed.count { it is ConnectException } })
      circuit.complete(attempt, ProviderHttp.classify(error))
    }
    request()
    assertEquals(0, circuit.openings)
    request()
    assertEquals(1, circuit.openings)
  }

  /** OkHttp repeats a «503, Retry-After: 0» by itself, whatever `retryOnConnectionFailure` says: a message would go twice. */
  @Test fun unMensajeDeSlackConRetryAfterCeroNoSeReenvia() {
    val server = Server(answer = "HTTP/1.1 503 X\r\nRetry-After: 0\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}")
    SlackApi({ "token" }, apiBase = "http://varias.example:${server.port}/").post("C1", "hola", "id")
    assertEquals(1, server.requests.get())
  }

  @Test fun unaRespuestaCortadaDespuesDeEnviarNoSeReenvia() = runBlocking {
    val server = Server(cut = true)
    resolveTo(healthy, closed)
    assertTrue(runCatching { post(server.url) }.exceptionOrNull() is IOException)
    assertEquals(1, server.requests.get())
    // Also when the first address had failed: only the connection was repeated.
    resolveTo(closed, healthy, alsoClosed)
    assertTrue(runCatching { post(server.url) }.exceptionOrNull() is IOException)
    assertEquals(2, server.requests.get())
  }

  @Test fun cancelarDuranteLaConexionCortaYNoPruebaOtraDireccion() = runBlocking {
    val server = Server()
    fillBacklog(server.port)
    resolveTo(silent, healthy)
    val job = async(Dispatchers.Default) { post(server.url, ProviderHttp.Limits(20_000, 1_000, 1_000, 30_000)) }
    while (lookups.get() == 0) Thread.sleep(5)
    Thread.sleep(200)
    val started = System.nanoTime()
    job.cancelAndJoin()
    assertTrue(job.isCancelled)
    assertTrue("${millis(started)} ms", millis(started) < 1_000)
    Thread.sleep(300)
    assertEquals(0, server.requests.get())
  }

  /** Slack's client: its own limits and `retryOnConnectionFailure(false)` over the shared base. */
  @Test fun slackTambienPruebaLaSiguiente() {
    val server = Server()
    resolveTo(closed, healthy)
    SlackApi({ "token" }, apiBase = "http://varias.example:${server.port}/").authTest()
    assertEquals(1, server.requests.get())
  }

  /** Gemini Live derives a WebSocket client, whose upgrade skips the network interceptors. */
  @Test fun unWebSocketTambienPruebaLaSiguiente() {
    val server = Server()
    resolveTo(closed, healthy)
    val ended = CountDownLatch(1)
    val code = AtomicInteger()
    val client = ProviderHttp.sharedBase().newBuilder().callTimeout(0, TimeUnit.MILLISECONDS).retryOnConnectionFailure(false).build()
    client.newWebSocket(Request.Builder().url(server.url).build(), object : WebSocketListener() {
      override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { code.set(response?.code ?: 0); ended.countDown() }
    })
    assertTrue(ended.await(5, TimeUnit.SECONDS))
    // The server is not a WebSocket one: its 200 proves the upgrade reached it.
    assertEquals(200, code.get())
    assertEquals(1, server.requests.get())
  }

  @Test fun elRepartoNuncaDaTodoElPlazoMientrasQuedeOtra() {
    assertEquals(5_000, AddressFallback.share(5_000, 0))
    assertEquals(2_500, AddressFallback.share(5_000, 1))
    assertEquals(2_000, AddressFallback.share(5_000, 7))
    assertEquals(750, AddressFallback.share(1_500, 3))
  }

  private companion object {
    const val OK = "HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\nok"
  }
}
