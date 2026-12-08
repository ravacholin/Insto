package com.example.clock

import android.content.Context
import androidx.core.content.edit
import org.json.JSONArray
import org.json.JSONObject

/** Where Insto keeps its timers and its stopwatch (1.51.0): one private preferences file, JSON per value. */
internal class LocalClockStore(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

  fun timers(): List<LocalTimer> = runCatching {
    val array = JSONArray(prefs.getString(TIMERS, "[]"))
    List(array.length()) { i -> timer(array.getJSONObject(i)) }
  }.getOrDefault(emptyList())

  fun saveTimers(timers: List<LocalTimer>) {
    val array = JSONArray()
    timers.forEach { array.put(json(it)) }
    // Written at once: an alarm's receiver can be the process's last work.
    prefs.edit(commit = true) { putString(TIMERS, array.toString()) }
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

    internal fun json(t: LocalTimer): JSONObject = JSONObject().put("id", t.id).put("label", t.label).put("duration", t.durationMs)
      .put("state", t.state.name).put("endsAtElapsed", t.endsAtElapsed).put("endsAtWall", t.endsAtWall)
      .put("remaining", t.remainingMs).put("boot", t.boot)

    internal fun timer(o: JSONObject) = LocalTimer(o.getString("id"), o.optString("label"), o.getLong("duration"),
      LocalTimerState.valueOf(o.getString("state")), o.getLong("endsAtElapsed"), o.getLong("endsAtWall"),
      o.getLong("remaining"), o.getInt("boot"))
  }
}
