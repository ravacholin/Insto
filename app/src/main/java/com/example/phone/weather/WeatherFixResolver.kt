package com.example.phone.weather

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

internal data class WeatherFixResolution(val fix: WeatherFix?, val verified: Boolean = false) {
  /** 1.111.0: where the phone really is, for «Lluvia inminente» and the rain questions; null when it was not verified. */
  val position: WeatherPoint? get() = fix?.takeIf { verified }?.point
}

internal class WeatherFixResolver(
  private val policy: WeatherLocationPolicy,
  private val clock: () -> Long,
  private val elapsed: () -> Long,
  private val permitted: () -> Boolean,
  private val last: () -> WeatherFix?,
  private val current: suspend () -> WeatherFix?,
) {
  private val lock = Mutex()
  private var lastAttemptEnded: Long? = null
  @Volatile private var lastResult: WeatherFix? = null

  fun allowed(): Boolean = permitted()

  fun lastKnown(): WeatherFix? = if (permitted()) newest() else null

  private fun newest(): WeatherFix? = listOfNotNull(last(), lastResult).maxByOrNull { it.time }

  suspend fun resolve(force: Boolean = false): WeatherFixResolution {
    val started = elapsed()
    return lock.withLock {
      if (!permitted()) return@withLock WeatherFixResolution(null)
      val ended = lastAttemptEnded
      val known = newest()
      val cached = known?.takeIf(::fresh)
      if (!force && cached != null) return@withLock WeatherFixResolution(cached, verified = true)
      if (ended != null && (ended >= started || !force && started - ended < policy.retryDelayMillis))
        return@withLock WeatherFixResolution(known, verified = cached != null)
      val fix = withTimeoutOrNull(policy.fixTimeoutMillis) { current() }?.takeIf(::fresh)
      lastAttemptEnded = elapsed()
      if (fix != null) lastResult = fix
      WeatherFixResolution(fix ?: known, verified = fix != null)
    }
  }

  private fun fresh(fix: WeatherFix) = clock() - fix.time in 0..policy.maxFixAgeMillis
}
