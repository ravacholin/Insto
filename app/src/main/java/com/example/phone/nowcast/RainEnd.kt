package com.example.phone.nowcast

import org.json.JSONObject

/**
 * Whether a rain is over (1.123.0). It begins as the notices say, with [NowcastRules.SPAN_WET] wet minutes of [NowcastRules.SPAN]; that it
 * no longer looks so is not that it stopped. [RainFollow] and [RainStop] read the same [Verdict], so they cannot say two things.
 *
 * It is over at once when the next [RainOutlook.WINDOW] is known and dry. With only the next [RainOutlook.DRY_MINUTES], and no other
 * rain in sight, when a second observation says so too ([NowcastData.repeated]), also without the date of the data. Loose drops,
 * a short pause or minutes without data leave it [Verdict.UNSURE]. Once it is over it stays so until it rains.
 *
 * [at] and [snapshot]: the first check that saw it dry. [home] and [episode]: where.
 */
data class RainEnd(val at: Long, val snapshot: Long?, val home: Boolean, val episode: Long?, val over: Boolean) {
  enum class Verdict { RAINING, UNSURE, OVER }
  /** [dry]: what this check alone sees. [kept]: for the next one. */
  class Step(val verdict: Verdict, val dry: Boolean, val kept: RainEnd?)

  fun json(): JSONObject = JSONObject().put("at", at).put("snapshot", snapshot).put("home", home).put("episode", episode).put("over", over)

  companion object {
    fun of(o: JSONObject) = RainEnd(o.getLong("at"), if (o.has("snapshot")) o.getLong("snapshot") else null, o.optBoolean("home"),
      if (o.has("episode")) o.getLong("episode") else null, o.optBoolean("over"))

    fun step(before: RainEnd?, raining: Boolean, slots: List<NowcastSlot>, now: Long, snapshot: Long?, home: Boolean, episode: Long?): Step {
      if (raining) return Step(Verdict.RAINING, dry = false, kept = null)
      val old = before?.takeIf { it.home == home && it.episode == episode && it.at <= now }
      val minutes = NowcastRules.minutes(slots, now)
      val window = (RainOutlook.WINDOW / NowcastRules.MINUTE).toInt()
      fun dry(span: Int) = minutes.take(span).all { it?.rate != null && !NowcastRules.wet(it) }
      val clear = dry(window)
      val dry = clear || dry(RainOutlook.DRY_MINUTES) && (RainOutlook.DRY_MINUTES until window).none { NowcastRules.begins(minutes, it) }
      if (old?.over == true) return Step(Verdict.OVER, dry, old)
      if (!dry) return Step(Verdict.UNSURE, dry = false, kept = null)
      val first = old?.takeIf { now - it.at <= NowcastRules.DOUBT_AGE } ?: RainEnd(now, snapshot, home, episode, over = false)
      val over = clear || first === old && !NowcastData.repeated(first.at, first.snapshot, now, snapshot)
      return Step(if (over) Verdict.OVER else Verdict.UNSURE, dry = true, kept = first.copy(over = over))
    }
  }
}
