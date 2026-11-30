package com.example.phone

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local operational counters for the Centro de salud: how often Insto does costly or frequent work. Counts only,
 * never content. Increments are in memory (a hot path such as the accessibility service pays one atomic add);
 * [LocalCountersStore] moves them to disk, per day, now and then. Pure, so it is tested without Android.
 */
object LocalCounters {
  enum class Key(val id: String, val label: String) {
    ACCESSIBILITY_EVENTS("accessibility.events", "Eventos de accesibilidad recibidos"),
    POLL_PANEL("poll.panel", "Sondeos del buzón al abrir el panel"),
    POLL_APP_OPENED("poll.app_opened", "Sondeos del buzón al abrir Insto"),
    POLL_NOTIFICATION("poll.notification", "Sondeos del buzón por una notificación de Instinct"),
    POLL_DOORBELL("poll.doorbell", "Sondeos del buzón por el timbre"),
    POLL_BACKUP("poll.backup", "Sondeos del buzón de respaldo"),
    POLL_SKIPPED_DOORBELL("poll.skipped_doorbell", "Sondeos del panel evitados por el timbre sano"),
    MAILBOX_HTTP("mailbox.http", "Intercambios HTTP del buzón"),
    TRANSCRIPTION_DOUBTFUL("transcription.doubtful", "Transcripciones rechazadas por baja confianza"),
    SPECULATION_USED("speculation.used", "Transcripciones anticipadas usadas"),
    SPECULATION_DISCARDED("speculation.discarded", "Transcripciones anticipadas descartadas"),
    SPECULATION_FAILED("speculation.failed", "Transcripciones anticipadas fallidas"),
    ;

    companion object {
      fun of(id: String): Key? = entries.firstOrNull { it.id == id }
      val polls = listOf(POLL_PANEL, POLL_APP_OPENED, POLL_NOTIFICATION, POLL_DOORBELL, POLL_BACKUP)
    }
  }

  private val pending = ConcurrentHashMap<Key, AtomicLong>()

  fun add(key: Key, amount: Long = 1L) {
    if (amount <= 0) return
    pending.getOrPut(key) { AtomicLong() }.addAndGet(amount)
  }

  /** Counts not yet on disk, without taking them. */
  fun peek(): Map<Key, Long> = pending.mapValues { it.value.get() }.filterValues { it > 0 }

  /** Takes the counts not yet on disk. */
  fun drain(): Map<Key, Long> = buildMap {
    pending.forEach { (key, value) -> value.getAndSet(0).takeIf { it > 0 }?.let { put(key, it) } }
  }

  /** Puts back counts that could not be written. */
  fun restore(counts: Map<Key, Long>) = counts.forEach { (key, amount) -> add(key, amount) }
}

/** Per-day totals of [LocalCounters], the last [MAX_DAYS] days. */
object LocalCounterDays {
  const val MAX_DAYS = 7

  data class Day(val day: String, val counts: Map<LocalCounters.Key, Long>)

  fun record(days: List<Day>, day: String, counts: Map<LocalCounters.Key, Long>): List<Day> {
    if (counts.isEmpty()) return days
    val today = days.firstOrNull { it.day == day } ?: Day(day, emptyMap())
    val merged = (today.counts.keys + counts.keys).associateWith { (today.counts[it] ?: 0L) + (counts[it] ?: 0L) }
    return (days.filter { it.day != day } + Day(day, merged)).sortedByDescending { it.day }.take(MAX_DAYS)
  }

  /** HTTP exchanges of the mailbox per poll, or null without polls. */
  fun exchangesPerPoll(day: Day): Double? {
    val polls = LocalCounters.Key.polls.sumOf { day.counts[it] ?: 0L }
    if (polls == 0L) return null
    return (day.counts[LocalCounters.Key.MAILBOX_HTTP] ?: 0L).toDouble() / polls
  }

  fun encode(days: List<Day>): String = JSONObject().put("days", JSONArray(days.map { day ->
    JSONObject().put("day", day.day).put("counts", JSONObject().apply { day.counts.forEach { (key, n) -> put(key.id, n) } })
  })).toString()

  fun decode(text: String): List<Day> {
    val days = JSONObject(text).optJSONArray("days") ?: return emptyList()
    return (0 until days.length()).map { index ->
      val o = days.getJSONObject(index)
      val counts = o.optJSONObject("counts") ?: JSONObject()
      Day(o.getString("day"), counts.keys().asSequence().mapNotNull { id ->
        LocalCounters.Key.of(id)?.let { it to counts.getLong(id) }
      }.toMap())
    }
  }
}
