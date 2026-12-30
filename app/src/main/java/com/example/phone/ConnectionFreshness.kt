package com.example.phone

import android.os.SystemClock
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import okhttp3.Interceptor
import okhttp3.Response

/**
 * Keeps a request from leaving on a pooled connection that died in silence (a phone that slept, an expired NAT entry),
 * for every client derived from [ProviderHttp.sharedBase].
 *
 * OkHttp measures a connection's idle time with `System.nanoTime()`, which stops while an Android phone sleeps, and a
 * cancelled call leaves an HTTP/2 connection in the pool as healthy. So, before a call takes a connection, the pool's
 * idle ones are closed when:
 * - the host's last answer is older than [IDLE_MILLIS], on a clock that counts the sleep; or
 * - a call timed out, or was cancelled without an answer, since the last time they were closed ([suspect]).
 *
 * Only idle connections are closed: calls in progress and WebSockets go on. Nothing is sent again. A dead connection
 * another call still holds is OkHttp's to discard, with the ping it sends when a read times out ([ProviderHttp.Limits.json]).
 */
internal object ConnectionFreshness : Interceptor {
  const val IDLE_MILLIS = 30_000L

  /** Milliseconds that keep counting while the phone sleeps. A seam for tests. */
  @Volatile var clock: () -> Long = ::elapsed

  private val lock = Any()
  private val answers = ConcurrentHashMap<String, Long>()
  private val suspected = AtomicBoolean()

  /** The next call opens a new connection. Never blocks: a cancellation may come from the main thread. */
  fun suspect() = suspected.set(true)

  private val network = AtomicLong()

  /** Which default network this is, counted since the process started ([ProviderCircuit]). */
  val networkEpoch: Long get() = network.get()

  /** 1.114.1: the default network is another one: what failed on the previous one says nothing about the providers. */
  fun networkChanged() {
    network.incrementAndGet()
    suspect()
  }

  override fun intercept(chain: Interceptor.Chain): Response {
    val host = chain.request().url.let { "${it.host}:${it.port}" }
    refresh(host)
    val response = try {
      chain.proceed(chain.request())
    } catch (error: IOException) {
      // Also covers a WebSocket's connection, which OkHttp runs without the client's event listener.
      if (error is InterruptedIOException || chain.call().isCanceled()) suspect()
      throw error
    }
    answers[host] = clock()
    return response
  }

  /** The check and the closing are one step: a simultaneous call waits here instead of taking an old connection. */
  private fun refresh(host: String) = synchronized(lock) {
    val idle = answers[host]?.let { clock() - it > IDLE_MILLIS } == true
    if (suspected.getAndSet(false) || idle) ProviderHttp.dropIdleConnections()
  }

  private fun elapsed(): Long = try {
    SystemClock.elapsedRealtime()
  } catch (_: RuntimeException) {
    // Plain JVM tests: Android's class is a stub that throws.
    System.nanoTime() / 1_000_000
  }
}
