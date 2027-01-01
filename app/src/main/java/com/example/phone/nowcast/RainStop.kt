package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.HourlyRain.Intensity
import com.example.phone.weather.WeatherPoint
import java.time.ZoneId
import kotlin.math.abs
import org.json.JSONObject

/**
 * «Avisar cuando esté por parar» (1.120.0): what is kept of the rain that falls to say once that it is about to stop, whether or
 * not it had a notice. Like [RainFollow], it works with what a check was already answered.
 *
 * [at]: the last check that said something of it. [wetAt] and [wets]: the last one that marked rain, and how many observations
 * ([NowcastData]) did before it was over. [enough]: two did, or one marked more than light rain. [endAt] and [snapshot]: where the last one with rain put its
 * end, and its data. [agreed]: other data had put it about there. [driedAt]: the first check that saw it dry. [given]: it was
 * already said, whatever became of its notice.
 */
data class RainStop(val home: Boolean, val point: WeatherPoint, val at: Long, val wetAt: Long, val wets: Int = 0, val enough: Boolean = false, val endAt: Long? = null,
  val snapshot: Long? = null, val agreed: Boolean = false, val driedAt: Long? = null, val given: Given? = null) {
  /** [until]: when its notice leaves the screen. */
  data class Given(val id: Long, val until: Long)
  /** Until then, more rain is this same one, and the notice can be tapped. */
  fun lasts(now: Long) = at <= now && (now - wetAt < NowcastRules.SAME_RAIN || given != null && now < given.until)

  fun json(): JSONObject = JSONObject().put("home", home).put("lat", point.latitude).put("lon", point.longitude).put("at", at).put("wetAt", wetAt).put("wets", wets)
    .put("enough", enough).put("end", endAt).put("snapshot", snapshot).put("agreed", agreed).put("dried", driedAt).put("given", given?.id).put("until", given?.until)

  /** [fires]: say it now, with a sound. Without it, [says] is what its notice says now if it is still on screen. [left]: the phone went somewhere else. */
  class Step(val stop: RainStop?, val says: Says? = null, val fires: Boolean = false, val left: Boolean = false)
  /** [unsure]: it no longer looks like rain, and is not known to be over ([RainEnd]). */
  data class Says(val raining: Boolean, val end: RainOutlook.End, val after: RainOutlook.After?, val level: Intensity, val until: Long, val unsure: Boolean = false)

  companion object {
    fun of(o: JSONObject): RainStop {
      fun time(key: String) = if (o.has(key)) o.getLong(key) else null
      return RainStop(o.getBoolean("home"), WeatherPoint(o.getDouble("lat"), o.getDouble("lon")), o.getLong("at"), o.getLong("wetAt"), o.optInt("wets"), o.optBoolean("enough"),
        time("end"), time("snapshot"), o.optBoolean("agreed"), time("dried"), time("given")?.let { Given(it, o.optLong("until")) })
    }

    private fun RainStop.far(place: NowcastPlace) = point.distanceTo(place.point) > NowcastRules.SAME_PLACE_KM
    /** As in [RainFollow.moved]. */
    fun moved(before: RainStop?, place: NowcastPlace) = (before != null && before.far(place) && before.home == place.home).let { left -> Step(before.takeUnless { left }, left = left) }

    /** [on]: the switch. [taken]: another notice sounds in this same check, and this one would come too late after it. */
    fun step(before: RainStop?, seen: RainFollow.Seen, on: Boolean, taken: Boolean): Step {
      val now = seen.now
      val moved = moved(before?.takeIf { it.lasts(now) }, seen.place)
      val kept = moved.stop
      if (seen.doubts.stale || kept?.far(seen.place) == true) return moved
      if (kept != null && !seen.reading.raining && (seen.end.verdict != RainEnd.Verdict.OVER || !seen.end.dry)) return kept.unsure(seen, moved.left)
      val next = (if (seen.reading.raining) wet(kept?.takeIf { now - it.wetAt < NowcastRules.SAME_RAIN }, seen) else kept?.dry(seen)) ?: return Step(null, left = moved.left)
      val end = if (seen.reading.raining) (seen.ahead as? RainOutlook.Ahead.Rain)?.end ?: RainOutlook.End.Unknown else RainOutlook.End.At(next.endAt!!)
      val after = (end as? RainOutlook.End.At)?.let { seen.after(maxOf(it.at, now)) }
      val near = if (next.driedAt != null) now - next.driedAt <= RainFollow.NEAR_END else next.endAt != null && next.endAt - now <= RainFollow.NEAR_END
      val fires = on && !taken && next.given == null && next.enough && next.agreed && near && after is RainOutlook.After.Dry
      // What is said of a rain that stopped is not renewed: half an hour after its end it is over.
      val until = minOf((next.endAt?.let { if (next.driedAt == null) maxOf(it, now) else it } ?: now) + RainFollow.LIFE, (after as? RainOutlook.After.Dry)?.until ?: Long.MAX_VALUE)
      val says = Says(seen.reading.raining, end, after, NowcastRules.level(seen.reading.falling), until).takeIf { (fires || next.given != null) && until > now }
      val given = if (fires) Given(now, until) else next.given?.let { if (says == null) it else it.copy(until = until) }
      return Step(next.copy(given = given), says, fires && says != null, moved.left)
    }

    /** Nothing sounds: only the words of its notice change. What was said to be over stays so, as in [RainFollow]. */
    private fun RainStop.unsure(seen: RainFollow.Seen, left: Boolean): Step {
      if (driedAt != null) return Step(this, left = left)
      val until = given?.let { RainFollow.unsure(wetAt, seen.now) }
      return Step(copy(at = seen.now, given = given?.copy(until = until ?: given.until)),
        until?.let { Says(false, RainOutlook.End.Unknown, seen.back, Intensity.LIGHT, it, unsure = true) }, left = left)
    }

    /** This check says nothing that the last one with rain had not said. */
    private fun RainStop.repeated(seen: RainFollow.Seen) = NowcastData.repeated(at, snapshot, seen.now, seen.snapshot, seen.same)

    private fun wet(kept: RainStop?, seen: RainFollow.Seen): RainStop {
      val repeated = kept?.repeated(seen) == true
      val wets = if (kept != null && kept.driedAt == null) kept.wets + (if (repeated) 0 else 1) else 1
      val end = ((seen.ahead as? RainOutlook.Ahead.Rain)?.end as? RainOutlook.End.At)?.at
      val agreed = end != null && kept?.endAt != null && kept.driedAt == null && abs(kept.endAt - end) <= NowcastRules.CONFIRM_DRIFT && (!repeated || kept.agreed)
      return RainStop(seen.place.home, kept?.point ?: seen.place.point, seen.now, seen.now, wets,
        kept?.enough == true || wets >= 2 || NowcastRules.level(seen.reading.falling) > Intensity.LIGHT, end, seen.snapshot, agreed, null, kept?.given)
    }

    private fun RainStop.dry(seen: RainFollow.Seen) = seen.now.let { now ->
      if (driedAt != null) copy(at = now, agreed = agreed || !repeated(seen))
      else copy(at = now, wets = 0, endAt = endAt?.takeIf { it in wetAt..now } ?: now, agreed = agreed || !repeated(seen), driedAt = now) }
  }
}

/** The words of «Avisar cuando esté por parar», when it goes out and when its rain changes. */
object RainStopText {
  fun title(says: RainStop.Says, now: Long, zone: ZoneId): String = when {
    says.unsure -> RainFollowText.UNSURE
    !says.raining -> "Ya no llueve"
    says.end is RainOutlook.End.At && says.end.at - now <= RainFollow.NEAR_END -> "Para ${NowcastText.near(says.end.at, zone)}"
    says.end is RainOutlook.End.At -> "Sigue lloviendo, hasta ${NowcastText.near(says.end.at, zone)}"
    says.end is RainOutlook.End.After -> "Sigue lloviendo, al menos hasta ${NowcastText.least(says.end.at, zone)}"
    else -> "Sigue lloviendo"
  }
  fun detail(says: RainStop.Says, now: Long, home: String?, zone: ZoneId): String = listOfNotNull(
    if (says.unsure) RainFollowText.unsure(says.after, zone) else says.after?.let { RainFollowText.after(it, zone).replaceFirstChar(Char::uppercase) } ?: if (says.raining) says.level.word.replaceFirstChar(Char::uppercase) else RainFollowText.none(now, zone),
    home?.let { "en $it, tu localidad habitual" }).joinToString(" · ")
}

/**
 * How one of those notices turned out (1.120.0), by what Rainbow marked later and nothing else: it is no hit, no miss and no
 * omission of [NowcastLog]. [endAt] and [until]: when it said the rain would stop and until when it would be dry. [seenAt]: the
 * last check about there. [dryAt]: the first one without rain. [againAt]: the first one with rain again before [until]. [broken]: for a long while nobody
 * looked, or the phone went somewhere else.
 */
data class RainStopRecord(val id: Long, val home: Boolean, val episode: Long?, val endAt: Long, val until: Long, val delivery: NowcastLog.Delivery, val seenAt: Long = id,
  val dryAt: Long? = null, val againAt: Long? = null, val broken: Boolean = false) {
  /** [raining]: null while it is not known whether it is over ([RainEnd]): it was looked at, and it is neither dry nor rain again. */
  fun checked(at: Long, home: Boolean, episode: Long?, raining: Boolean?): RainStopRecord = when {
    broken || home != this.home || seenAt >= until || at <= seenAt -> this
    episode != this.episode || at - seenAt > HOLE -> copy(broken = true)
    raining == null -> copy(seenAt = at)
    raining -> copy(seenAt = at, againAt = againAt ?: at.takeIf { dryAt != null && it < until - MARGIN })
    else -> copy(seenAt = at, dryAt = dryAt ?: at)
  }
  val stopped: Boolean get() = dryAt != null && dryAt <= endAt + LATE
  /** Null while it is not known. */
  val kept: Boolean? get() = when {
    broken -> null
    againAt != null || !stopped && seenAt >= endAt + LATE -> false
    stopped && seenAt >= until - MARGIN -> true
    else -> null
  }

  fun json(): JSONObject = JSONObject().put("id", id).put("home", home).put("episode", episode).put("end", endAt).put("until", until).put("delivery", delivery.name).put("seen", seenAt)
    .put("dry", dryAt).put("again", againAt).put("broken", broken)

  companion object {
    /** The checks are every 10 or 20 minutes: a dry one this long after the end still agrees with it. */
    const val LATE = 25 * MINUTE
    /** The next rain may come a little sooner than it was said. */
    const val MARGIN = 10 * MINUTE
    const val HOLE = 45 * MINUTE
    const val MAX = 60

    fun of(o: JSONObject): RainStopRecord {
      fun time(key: String) = if (o.has(key)) o.getLong(key) else null
      return RainStopRecord(o.getLong("id"), o.optBoolean("home"), time("episode"), o.getLong("end"), o.getLong("until"),
        NowcastLog.Delivery.entries.firstOrNull { it.name == o.optString("delivery") } ?: NowcastLog.Delivery.PENDING, o.optLong("seen"), time("dry"), time("again"), o.optBoolean("broken"))
    }

    /** One line; null when there is none. */
    fun summary(all: List<RainStopRecord>): String? {
      if (all.isEmpty()) return null
      val known = all.filter { it.kept != null }
      val again = known.count { it.againAt != null }
      val on = known.count { !it.stopped }
      val drift = known.mapNotNull { it.dryAt?.let { dry -> abs(dry - it.endAt) / MINUTE } }.sorted()
      return listOfNotNull("Avisos de que para la lluvia: ${all.size}", if (known.isEmpty()) "todavía sin resultado" else "se cumplieron ${known.count { it.kept == true }} de ${known.size}",
        on.takeIf { it > 0 }?.let { "siguió lloviendo en $it" }, again.takeIf { it > 0 }?.let { "volvió a llover antes de lo dicho en $it" },
        drift.takeIf { it.isNotEmpty() }?.let { "primera consulta seca a ${it[it.size / 2]} min de la hora prevista" }).joinToString(" · ") + ". Según Rainbow, no según vos: no cuenta en los aciertos."
    }
  }
}
