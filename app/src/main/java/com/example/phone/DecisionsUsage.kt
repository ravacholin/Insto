package com.example.phone

/**
 * Gemini Decisions' use by window (docs/INTERPRETACION-HIBRIDA.md, «Etapa 3 → Cuotas»): requests in the last minute
 * (RPM) and today (RPD), estimated tokens in the last minute (TPM), quota answers and the latency of the answers.
 *
 * It decides one thing only: whether **experimental** work (the Lab's comparisons, the shadow mode) may send a request
 * now. A request the person is waiting for is never held here; it is limited only by the provider's own answer (a 429
 * opens that model's circuit, [GeminiTransport.ModelQuotas]) and by [com.example.ai.InteractivePriority]. Experimental
 * work yields when it would take more than [Limits.backgroundShare] of a window, or for a minute after a quota answer,
 * so the person's requests keep the quota.
 *
 * The limits are assumptions, not Google's published numbers for this key (they depend on the project's tier): generous
 * enough not to hold experiments for nothing, and only experiments ever wait for them. Counts only, never the text.
 */
class DecisionsUsage(
  private val limits: Limits = Limits(),
  private val clock: () -> Long = System::currentTimeMillis,
) {
  data class Limits(
    val requestsPerMinute: Int = 60,
    val requestsPerDay: Int = 10_000,
    val tokensPerMinute: Int = 250_000,
    /** The part of each window experimental work may use; the rest is the person's. */
    val backgroundShare: Double = .5,
    /** How long experimental work waits after a quota answer. */
    val quotaCooldownMillis: Long = 60_000,
  )

  data class Snapshot(
    val requestsLastMinute: Int,
    val requestsToday: Int,
    val tokensLastMinute: Int,
    val quotaAnswers: Int,
    val p50Millis: Long?,
    val p90Millis: Long?,
    val p95Millis: Long?,
  )

  private class Sent(val at: Long, val tokens: Int)

  private val minute = ArrayDeque<Sent>()
  private val latencies = ArrayDeque<Long>()
  private var day = -1L
  private var today = 0
  private var quotaAnswers = 0
  private var lastQuotaAt: Long? = null

  /** Whether a request may leave now: always for an interactive one; within the experimental share otherwise. */
  @Synchronized fun admit(background: Boolean, tokens: Int): Boolean {
    if (!background) return true
    val now = clock()
    prune(now)
    if (lastQuotaAt?.let { now - it < limits.quotaCooldownMillis } == true) return false
    val share = limits.backgroundShare
    return minute.size + 1 <= limits.requestsPerMinute * share &&
      minute.sumOf { it.tokens } + tokens <= limits.tokensPerMinute * share &&
      today + 1 <= limits.requestsPerDay * share
  }

  /** One request that left, with its estimated [tokens]; [millis] when it was answered. */
  @Synchronized fun record(tokens: Int, millis: Long?, quota: Boolean = false) {
    val now = clock()
    prune(now)
    minute.addLast(Sent(now, tokens))
    today++
    if (quota) { quotaAnswers++; lastQuotaAt = now }
    if (millis != null) {
      latencies.addLast(millis)
      while (latencies.size > LATENCY_SAMPLES) latencies.removeFirst()
    }
  }

  @Synchronized fun snapshot(): Snapshot {
    prune(clock())
    val sorted = latencies.sorted()
    fun percentile(p: Double) = sorted.takeIf { it.isNotEmpty() }?.let { it[((it.size - 1) * p).toInt()] }
    return Snapshot(minute.size, today, minute.sumOf { it.tokens }, quotaAnswers, percentile(.5), percentile(.9), percentile(.95))
  }

  private fun prune(now: Long) {
    while (minute.isNotEmpty() && now - minute.first().at >= 60_000) minute.removeFirst()
    val currentDay = now / DAY_MILLIS
    if (currentDay != day) { day = currentDay; today = 0 }
  }

  companion object {
    private const val DAY_MILLIS = 86_400_000L
    private const val LATENCY_SAMPLES = 200

    /** The panel's, the Lab's and the shadow's real requests: they share the key and its quota. */
    val shared = DecisionsUsage()

    /** A rough token estimate (four characters a token), enough to compare with a per-minute budget. */
    fun tokens(vararg texts: String): Int = texts.sumOf { it.length } / 4 + 1
  }
}
