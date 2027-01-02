package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE

/**
 * Whether two checks are one observation or two (1.123.0): the only criterion to confirm a rain, take a notice back, see it end or grow,
 * and say how much it can be counted on, in the real checks and in the shadow.
 *
 * With the date of both data, it alone says it. The same data is one observation even if its content changed: the source says
 * nothing new came in, and both are asked at once, so what changed may be a renewal half done. Its words are shown, and they
 * confirm nothing. Other data with the same content is another observation, because a forecast can be steady.
 *
 * Without one of the dates, each check counts, except one made right after another that says the same: that the content is the same
 * is not enough to call it repeated.
 */
object NowcastData {
  /** Half of [NowcastRules.RENEWAL], and less than what there is between two alarms: a check of the usual pace is never held back by it. */
  const val SOON = 5 * MINUTE

  /** How far ahead of the phone's clock a date may be and still be believed (1.126.0). */
  const val CLOCK_DRIFT = 2 * MINUTE

  /** [snapshot], in epoch seconds, when it can be the date of data read at [at]. One that is still to come says nothing of how old the data is (1.126.0). */
  fun known(snapshot: Long?, at: Long): Long? = snapshot?.takeIf { it > 0 && it <= (at + CLOCK_DRIFT) / 1_000 }

  /** Whether two checks are, beyond doubt, of different data (1.126.0): what it takes for one to confirm the other. */
  fun distinct(before: Long?, snapshot: Long?): Boolean = before != null && snapshot != null && before != snapshot

  /** [same]: whether the two forecasts say the same of the minutes they share ([ForecastPrint.same]); null when it is not known. */
  fun repeated(beforeAt: Long, before: Long?, at: Long, snapshot: Long?, same: Boolean? = null): Boolean =
    if (before != null && snapshot != null) before == snapshot else same == true && at - beforeAt in 0 until SOON
}
