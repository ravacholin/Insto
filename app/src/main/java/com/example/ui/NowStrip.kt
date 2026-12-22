package com.example.ui

import com.example.phone.DayBriefing
import com.example.phone.PendingRequests
import java.util.Calendar
import java.util.TimeZone

/**
 * La franja «Ahora» (1.44.0): what Insto left running, in one model. Timers from the panel's journal and the temporary
 * mode with its end ([DayBriefing.running]), requests kept without Internet ([PendingRequests]) and the person's
 * reminders by place or by state. Ordered by what ends first. Pure: the panel and the Inicio read the sources apart
 * ([NowStripSources]) and draw the same line. Nothing here leaves the phone.
 */
object NowStrip {
  enum class Kind { TIMER, MODE, PENDING, PLACE_REMINDER, STATE_REMINDER, SCENE, STOPWATCH,
    /** 1.67.0: a send to the agent that Slack has not accepted yet ([com.example.phone.DotOutbox]). */
    OUTBOX,
    /**
     * 1.80.0: a request Slack accepted that is followed ([com.example.phone.DotRequestTracker]): delayed without a
     * verified answer, or with an answer detected in its thread in the last hour.
     */
    DOT_REQUEST }

  /** A scene without a duration (1.45.0): on until it is ended. */
  const val OPEN_ENDED = Long.MAX_VALUE

  /** One thing running. [until] is when it ends (a timer, a mode) or expires (a request, a reminder). */
  data class Item(val id: String, val kind: Kind, val label: String, val until: Long, val detail: String? = null,
    /** «Hasta que…» (1.48.0): «llegues a casa»; [until] then is its cap. */
    val condition: String? = null,
    /** The condition can no longer be watched: «No puedo ver cuándo llegás; termina 18:40.» */
    val blind: String? = null,
    /** 1.51.0: a paused timer's or stopwatch's frozen time, in milliseconds ([until] is then [OPEN_ENDED]). */
    val paused: Long? = null,
    /** 1.51.0: a running stopwatch counts up from this instant (wall clock). */
    val since: Long? = null,
    /**
     * 1.55.0: a timer's whole duration in milliseconds, «+1 min» included (the store adds it to the duration as it adds
     * it to what is left, so what has run never goes back). Null when unknown: then no thread and no bar is drawn.
     */
    val totalMs: Long? = null,
    /** 1.73.0: its source could not be read now; this is its last valid reading, shown as such. */
    val stale: Boolean = false,
    /** 1.76.0: «Abrir en Slack» on the message or thread of a send that reached Slack, at least in part. */
    val link: String? = null,
    /** 1.87.0: a send to the agent kept in «Pedidos en espera», for «Mandar todos». */
    val send: Boolean = false)

  /**
   * 1.73.0: where each thing comes from. Each source is read on its own; one that fails says so and never hides the
   * others ([Reading], [merge]).
   */
  enum class Source(val label: String, val kinds: Set<Kind>) {
    CLOCK("temporizadores y cronómetro", setOf(Kind.TIMER, Kind.STOPWATCH)),
    MODES("modos", setOf(Kind.MODE)),
    SCENES("escenas", setOf(Kind.SCENE)),
    PENDING("pendientes", setOf(Kind.PENDING)),
    REMINDERS("recordatorios", setOf(Kind.PLACE_REMINDER, Kind.STATE_REMINDER)),
    OUTBOX("envíos al agente", setOf(Kind.OUTBOX, Kind.DOT_REQUEST));

    companion object {
      fun of(kind: Kind): Source = entries.first { kind in it.kinds }
    }
  }

  /** One pass over the sources: what was read and which sources could not be read. */
  data class Reading(val items: List<Item>, val failed: Set<Source> = emptySet()) {
    /** Nothing could be read. */
    val unavailable: Boolean get() = failed.size == Source.entries.size
  }

  /**
   * The rows to show after [reading]: what was read, plus, for each source that failed, its last valid things from
   * [previous] that are still live, marked [Item.stale]. A source that was read replaces its old rows entirely.
   */
  fun merge(previous: List<Item>, reading: Reading, now: Long): List<Item> {
    if (reading.failed.isEmpty()) return reading.items
    val kept = previous.filter { Source.of(it.kind) in reading.failed && it.until > now }
      .map { if (it.stale) it else it.copy(stale = true) }
    return (reading.items.filter { Source.of(it.kind) !in reading.failed } + kept)
      .sortedWith(compareBy<Item>({ it.until }, { it.kind.ordinal }))
  }

  /**
   * What Pill and Main draw of [items]: everything but the requests followed in Slack ([Kind.DOT_REQUEST]).
   * Their tracking, notifications and what «¿qué tengo puesto?» says are unchanged; only the panel «Ahora» leaves them
   * out, so its line, its rows and its count are those of what is drawn. [Kind.OUTBOX] stays: it may still need a touch.
   */
  fun visible(items: List<Item>): List<Item> = items.filter { it.kind != Kind.DOT_REQUEST }

  /** «Sin datos de temporizadores y cronómetro y recordatorios.»: the discreet line for sources that failed. */
  fun unavailableLine(failed: Set<Source>): String? = failed.takeIf { it.isNotEmpty() }
    ?.let { sources -> "Sin datos de " + sources.sortedBy { it.ordinal }.joinToString(", ") { it.label } + "." }

  /** A live reminder of the person, as the sources read it. */
  data class Reminder(val id: String, val title: String, val expiresAt: Long, val place: Boolean)

  /** One piece of the compact line. [countdownUntil]: the timer's remaining time is drawn live (RollingDigits). */
  data class Segment(val text: String, val countdownUntil: Long? = null, val countupFrom: Long? = null)

  const val MAX_SEGMENTS = 3
  const val SPOKEN_MAX = 3

  fun build(
    running: List<DayBriefing.Running>,
    pending: List<PendingRequests.Request>,
    reminders: List<Reminder>,
    now: Long,
  ): List<Item> {
    val items = ArrayList<Item>()
    running.filter { it.until > now }.forEachIndexed { i, r ->
      items += if (r.timer) Item(r.id?.let { "timer:$it" } ?: "timer:$i:${r.until}", Kind.TIMER, r.label, r.until, detail = r.id, paused = r.paused,
        totalMs = r.total)
        else Item("mode:${r.until}", Kind.MODE, r.label, r.until)
    }
    PendingRequests.live(pending, now).forEach { p ->
      // 1.76.0: a kept send to the agent says how far it got and opens its message in Slack when it has one.
      val label = p.text?.takeIf { it.isNotBlank() }?.let { "«${it.take(60)}»" } ?: p.send?.fileName ?: "Audio guardado"
      items += Item("pending:${p.id}", Kind.PENDING, p.delivery?.let { "$label · ${it.label.lowercase()}" } ?: label,
        p.expiresAt, detail = p.id, link = p.send?.let(com.example.phone.DotSlackLinks::of), send = p.send != null)
    }
    reminders.filter { it.expiresAt > now }.forEach { r ->
      items += Item("reminder:${r.id}", if (r.place) Kind.PLACE_REMINDER else Kind.STATE_REMINDER, r.title, r.expiresAt, detail = r.id)
    }
    return items.sortedWith(compareBy<Item>({ it.until }, { it.kind.ordinal }))
  }

  /** 1.87.0: whether «Mandar todos» is offered: two or more sends to the agent wait. */
  fun sendAll(items: List<Item>): Boolean = items.count { it.send } >= 2

  /**
   * 1.87.0: until when a send created at [createdAt] is shown as queued. Past its time it is still in the queue until
   * the job runs (it needs a network) and moves it to «Pedidos en espera»: meanwhile its row must not disappear.
   */
  fun queuedUntil(createdAt: Long, now: Long): Long =
    (createdAt + com.example.phone.DotOutbox.REQUEST_TTL).takeIf { it > now } ?: OPEN_ENDED

  /** Insto's stopwatch (1.51.0): counting since [now] - [elapsed], or paused at [elapsed]. */
  fun stopwatch(running: Boolean, elapsed: Long, now: Long): Item =
    Item("stopwatch", Kind.STOPWATCH, "Cronómetro", OPEN_ENDED, paused = if (running) null else elapsed, since = if (running) now - elapsed else null)

  /** «4:12» left of a timer, «12:03» on a stopwatch, frozen when paused. */
  fun time(item: Item, now: Long): String = when {
    item.paused != null -> com.example.clock.ClockSpeech.clock(item.paused, up = item.kind == Kind.STOPWATCH)
    item.kind == Kind.STOPWATCH -> com.example.clock.ClockSpeech.clock(now - (item.since ?: now), up = true)
    else -> remaining(item.until, now)
  }

  /**
   * 1.55.0: what is left of a timer as a fraction of its whole, 0..1 (frozen when paused); null for anything else or
   * without [Item.totalMs]. The thread under a timer's row and the result card draw it.
   */
  fun left(item: Item, now: Long): Float? {
    val total = item.totalMs?.takeIf { it > 0L && item.kind == Kind.TIMER } ?: return null
    val remaining = item.paused ?: (item.until - now)
    return (remaining.toFloat() / total).coerceIn(0f, 1f)
  }

  /** 1.55.0: the last [FINAL_MILLIS] of a running timer, when its digits turn Paper. */
  fun final(item: Item, now: Long): Boolean =
    item.kind == Kind.TIMER && item.paused == null && item.until - now in 0..FINAL_MILLIS

  const val FINAL_MILLIS = 10_000L

  /**
   * 1.55.0: the strip's rows: what is [live], plus a running timer that ended less than [linger] ago, so its row can
   * flash once at zero before it goes. [linger] 0 (reduced motion): only what is live.
   */
  fun rows(items: List<Item>, now: Long, linger: Long): List<Item> = items.filter {
    it.until > now || linger > 0 && it.kind == Kind.TIMER && it.paused == null && now - it.until < linger
  }

  /**
   * 1.55.0: when the strip's clock ticks next: the next whole second or, sooner, a running timer's end (its flash) or
   * the end of its [linger] (the row goes).
   */
  fun nextTick(items: List<Item>, now: Long, linger: Long): Long {
    var next = now + 1_000L - now % 1_000L
    items.filter { it.kind == Kind.TIMER && it.paused == null && it.until != OPEN_ENDED }.forEach { t ->
      listOf(t.until, t.until + linger).filter { it > now }.minOrNull()?.let { if (it < next) next = it }
    }
    return next
  }

  /** The items still running at [now] (a timer that ended goes without waiting for the sources). */
  fun live(items: List<Item>, now: Long): List<Item> = items.filter { it.until > now }

  /**
   * «Ahora · Timer 4:12 · No molestar hasta 18:30 · 2 pendientes»: requests and reminders are counted together each,
   * in the place of the first of them; past [max] pieces, «+N» with the number of things left out. Empty: nothing.
   */
  fun segments(items: List<Item>, now: Long, zone: TimeZone = TimeZone.getDefault(), max: Int = MAX_SEGMENTS): List<Segment> {
    val shown = live(items, now)
    if (shown.isEmpty()) return emptyList()
    data class Piece(val segment: Segment, val count: Int)
    val pieces = ArrayList<Piece>()
    var pendingDone = false
    var remindersDone = false
    var outboxDone = false
    var trackedDone = false
    for (item in shown) when (item.kind) {
      Kind.TIMER -> pieces += Piece(item.paused?.let { Segment("Timer pausado ${time(item, now)}") }
        ?: Segment("Timer", countdownUntil = item.until), 1)
      Kind.STOPWATCH -> pieces += Piece(item.since?.let { Segment("Cronómetro", countupFrom = it) }
        ?: Segment("Cronómetro pausado ${time(item, now)}"), 1)
      Kind.MODE -> pieces += Piece(Segment(item.condition?.let { "${item.label} hasta que $it" } ?: "${item.label} hasta ${clock(item.until, zone)}"), 1)
      Kind.SCENE -> pieces += Piece(Segment(item.condition?.let { "${item.label} hasta que $it" }
        ?: if (item.until == OPEN_ENDED) item.label else "${item.label} hasta ${clock(item.until, zone)}"), 1)
      Kind.PENDING -> if (!pendingDone) {
        pendingDone = true
        val n = shown.count { it.kind == Kind.PENDING }
        pieces += Piece(Segment(if (n == 1) "1 pendiente" else "$n pendientes"), n)
      }
      Kind.OUTBOX -> if (!outboxDone) {
        outboxDone = true
        val n = shown.count { it.kind == Kind.OUTBOX }
        pieces += Piece(Segment("$n en cola"), n)
      }
      Kind.DOT_REQUEST -> if (!trackedDone) {
        trackedDone = true
        val n = shown.count { it.kind == Kind.DOT_REQUEST }
        pieces += Piece(Segment(if (n == 1) "1 pedido en seguimiento" else "$n pedidos en seguimiento"), n)
      }
      Kind.PLACE_REMINDER, Kind.STATE_REMINDER -> if (!remindersDone) {
        remindersDone = true
        val n = shown.count { it.kind == Kind.PLACE_REMINDER || it.kind == Kind.STATE_REMINDER }
        pieces += Piece(Segment(if (n == 1) "1 recordatorio" else "$n recordatorios"), n)
      }
    }
    if (pieces.size <= max) return pieces.map { it.segment }
    val hidden = pieces.drop(max).sumOf { it.count }
    return pieces.take(max).map { it.segment } + Segment("+$hidden")
  }

  /** «4:12», «1:02:05»: what is left of a timer. */
  fun remaining(until: Long, now: Long): String {
    val s = ((until - now).coerceAtLeast(0) + 999) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
  }

  /** The line as one sentence, for TalkBack and the tests. */
  fun line(items: List<Item>, now: Long, zone: TimeZone = TimeZone.getDefault(), max: Int = MAX_SEGMENTS): String? {
    val segments = segments(items, now, zone, max).takeIf { it.isNotEmpty() } ?: return null
    return "Ahora · " + segments.joinToString(" · ") { s -> s.countdownUntil?.let { "${s.text} ${remaining(it, now)}" }
      ?: s.countupFrom?.let { "${s.text} ${com.example.clock.ClockSpeech.clock(now - it, up = true)}" } ?: s.text }
  }

  /** The row of one item, expanded. */
  fun rowText(item: Item, now: Long, zone: TimeZone = TimeZone.getDefault()): String =
    freshRowText(item, now, zone) + if (item.stale) " (sin actualizar)" else ""

  private fun freshRowText(item: Item, now: Long, zone: TimeZone): String = item.blind?.let { "${item.label}. $it" }
    ?: item.condition?.let { "${item.label} hasta que $it (o hasta las ${clock(item.until, zone)})" } ?: when (item.kind) {
    Kind.TIMER -> if (item.paused != null) "${item.label}, pausado" else item.label
    Kind.STOPWATCH -> if (item.paused != null) "Cronómetro, pausado" else "Cronómetro"
    Kind.MODE -> "${item.label} hasta las ${clock(item.until, zone)}"
    Kind.SCENE -> if (item.until == OPEN_ENDED) "${item.label} activo" else "${item.label} hasta las ${clock(item.until, zone)}"
    Kind.PENDING -> "Pendiente: ${item.label}"
    Kind.OUTBOX -> "En cola: ${item.label}"
    Kind.DOT_REQUEST -> item.label
    Kind.PLACE_REMINDER, Kind.STATE_REMINDER -> item.label
  }

  /** What «¿qué tengo puesto?» reads aloud: up to [SPOKEN_MAX] things, then «y N más». */
  fun spoken(items: List<Item>, now: Long, zone: TimeZone = TimeZone.getDefault(), failed: Set<Source> = emptySet()): String {
    val shown = live(items, now)
    // 1.73.0: what could not be read is never said as «nothing».
    val unread = failed.takeIf { it.isNotEmpty() }?.let { sources ->
      "No pude leer " + sources.sortedBy { it.ordinal }.joinToString(", ") { it.label } + "."
    }
    if (shown.isEmpty()) return unread ?: NOTHING
    val parts = shown.take(SPOKEN_MAX).map { item ->
      when (item.kind) {
        Kind.TIMER -> item.paused?.let { "${item.label}, pausado con ${com.example.clock.ClockSpeech.duration(it)}" }
          ?: "${item.label}, faltan ${spokenRemaining(item.until, now)}"
        Kind.STOPWATCH -> "El cronómetro ${if (item.paused != null) "está pausado en" else "lleva"} " +
          com.example.clock.ClockSpeech.duration(item.paused ?: (now - (item.since ?: now)))
        else -> rowText(item, now, zone)
      }
    }
    val more = shown.size - parts.size
    return parts.joinToString(". ") + (if (more > 0) ". Y $more más." else ".") + (unread?.let { " $it" } ?: "")
  }

  private fun spokenRemaining(until: Long, now: Long): String {
    val minutes = ((until - now).coerceAtLeast(0) + 59_999) / 60_000
    return when {
      minutes <= 1 -> "menos de un minuto"
      minutes < 60 -> "$minutes minutos"
      else -> "${minutes / 60} h ${minutes % 60} min"
    }
  }

  const val NOTHING = "No dejé nada corriendo."

  private val voice = Regex("^(?:che |insto )?(?:que tengo puesto|que esta corriendo|que deje activo|que tengo corriendo|que deje corriendo|cuanto le falta al (?:timer|temporizador))$")

  /** «¿Qué tengo puesto?», «¿qué está corriendo?», «¿qué dejé activo?», «¿cuánto le falta al timer?»: whole phrase only. */
  fun parseVoice(text: String): Boolean = voice.matches(SettingsIndex.normalized(text))

  private fun clock(at: Long, zone: TimeZone): String = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { "%d:%02d".format(it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }
}
