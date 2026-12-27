package com.example.phone

import kotlinx.coroutines.channels.Channel

internal data class PendingHealthObservation(
  val id: String,
  val code: HealthCode,
  val evidence: HealthEvidence,
  val duration: Long? = null,
  val stage: HealthStage? = null,
  val executionRef: String? = null,
  val count: Long = 1,
  val samples: List<Long> = listOfNotNull(duration),
) {
  val critical get() = id == "ai.router" || code.state.isProblem || code == HealthCode.UNSUPPORTED || id == "omniremote.authorization" ||
    // Only the plain successes may be merged or lost: every other result changes a rate.
    code.outcome.let { it != null && it != HealthOutcome.VERIFIED && it != HealthOutcome.UNVERIFIED }
  fun equivalent(other: PendingHealthObservation) = code == other.code && evidence == other.evidence &&
    stage == other.stage && executionRef == other.executionRef
}

/** Admission never waits for the diagnostic consumer. Only registered IDs may be offered. */
internal class HealthObservations(private val capacity: Int = 128) {
  data class Stats(val consolidated: Long, val dropped: Long, val criticalCompacted: Long, val peak: Int)
  sealed interface Item {
    data class Observation(val value: PendingHealthObservation) : Item
    data class Invalidation(val ids: Set<String>) : Item
  }

  private data class Entry(val sequence: Long, val value: PendingHealthObservation)
  private val ordinary = LinkedHashMap<String, Entry>()
  private val critical = ArrayDeque<Entry>()
  private enum class IncidentKind { AUTHORIZATION_LOST, AUTHORIZATION_RESTORED, UNCERTAIN, OPERATIONAL, ROUTER_SUCCESS, ROUTER_REJECTION }
  // Keep authorization and uncertain execution evidence when operational failures flood the queue.
  private val overflow = LinkedHashMap<Pair<String, IncidentKind>, Entry>()
  private val invalidations = LinkedHashMap<String, Long>()
  private var sequence = 0L
  private var consolidated = 0L
  private var dropped = 0L
  private var criticalCompacted = 0L
  private var peak = 0
  private val wake = Channel<Unit>(Channel.CONFLATED)

  init { require(capacity > 0) }

  @Synchronized fun offer(value: PendingHealthObservation) {
    val next = Entry(++sequence, value)
    if (value.critical) {
      val key = value.id to kind(value)
      val previous = overflow[key]
      if (critical.size < capacity && previous == null) critical.addLast(next)
      else if (previous == null) overflow[key] = next
      else {
        criticalCompacted++
        val same = previous.value.equivalent(value)
        if (same) {
          consolidated++
          val barrier = maxOf(invalidations[value.id] ?: 0, ordinary[value.id]?.sequence ?: 0,
            critical.lastOrNull { it.value.id == value.id }?.sequence ?: 0, latestOverflow(value.id))
          val position = if (barrier > previous.sequence) next else previous
          overflow[key] = position.copy(value = combine(previous.value, value))
        } else {
          dropped += previous.value.count
          overflow[key] = next
        }
      }
    } else {
      val previous = ordinary.remove(value.id)
      val latestCritical = maxOf(
        critical.lastOrNull { it.value.id == value.id }?.sequence ?: 0,
        latestOverflow(value.id),
      )
      if (previous != null && previous.value.equivalent(value) &&
        previous.sequence > maxOf(latestCritical, invalidations[value.id] ?: 0)) {
        consolidated++
        ordinary[value.id] = next.copy(value = combine(previous.value, value))
      } else {
        if (previous != null) dropped += previous.value.count
        if (ordinary.size == capacity) dropped += ordinary.remove(ordinary.keys.first())!!.value.count
        ordinary[value.id] = next
      }
    }
    peak = maxOf(peak, ordinary.size + critical.size + overflow.size + invalidations.size)
    wake.trySend(Unit)
  }

  @Synchronized fun invalidate(ids: Set<String>) {
    ids.forEach { invalidations[it] = ++sequence }
    peak = maxOf(peak, ordinary.size + critical.size + overflow.size + invalidations.size)
    wake.trySend(Unit)
  }

  @Synchronized fun stats() = Stats(consolidated, dropped, criticalCompacted, peak)

  suspend fun receive(): Item {
    while (true) {
      poll()?.let { return it }
      wake.receive()
    }
  }

  @Synchronized internal fun poll(): Item? {
    val overflowEntry = overflow.values.minByOrNull(Entry::sequence)
    val head = critical.firstOrNull()?.takeIf { overflowEntry == null || it.sequence < overflowEntry.sequence }
      ?: overflowEntry
    val invalidation = invalidations.entries.minByOrNull { it.value }
    if (invalidation != null && (head == null || invalidation.value < head.sequence)) {
      val id = invalidation.key
      val before = ordinary[id]?.takeIf { it.sequence < invalidation.value }
      if (before != null) return Item.Observation(ordinary.remove(id)!!.value)
      val ids = invalidations.filterValues { head == null || it < head.sequence }.keys.filter { affected ->
        ordinary[affected]?.let { it.sequence < invalidations.getValue(affected) } != true
      }.toSet()
      ids.forEach(invalidations::remove)
      return Item.Invalidation(ids)
    }
    if (head != null) {
      val id = head.value.id
      val before = ordinary[id]?.takeIf { it.sequence < head.sequence }
      if (before != null) return Item.Observation(ordinary.remove(id)!!.value)
      if (head === overflowEntry) overflow.remove(id to kind(head.value)) else critical.removeFirst()
      return Item.Observation(head.value)
    }
    return ordinary.keys.firstOrNull()?.let { Item.Observation(ordinary.remove(it)!!.value) }
  }

  private fun latestOverflow(id: String) = IncidentKind.entries.maxOf { overflow[id to it]?.sequence ?: 0 }

  private fun kind(value: PendingHealthObservation) = when {
    value.id == "ai.router" && value.code == HealthCode.VERIFIED -> IncidentKind.ROUTER_SUCCESS
    value.id == "ai.router" && value.code == HealthCode.SEMANTIC_REJECTION -> IncidentKind.ROUTER_REJECTION
    value.id == "omniremote.authorization" && value.code == HealthCode.VERIFIED -> IncidentKind.AUTHORIZATION_RESTORED
    value.id == "omniremote.authorization" || value.code in authorizationCodes -> IncidentKind.AUTHORIZATION_LOST
    value.code == HealthCode.NO_RESULT || value.stage == HealthStage.VERIFICATION -> IncidentKind.UNCERTAIN
    else -> IncidentKind.OPERATIONAL
  }

  private fun combine(previous: PendingHealthObservation, latest: PendingHealthObservation) =
    latest.copy(count = previous.count + latest.count, samples = (previous.samples + latest.samples).takeLast(32))

  private companion object {
    val authorizationCodes = setOf(HealthCode.PERMISSION, HealthCode.PROVIDER_UNTRUSTED,
      HealthCode.CREDENTIAL_REJECTED, HealthCode.SYSTEM, HealthCode.CREDENTIAL_UNREADABLE)
  }
}
