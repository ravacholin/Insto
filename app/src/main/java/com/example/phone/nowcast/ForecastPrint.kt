package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import kotlin.math.round
import org.json.JSONArray
import org.json.JSONObject

/**
 * What is kept of a forecast to tell whether the next one says the same of the minutes both have (1.119.0). The source
 * does not say that the forecast of a point comes from the data its snapshot names, and both are asked at once: this only
 * measures it. [hashes]: one for each [STEP] from [from], of the rates from there to [until]. [at]: the check it is of.
 */
data class ForecastPrint(val at: Long, val from: Long, val until: Long, val hashes: List<Int>) {
  /** Whether [slots] says the same; null when they share too little, or both only say that it stays dry, which proves nothing. */
  fun same(slots: List<NowcastSlot>): Boolean? {
    val start = maxOf(from, boundary(slots.minOfOrNull { it.beginMillis } ?: return null))
    if (until - start < COMMON) return null
    val rates = rates(slots, start, until)
    val equal = rates.foldRight(SEED, ::mixed) == hashes.getOrNull(((start - from) / STEP).toInt())
    return equal.takeUnless { equal && rates.all { it <= 0 } }
  }

  fun json(): JSONObject = JSONObject().put("at", at).put("from", from).put("until", until).put("hashes", JSONArray(hashes))

  companion object {
    const val STEP = 5 * MINUTE
    /** With fewer minutes in common nothing is compared. */
    const val COMMON = 60 * MINUTE
    private const val SEED = 17
    private fun mixed(rate: Int, rest: Int) = rest * 31 + rate
    private fun boundary(at: Long) = -Math.floorDiv(-at, STEP) * STEP

    /** In hundredths of mm/h; -1 where the forecast says nothing. */
    private fun rates(slots: List<NowcastSlot>, from: Long, until: Long) =
      NowcastRules.minutes(slots, from).take(((until - from) / MINUTE).toInt()).map { slot -> slot?.rate?.let { round(it * 100).toInt() } ?: -1 }

    fun of(slots: List<NowcastSlot>, at: Long): ForecastPrint? {
      if (slots.isEmpty()) return null
      val from = boundary(slots.minOf { it.beginMillis })
      val until = minOf(Math.floorDiv(slots.maxOf { it.endMillis }, MINUTE) * MINUTE, from + NowcastRules.REACH_MINUTES * MINUTE)
      if (until - from < COMMON) return null
      val every = (STEP / MINUTE).toInt()
      val suffixes = rates(slots, from, until).runningFoldRight(SEED, ::mixed).dropLast(1)
      return ForecastPrint(at, from, until, suffixes.filterIndexed { i, _ -> i % every == 0 })
    }

    private inline fun <T, R> List<T>.runningFoldRight(initial: R, operation: (T, R) -> R): List<R> =
      ArrayDeque<R>(size + 1).also { all -> all.add(initial); for (i in indices.reversed()) all.addFirst(operation(this[i], all.first())) }

    fun of(o: JSONObject): ForecastPrint = o.getJSONArray("hashes").let { all ->
      ForecastPrint(o.getLong("at"), o.getLong("from"), o.getLong("until"), (0 until all.length()).map(all::getInt)) }
  }
}
