package com.example.phone

/**
 * The calls to AI providers that really left the phone, by function, provider and model: the only source of their
 * latency. A key is made of catalogue names; never a text, a key or an address.
 */
internal object HealthCalls {
  const val MAX = 48
  /** Set by [CapabilityHealthRuntime]; null in tests and before it starts. */
  @Volatile var observer: ((key: String, outcome: HealthOutcome, millis: Long?) -> Unit)? = null

  private val KEY = Regex("[a-z_]{1,32}\\|[a-z_]{1,16}\\|[A-Za-z0-9._:/-]{1,80}")
  fun valid(key: String) = KEY.matches(key)
  fun key(function: String?, provider: String, model: String) = "${function ?: "unattributed"}|${provider.lowercase()}|$model"

  fun report(function: String?, provider: String, model: String, outcome: HealthOutcome, millis: Long?) {
    if (Simulation.running) return
    observer?.invoke(key(function, provider, model), outcome, millis)
  }
}
