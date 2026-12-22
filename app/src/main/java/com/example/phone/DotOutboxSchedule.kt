package com.example.phone

/**
 * 1.88.0: which sends may go at the same time and when the outbox's job runs next. Pure: [DotOutbox] reads the queue
 * and asks here, always with every pending send, so one send's wait never replaces another's.
 */
object DotOutboxSchedule {
  /**
   * Each lane sends one thing at a time, in order. A file the person attached (up to 90 s of upload) has its own, so it
   * never holds a text. A long text that travels as a file is still a text: it keeps its place among them.
   */
  enum class Lane { TEXT, FILE }

  /** Whether Slack can be used: [UNREADABLE] is a saved token or configuration that cannot be read right now. */
  enum class Link { READY, UNREADABLE, MISSING }

  /**
   * A send in flight is looked at again after this, only in case the process dies with it: normally its end schedules
   * the next job. Longer than an upload's own limit (90 s).
   */
  const val IN_FLIGHT_GUARD = 2 * 60_000L

  fun lane(item: DotOutboxItem): Lane = if (item.kind == DotOutboxItem.Kind.FILE) Lane.FILE else Lane.TEXT

  /**
   * The send of the other lane that [item] waits for, to keep the order inside one thread: one in flight, or an earlier
   * one whose time came. One that waits for its own retry holds nobody, as always.
   */
  fun waitsFor(item: DotOutboxItem, pending: List<DotOutboxItem>, inFlight: Set<String>, now: Long): DotOutboxItem? =
    if (item.threadTs == null) null
    else pending.firstOrNull { other ->
      other.id != item.id && other.threadTs == item.threadTs && lane(other) != lane(item) &&
        (other.id in inFlight || (other.createdAt < item.createdAt && other.nextAt <= now && !DotOutboxPolicy.expired(other, now)))
    }

  /**
   * How long until the job has something to do, or null with nothing pending: the earliest of every pending send's
   * next attempt (never before [blockedUntil]) and expiry. Without a configuration ([Link.MISSING]) nothing can be
   * tried, so only the expiry counts: saving a token or a configuration arms the job again
   * ([DotOutbox.configurationSaved]).
   */
  fun delay(pending: List<DotOutboxItem>, now: Long, blockedUntil: Long, link: Link, inFlight: Set<String>): Long? {
    if (pending.isEmpty()) return null
    val guard = now + IN_FLIGHT_GUARD
    val filesBusy = pending.any { it.id in inFlight && lane(it) == Lane.FILE }
    fun ready(item: DotOutboxItem): Long =
      if (item.id in inFlight || (filesBusy && lane(item) == Lane.FILE)) maxOf(item.nextAt, guard) else maxOf(item.nextAt, blockedUntil)
    val at = pending.minOf { item ->
      if (DotOutboxPolicy.expired(item, now)) return@minOf when {
        // The lane that sends it (or the file ahead of it) is busy: it is expired once that ends.
        item.id in inFlight || (filesBusy && lane(item) == Lane.FILE) -> guard
        item.error == DotOutboxRecovery.NOT_KEPT -> item.nextAt
        else -> now
      }
      val attempt = maxOf(ready(item), waitsFor(item, pending, inFlight, now)?.let(::ready) ?: 0L)
      val expiry = item.createdAt + item.kind.ttlMillis
      when (link) {
        Link.READY -> minOf(attempt, expiry)
        Link.UNREADABLE -> minOf(maxOf(attempt, now + DotOutboxPolicy.MAX_BACKOFF), expiry)
        Link.MISSING -> expiry
      }
    }
    val wait = (at - now).coerceAtLeast(0)
    return if (link == Link.READY) wait.coerceAtMost(DotOutboxPolicy.MAX_BACKOFF) else wait
  }

  /**
   * Whether a new token or configuration ends [item]'s wait: it waited because Slack refused the old one, not for the
   * network, a Retry-After or a search.
   */
  fun freedByConfiguration(item: DotOutboxItem): Boolean = item.state == DotOutboxItem.State.PENDING && item.error != null &&
    item.error != SlackError.DESTINATION_CHANGED && item.error != DotOutboxRecovery.NOT_KEPT && !SlackError(item.error).transient
}

/**
 * 1.88.0: the validated networks, so the waiting requests are read when one becomes validated and not on each change
 * of its signal ([android.net.ConnectivityManager.NetworkCallback.onCapabilitiesChanged] brings both).
 */
internal class ValidatedNetworks<T : Any> {
  private val validated = HashSet<T>()

  /** True only when [network] was not validated and now is. */
  @Synchronized fun changed(network: T, isValidated: Boolean): Boolean =
    if (isValidated) validated.add(network) else { validated.remove(network); false }

  @Synchronized fun lost(network: T) { validated.remove(network) }
}
