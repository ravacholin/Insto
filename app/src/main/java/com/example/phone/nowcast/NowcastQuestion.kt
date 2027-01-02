package com.example.phone.nowcast

import kotlin.math.abs

/** What a question asked by hand can take from a forecast and from the last check (1.123.0), the pure part. */
object NowcastQuestion {
  /**
   * Whether [forecast] answers it now. An expired one does not, and Open-Meteo answers alone; but the notice that was tapped is answered with
   * its own, which then says that it is not current. Of data of unknown age, [RainOutlook.answer] says less.
   */
  fun answers(forecast: RainOutlook.Minutes, tapped: Boolean, now: Long): Boolean = tapped || !NowcastRules.stale(forecast.snapshot, now)

  /**
   * Whether «Actualizar» can bring something newer than [forecast] (1.124.0): Rainbow renews its data every ten minutes, and [lag]
   * later it can be read. Before that a request would be spent on the same minutes. Of unknown age, after a minute.
   */
  fun renewed(forecast: RainOutlook.Minutes, lag: Long, now: Long): Boolean = forecast.snapshot?.let { now >= it * 1_000 + NowcastRules.RENEWAL + lag }
    ?: (now - forecast.fetchedAt >= NowcastRules.MINUTE)

  /** How much the last check said to count on the rain of [forecast]: only if it is about the same place, the same rain and the same forecast. */
  fun trust(forecast: RainOutlook.Minutes, state: NowcastState, place: NowcastPlace, now: Long): NowcastConfidence.Trust? {
    val last = state.last ?: return null
    if (now - last.at !in 0..NowcastRules.CONFIRM_AGE || last.point.distanceTo(place.point) > NowcastRules.CONFIRM_KM || NowcastRules.stale(forecast.snapshot, now)) return null
    val onset = NowcastRules.read(forecast.slots, now)?.onset ?: return null
    if (last.onsetAt == null || abs(onset.at - last.onsetAt) > NowcastRules.CONFIRM_DRIFT) return null
    val same = forecast.fetchedAt == last.at || (last.snapshot == null || forecast.snapshot == null || last.snapshot == forecast.snapshot) &&
      state.print?.takeIf { it.at == last.at }?.same(forecast.slots) == true
    return last.trust.takeIf { same }
  }
}
