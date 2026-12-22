package com.example.clock

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.phone.SwallowedFailures
import org.json.JSONArray
import org.json.JSONObject

/** Where Insto keeps its timers and its stopwatch (1.51.0): one private preferences file, JSON per value. */
internal class LocalClockStore(private val prefs: SharedPreferences) {
  constructor(context: Context) : this(context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE))

  /** The readable timers: a damaged record is left out by itself, never with the healthy ones. */
  fun timers(): List<LocalTimer> {
    val raw = rawTimers() ?: return emptyList()
    val read = decode(raw)
    read.error?.let { noteOnce(raw, it) }
    return read.timers
  }

  fun saveTimers(timers: List<LocalTimer>) {
    val array = JSONArray()
    timers.forEach { array.put(json(it)) }
    val previous = rawTimers()
    // Written at once: an alarm's receiver can be the process's last work.
    prefs.edit(commit = true) {
      // What cannot be read at all is set aside in the same write that replaces it.
      if (previous != null && decode(previous).unreadable) putString(TIMERS_DAMAGED, previous)
      putString(TIMERS, array.toString())
    }
  }

  private fun rawTimers(): String? =
    try { prefs.getString(TIMERS, null) } catch (_: ClassCastException) { prefs.all[TIMERS]?.toString() }

  /** One note per damaged value, also across processes: the list is read many times before it is saved again. */
  private fun noteOnce(raw: String, error: Throwable) = synchronized(noteLock) {
    val mark = raw.hashCode()
    if (prefs.contains(TIMERS_NOTED) && prefs.getInt(TIMERS_NOTED, 0) == mark) return@synchronized
    prefs.edit { putInt(TIMERS_NOTED, mark) }
    // Only the exception's class is kept there: never a label nor the record.
    SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
  }

  fun stopwatch(): LocalStopwatch = runCatching {
    val o = JSONObject(prefs.getString(STOPWATCH, null) ?: return LocalStopwatch())
    LocalStopwatch(o.getBoolean("running"), o.getLong("accumulated"), o.getLong("startedElapsed"), o.getLong("startedWall"), o.getInt("boot"))
  }.getOrDefault(LocalStopwatch())

  fun saveStopwatch(stopwatch: LocalStopwatch) {
    prefs.edit(commit = true) {
      putString(STOPWATCH, JSONObject().put("running", stopwatch.running).put("accumulated", stopwatch.accumulatedMs)
        .put("startedElapsed", stopwatch.startedElapsed).put("startedWall", stopwatch.startedWall).put("boot", stopwatch.boot)
        .toString())
    }
  }

  companion object {
    const val FILE = "insto_local_clock"
    private const val TIMERS = "timers"
    private const val STOPWATCH = "stopwatch"
    internal const val TIMERS_DAMAGED = "timers_damaged"
    private const val TIMERS_NOTED = "timers_noted"
    private val noteLock = Any()

    /** [error]: the first failure, if any record was left out; [unreadable]: not even the list could be read. */
    private class Read(val timers: List<LocalTimer>, val error: Throwable?, val unreadable: Boolean)

    private fun decode(raw: String): Read {
      val array = runCatching { JSONArray(raw) }.getOrElse { return Read(emptyList(), it, unreadable = true) }
      val records = List(array.length()) { i -> runCatching { timer(array.getJSONObject(i)) } }
      return Read(records.mapNotNull { it.getOrNull() }, records.firstNotNullOfOrNull { it.exceptionOrNull() }, unreadable = false)
    }

    internal fun json(t: LocalTimer): JSONObject = JSONObject().put("id", t.id).put("label", t.label).put("duration", t.durationMs)
      .put("state", t.state.name).put("endsAtElapsed", t.endsAtElapsed).put("endsAtWall", t.endsAtWall)
      .put("remaining", t.remainingMs).put("boot", t.boot)

    internal fun timer(o: JSONObject) = LocalTimer(o.getString("id"), o.optString("label"), o.getLong("duration"),
      LocalTimerState.valueOf(o.getString("state")), o.getLong("endsAtElapsed"), o.getLong("endsAtWall"),
      o.getLong("remaining"), o.getInt("boot"))
  }
}
