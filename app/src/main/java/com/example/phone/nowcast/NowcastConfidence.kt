package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.HourlyRain
import kotlin.math.abs

/**
 * How much a rain that is announced can be counted on (1.118.0), in four words and never in percent: nobody has measured
 * one yet. It decides no notice: it is shown and recorded, to see later how often each level was right, and only the rule
 * «Fusión», in the shadow, looks at it. Rainbow may read the same radars as SINARAME: that both agree is not an
 * independent proof.
 */
enum class NowcastConfidence(val text: String) {
  HIGH("alta"), MEDIUM("media"), LOW("baja"), UNKNOWN("indeterminada");

  /**
   * In favour: [steady] (two checks with other data, 15 minutes apart at most), [radar], [warning] (the SMN's), [hourly]
   * (Open-Meteo's, which never raises the level by itself) and [around]. Against: [radarDry], [shifted] and [apart].
   * [unreadable]: too many gaps, or data too old to say anything.
   */
  data class Evidence(val steady: Boolean = false, val radar: Boolean = false, val warning: Boolean = false, val hourly: Boolean = false, val around: Boolean = false,
    val radarDry: Boolean = false, val shifted: Boolean = false, val apart: Boolean = false, val unreadable: Boolean = false) {
    val against get() = listOf(radarDry, shifted, apart).count { it }
  }

  /** [level], and who said something of the rain it is about, besides Rainbow, in the order they are named. */
  data class Trust(val level: NowcastConfidence, val also: List<Source> = emptyList())
  enum class Source(val text: String) { RADAR("radar ${SinarameRadar.NAME}"), SMN("SMN"), OPEN_METEO("Open-Meteo") }

  companion object {
    /** Fewer known minutes than this in the first hour: more than 20 % of gaps. */
    const val KNOWN_MINUTES = 48
    /** Older data gives no notice either (1.119.0): see [NowcastRules.stale]. */
    const val SNAPSHOT_AGE = 30 * MINUTE

    fun of(evidence: Evidence): NowcastConfidence = when {
      evidence.unreadable -> UNKNOWN
      evidence.steady && (evidence.radar || evidence.warning) && evidence.against == 0 -> HIGH
      (evidence.steady || evidence.radar || evidence.warning || evidence.around) && evidence.against <= 1 -> MEDIUM
      else -> LOW
    }

    /** What each source says of the rain of [input]; null without a rain ahead. [last]: the check before. */
    fun evidence(input: NowcastInput, last: NowcastState.Check?): Evidence? {
      val reading = input.reading ?: return null
      val place = input.place ?: return null
      val onset = reading.onset?.takeIf { !reading.raining } ?: return null
      val previous = last?.takeIf { it.home == null || it.home == place.home }
      // Without the date of both, it is not known that they are two: it is not said to be steady.
      val otherData = previous?.snapshot != null && input.snapshot != null && !NowcastData.repeated(previous.at, previous.snapshot, input.at, input.snapshot)
      val radar = input.radar?.takeIf { it.trusted }
      return Evidence(
        steady = otherData && NowcastRules.confirmed(previous, onset, place, input.at),
        radar = radar?.view == RadarNote.View.ARRIVAL && abs(radar.startAt - onset.at) <= NowcastRules.RADAR_DRIFT,
        warning = input.warning == true,
        hourly = (input.hourly.entries.firstOrNull { onset.at - it.key in 0 until 60 * MINUTE }?.value ?: 0) >= HourlyRain.RAIN_PERCENT,
        around = (input.around as? NowcastRules.Around.Points)?.let { it.count >= NowcastRules.AROUND_AGREE } == true,
        // The radar looks no farther than its own reach: a rain after it says nothing against.
        radarDry = radar?.view == RadarNote.View.DRY && onset.at - input.at <= RadarReading.START_MAX,
        shifted = NowcastRules.shifted(previous, onset, place, input.at, input.snapshot),
        apart = (input.around as? NowcastRules.Around.Points)?.let { it.count < NowcastRules.AROUND_AGREE } == true,
        unreadable = reading.known < KNOWN_MINUTES || NowcastRules.stale(input.snapshot, input.at))
    }

    fun of(input: NowcastInput, last: NowcastState.Check?): NowcastConfidence? = evidence(input, last)?.let(::of)

    /** Null without a rain ahead. A source with no data, or a radar whose data is not good, is not named. */
    fun trust(input: NowcastInput, last: NowcastState.Check?): Trust? = of(input, last)?.let { level ->
      Trust(level, listOfNotNull(Source.RADAR.takeIf { input.radar?.trusted == true && input.radar.view != RadarNote.View.NONE },
        Source.SMN.takeIf { input.warning == true }, Source.OPEN_METEO.takeIf { input.hourly.isNotEmpty() }))
    }
  }
}
