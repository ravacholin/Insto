package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.HourlyRain.Intensity
import com.example.phone.weather.WeatherPoint
import java.time.ZoneId
import org.json.JSONObject

/**
 * The rain the notice on screen goes with until it ends (1.120.0). It is looked at after [NowcastRules.decide], with what that
 * check was answered: it asks nobody, decides no notice and does not set the pace. One at a time.
 *
 * [id]: the notice. [at]: the last check that said something of this rain. [until]: when what was said then is too old to stay on
 * screen, and the rain is forgotten. [level]: what was falling then, and [top] the most since it last grew. [endAt]: when it was
 * going to stop. [stoppedAt] and [driedAt]: about when it did, and the first check that saw it. [wetAt]: the last check with rain.
 */
data class RainFollow(val id: Long, val home: Boolean, val point: WeatherPoint, val at: Long, val until: Long, val stage: Stage = Stage.EXPECTED,
  val level: Intensity? = null, val top: Intensity? = null, val endAt: Long? = null, val stoppedAt: Long? = null, val driedAt: Long? = null, val wetAt: Long = at) {
  /** [EXPECTED]: the notice as it was given, which [NowcastRules.decide] moves. [UNSURE]: it no longer looks like rain and is not known to be over (1.123.0). */
  enum class Stage { EXPECTED, RAINING, EASING, STOPPING, UNSURE, STOPPED }

  fun json(): JSONObject = JSONObject().put("id", id).put("home", home).put("lat", point.latitude).put("lon", point.longitude).put("at", at).put("until", until)
    .put("stage", stage.name).put("level", level?.name).put("top", top?.name).put("end", endAt).put("stopped", stoppedAt).put("dried", driedAt).put("wet", wetAt)

  /**
   * What one check answered. [ahead] and [after]: what the same forecast says of this rain and of what comes after it. [end]: whether it is
   * over, from what was kept [before] of it. [snapshot] and [same]: as in [NowcastData].
   */
  class Seen(val now: Long, val place: NowcastPlace, val reading: NowcastRules.Reading, val slots: List<NowcastSlot>, val doubts: RainOutlook.Doubts,
    val snapshot: Long? = null, val same: Boolean? = null, before: RainEnd? = null, episode: Long? = null) {
    val end = RainEnd.step(before, reading.raining, slots, now, snapshot, place.home, episode)
    /** When it may rain again, seen in less than [RainOutlook.WINDOW]. */
    val back get() = after(now) as? RainOutlook.After.Pause
    val ahead = RainOutlook.read(slots, now)
    fun after(from: Long) = RainOutlook.after(slots, from, now, doubts)
  }

  /** [says]: what the notice on screen must say now; null when this check leaves it as it is. [left]: the notice of a place that was left. */
  class Step(val follow: RainFollow?, val says: Says? = null, val left: Long? = null)
  /** [end]: null when it is not known. */
  data class Says(val stage: Stage, val level: Intensity, val end: RainOutlook.End, val after: RainOutlook.After?, val until: Long)

  companion object {
    /** What is on screen leaves it this long after the last answer. */
    const val LIFE = 30 * MINUTE
    /** «Por parar»: the end is this near. */
    const val NEAR_END = 20 * MINUTE

    fun of(o: JSONObject): RainFollow? {
      fun time(key: String) = if (o.has(key)) o.getLong(key) else null
      fun level(key: String) = Intensity.entries.firstOrNull { it.name == o.optString(key) }
      return RainFollow(o.getLong("id"), o.getBoolean("home"), WeatherPoint(o.getDouble("lat"), o.getDouble("lon")), o.getLong("at"), o.getLong("until"),
        Stage.entries.firstOrNull { it.name == o.optString("stage") } ?: return null, level("level"), level("top"), time("end"), time("stopped"), time("dried"),
        // Up to 1.122.0, without drops in between, it was the last check.
        time("wet") ?: o.getLong("at"))
    }

    /** The phone is in another place. The habitual locality, when the phone's position is not known, does not say so. */
    private fun RainFollow.far(place: NowcastPlace) = point.distanceTo(place.point) > NowcastRules.SAME_PLACE_KM
    /** What a check at [place] does to a rain of another place, also when Rainbow did not answer. */
    fun moved(before: RainFollow?, place: NowcastPlace): Step = Step(before?.takeUnless { it.far(place) && it.home == place.home }, left = before?.takeIf { it.far(place) && it.home == place.home }?.id)

    /** [before]: what was kept. [decision]: the one of this same check, already taken. */
    fun step(before: NowcastState, decision: NowcastRules.Decision, seen: Seen): Step {
      val moved = moved(before.follow?.takeIf { seen.now < it.until }, seen.place)
      val kept = moved.follow
      val started = begun(before, decision, kept, seen)
      // The phone's position failed and the check was made for the habitual locality, which is far: nothing new is known.
      if (started == null || started.far(seen.place)) return Step(started, left = moved.left)
      // Data this old does not say what is falling now: what is on screen leaves when its time comes.
      if (seen.doubts.stale) return Step(started, left = moved.left)
      val (next, says) = started.next(decision.state, seen)
      val given = decision.given || decision.kept?.loud == true
      return Step(next, says.takeUnless { given || waits(decision.state, seen.now) }, moved.left)
    }

    /** A notice of another rain ends the one before; «Se larga fuerte» and «Viene más fuerte» are the same rain with another notice. */
    private fun begun(before: NowcastState, decision: NowcastRules.Decision, kept: RainFollow?, seen: Seen): RainFollow? {
      fun new(id: Long) = RainFollow(id, seen.place.home, seen.place.point, seen.now, seen.now + LIFE)
      decision.notice?.let { return if (it.reason == NowcastLog.Reason.ALONE) kept else new(it.id) }
      decision.late?.let { return new(it.id) }
      decision.heavier?.let { return kept?.copy(id = it.id) ?: new(it.id) }
      if (kept != null && kept.stage != Stage.STOPPED) return kept
      // A notice given before 1.120.0, or by the radar alone: from when Rainbow sees its rain.
      val given = before.warned(seen.place.home)?.takeIf { it.alive(seen.now) && !it.retracted && it.id != kept?.id } ?: return kept
      val same = seen.reading.onset?.let { kotlin.math.abs(it.at - given.shownAt) <= NowcastRules.MOVED } == true
      return if (same && decision.retract != given.id && NowcastRules.here(given, seen.place) == true) new(given.id).copy(point = given.point ?: seen.place.point) else kept
    }

    /** A notice of heavy rain that has not come yet stays as it is. */
    fun waits(state: NowcastState, now: Long) = listOfNotNull(state.fall.heavy, state.homeFall.heavy).any { it.live && !it.retracted && now < it.shownAt }

    /** Until when «parece que está parando» can be said of a rain last seen at [wetAt]; null when more rain would be another. */
    fun unsure(wetAt: Long, now: Long): Long? = minOf(now + LIFE, wetAt + NowcastRules.SAME_RAIN).takeIf { it > now }

    /** The notice [id] while its rain has not come. */
    private fun NowcastState.ahead(id: Long, now: Long) =
      listOfNotNull(warned, homeWarned, fall.heavy, homeFall.heavy).firstOrNull { it.id == id && it.alive(now) && !it.retracted }

    private fun RainFollow.next(state: NowcastState, seen: Seen): Pair<RainFollow?, Says?> {
      val now = seen.now
      if (!seen.reading.raining) {
        if (stage == Stage.EXPECTED) return state.ahead(id, now)?.let { copy(at = now, until = it.shownAt + NowcastRules.NOTICE_LIFE) } to null
        if (seen.end.verdict != RainEnd.Verdict.OVER || !seen.end.dry) {
          // Loose drops once it was said to be over: what is on screen stays until its time.
          if (stage == Stage.STOPPED) return this to null
          val until = unsure(wetAt, now) ?: return null to null
          return copy(at = now, until = until, stage = Stage.UNSURE) to Says(Stage.UNSURE, Intensity.LIGHT, RainOutlook.End.Unknown, seen.back, until)
        }
        val stopped = stoppedAt ?: endAt?.takeIf { it in wetAt..now } ?: now
        val dried = driedAt ?: now
        val after = seen.after(stopped)
        val until = minOf(dried + LIFE, (after as? RainOutlook.After.Dry)?.until ?: Long.MAX_VALUE)
        if (until <= now) return null to null
        return copy(at = now, until = until, stage = Stage.STOPPED, endAt = null, stoppedAt = stopped, driedAt = dried) to
          Says(Stage.STOPPED, level ?: Intensity.LIGHT, RainOutlook.End.Unknown, after, until)
      }
      val rain = seen.ahead as? RainOutlook.Ahead.Rain
      val falling = NowcastRules.level(seen.reading.falling)
      val most = if (level == null || top == null || falling > level) falling else top
      val end = rain?.end ?: RainOutlook.End.Unknown
      val at = (end as? RainOutlook.End.At)?.at
      val next = copy(at = now, wetAt = now, until = now + LIFE, level = falling, top = most, endAt = at, stoppedAt = null, driedAt = null, stage = when {
        at != null && at - now <= NEAR_END -> Stage.STOPPING
        falling < most && rain != null && NowcastRules.level(rain.peak) <= falling -> Stage.EASING
        else -> Stage.RAINING
      })
      return next to Says(next.stage, falling, end, at?.let(seen::after), next.until)
    }
  }
}

/** The words of each stage. Hours and never how long: the notice stays on screen. Rainbow is asked every ten minutes, so nothing has «just» begun or ended. */
object RainFollowText {
  fun title(says: RainFollow.Says, zone: ZoneId): String {
    val end = when (val end = says.end) {
      is RainOutlook.End.At -> ", hasta ${NowcastText.near(end.at, zone)}"
      is RainOutlook.End.After -> ", al menos hasta ${NowcastText.least(end.at, zone)}"
      RainOutlook.End.Unknown -> ""
    }
    return when (says.stage) {
      RainFollow.Stage.EASING -> "La lluvia afloja$end"
      RainFollow.Stage.STOPPING -> "Por parar${end.replace("hasta ", "")}"
      RainFollow.Stage.UNSURE -> UNSURE
      RainFollow.Stage.STOPPED -> "Ya no llueve"
      else -> "Llueve$end"
    }
  }

  const val UNSURE = "Parece que está parando"
  /** [back]: when it is seen to rain again. */
  fun unsure(back: RainOutlook.After?, zone: ZoneId) = if (back is RainOutlook.After.Pause) "Puede volver ${NowcastText.near(back.back, zone)}" else "Todavía puede lloviznar"

  /** [home]: as in [NowcastText.detail]. */
  fun detail(says: RainFollow.Says, at: Long, home: String?, zone: ZoneId): String {
    if (says.stage == RainFollow.Stage.UNSURE) return listOfNotNull(unsure(says.after, zone), home?.let { "en $it, tu localidad habitual" }).joinToString(" · ")
    val after = says.after?.let { after(it, zone) }
    return listOfNotNull(if (says.stage != RainFollow.Stage.STOPPED) says.level.word.replaceFirstChar(Char::uppercase)
      else after?.replaceFirstChar(Char::uppercase) ?: none(at, zone),
      after?.takeIf { says.stage != RainFollow.Stage.STOPPED }?.let { "luego $it" }, home?.let { "en $it, tu localidad habitual" }).joinToString(" · ")
  }

  /** It is dry and what comes after is not known. */
  fun none(at: Long, zone: ZoneId) = "Sin lluvia en los datos de ${NowcastText.near(at, zone).removePrefix("cerca de ")}"

  fun after(after: RainOutlook.After, zone: ZoneId): String = when (after) {
    is RainOutlook.After.Dry -> if (after.least) "seco al menos hasta ${NowcastText.least(after.until, zone)}" else "seco hasta ${NowcastText.near(after.until, zone)}"
    is RainOutlook.After.Pause -> "vuelve ${NowcastText.near(after.back, zone)}"
  }
}
