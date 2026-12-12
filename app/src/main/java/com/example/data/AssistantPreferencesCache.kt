package com.example.data

import android.content.Context
import com.example.InstoApplication
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Process-wide, non-blocking view of the assistant preferences.
 *
 * Main-thread code reads [current] and never waits for DataStore. Only before the first load completes (a cold
 * start) is it `null`; callers then either show a neutral state or call [awaitCurrent] from a coroutine.
 * Writes still go through [AssistantPreferencesRepository]; the cache follows them through its flow.
 *
 * 1.73.0: self-healing. A failed read never ends the observation: the cache keeps the last stored value, says so in
 * [status], and reads again after a bounded backoff ([Backoff]: 0.5 s doubling up to 30 s, only while it fails). An
 * unreadable store before any value gives the defaults ([Status.DEFAULTS]), as before; [awaitCurrent] waits at most
 * [startupWaitMillis]. The first failure of a streak and its recovery go to [onHealth] (the Centro de salud).
 */
class AssistantPreferencesCache(
  source: Flow<AssistantPreferences>,
  scope: CoroutineScope,
  private val backoff: Backoff = Backoff(),
  private val onHealth: (Health) -> Unit = {},
  private val startupWaitMillis: Long = STARTUP_WAIT_MILLIS,
) {
  /** Where [current] comes from. */
  enum class Status {
    /** Nothing read yet: [current] is `null`. */
    LOADING,
    /** The stored preferences, as DataStore last emitted them. */
    STORED,
    /** The store could not be read before any value: the defaults stand in (not the person's choices). */
    DEFAULTS,
    /** A read failed after a value was loaded: [current] is the last stored value, kept while it retries. */
    UNAVAILABLE,
  }

  /** A transition for the Centro de salud: the first failure of a streak, or the recovery that ends it. */
  data class Health(val failed: Boolean, val failures: Int, val error: Throwable? = null)

  /** Capped exponential backoff between reads while the store fails. Never retries while it works. */
  data class Backoff(val initialMillis: Long = 500, val maxMillis: Long = 30_000) {
    fun delayFor(failures: Int): Long =
      (initialMillis shl (failures - 1).coerceIn(0, 20)).coerceAtMost(maxMillis)
  }

  private val values = MutableStateFlow<AssistantPreferences?>(null)
  private val state = MutableStateFlow(Status.LOADING)

  /** `null` until the first value is read; afterwards the last valid value (see [status]). */
  val preferences: StateFlow<AssistantPreferences?> = values.asStateFlow()

  val status: StateFlow<Status> = state.asStateFlow()

  /** The latest loaded value, or `null` during a cold start. Never blocks. */
  val current: AssistantPreferences? get() = values.value

  init {
    scope.launch {
      var failures = 0
      while (true) {
        try {
          source.collect { prefs ->
            values.value = prefs
            state.value = Status.STORED
            if (failures > 0) {
              onHealth(Health(failed = false, failures = failures))
              failures = 0
            }
          }
          return@launch // A DataStore flow never completes; a finished source has nothing more to say.
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          failures++
          when {
            state.value == Status.STORED -> state.value = Status.UNAVAILABLE
            values.value == null && error is IOException -> {
              // Unreadable before any value (DataStore's advice for corruption): the defaults, said as such.
              values.value = AssistantPreferences()
              state.value = Status.DEFAULTS
            }
            values.value == null -> state.value = Status.UNAVAILABLE
          }
          if (failures == 1) onHealth(Health(failed = true, failures = failures, error = error))
          delay(backoff.delayFor(failures))
        }
      }
    }
  }

  /**
   * The latest value; suspends (without blocking a thread) until the first load, at most [startupWaitMillis]. Past
   * that, the defaults: a start never waits indefinitely on a store that does not answer ([status] says why).
   */
  suspend fun awaitCurrent(): AssistantPreferences = values.value
    ?: withTimeoutOrNull(startupWaitMillis) { values.filterNotNull().first() }
    ?: AssistantPreferences()

  companion object {
    const val STARTUP_WAIT_MILLIS = 3_000L
    /** The Centro de salud's row for this cache. */
    const val HEALTH_ID = "assistant.preferences"

    @Volatile private var fallback: AssistantPreferencesCache? = null

    fun create(context: Context): AssistantPreferencesCache = AssistantPreferencesCache(
      AssistantPreferencesRepository(context.applicationContext).preferencesFlow,
      CoroutineScope(SupervisorJob() + Dispatchers.Default),
      onHealth = { health ->
        com.example.phone.CapabilityHealthRuntime.current()?.report(HEALTH_ID,
          if (health.failed) com.example.phone.HealthCode.PREFERENCES_UNREADABLE else com.example.phone.HealthCode.VERIFIED)
      },
    )

    /** The application's cache; a process-wide one only when the application is not [InstoApplication]. */
    fun of(context: Context): AssistantPreferencesCache =
      (context.applicationContext as? InstoApplication)?.preferencesCache
        ?: fallback ?: synchronized(this) { fallback ?: create(context).also { fallback = it } }
  }
}
