package com.example.phone

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.InetAddress
import java.util.concurrent.TimeUnit
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Connection
import okhttp3.Dns
import okhttp3.EventListener
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.BufferedSink

/**
 * The single HTTP transport of the app: one OkHttp pool for Gemini, Groq, SMN and Open-Meteo.
 *
 * Policies shared by every request, whatever the caller:
 * - no redirects and no automatic retries: a POST is sent at most once, its outcome is never guessed;
 * - when the TCP connection to one address fails, the host's next address is tried within the same connect limit, before
 *   anything is sent ([AddressFallback]);
 * - idle connections that may have died in silence are closed before a call can take one ([ConnectionFreshness]);
 * - finite connect, write and read limits per I/O operation, plus a whole-call deadline;
 * - bounded response bodies;
 * - cancelling the calling coroutine cancels the call and drops the late answer.
 *
 * Tests replace the network with an [Interceptor] (`transport`), never the policies above.
 */
internal object ProviderHttp {
  @Volatile var connectionLogger: ((String) -> Unit)? = null

  /**
   * Explicit limits of one exchange. [connectMillis], [writeMillis] and [readMillis] bound each I/O operation, so
   * a large upload that keeps progressing is not cut; [callMillis] bounds the whole exchange, including DNS.
   */
  data class Limits(val connectMillis: Int, val writeMillis: Int, val readMillis: Int, val callMillis: Long) {
    init { require(connectMillis > 0 && writeMillis > 0 && readMillis > 0 && callMillis > 0) { "Límites HTTP finitos" } }

    companion object {
      /**
       * A JSON request inside a caller deadline of [budgetMillis]. The caller's coroutine deadline decides first;
       * the call deadline is a backstop with [GRACE_MILLIS] of slack, so OkHttp threads never outlive it unbounded.
       *
       * The read limit ends [READ_MARGIN_MILLIS] before the budget (a fifth of a short one): only a read that times out
       * makes OkHttp ping an HTTP/2 connection and stop using it if nothing comes back. A cancelled call does not.
       */
      fun json(budgetMillis: Long): Limits {
        val budget = budgetMillis.coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        val read = (budget - minOf(READ_MARGIN_MILLIS, budget / 5)).coerceIn(1, 8_000)
        return Limits(minOf(5_000, budget), minOf(5_000, budget), read, budget + GRACE_MILLIS)
      }

      /** Audio upload: up to 24 MB on a mobile link. Each write may stall 30 s; the whole call ends at 60 s. */
      val UPLOAD = Limits(connectMillis = 15_000, writeMillis = 30_000, readMillis = 30_000, callMillis = 60_000 + GRACE_MILLIS)

      /** Default for any request that did not declare its own limits. */
      val DEFAULT = Limits(connectMillis = 10_000, writeMillis = 10_000, readMillis = 10_000, callMillis = 30_000)

      const val GRACE_MILLIS = 1_000L
      const val READ_MARGIN_MILLIS = 250
    }
  }

  /** Transport-level classification. Callers map it to their own user-facing messages. */
  enum class FailureKind { AUTH, QUOTA, TIMEOUT, NETWORK, SERVER, UNAVAILABLE, INVALID_REQUEST, INVALID_RESPONSE, TOO_LARGE, CANCELLED }

  /** Null for 2xx. Every non-2xx status maps to exactly one kind; nothing is retried here. */
  fun classifyStatus(code: Int): FailureKind? = when (code) {
    in 200..299 -> null
    401, 403 -> FailureKind.AUTH
    408 -> FailureKind.TIMEOUT
    429 -> FailureKind.QUOTA
    404, 405, 501 -> FailureKind.UNAVAILABLE
    in 500..599 -> FailureKind.SERVER
    in 400..499 -> FailureKind.INVALID_REQUEST
    else -> FailureKind.INVALID_RESPONSE // 1xx/3xx: redirects are never followed.
  }

  /**
   * Classifies a thrown error. A coroutine cancellation is [FailureKind.CANCELLED] and must be rethrown by the
   * caller, never reported as a provider failure nor used to try another provider.
   */
  fun classify(error: Throwable): FailureKind = when (error) {
    is CancellationException -> FailureKind.CANCELLED
    is ResponseTooLarge -> FailureKind.TOO_LARGE
    // SocketTimeoutException and OkHttp's whole-call "timeout" are both InterruptedIOException.
    is InterruptedIOException -> FailureKind.TIMEOUT
    is IOException -> FailureKind.NETWORK
    else -> FailureKind.INVALID_RESPONSE
  }

  /** Sanitized phase when the socket or its peer failed before a complete HTTP response. */
  fun networkHealth(error: Throwable, exchange: Exchange): HealthCode? = when (error) {
    is java.net.UnknownHostException -> HealthCode.DNS
    is javax.net.ssl.SSLException -> HealthCode.TLS
    is java.net.ConnectException, is java.net.NoRouteToHostException -> HealthCode.CONNECT
    is java.net.ProtocolException -> HealthCode.HTTP_RESPONSE
    is IOException -> exchange.failurePhase.takeUnless { error is InterruptedIOException }
    else -> null
  }

  /**
   * How far one exchange got. Contains no addresses, headers or payload. It can also travel in the coroutine context:
   * whoever cuts the exchange from outside (the transcription chain) still knows what it was waiting on.
   */
  class Exchange : AbstractCoroutineContextElement(Exchange) {
    companion object Key : CoroutineContext.Key<Exchange>
    @Volatile var failurePhase: HealthCode? = null
    /** The request left on a connection that was already open. */
    @Volatile var reused = false
    /** The final response headers arrived. */
    @Volatile var answered = false

    /** What a timeout of this exchange says: silence on a reused connection may be the connection's, not the provider's. */
    val timeoutHealth: HealthCode get() = if (reused && !answered) HealthCode.STALE_CONNECTION else HealthCode.TIMEOUT
  }

  /** [metrics]: false for data requests (SMN), which never reach Gemini/Groq diagnostics. */
  private class Timings(private val metrics: Boolean) : EventListener() {
    private var setupStarted: Long? = null
    @Volatile private var answered = false
    private fun phase(call: Call, code: HealthCode) {
      call.request().tag(Exchange::class.java)?.failurePhase = code
    }

    override fun dnsStart(call: Call, domainName: String) {
      beginSetup()
      phase(call, HealthCode.DNS)
    }

    override fun connectStart(call: Call, inetSocketAddress: java.net.InetSocketAddress, proxy: java.net.Proxy) {
      beginSetup()
      phase(call, HealthCode.CONNECT)
    }

    override fun secureConnectStart(call: Call) = phase(call, HealthCode.TLS)
    override fun requestHeadersEnd(call: Call, request: Request) = phase(call, HealthCode.NETWORK)
    override fun requestBodyEnd(call: Call, byteCount: Long) = phase(call, HealthCode.HTTP_RESPONSE)
    override fun responseHeadersStart(call: Call) = phase(call, HealthCode.HTTP_RESPONSE)

    // OkHttp reports the start before reading: only the end proves that something arrived.
    override fun responseHeadersEnd(call: Call, response: Response) {
      answered = true
      call.request().tag(Exchange::class.java)?.answered = true
    }

    /** Runs inside [Call.cancel], so the mark is there before whoever cancelled can ask another provider. */
    override fun canceled(call: Call) {
      if (!answered) ConnectionFreshness.suspect()
    }

    /**
     * Runs once the connection is released and before the caller hears of the failure. It repeats the mark of
     * [canceled]: closing the idle connections in between would have found this one still in use.
     */
    override fun callFailed(call: Call, ioe: IOException) {
      if (ioe is InterruptedIOException || !answered && call.isCanceled()) ConnectionFreshness.suspect()
    }

    private fun beginSetup() {
      if (setupStarted == null) setupStarted = System.nanoTime()
    }
    override fun connectionAcquired(call: Call, connection: Connection) {
      call.request().tag(Exchange::class.java)?.reused = setupStarted == null
      if (!metrics) return
      // Solo los proveedores de interpretación alimentan sus métricas; otro host no se etiqueta como Gemini.
      if (call.request().method != "POST" || call.request().url.encodedPath.endsWith("/audio/transcriptions")) return
      val provider = providerFor(call.request().url.host) ?: return
      val millis = setupStarted?.let { (System.nanoTime() - it) / 1_000_000 } ?: return
      GeminiDiagnostics.connection(provider, millis)
      connectionLogger?.invoke("${provider.label}_connection_ms=$millis")
    }
  }

  internal fun providerFor(host: String): GeminiTransport.Provider? = when (host) {
    "api.groq.com" -> GeminiTransport.Provider.GROQ
    "generativelanguage.googleapis.com" -> GeminiTransport.Provider.GEMINI
    else -> null
  }

  private val client = OkHttpClient.Builder()
    .dns(PreferIpv4Dns)
    .socketFactory(AddressFallback.Sockets)
    .followRedirects(false)
    .followSslRedirects(false)
    .retryOnConnectionFailure(false)
    .connectTimeout(Limits.DEFAULT.connectMillis.toLong(), TimeUnit.MILLISECONDS)
    .writeTimeout(Limits.DEFAULT.writeMillis.toLong(), TimeUnit.MILLISECONDS)
    .readTimeout(Limits.DEFAULT.readMillis.toLong(), TimeUnit.MILLISECONDS)
    .callTimeout(Limits.DEFAULT.callMillis, TimeUnit.MILLISECONDS)
    .eventListenerFactory { Timings(metrics = true) }
    .addNetworkInterceptor { chain ->
      AddressFallback.requestStarted()
      val response = chain.proceed(chain.request())
      // «503, Retry-After: 0» makes OkHttp send the request again by itself, whatever retryOnConnectionFailure says,
      // unless its body is one-shot (Slack's are not, and a HEAD has none). Whether to repeat is the caller's decision.
      if (response.code == 503 && response.header("Retry-After")?.trim()?.toIntOrNull() == 0)
        response.newBuilder().removeHeader("Retry-After").build()
      else response
    }
    .addInterceptor(ConnectionFreshness)
    .addInterceptor { chain ->
      val limits = chain.request().tag(Limits::class.java) ?: return@addInterceptor chain.proceed(chain.request())
      chain.withConnectTimeout(limits.connectMillis, TimeUnit.MILLISECONDS)
        .withWriteTimeout(limits.writeMillis, TimeUnit.MILLISECONDS)
        .withReadTimeout(limits.readMillis, TimeUnit.MILLISECONDS)
        .proceed(chain.request())
    }
    .addInterceptor(AddressFallback)
    .build()

  /**
   * Same pool, dispatcher, redirect policy and timeouts as [client], without the provider timings:
   * data requests (SMN) never reach Gemini/Groq diagnostics.
   */
  private val dataClient: OkHttpClient by lazy { client.newBuilder().eventListenerFactory { Timings(metrics = false) }.build() }

  /**
   * The base every other OkHttp client of the app derives from with `newBuilder()`: they share this connection
   * pool and dispatcher (threads, keep-alive sockets) instead of each `OkHttpClient()` creating its own. The
   * derived client sets explicitly any policy it needs that differs from the ones here (redirects, retries, limits).
   */
  fun sharedBase(): OkHttpClient = dataClient

  /**
   * 1.87.0: closes the shared pool's idle connections; calls in progress go on. After the phone changed networks an idle
   * socket belongs to the old one, and the first request on it would wait for a timeout. It closes sockets: off the
   * main thread.
   */
  fun dropIdleConnections() = client.connectionPool.evictAll()

  /** A connection attempt was abandoned without an answer: the next call leaves on a new connection ([ConnectionFreshness]). */
  fun suspectConnections() = ConnectionFreshness.suspect()

  /** A test transport runs after the limits interceptor, so it observes the effective limits of the chain. */
  private fun OkHttpClient.with(transport: Interceptor?): OkHttpClient =
    if (transport == null) this else newBuilder().addInterceptor(transport).build()

  /** Response of a bounded exchange. Header names are lower case; only the first value of each is kept. */
  class BoundedResponse(val code: Int, val headers: Map<String, String>, val body: ByteArray)

  class ResponseTooLarge : IOException("Respuesta demasiado grande")

  /**
   * Bounded GET without following redirects. The body is read up to [maxBytes]; a larger declared or actual body
   * throws [ResponseTooLarge]. Cancelling the caller cancels the call.
   */
  suspend fun get(
    url: String,
    headers: Map<String, String>,
    connectMillis: Int,
    readMillis: Int,
    maxBytes: Int,
    transport: Interceptor? = null,
  ): BoundedResponse {
    val limits = Limits(connectMillis, connectMillis, readMillis, (connectMillis + readMillis).toLong())
    return bounded("GET", url, headers, null, limits, maxBytes, transport)
  }

  /** A bounded exchange for an API that needs status, headers and a small response on every HTTP outcome. */
  suspend fun bounded(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: RequestBody?,
    limits: Limits,
    maxBytes: Int,
    transport: Interceptor? = null,
    retainErrorStatus: Boolean = false,
  ): BoundedResponse {
    val request = Request.Builder().url(url).method(method, body)
      .tag(Limits::class.java, limits)
      .tag(Exchange::class.java, currentCoroutineContext()[Exchange])
      .apply { headers.forEach { (name, value) -> header(name, value) } }
      .build()
    return execute(dataClient.with(transport), request, limits) { response ->
      val body = try {
        val declared = response.body?.contentLength() ?: -1L
        if (declared > maxBytes) throw ResponseTooLarge()
        response.body?.byteStream()?.use { it.readBounded(maxBytes) { ResponseTooLarge() } } ?: byteArrayOf()
      } catch (e: IOException) {
        if (!retainErrorStatus || response.isSuccessful) throw e
        byteArrayOf()
      }
      val names = response.headers.names().associate { name -> name.lowercase(java.util.Locale.ROOT) to response.headers[name].orEmpty() }
      BoundedResponse(response.code, names, body)
    }
  }

  suspend fun warm(geminiEnabled: Boolean) = coroutineScope {
    for (host in listOfNotNull("api.groq.com", "generativelanguage.googleapis.com".takeIf { geminiEnabled })) {
      launch {
        withTimeoutOrNull(5_000) {
          try {
            val limits = Limits.json(5_000)
            val request = Request.Builder().url("https://$host/").head().tag(Limits::class.java, limits).build()
            execute(client, request, limits) { }
          } catch (_: IOException) { }
        }
      }
    }
  }

  /**
   * POST of a one-shot body. [write] streams the body (never buffered here); [read] receives the status and a
   * lazily opened body stream. The request is sent at most once: no retry, no redirect.
   */
  suspend fun <T> post(
    url: String,
    headers: Map<String, String>,
    contentType: String,
    length: Long,
    limits: Limits,
    transport: Interceptor? = null,
    write: (java.io.OutputStream) -> Unit,
    read: (Int, () -> InputStream) -> T,
  ): T {
    val body = object : RequestBody() {
      override fun contentType(): MediaType = contentType.toMediaType()
      override fun contentLength(): Long = length
      override fun isOneShot(): Boolean = true
      override fun writeTo(sink: BufferedSink) = write(sink.outputStream())
    }
    return post(url, headers, body, limits, transport, read)
  }

  /** POST of a prepared OkHttp body (for example, a streaming [okhttp3.MultipartBody]). */
  suspend fun <T> post(
    url: String,
    headers: Map<String, String>,
    body: RequestBody,
    limits: Limits,
    transport: Interceptor? = null,
    read: (Int, () -> InputStream) -> T,
  ): T = postReadingHeaders(url, headers, body, limits, transport) { code, _, input -> read(code, input) }

  /** Same as [post]; [read] also receives the response headers by name (case-insensitive), first value only. */
  suspend fun <T> postReadingHeaders(
    url: String,
    headers: Map<String, String>,
    body: RequestBody,
    limits: Limits,
    transport: Interceptor? = null,
    exchange: Exchange? = null,
    read: (Int, (String) -> String?, () -> InputStream) -> T,
  ): T {
    // Every upload to an AI provider passes here: «Solo local» (docs/MODELOS-IA.md) stops it before any byte leaves.
    com.example.ai.AiModelCenter.requireRemote()
    val request = Request.Builder().url(url).post(body)
      .tag(Limits::class.java, limits)
      .tag(Exchange::class.java, exchange ?: currentCoroutineContext()[Exchange])
      .apply { headers.forEach { (name, value) -> header(name, value) } }
      .build()
    return execute(client.with(transport), request, limits) { response ->
      read(response.code, { name -> response.header(name) }) {
        response.body?.byteStream() ?: java.io.ByteArrayInputStream(byteArrayOf())
      }
    }
  }

  /**
   * The wait a `Retry-After` header asks for, in milliseconds, read only on 429 and 503 (elsewhere it is not a quota
   * or overload signal). Accepts delta-seconds and an HTTP date; null when absent, invalid or already past. Capped
   * at [maximum], which defaults to [MAX_RETRY_AFTER_MILLIS].
   */
  fun retryAfterMillis(
    code: Int,
    value: String?,
    nowMillis: Long = System.currentTimeMillis(),
    maximum: Long = MAX_RETRY_AFTER_MILLIS,
  ): Long? {
    if (code != 429 && code != 503) return null
    val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val millis = text.toLongOrNull()?.takeIf { it >= 0 }?.let { minOf(it, maximum / 1000) * 1000 }
      ?: runCatching {
        // minSdk 24: no java.time. The IMF-fixdate of RFC 9110, always in GMT.
        java.text.SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss zzz", java.util.Locale.US)
          .apply { timeZone = java.util.TimeZone.getTimeZone("GMT"); isLenient = false }
          .parse(text)!!.time - nowMillis
      }.getOrNull()
      ?: return null
    return millis.takeIf { it > 0 }?.coerceAtMost(maximum)
  }

  const val MAX_RETRY_AFTER_MILLIS = 15 * 60_000L

  /**
   * Runs the call on OkHttp's dispatcher and suspends until it ends. Cancellation cancels the call at once and
   * the coroutine stops waiting, even while the system DNS is still blocked: the late answer is closed and dropped.
   */
  private suspend fun <T> execute(client: OkHttpClient, request: Request, limits: Limits, handle: (Response) -> T): T {
    val call = client.newCall(request)
    call.timeout().timeout(limits.callMillis, TimeUnit.MILLISECONDS)
    return suspendCancellableCoroutine { continuation ->
      continuation.invokeOnCancellation { call.cancel() }
      call.enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
          if (continuation.isActive) continuation.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
          val outcome = try {
            Result.success(response.use(handle))
          } catch (error: Throwable) {
            Result.failure(error)
          }
          if (!continuation.isActive) return
          outcome.fold(continuation::resume, continuation::resumeWithException)
        }
      })
    }
  }
}

internal fun InputStream.readBounded(limit: Int, tooLarge: () -> Exception): ByteArray {
  val output = ByteArrayOutputStream()
  val buffer = ByteArray(4096)
  while (true) {
    val count = read(buffer)
    if (count < 0) return output.toByteArray()
    if (output.size() + count > limit) throw tooLarge()
    output.write(buffer, 0, count)
  }
}

/**
 * IPv4 addresses first, then the rest, as the system returned them. The system lists IPv6 first: on a network whose
 * IPv6 does not route (common on home and mobile networks), every request to a dual-stack host (Gemini, Groq, Slack,
 * Spotify) waited out its budget on the IPv6 address, while the browser, which tries both at once, worked. This only
 * sets the order. OkHttp 4 with `retryOnConnectionFailure(false)` never tries a second address by itself:
 * [AddressFallback] does. Every client of the app derives from [ProviderHttp.sharedBase], so they all get both. A
 * network with only IPv6 (or NAT64) returns no IPv4 address and keeps its order.
 */
internal object PreferIpv4Dns : Dns {
  /** Tests replace the system's resolver. */
  @Volatile var system: Dns = Dns.SYSTEM

  override fun lookup(hostname: String): List<InetAddress> = AddressFallback.pending(hostname) { order(system.lookup(hostname)) }

  fun order(addresses: List<InetAddress>): List<InetAddress> {
    val (v4, other) = addresses.partition { it is java.net.Inet4Address }
    return v4 + other
  }
}
