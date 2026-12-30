package com.example.phone

import com.example.ai.AiFailure
import com.example.ai.AiProvider
import com.example.ai.AiRecoveryPolicy
import com.example.speech.FallbackAudioTranscriber
import com.example.speech.GroqTranscriber
import com.example.speech.LocalTranscriber
import com.example.speech.LocalTranscription
import com.example.speech.RemoteTranscriptionProvider
import com.example.speech.TranscriptionCircuitBreaker
import com.example.speech.TranscriptionSource
import com.example.speech.WordConfidence
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Connections that die in silence, over real local sockets: the relay goes on accepting, and says nothing. */
class ConnectionFreshnessTest {
  private val loopback = InetAddress.getByName("127.0.0.1")
  private val closing = CopyOnWriteArrayList<AutoCloseable>()
  @Volatile private var now = 1_000_000L

  @Before fun setUp() {
    ConnectionFreshness.clock = { now }
    ProviderHttp.dropIdleConnections()
  }

  @After fun tearDown() {
    ConnectionFreshness.clock = { System.nanoTime() / 1_000_000 }
    closing.forEach { runCatching { it.close() } }
    ProviderHttp.dropIdleConnections()
  }

  /** Forwards bytes to [target]. A frozen connection swallows them without closing, like an expired NAT entry. */
  private inner class Relay(private val target: Int) {
    private inner class Link(val client: Socket, val server: Socket) { @Volatile var frozen = false }
    private val links = CopyOnWriteArrayList<Link>()
    private val listener = ServerSocket(0, 50, loopback).also { closing += it }
    val port = listener.localPort
    val url = "http://127.0.0.1:$port/x"
    val connections get() = links.size
    /** Requests written by the client, also the swallowed ones (HTTP/1.1 only). */
    val posts = AtomicInteger()
    @Volatile var freezeNew = false

    init {
      thread(isDaemon = true) {
        while (true) {
          val client = try { listener.accept() } catch (_: IOException) { return@thread }
          val link = Link(client, Socket(loopback, target)).also { it.frozen = freezeNew; links += it }
          closing += client; closing += link.server
          pump(link, link.client, link.server, count = true)
          pump(link, link.server, link.client, count = false)
        }
      }
    }

    private fun pump(link: Link, from: Socket, to: Socket, count: Boolean) = thread(isDaemon = true) {
      runCatching {
        val buffer = ByteArray(8192)
        while (true) {
          val read = from.getInputStream().read(buffer)
          if (read < 0) break
          if (count && String(buffer, 0, read, Charsets.ISO_8859_1).startsWith("POST ")) posts.incrementAndGet()
          if (!link.frozen) to.getOutputStream().write(buffer, 0, read)
        }
        if (!link.frozen) to.close()
      }
    }

    fun freeze() = links.forEach { it.frozen = true }
  }

  private fun server(http2: Boolean = false, answer: (RecordedRequest) -> MockResponse = { MockResponse().setBody("{}") }): MockWebServer {
    val server = MockWebServer()
    if (http2) server.protocols = listOf(Protocol.H2_PRIOR_KNOWLEDGE)
    server.dispatcher = object : Dispatcher() { override fun dispatch(request: RecordedRequest) = answer(request) }
    server.start(loopback, 0)
    closing += AutoCloseable { server.shutdown() }
    return server
  }

  private suspend fun post(url: String, budget: Long = 1_500, provider: GeminiTransport.Provider = GeminiTransport.Provider.GEMINI,
    circuits: GeminiTransport.ModelQuotas = GeminiTransport.ModelQuotas()) =
    GeminiTransport.post({ "clave" }, "{}", url, null, budget, provider = provider, model = "m", circuits = circuits)

  private suspend fun code(block: suspend () -> Unit): HealthCode? =
    (runCatching { block() }.exceptionOrNull() as DecisionException?)?.operationalCode

  /** Leaves an open idle connection without touching any circuit. */
  private suspend fun prime(url: String) {
    ProviderHttp.post(url, emptyMap(), "application/json", 2, ProviderHttp.Limits.json(1_500), write = { it.write("{}".toByteArray()) }) { _, input ->
      input().use { it.readBytes() }
    }
  }

  @Test fun afterSleepingTheFirstRequestLeavesOnANewConnection() = runBlocking {
    val relay = Relay(server().port)
    post(relay.url)
    now += 1_000
    post(relay.url)
    assertEquals("A recent connection is reused", 1, relay.connections)
    relay.freeze()
    now += ConnectionFreshness.IDLE_MILLIS + 1
    post(relay.url)
    assertEquals(2, relay.connections)
    assertEquals(3, relay.posts.get())
  }

  /** 1.114.1: Groq asked while Gemini is still silent must not take a connection that died with Gemini's. */
  @Test fun groqAskedInParallelLeavesOnANewConnection() = runBlocking {
    val gemini = Relay(server().port)
    val groq = Relay(server().port)
    prime(gemini.url); prime(groq.url)
    gemini.freeze(); groq.freeze()
    fun reader(provider: AiProvider, url: String, service: GeminiTransport.Provider) = object : RequestReader {
      override fun ready() = true
      override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(provider, "m") {
        post(url, 8_000, service)
        RequestContract.parse(org.json.JSONObject("""{"kind":"plan","unrepresented":[],"steps":[{"id":"s1","command":{"type":"torch","enabled":true}}]}"""))
      })
    }
    val router = HybridPhoneRouter({ true }, DecisionClassifier { error("Decisions") })
    val stage = ModelFirstStage(LocalInterpretationStage(router, null, null, { null }, { null }, { null }, { _, _ -> false }),
      listOf(reader(AiProvider.GEMINI, gemini.url, GeminiTransport.Provider.GEMINI), reader(AiProvider.GROQ, groq.url, GeminiTransport.Provider.GROQ)),
      DecisionsCircuitBreaker())
    val began = System.nanoTime()
    val outcome = stage.interpret(InterpretationRequest("necesito luz acá"), PhoneRoute.Instinct) {}
    assertTrue("${outcome.failure}", outcome.result is InterpretationResult.Direct)
    assertTrue("Groq answers before Gemini's time ends", (System.nanoTime() - began) / 1_000_000 < 4_000)
    assertEquals("A new connection", 2, groq.connections)
  }

  @Test fun geminiTimesOutOnADeadConnectionAndGroqAnswersInTheSameRequest() = runBlocking {
    val gemini = Relay(server().port)
    val groq = Relay(server().port)
    prime(gemini.url); prime(groq.url)
    gemini.freeze(); groq.freeze()
    assertEquals(HealthCode.STALE_CONNECTION, code { post(gemini.url, 800) })
    assertEquals("{}", post(groq.url, 800, GeminiTransport.Provider.GROQ))
    assertEquals("Nothing is sent twice", 2, gemini.posts.get())
    assertEquals(2, groq.posts.get())
    // Nor does Gemini go back to the dead one.
    assertEquals("{}", post(gemini.url, 800))
  }

  /** The transcription chain cuts from outside, long before the upload's own read limit. */
  @Test fun aCancelledCallAlsoLeavesTheNextOneOnANewConnection() = runBlocking {
    val relay = Relay(server { MockResponse().setBody("""{"text":"hola"}""") }.port)
    val breaker = TranscriptionCircuitBreaker()
    val audio = File.createTempFile("freshness", ".m4a").apply { writeBytes(ByteArray(100)) }
    closing += AutoCloseable { audio.delete() }
    val toRelay = Interceptor { it.proceed(it.request().newBuilder().url(relay.url).build()) }
    val chain = FallbackAudioTranscriber(
      chain = { listOf(RemoteTranscriptionProvider(TranscriptionSource.GROQ, GroqTranscriber({ "clave" }, toRelay), breaker)) },
      local = object : LocalTranscriber {
        override fun isReady() = true
        override suspend fun transcribe(file: File) = LocalTranscription("local", WordConfidence.NONE)
      },
      // Not validated: the shortest limit of the chain, so the test does not wait eight seconds.
      enabled = { true }, network = { NetworkAccess.UNVALIDATED })
    prime(relay.url)
    relay.freeze()
    val failed = chain.transcribeDetailed(audio)
    assertEquals(TranscriptionSource.LOCAL, failed.source)
    assertEquals(HealthCode.STALE_CONNECTION, failed.remoteFailure!!.healthCode)
    assertEquals(TranscriptionSource.GROQ, chain.transcribeDetailed(audio).source)
    assertEquals(2, relay.connections)
    assertEquals(3, relay.posts.get())
  }

  private fun http2(): OkHttpClient = ProviderHttp.sharedBase().newBuilder().protocols(listOf(Protocol.H2_PRIOR_KNOWLEDGE)).build()

  private fun request(url: String, budget: Long) = Request.Builder().url(url).post("{}".toRequestBody("application/json".toMediaType()))
    .tag(ProviderHttp.Limits::class.java, ProviderHttp.Limits.json(budget)).build()

  private fun OkHttpClient.start(url: String, budget: Long): CompletableFuture<Int> {
    val result = CompletableFuture<Int>()
    newCall(request(url, budget)).enqueue(object : Callback {
      override fun onFailure(call: Call, e: IOException) { result.completeExceptionally(e) }
      override fun onResponse(call: Call, response: Response) { response.use { result.complete(it.code) } }
    })
    return result
  }

  private fun until(what: String, condition: () -> Boolean) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
    while (!condition()) { assertTrue(what, System.nanoTime() < deadline); Thread.sleep(10) }
  }

  /** Closing idle connections cannot reach one that another call holds: the read limit makes OkHttp discard it. */
  @Test fun aDeadConnectionHeldByAnotherCallIsDiscardedAfterTheReadLimit() {
    val relay = Relay(server(http2 = true).port)
    val client = http2()
    client.newCall(request(relay.url, 1_500)).execute().close()
    relay.freeze()
    val held = client.start(relay.url, 8_000)
    until("The other call holds the connection") { client.connectionPool.idleConnectionCount() == 0 }
    val started = System.nanoTime()
    val error = runCatching { client.newCall(request(relay.url, 1_000)).execute().close() }.exceptionOrNull()
    assertTrue("$error", error is SocketTimeoutException)
    assertTrue("Before the budget ends", TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started) < 1_000)
    Thread.sleep(1_100) // OkHttp waits one second for the ping's answer.
    assertEquals(200, client.newCall(request(relay.url, 1_500)).execute().use { it.code })
    assertEquals(2, relay.connections)
    assertTrue("The other call was not cut", !held.isDone)
  }

  @Test fun aSlowProviderOnAHealthyConnectionCutsNobodyElse() {
    val slow = server(http2 = true) {
      when (it.path) {
        "/lento" -> MockResponse().setHeadersDelay(2_500, TimeUnit.MILLISECONDS)
        "/colgado" -> MockResponse().setHeadersDelay(4, TimeUnit.SECONDS)
        else -> MockResponse()
      }
    }
    val relay = Relay(slow.port)
    val base = "http://127.0.0.1:${relay.port}"
    val client = http2()
    client.newCall(request("$base/x", 1_500)).execute().close()
    val other = client.start("$base/lento", 8_000)
    until("The other call is in progress") { slow.requestCount == 2 }
    assertTrue(runCatching { client.newCall(request("$base/colgado", 700)).execute().close() }.exceptionOrNull() is SocketTimeoutException)
    Thread.sleep(1_100)
    assertEquals(200, client.newCall(request("$base/x", 1_500)).execute().use { it.code })
    assertEquals(200, other.get(5, TimeUnit.SECONDS))
    assertEquals("The connection answered the ping: it stays", 1, relay.connections)
    assertEquals("Every request arrived once", 4, slow.requestCount)
  }

  @Test fun onlyTimeoutsOnNewConnectionsOpenTheCircuits() = runBlocking {
    val relay = Relay(server().port)
    val circuits = GeminiTransport.ModelQuotas()
    val decisions = DecisionsCircuitBreaker()
    suspend fun ask(): HealthCode? {
      val attempt = decisions.acquire()!!
      return try {
        post(relay.url, 600, GeminiTransport.Provider.GROQ, circuits)
        decisions.complete(attempt, null)
        null
      } catch (error: DecisionException) {
        decisions.complete(attempt, error)
        error.operationalCode
      }
    }
    repeat(2) {
      prime(relay.url)
      relay.freeze()
      assertEquals(HealthCode.STALE_CONNECTION, ask())
    }
    assertTrue(!decisions.openRecently())
    relay.freezeNew = true
    repeat(2) { assertEquals(HealthCode.TIMEOUT, ask()) }
    assertTrue(decisions.openRecently())
    assertEquals(HealthCode.CIRCUIT_OPEN, code { post(relay.url, 600, GeminiTransport.Provider.GROQ, circuits) })
    assertEquals("One request per call, none repeated", 6, relay.posts.get())
  }

  @Test fun aDeadConnectionStillLetsTheOtherProviderAnswer() {
    val error = DecisionException("tardó", GeminiFailureKind.TIMEOUT, HealthCode.STALE_CONNECTION)
    assertEquals(AiFailure.STALE_CONNECTION, AiFailure.of(error))
    assertTrue(AiRecoveryPolicy.allowsNext(error, AiProvider.GEMINI, AiProvider.GROQ))
    assertTrue(AiRecoveryPolicy.allowsNext(error, AiProvider.GROQ, AiProvider.PHONE))
    assertTrue(!AiRecoveryPolicy.allowsNext(error, AiProvider.GEMINI, AiProvider.GEMINI))
  }

  @Test fun aRequestTheServerReceivedButDidNotAnswerIsNeverRepeated() = runBlocking {
    val silent = server { MockResponse().setHeadersDelay(3, TimeUnit.SECONDS) }
    val url = "http://127.0.0.1:${silent.port}/x"
    assertEquals(HealthCode.TIMEOUT, code { post(url, 500) })
    Thread.sleep(300)
    assertEquals(1, silent.requestCount)
  }
}
