package com.example.phone

/**
 * What one execution was, for the statistics of the Centro de salud. [HealthCode] says why; this says how it counts:
 * a refusal by content, a cancellation or a step that never ran is not a failure of the capability.
 */
internal enum class HealthOutcome(val key: Char, val label: String, val kind: Kind) {
  VERIFIED('v', "éxito verificado", Kind.ANSWERED),
  UNVERIFIED('u', "éxito sin verificación final", Kind.ANSWERED),
  PARTIAL('p', "éxito parcial", Kind.ANSWERED),
  SEMANTIC('m', "rechazo por contenido", Kind.ANSWERED),
  TECHNICAL('t', "fallo técnico", Kind.FAILED),
  NETWORK('n', "fallo de red", Kind.FAILED),
  TIMEOUT('o', "tiempo agotado", Kind.FAILED),
  AUTH('a', "autenticación rechazada", Kind.FAILED),
  QUOTA('q', "cuota o límite", Kind.FAILED),
  PROVIDER('r', "error del proveedor", Kind.FAILED),
  FUNCTIONAL('f', "acción no lograda", Kind.FAILED),
  BLOCKED('b', "bloqueada antes de ejecutar", Kind.NOT_RUN),
  UNSUPPORTED('x', "no soportada", Kind.NOT_RUN),
  SKIPPED('s', "omitida", Kind.NOT_RUN),
  CANCELLED('c', "cancelada", Kind.NOT_RUN),
  SUPERSEDED('d', "reemplazada por otra orden", Kind.NOT_RUN);

  enum class Kind { ANSWERED, FAILED, NOT_RUN }

  val answered get() = kind == Kind.ANSWERED
  val failed get() = kind == Kind.FAILED
  /** The operation ran and its technology failed; a [FUNCTIONAL] failure ran well and did not get its effect. */
  val technical get() = failed && this != FUNCTIONAL

  companion object { val byKey = entries.associateBy(HealthOutcome::key) }
}

/** Null: the code describes a condition (a declaration, a preflight), not an execution. */
internal val HealthCode.outcome: HealthOutcome? get() = when (this) {
  HealthCode.UNKNOWN, HealthCode.DECLARATION, HealthCode.PREFLIGHT, HealthCode.PAUSED -> null
  HealthCode.VERIFIED -> HealthOutcome.VERIFIED
  HealthCode.HANDOFF -> HealthOutcome.UNVERIFIED
  HealthCode.LIMITED, HealthCode.PARTIAL, HealthCode.CLARIFICATION -> HealthOutcome.PARTIAL
  HealthCode.SEMANTIC_REJECTION, HealthCode.SAFETY_BLOCK -> HealthOutcome.SEMANTIC
  HealthCode.OFFLINE, HealthCode.NETWORK, HealthCode.DNS, HealthCode.CONNECT, HealthCode.TLS, HealthCode.HTTP_RESPONSE,
  HealthCode.STALE_CONNECTION ->
    HealthOutcome.NETWORK
  HealthCode.TIMEOUT -> HealthOutcome.TIMEOUT
  HealthCode.CREDENTIAL_REJECTED, HealthCode.SCOPES, HealthCode.PROVIDER_UNTRUSTED -> HealthOutcome.AUTH
  HealthCode.RATE_LIMIT, HealthCode.QUOTA -> HealthOutcome.QUOTA
  HealthCode.PROVIDER_DOWN, HealthCode.MODEL, HealthCode.GENERATION, HealthCode.HTTP_REQUEST_REJECTED -> HealthOutcome.PROVIDER
  HealthCode.NO_RESULT, HealthCode.REJECTED -> HealthOutcome.FUNCTIONAL
  HealthCode.PERMISSION, HealthCode.CONFIG, HealthCode.CREDENTIAL_MISSING, HealthCode.CREDENTIAL_UNREADABLE,
  HealthCode.SYSTEM, HealthCode.PROVIDER_MISSING, HealthCode.DEVICE_MISSING, HealthCode.MODEL_FILES -> HealthOutcome.BLOCKED
  HealthCode.UNSUPPORTED -> HealthOutcome.UNSUPPORTED
  HealthCode.DISABLED, HealthCode.CIRCUIT_OPEN, HealthCode.BUDGET_EXHAUSTED, HealthCode.UNLOCK, HealthCode.CONSENT ->
    HealthOutcome.SKIPPED
  HealthCode.CANCELLED -> HealthOutcome.CANCELLED
  HealthCode.SUPERSEDED -> HealthOutcome.SUPERSEDED
  // A broken contract, an unreadable model or an internal error: the provider is not blamed without evidence.
  HealthCode.JOB_MISSING, HealthCode.PUBLICATION_STORAGE, HealthCode.PREFERENCES_UNREADABLE, HealthCode.RESPONSE,
  HealthCode.INTERPRETATION, HealthCode.VERSION, HealthCode.DEVICE_UNREACHABLE, HealthCode.MICROPHONE,
  HealthCode.MODEL_LOAD, HealthCode.INTERNAL -> HealthOutcome.TECHNICAL
}

/** A provider that was never asked was skipped; for the whole request, the same cause means it was not resolved. */
internal fun HealthCode.outcomeOf(id: String): HealthOutcome? = when {
  id != "ai.router" -> outcome
  this == HealthCode.BUDGET_EXHAUSTED -> HealthOutcome.TIMEOUT
  this == HealthCode.CIRCUIT_OPEN || this == HealthCode.DISABLED -> HealthOutcome.TECHNICAL
  else -> outcome
}

/** The installed build an execution ran on. */
internal data class HealthRelease(val version: String, val build: Int, val commit: String = "") {
  companion object { val UNKNOWN = HealthRelease("", 0) }
}

/**
 * Counts by outcome and a latency histogram, mergeable: two hours add up to the same percentiles as their samples.
 * Only answers feed the latency (a timeout measures the limit, not the provider).
 */
internal data class HealthStats(
  val counts: Map<HealthOutcome, Long> = emptyMap(),
  val latency: Map<Int, Long> = emptyMap(),
  val recoveries: Long = 0,
) {
  fun count(outcome: HealthOutcome) = counts[outcome] ?: 0
  private fun sum(accept: (HealthOutcome) -> Boolean) = counts.entries.sumOf { if (accept(it.key)) it.value else 0 }
  val answered get() = sum(HealthOutcome::answered)
  val failed get() = sum(HealthOutcome::failed)
  val technicalFailures get() = sum(HealthOutcome::technical)
  /** Executions that ran: what a rate divides by. Skipped, blocked and cancelled ones are apart. */
  val ran get() = answered + failed
  val notRun get() = sum { it.kind == HealthOutcome.Kind.NOT_RUN }
  val latencySamples get() = latency.values.sum()
  val empty get() = counts.isEmpty() && recoveries == 0L

  /** The technology answered, whatever the answer. Null without enough executions. */
  val technicalRate: Double? get() = if (ran < MIN_RATE) null else 1.0 - technicalFailures.toDouble() / ran

  /** Executions with a known final result that reached it in full. An unverified hand-off says neither. */
  val functionalRate: Double? get() {
    val known = ran - count(HealthOutcome.UNVERIFIED)
    return if (known < MIN_RATE) null else count(HealthOutcome.VERIFIED).toDouble() / known
  }

  fun plus(outcome: HealthOutcome, amount: Long, samples: List<Long> = emptyList(), recovered: Boolean = false): HealthStats {
    val latencies = if (!outcome.answered || samples.isEmpty()) latency else latency.toMutableMap().also { table ->
      samples.forEach { table.merge(slot(it), 1L, Long::plus) }
    }
    return HealthStats(counts + (outcome to count(outcome) + amount), latencies, recoveries + if (recovered) 1 else 0)
  }

  operator fun plus(other: HealthStats) = HealthStats(merge(counts, other.counts), merge(latency, other.latency),
    recoveries + other.recoveries)

  /** The upper edge of the histogram's slot (at most 20 % above the sample), or null when the sample is too small. */
  fun percentile(percent: Int): Long? {
    val total = latencySamples
    if (total < required(percent)) return null
    val rank = (total * percent + 99) / 100
    var seen = 0L
    for (slot in latency.keys.sorted()) {
      seen += latency.getValue(slot)
      if (seen >= rank) return EDGES[slot]
    }
    return null
  }

  fun encode() = buildString {
    HealthOutcome.entries.forEach { outcome -> counts[outcome]?.let { append(outcome.key).append(it) } }
    append('/')
    append(latency.entries.sortedBy { it.key }.joinToString(",") { "${it.key}.${it.value}" })
    if (recoveries > 0) append('/').append(recoveries)
  }

  companion object {
    const val MIN_RATE = 5L
    /** p50 needs 5 samples, p95 20 and p99 100: below that the number would be one case, not a tendency. */
    fun required(percent: Int): Long = if (percent <= 50) 5 else if (percent <= 95) 20 else 100

    /** 1, 2, 3, 5, 7, 10 ms and then steps of 20 % up to about four minutes. */
    val EDGES: LongArray = buildList {
      addAll(listOf(1L, 2, 3, 5, 7, 10))
      while (last() < 240_000L) add((last() * 12 + 9) / 10)
    }.toLongArray()

    fun slot(millis: Long): Int = EDGES.binarySearch(millis.coerceAtLeast(0)).let { if (it >= 0) it else -it - 1 }
      .coerceAtMost(EDGES.lastIndex)

    private fun <K> merge(a: Map<K, Long>, b: Map<K, Long>): Map<K, Long> =
      if (a.isEmpty()) b else if (b.isEmpty()) a else a.toMutableMap().also { table -> b.forEach { (k, v) -> table.merge(k, v, Long::plus) } }

    private val COUNT = Regex("([a-z])([0-9]{1,15})")

    fun decode(text: String): HealthStats {
      val parts = text.split('/')
      return HealthStats(
        COUNT.findAll(parts[0]).mapNotNull { match ->
          HealthOutcome.byKey[match.groupValues[1][0]]?.let { it to match.groupValues[2].toLong() }
        }.toMap(),
        parts.getOrNull(1)?.takeIf(String::isNotEmpty)?.split(',')?.associate { entry ->
          entry.substringBefore('.').toInt().coerceIn(0, EDGES.lastIndex) to entry.substringAfter('.').toLong()
        }.orEmpty(),
        parts.getOrNull(2)?.toLongOrNull() ?: 0)
    }
  }
}

/** What a build did, kept apart from the others so an update can be compared with the one before. */
internal data class HealthVersionStats(val release: HealthRelease, val since: Long, val last: Long, val stats: HealthStats)

/**
 * The windows of one capability, updated as executions arrive: quarters of an hour for two hours, hours for a day and
 * days for a week, at most [MAX_BUCKETS]; and the last [MAX_VERSIONS] builds.
 */
internal data class HealthHistory(
  val buckets: List<Bucket> = emptyList(),
  val versions: List<HealthVersionStats> = emptyList(),
) {
  data class Bucket(val start: Long, val span: Long, val stats: HealthStats)

  val last get() = versions.maxOfOrNull { it.last } ?: 0L

  fun add(now: Long, release: HealthRelease, change: (HealthStats) -> HealthStats): HealthHistory {
    val start = now - now.mod(QUARTER)
    val current = buckets.lastOrNull { it.start == start && it.span == QUARTER }
    val updated = if (current != null) buckets.map { if (it === current) it.copy(stats = change(it.stats)) else it }
      else compact(buckets, now) + Bucket(start, QUARTER, change(HealthStats()))
    val version = versions.firstOrNull { it.release == release }
    val slice = version?.copy(last = now, stats = change(version.stats)) ?: HealthVersionStats(release, now, now, change(HealthStats()))
    return HealthHistory(updated, (versions.filter { it !== version } + slice).takeLast(MAX_VERSIONS))
  }

  /** Up to one bucket of slack: a day may start within its first hour, never carry the day before. */
  fun window(millis: Long, now: Long): HealthStats = buckets.filter {
    val slack = if (millis <= HOUR) QUARTER else if (millis <= DAY) HOUR else DAY
    it.start > now - millis - slack && it.start <= now
  }.fold(HealthStats()) { total, bucket -> total + bucket.stats }

  fun version(release: HealthRelease): HealthVersionStats? = versions.firstOrNull { it.release == release }

  /** The build before [release] with executions of this capability. */
  fun previous(release: HealthRelease): HealthVersionStats? = versions.lastOrNull { it.release != release }

  companion object {
    const val QUARTER = 15 * 60_000L
    const val HOUR = 60 * 60_000L
    const val DAY = 24 * HOUR
    const val WEEK = 7 * DAY
    const val MAX_VERSIONS = 4
    const val MAX_BUCKETS = 48

    fun compact(buckets: List<Bucket>, now: Long): List<Bucket> = buckets
      // A clock moved back leaves buckets in the future: they belong to no window.
      .filter { it.start + it.span > now - WEEK && it.start <= now + DAY }
      .groupBy { bucket ->
        val age = now - bucket.start
        val span = maxOf(bucket.span, if (age < 2 * HOUR) QUARTER else if (age < DAY + HOUR) HOUR else DAY)
        bucket.start - bucket.start.mod(span) to span
      }
      .map { (key, group) -> Bucket(key.first, key.second, group.fold(HealthStats()) { total, bucket -> total + bucket.stats }) }
      .sortedBy(Bucket::start).takeLast(MAX_BUCKETS)
  }
}

/** The change of one capability between two builds. Only what the samples support is said. */
internal data class HealthChange(val id: String, val metric: Metric, val from: HealthRelease, val before: Double, val after: Double,
  val samplesBefore: Long, val samplesAfter: Long) {
  enum class Metric { FAILURE_RATE, P95_MS }
  val worse get() = after > before

  companion object {
    private const val MIN_SAMPLE = 10L

    fun of(id: String, history: HealthHistory, release: HealthRelease): List<HealthChange> {
      val current = history.version(release) ?: return emptyList()
      val previous = history.previous(release) ?: return emptyList()
      return listOfNotNull(rate(id, previous, current), latency(id, previous, current))
    }

    /** Two proportions: at least ten points apart, and unlikely (z ≥ 1.96) to be chance with these samples. */
    private fun rate(id: String, previous: HealthVersionStats, current: HealthVersionStats): HealthChange? {
      val n1 = previous.stats.ran
      val n2 = current.stats.ran
      if (n1 < MIN_SAMPLE || n2 < MIN_SAMPLE) return null
      val p1 = previous.stats.failed.toDouble() / n1
      val p2 = current.stats.failed.toDouble() / n2
      val pooled = (previous.stats.failed + current.stats.failed).toDouble() / (n1 + n2)
      val error = kotlin.math.sqrt(pooled * (1 - pooled) * (1.0 / n1 + 1.0 / n2))
      if (kotlin.math.abs(p2 - p1) < .10 || error == 0.0 || kotlin.math.abs(p2 - p1) / error < 1.96) return null
      return HealthChange(id, Metric.FAILURE_RATE, previous.release, p1, p2, n1, n2)
    }

    private fun latency(id: String, previous: HealthVersionStats, current: HealthVersionStats): HealthChange? {
      val before = previous.stats.percentile(95)?.toDouble() ?: return null
      val after = current.stats.percentile(95)?.toDouble() ?: return null
      if (maxOf(before, after) < 1.5 * minOf(before, after) || kotlin.math.abs(after - before) < 200) return null
      return HealthChange(id, Metric.P95_MS, previous.release, before, after, previous.stats.latencySamples, current.stats.latencySamples)
    }
  }
}
