package com.example.phone

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Tries a host's next address when the TCP connection to one fails, for every client derived from
 * [ProviderHttp.sharedBase], also those with `retryOnConnectionFailure(false)`.
 *
 * OkHttp 4 gates both things with that one flag: trying another address and sending again a request that may have left.
 * The app needs the first and must never do the second, so the flag stays off and only this case is repeated: the last
 * thing the attempt did was a TCP connection that never opened. Without a connection no byte of the request exists on
 * the network. A failure after that (TLS, writing, reading, a cut response) is never repeated here.
 *
 * All the addresses share the caller's connect limit, counted from the first one, and one that does not answer leaves
 * time for the others ([share]). The deadline of the call, its cancellation and its events stay OkHttp's: the caller
 * sees one call and, if every address fails, one error (the first, with the others suppressed).
 *
 * OkHttp 4 resolves and connects on the thread that runs the interceptors, so the attempt travels in a [ThreadLocal].
 */
internal object AddressFallback : Interceptor {
  /** At least this much for an address, as long as it leaves half of what remains for the others. */
  private const val MIN_SHARE_MILLIS = 2_000L

  private class Attempt {
    val resolved = HashMap<String, List<InetAddress>>()
    val tried = HashSet<InetAddress>()
    var host: String? = null
    var deadlineNanos: Long? = null
    /** The last socket of the attempt never connected. */
    var connectFailed = false
    /** A request reached a connection at some point: nothing is repeated any more. */
    var requestStarted = false

    fun left(): List<InetAddress> = resolved[host].orEmpty().filterNot { it in tried }
  }

  private val current = ThreadLocal<Attempt?>()

  override fun intercept(chain: Interceptor.Chain): Response {
    val outer = current.get()
    val attempt = Attempt()
    current.set(attempt)
    try {
      var first: IOException? = null
      while (true) {
        attempt.connectFailed = false
        try {
          return chain.proceed(chain.request())
        } catch (error: IOException) {
          first?.addSuppressed(error)
          val reported = first ?: error.also { first = it }
          val another = attempt.connectFailed && !attempt.requestStarted && !chain.call().isCanceled() &&
            attempt.left().isNotEmpty() && !attempt.expired()
          if (!another) throw if (chain.call().isCanceled()) error else reported
        }
      }
    } finally {
      current.set(outer)
    }
  }

  private fun Attempt.expired(): Boolean = deadlineNanos?.let { it - System.nanoTime() <= 0 } ?: false

  /** The addresses of [host] this call has not tried yet; [resolve] runs once per host and call. */
  fun pending(host: String, resolve: () -> List<InetAddress>): List<InetAddress> {
    val attempt = current.get() ?: return resolve()
    attempt.host = host
    val all = attempt.resolved.getOrPut(host, resolve)
    return attempt.left().ifEmpty { all }
  }

  /** A connection carries the request from here on. */
  fun requestStarted() {
    current.get()?.requestStarted = true
  }

  /**
   * How long one address may take, with [remaining] ms for all of them and [others] still untried after it: never more
   * than half while another one waits, and an equal part when that is longer than the usual minimum.
   */
  internal fun share(remaining: Long, others: Int): Long = when {
    others <= 0 -> remaining
    else -> maxOf(remaining / (others + 1), minOf(remaining / 2, MIN_SHARE_MILLIS))
  }.coerceAtLeast(1)

  /** OkHttp's plain sockets, which also report how the connection of the current attempt ended. */
  object Sockets : SocketFactory() {
    override fun createSocket(): Socket = AttemptSocket()
    // OkHttp only uses the one above; these keep the contract of the default factory.
    override fun createSocket(host: String?, port: Int): Socket = getDefault().createSocket(host, port)
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket =
      getDefault().createSocket(host, port, localHost, localPort)
    override fun createSocket(host: InetAddress?, port: Int): Socket = getDefault().createSocket(host, port)
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket =
      getDefault().createSocket(address, port, localAddress, localPort)
  }

  private class AttemptSocket : Socket() {
    override fun connect(endpoint: SocketAddress?, timeout: Int) {
      val attempt = current.get()
      val address = (endpoint as? InetSocketAddress)?.address
      if (attempt == null || address == null) return super.connect(endpoint, timeout)
      attempt.tried += address
      attempt.connectFailed = true
      super.connect(endpoint, limit(attempt, timeout))
      attempt.connectFailed = false
    }

    private fun limit(attempt: Attempt, timeout: Int): Int {
      if (timeout <= 0) return timeout // No limit asked: none is invented.
      val now = System.nanoTime()
      val deadline = attempt.deadlineNanos ?: (now + TimeUnit.MILLISECONDS.toNanos(timeout.toLong())).also { attempt.deadlineNanos = it }
      val remaining = TimeUnit.NANOSECONDS.toMillis(deadline - now).coerceIn(1, timeout.toLong())
      return share(remaining, attempt.left().size).toInt()
    }
  }
}
