package com.example.clock

import java.text.Normalizer
import java.util.Locale

/**
 * The phone's clocks at one instant: [elapsed] (SystemClock.elapsedRealtime, immune to clock changes), [wall]
 * (System.currentTimeMillis) and the [boot] count. After a reboot the elapsed clock starts over, so a timer armed in an
 * earlier boot falls back to its wall-clock end.
 */
data class ClockNow(val elapsed: Long, val wall: Long, val boot: Int)

enum class LocalTimerState { RUNNING, PAUSED, RINGING }

/**
 * A timer owned by Insto (1.51.0). While [LocalTimerState.RUNNING] it ends at [endsAtElapsed] in boot [boot] (or
 * [endsAtWall] in another one); while paused, [remainingMs] is what is left; while ringing, [endsAtWall] is when it
 * ended.
 */
data class LocalTimer(
  val id: String,
  val label: String,
  val durationMs: Long,
  val state: LocalTimerState,
  val endsAtElapsed: Long,
  val endsAtWall: Long,
  val remainingMs: Long,
  val boot: Int,
) {
  fun remaining(now: ClockNow): Long = when (state) {
    LocalTimerState.PAUSED -> remainingMs
    LocalTimerState.RINGING -> 0L
    LocalTimerState.RUNNING -> (-overdue(now)).coerceAtLeast(0L)
  }

  /** How long ago a running timer ended (negative while it still runs). */
  fun overdue(now: ClockNow): Long =
    if (boot >= 0 && boot == now.boot) now.elapsed - endsAtElapsed else now.wall - endsAtWall

  /** The wall-clock end of a running timer, as the strip and the ruler draw it. */
  fun wallEnd(now: ClockNow): Long = now.wall + remaining(now)

  /** «pasta» in quotes or, without a label, «de 10 minutos». */
  val name: String get() = label.ifBlank { null }?.let { "«$it»" } ?: "de ${ClockSpeech.duration(durationMs)}"
}

/** Pure operations over the timers; [LocalClockController] persists them and arms Android. */
object LocalTimers {
  const val MAX_SECONDS = 24 * 60 * 60
  const val MAX_TIMERS = 20

  sealed interface Change {
    data class Done(val timers: List<LocalTimer>, val timer: LocalTimer) : Change
    data class Rejected(val message: String) : Change
  }

  sealed interface Selection {
    data class One(val timer: LocalTimer) : Selection
    data object None : Selection
    data class Many(val timers: List<LocalTimer>) : Selection
  }

  fun start(timers: List<LocalTimer>, id: String, seconds: Int, label: String, now: ClockNow): Change {
    if (seconds !in 1..MAX_SECONDS) return Change.Rejected("Puedo poner temporizadores de hasta 24 horas.")
    if (timers.size >= MAX_TIMERS) return Change.Rejected("Ya hay $MAX_TIMERS temporizadores. Cancelá alguno antes de poner otro.")
    val ms = seconds * 1000L
    val timer = LocalTimer(id, label.trim(), ms, LocalTimerState.RUNNING, now.elapsed + ms, now.wall + ms, ms, now.boot)
    return Change.Done(timers + timer, timer)
  }

  fun pause(timers: List<LocalTimer>, id: String, now: ClockNow): Change = update(timers, id) { t ->
    when (t.state) {
      LocalTimerState.PAUSED -> Change.Rejected("El temporizador ${t.name} ya está pausado.")
      LocalTimerState.RINGING -> Change.Rejected("El temporizador ${t.name} ya terminó.")
      LocalTimerState.RUNNING -> {
        val left = t.remaining(now)
        if (left <= 0L) Change.Rejected("El temporizador ${t.name} ya terminó.")
        else Change.Done(timers, t.copy(state = LocalTimerState.PAUSED, remainingMs = left))
      }
    }
  }

  fun resume(timers: List<LocalTimer>, id: String, now: ClockNow): Change = update(timers, id) { t ->
    when (t.state) {
      LocalTimerState.RUNNING -> Change.Rejected("El temporizador ${t.name} ya está corriendo.")
      LocalTimerState.RINGING -> Change.Rejected("El temporizador ${t.name} ya terminó.")
      LocalTimerState.PAUSED -> Change.Done(timers, running(t, t.remainingMs, now))
    }
  }

  /** Adds [ms] to what is left; a ringing timer starts again with [ms] («+1 min»). */
  fun add(timers: List<LocalTimer>, id: String, ms: Long, now: ClockNow): Change = update(timers, id) { t ->
    val left = t.remaining(now) + ms
    if (ms <= 0L || left > MAX_SECONDS * 1000L) Change.Rejected("Un temporizador puede durar hasta 24 horas.")
    else when (t.state) {
      LocalTimerState.PAUSED -> Change.Done(timers, t.copy(remainingMs = left, durationMs = t.durationMs + ms))
      LocalTimerState.RUNNING -> Change.Done(timers, running(t, left, now).copy(durationMs = t.durationMs + ms))
      LocalTimerState.RINGING -> Change.Done(timers, running(t, ms, now))
    }
  }

  fun ring(timers: List<LocalTimer>, id: String, now: ClockNow): Change = update(timers, id) { t ->
    // An exact alarm can arrive a hair early; a second is the same moment for a person.
    if (t.state != LocalTimerState.RUNNING || t.remaining(now) > RING_TOLERANCE) Change.Rejected("No vence todavía.")
    else Change.Done(timers, t.copy(state = LocalTimerState.RINGING, endsAtWall = now.wall))
  }

  /**
   * 1.54.0, «no, de 15» after «poné un timer de 10»: the timer [previousId] goes (running, paused or ringing) and
   * [newId] starts with [seconds] and [label]. With [previousId] gone or null, only the new one starts. Nothing changes
   * when the new one is rejected.
   */
  fun replace(timers: List<LocalTimer>, previousId: String?, newId: String, seconds: Int, label: String, now: ClockNow): Change =
    start(timers.filterNot { previousId != null && it.id == previousId }, newId, seconds, label, now)

  /** 1.54.0: whether starting the app has anything to repair: a timer running or ringing. */
  fun needsRearm(timers: List<LocalTimer>): Boolean =
    timers.any { it.state == LocalTimerState.RUNNING || it.state == LocalTimerState.RINGING }

  /** A timer that ended with the phone unable to ring is still rung up to this late; an older one is only told. */
  const val LATE_LIMIT = 15 * 60_000L

  /** A timer dropped without ringing, and when it ended by the wall clock. */
  data class Missed(val timer: LocalTimer, val endedAt: Long)

  /**
   * What [recover] decides: the [timers] that stay, the running ones to [arm] again, whether any [rings] now, and the
   * [missed] ones, which are no longer in [timers]: a second pass never tells them again.
   */
  data class Recovery(val timers: List<LocalTimer>, val arm: List<LocalTimer>, val rings: Boolean, val missed: List<Missed>)

  fun recover(timers: List<LocalTimer>, now: ClockNow): Recovery {
    val kept = ArrayList<LocalTimer>()
    val arm = ArrayList<LocalTimer>()
    val missed = ArrayList<Missed>()
    var rings = false
    for (timer in timers) {
      if (timer.state == LocalTimerState.PAUSED) { kept += timer; continue }
      if (timer.state == LocalTimerState.RUNNING && timer.remaining(now) > RING_TOLERANCE) { kept += timer; arm += timer; continue }
      // Ringing here is a ring the process lost: Android ended the service.
      val ringing = timer.state == LocalTimerState.RINGING
      val late = if (ringing) now.wall - timer.endsAtWall else timer.overdue(now)
      if (late > LATE_LIMIT) { missed += Missed(timer, now.wall - late); continue }
      rings = true
      kept += if (ringing) timer else timer.copy(state = LocalTimerState.RINGING, endsAtWall = now.wall)
    }
    return Recovery(kept, arm, rings, missed)
  }

  /**
   * 1.54.0: a running timer whose end has passed. Its alarm already went off (Android keeps the PendingIntent), or it
   * never did; either way it is not armed any more.
   */
  fun pastDue(timer: LocalTimer, now: ClockNow): Boolean =
    timer.state == LocalTimerState.RUNNING && timer.remaining(now) <= 0L

  fun cancel(timers: List<LocalTimer>, id: String): Change {
    val timer = timers.firstOrNull { it.id == id } ?: return Change.Rejected(GONE)
    return Change.Done(timers.filterNot { it.id == id }, timer)
  }

  /**
   * The timer a request names: by its id, by its label («el de la pasta»), or the only one there is. A ringing timer
   * wins when nothing is named, because «pará el timer» while it rings means that one.
   */
  fun select(timers: List<LocalTimer>, query: String = "", id: String = ""): Selection {
    if (id.isNotBlank()) return timers.firstOrNull { it.id == id }?.let { Selection.One(it) } ?: Selection.None
    if (timers.isEmpty()) return Selection.None
    val wanted = fold(query)
    if (wanted.isBlank()) {
      val ringing = timers.filter { it.state == LocalTimerState.RINGING }
      return when {
        timers.size == 1 -> Selection.One(timers.single())
        ringing.size == 1 -> Selection.One(ringing.single())
        else -> Selection.Many(timers)
      }
    }
    val exact = timers.filter { fold(it.label) == wanted }
    val partial = exact.ifEmpty {
      timers.filter { fold(it.label).let { label -> label.isNotBlank() && (wanted in label || label in wanted) } }
    }
    val byDuration = partial.ifEmpty { timers.filter { it.label.isBlank() && fold(ClockSpeech.duration(it.durationMs)) == wanted } }
    return when (byDuration.size) {
      0 -> Selection.None
      1 -> Selection.One(byDuration.single())
      else -> Selection.Many(byDuration)
    }
  }

  /** «el de la pasta» → «pasta»: lower case, no accents, no leading article or «de». */
  fun fold(text: String): String {
    val plain = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(marks, "")
      .replace(punctuation, " ").replace(spaces, " ").trim()
    return plain.replace(leading, "").trim()
  }

  private fun running(t: LocalTimer, left: Long, now: ClockNow) = t.copy(state = LocalTimerState.RUNNING,
    endsAtElapsed = now.elapsed + left, endsAtWall = now.wall + left, remainingMs = left, boot = now.boot)

  private inline fun update(timers: List<LocalTimer>, id: String, change: (LocalTimer) -> Change): Change {
    val timer = timers.firstOrNull { it.id == id } ?: return Change.Rejected(GONE)
    return when (val result = change(timer)) {
      is Change.Done -> Change.Done(timers.map { if (it.id == id) result.timer else it }, result.timer)
      is Change.Rejected -> result
    }
  }

  const val RING_TOLERANCE = 1_000L
  const val GONE = "Ese temporizador ya no está."
  private val marks = Regex("\\p{M}+")
  private val punctuation = Regex("[¿?¡!,.;:«»\"]")
  private val spaces = Regex("\\s+")
  private val leading = Regex("^(?:(?:el|la|los|las|un|una|del|de|para|llamado|que dice)\\s+)+")
}
