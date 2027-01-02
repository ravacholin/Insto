package com.example.phone.nowcast

import com.example.phone.InfoAnswer
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.FallbackWeather
import com.example.phone.weather.HourlyAsk
import com.example.phone.weather.HourlyRain
import com.example.phone.weather.OpenMeteoDay
import com.example.phone.weather.PlaceClock
import com.example.phone.weather.SmnWeatherText
import java.math.BigDecimal
import java.math.RoundingMode
import kotlin.math.round

/**
 * «¿Cuándo llueve?» and «¿Cuándo para?» (1.111.0), the pure part: Rainbow's next four hours minute by minute, and
 * Open-Meteo for what comes after. The start is read as the notice reads it. Everything is approximate and says so, less
 * precisely the farther it is; a missing datum is never zero nor «it will not rain».
 */
object RainOutlook {
  /** Dry time that ends the rain. */
  const val DRY_MINUTES = 15
  private const val HOUR = 60 * MINUTE
  private const val NBSP = InfoAnswer.NBSP
  private val TRACE = BigDecimal("0.1")

  /** Open-Meteo alone, as before 1.111.0, and the next days when nothing is probable in its hours. */
  fun answer(stop: Boolean, weather: FallbackWeather, days: List<OpenMeteoDay>?, place: String, now: Long, sight: RainSight? = null): InfoAnswer {
    val answer = HourlyRain.answer(if (stop) HourlyAsk.Stop else HourlyAsk.Start, weather, place, now).let { answer ->
      if (days.isNullOrEmpty() || !needsDays(null, weather, now)) answer
      else later(weather, days, now).let { later -> answer.copy(spoken = "${answer.spoken} ${later.text}", rows = answer.rows + InfoAnswer.Row("Después", later.row)) }
    }
    val radar = sight?.let { byRadar(stop, it, place, now, PlaceClock(weather.utcOffsetSeconds)) } ?: return answer
    // The rain it sees coming is sooner and surer than an hourly chance; that it sees none is only added, because after its reach it knows nothing.
    return if (sight.arrival != null) radar.copy(spoken = "${radar.spoken} ${answer.spoken}", rows = radar.rows + answer.rows, source = listOfNotNull(radar.source, answer.source).joinToString(" · "))
      else answer.copy(spoken = "${radar.spoken} ${answer.spoken}", rows = radar.rows + answer.rows, source = listOfNotNull(answer.source, radar.source).joinToString(" · "))
  }

  /** The radar alone (1.126.0): a start, or until when it sees none. Never how much nor for how long. Null when it cannot be trusted with either. */
  fun byRadar(stop: Boolean, sight: RainSight, place: String, now: Long, clock: PlaceClock = PlaceClock(null)): InfoAnswer? {
    val label = if (stop) "¿Cuándo para?" else "¿Cuándo llueve?"
    val rows = listOf(InfoAnswer.Row("Radar", sight.text))
    val source = "radar ${SinarameRadar.NAME}"
    return if (sight.arrival != null) InfoAnswer(InfoAnswer.Kind.RAIN, label, short(sight.arrival, now, clock), "en $place, según el radar", rows, source,
      "Según el radar, la lluvia llegaría ${moment(sight.arrival, now, clock)}. El radar no dice con qué intensidad ni cuánto dura.", weatherCondition = InfoAnswer.WeatherCondition.RAIN)
    else if (sight.dryUntil != null) InfoAnswer(InfoAnswer.Kind.RAIN, label, null, "en $place, según el radar", rows, source,
      "El radar no ve lluvia en camino hasta ${exact(sight.dryUntil, clock)}. Más allá no alcanza a ver.")
    else null
  }
  /** Never later than [at]. */
  private fun exact(at: Long, clock: PlaceClock) = clock.midnight(at).let { it + Math.floorDiv(at - it, 5 * MINUTE) * 5 * MINUTE }.let { "${the(clock.hour(it))} ${clock.time(it)}" }

  /** What a radar that can be trusted says against Rainbow, within what it can see (1.126.0). Null when it says nothing, or the same. */
  private fun against(ahead: Ahead, minutes: Minutes, now: Long, clock: PlaceClock): String? {
    val arrival = minutes.arrival?.takeIf { it > now }
    return when {
      ahead is Ahead.Dry && arrival != null && arrival < ahead.until -> "El radar, en cambio, ve llegar lluvia ${moment(arrival, now, clock)}."
      ahead !is Ahead.Rain || ahead.raining -> null
      minutes.dryUntil != null && ahead.start <= minutes.dryUntil -> "El radar, en cambio, no ve lluvia hasta ${exact(minutes.dryUntil, clock)}."
      arrival != null && ahead.start - arrival > NowcastRules.RADAR_DRIFT -> "El radar, en cambio, la ve llegar antes: ${moment(arrival, now, clock)}."
      else -> null
    }
  }

  /** What was read for one question. [radar] and [record] are the optional rows, already written. */
  data class Minutes(val slots: List<NowcastSlot>, val fetchedAt: Long, val radar: String? = null, val record: String? = null, val trust: NowcastConfidence.Trust? = null,
    /** The data it was made with, when it is known, and what a radar that can be trusted sees coming (1.120.0). */
    val snapshot: Long? = null, val arrival: Long? = null,
    /** Until when that radar sees no rain (1.126.0); null when it does not say so. */
    val dryUntil: Long? = null)

  sealed interface End {
    data class At(val at: Long) : End
    /** Still raining where the data ends. */
    data class After(val at: Long) : End
    /** Minutes are missing on the way. */
    data object Unknown : End
  }

  sealed interface Ahead {
    /**
     * [millimetres]: until the end or as far as the data goes; null when minutes are missing. [peakAt]: when [peak] comes, and
     * [phases]: how it goes until then (1.118.0).
     */
    data class Rain(val raining: Boolean, val start: Long, val end: End, val peak: Double, val millimetres: BigDecimal?, val peakAt: Long = start,
      val phases: List<RainPhase> = emptyList()) : Ahead
    /** No rain until [until]: as far as the data can tell. */
    data class Dry(val until: Long) : Ahead
  }

  /** Where a rain that begins with [minutes] ends: the first of [DRY_MINUTES] known and dry; null when the data does not show it. */
  internal fun dryFrom(minutes: List<NowcastSlot?>): Int? = minutes.indices.firstOrNull { i ->
    i + DRY_MINUTES <= minutes.size && minutes.subList(i, i + DRY_MINUTES).all { it?.rate != null && !NowcastRules.wet(it) }
  }

  /** Null when the data does not reach to say anything of the next hour. */
  fun read(slots: List<NowcastSlot>, now: Long): Ahead? {
    val reading = NowcastRules.read(slots, now) ?: return null
    val minutes = NowcastRules.minutes(slots, now)
    val reach = minutes.indexOfLast { it?.rate != null } + 1
    val onset = reading.onset
    if (onset == null) {
      // A gap long enough to hide a start: nothing is said past it.
      val hidden = (0 until reach).firstOrNull { i ->
        minutes.subList(i, minOf(i + NowcastRules.SPAN, reach)).count { it?.rate == null || NowcastRules.wet(it) } >= NowcastRules.SPAN_WET
      } ?: reach
      return if (hidden * MINUTE < HOUR - DRY_MINUTES * MINUTE) null else Ahead.Dry(now + hidden * MINUTE)
    }
    val first = ((onset.at - now + MINUTE - 1) / MINUTE).toInt()
    val known = minutes.subList(first, reach)
    val dry = dryFrom(known)
    val spell = known.subList(0, dry ?: known.size)
    val whole = spell.all { it?.rate != null }
    val lastWet = spell.indexOfLast(NowcastRules::wet) + 1
    return Ahead.Rain(reading.raining, onset.at, when {
      // Rain just where the data ends says nothing of how long it lasts.
      !whole || dry == null && lastWet < DRY_MINUTES -> End.Unknown
      dry != null -> End.At(onset.at + dry * MINUTE)
      else -> End.After(onset.at + lastWet * MINUTE)
    }, spell.maxOf { it?.rate ?: 0.0 },
      if (whole) spell.fold(BigDecimal.ZERO) { sum, slot -> sum + slot!!.rate!!.toBigDecimal() }.divide(BigDecimal(60), 3, RoundingMode.HALF_UP) else null,
      onset.at + spell.indices.maxBy { spell[it]?.rate ?: 0.0 } * MINUTE, RainPhase.of(spell.take(lastWet)))
  }

  /** The least a dry window lasts; a shorter one is a pause (1.120.0). */
  const val WINDOW = 30 * MINUTE

  /** What comes after a rain that stops at [from] (1.120.0). Null when it is not known. */
  sealed interface After {
    val from: Long
    /** Dry until the next start; [least]: the data ends there, without one. */
    data class Dry(override val from: Long, val until: Long, val least: Boolean) : After
    /** It rains again at [back], too soon to call it dry. */
    data class Pause(override val from: Long, val back: Long) : After
  }

  /** What speaks against a dry window, besides Rainbow's own minutes. [arrival]: the rain a trusted radar sees coming. [hourly]: Open-Meteo's chance, by the start of each hour. */
  data class Doubts(val stale: Boolean = false, val arrival: Long? = null, val hourly: Map<Long, Int> = emptyMap(),
    /** The age of the data is not known, and it is said to somebody who asks: it is not sure enough to promise a dry window (1.123.0). */
    val unknown: Boolean = false) {
    /**
     * An hour that is mostly outside the window says nothing against it: its chance is the one of the rain that ends, or of
     * the one that comes.
     */
    fun against(dry: After.Dry) = unknown || arrival != null && arrival in dry.from until dry.until || hourly.any { (at, percent) ->
      percent >= HourlyRain.RAIN_PERCENT && minOf(dry.until, at + HOUR) - maxOf(dry.from, at) > HOUR / 2 }
  }

  /** [after] of [rain], from its end. */
  fun after(rain: Ahead.Rain, slots: List<NowcastSlot>, now: Long, doubts: Doubts = Doubts()): After? =
    (rain.end as? End.At)?.let { after(slots, it.at, now, doubts) }

  /**
   * From [from], when a rain stops or stopped, to the next start, which is read as [NowcastRules.read] does. A gap that could hide
   * a start says nothing, and neither do old data nor a window something speaks against.
   */
  fun after(slots: List<NowcastSlot>, from: Long, now: Long, doubts: Doubts = Doubts()): After? {
    if (doubts.stale) return null
    val minutes = NowcastRules.minutes(slots, now)
    val known = minutes.subList(0, minutes.indexOfLast { it?.rate != null } + 1)
    val first = ((from - now + MINUTE - 1) / MINUTE).toInt().coerceAtLeast(0)
    val start = (first until known.size).firstOrNull { NowcastRules.begins(known, it) { slot -> slot?.rate == null || NowcastRules.wet(slot) } }
    if (start != null && !NowcastRules.begins(known, start)) return null
    // Wet minutes just where the data ends may be a start: they are not called dry.
    val end = start ?: (maxOf(first, known.size - NowcastRules.SPAN) until known.size).firstOrNull { NowcastRules.wet(known[it]) } ?: known.size
    val until = now + end * MINUTE
    return when {
      until - from >= WINDOW -> After.Dry(from, until, least = start == null).takeUnless(doubts::against)
      start != null -> After.Pause(from, until)
      else -> null
    }
  }

  /** The strip of [rain], with its ends as the cards say them. */
  fun strip(rain: Ahead.Rain, now: Long, clock: PlaceClock): RainStrip? = rain.phases.takeIf { it.isNotEmpty() }
    ?.let { RainStrip(it, if (rain.raining) "ahora" else short(rain.start, now, clock), until(rain.end, now, clock)) }

  /** «~15:40», when the heaviest comes later than the start, and it is more than what falls then. Null otherwise. */
  fun strongest(rain: Ahead.Rain, now: Long, clock: PlaceClock): String? =
    short(rain.peakAt, now, clock).takeIf { rain.phases.size > 1 && rain.peakAt - maxOf(rain.start, now) >= 5 * MINUTE }

  private fun until(end: End, now: Long, clock: PlaceClock) = when (end) {
    is End.At -> short(end.at, now, clock)
    is End.After -> "${clock.time(least(end.at, clock))} o más"
    End.Unknown -> "sin datos suficientes"
  }

  // ---- Words ------------------------------------------------------------------------------------------------------

  private fun the(hour: Int) = if (hour == 1) "la" else "las"
  private fun PlaceClock.time(at: Long) = clock(at).removePrefix("0")
  private fun minutes(millis: Long) = (round(millis / (5.0 * MINUTE)).toInt() * 5).coerceAtLeast(5)
  /** The zone's own round tens and hours, also where it is not a whole number of hours from UTC. */
  private fun PlaceClock.rounded(at: Long, minutes: Int): Long = midnight(at).let { it + Math.floorDiv(at - it + minutes * MINUTE / 2, minutes * MINUTE) * minutes * MINUTE }

  /** «en unos 25 minutos, cerca de las 14:35» · «cerca de las 15:40» · «entre las 16 y las 17», by how far it is. */
  fun moment(at: Long, now: Long, clock: PlaceClock): String {
    val away = at - now
    fun near(minutes: Int) = clock.rounded(at, minutes).let { "cerca de ${the(clock.hour(it))} ${clock.time(it)}" }
    return when {
      away <= HOUR -> "en unos ${minutes(away)} minutos, ${near(5)}"
      away <= 2 * HOUR -> near(10)
      else -> clock.hour(at).let { "entre ${the(it)} $it y ${the((it + 1) % 24)} ${(it + 1) % 24}" }
    }
  }

  /** [moment] for a card: «~14:35», «16 a 17 h». */
  private fun short(at: Long, now: Long, clock: PlaceClock): String = when {
    at - now <= HOUR -> "~${clock.time(clock.rounded(at, 5))}"
    at - now <= 2 * HOUR -> "~${clock.time(clock.rounded(at, 10))}"
    else -> clock.hour(at).let { "$it a ${(it + 1) % 24}${NBSP}h" }
  }

  /** «al menos hasta»: never later than what is known. */
  private fun least(at: Long, clock: PlaceClock) = clock.midnight(at).let { it + Math.floorDiv(at - it, 10 * MINUTE) * 10 * MINUTE }

  private fun amount(value: BigDecimal) = if (value < TRACE) "menos de 0,1${NBSP}mm" else HourlyRain.mm(value)

  private fun hours(until: Long, now: Long): String = when (val hours = ((until - now + DRY_MINUTES * MINUTE) / HOUR).toInt()) {
    1 -> "la próxima hora"
    else -> "las próximas $hours horas"
  }

  /**
   * «unos 40 min · 8 mm» for a notice (1.116.0), from its start, or from [since]. «al menos» when the rain goes past the
   * data, and then never more than what is known. Null when there is nothing to say: what is missing is not said as zero.
   */
  fun lasts(rain: Ahead.Rain, since: Long = rain.start): String? {
    val length = when (val end = rain.end) {
      is End.At -> length(end.at - since, least = false)
      is End.After -> "al menos ${length(end.at - since, least = true)}"
      End.Unknown -> null
    }
    val fallen = rain.millimetres?.takeIf { it >= TRACE }?.let {
      if (rain.end is End.At) HourlyRain.mm(it) else "al menos ${HourlyRain.mm(it.setScale(if (it < BigDecimal.TEN) 1 else 0, RoundingMode.FLOOR))}"
    }
    return listOfNotNull(length, fallen).joinToString(" · ").ifEmpty { null }
  }

  /** «unos 40 min», by fives; «alrededor de 1 h 20», by tens. [least]: the bare length, rounded down. */
  private fun length(millis: Long, least: Boolean): String {
    fun by(step: Int) = (if (least) Math.floorDiv(millis, step * MINUTE).toInt() else round(millis / (step.toDouble() * MINUTE)).toInt()) * step
    val short = by(5).coerceAtLeast(5)
    if (short < 60) return if (least) "$short${NBSP}min" else "unos $short${NBSP}min"
    val long = by(10)
    val text = "${long / 60}${NBSP}h" + if (long % 60 == 0) "" else "$NBSP${long % 60}"
    return if (least) text else "alrededor de $text"
  }

  // ---- The answer -------------------------------------------------------------------------------------------------

  /**
   * The answer from both sources. [weather] is null when Open-Meteo failed; [days], when its daily forecast was not
   * needed ([needsDays]) or failed. [named]: a place said by name, which the sentence repeats.
   */
  fun answer(stop: Boolean, minutes: Minutes, ahead: Ahead, weather: FallbackWeather?, days: List<OpenMeteoDay>?, place: String, named: Boolean,
    now: Long): InfoAnswer {
    val clock = PlaceClock(weather?.utcOffsetSeconds)
    val shown = when (ahead) {
      is Ahead.Rain -> rain(stop, ahead, after(ahead, minutes.slots, now, Doubts(NowcastRules.stale(minutes.snapshot, now), minutes.arrival,
        weather?.hours.orEmpty().mapNotNull { hour -> hour.probability?.let { hour.atMillis to it } }.toMap(), unknown = minutes.snapshot == null)), now, clock)
      is Ahead.Dry -> dry(stop, ahead, weather, days, now, clock, sure = minutes.snapshot != null)
    }
    // Only the notice that was tapped is answered with data this old.
    val old = minutes.snapshot?.takeIf { NowcastRules.stale(it, now) }?.let { "de las ${clock.time(it * 1_000)}" }
    fun lower(text: String) = text.replaceFirstChar(Char::lowercase).replace("rainbow no", "Rainbow no")
    val text = if (old != null) "Con datos $old, que ya no son actuales: ${lower(shown.text)}" else if (named) "En $place, ${lower(shown.text)}" else shown.text
    val against = against(ahead, minutes, now, clock)
    val trust = minutes.trust.takeIf { ahead is Ahead.Rain && old == null }
    val sources = trust?.let { NowcastText.sources(it) }
    val rows = listOfNotNull(old?.let { InfoAnswer.Row("Datos", "$it: ya no son actuales") }, against?.let { InfoAnswer.Row("Las fuentes", "Rainbow y el radar no coinciden") }) + shown.rows + listOfNotNull(trust?.let { InfoAnswer.Row("Confianza", it.level.text) }, sources?.let { InfoAnswer.Row("Fuentes", it) }, minutes.radar?.let { InfoAnswer.Row("Radar", it) }, minutes.record?.let { InfoAnswer.Row("Aciertos", it) })
    val source = listOfNotNull(RainbowNowcast.NAME + (minutes.snapshot?.let { ", datos de las ${clock.clock(it * 1_000)}" } ?: ", consultado a las ${clock.clock(minutes.fetchedAt)}"), "Open-Meteo".takeIf { shown.openMeteo }?.let { name -> name + weather?.let { HourlyRain.asked(it, ", ") }.orEmpty() },
      "radar ${SinarameRadar.NAME}".takeIf { minutes.radar != null && sources == null }).joinToString(" · ")
    return InfoAnswer(InfoAnswer.Kind.RAIN, if (stop) "¿Cuándo para?" else "¿Cuándo llueve?", shown.headline.takeIf { old == null && (against == null || ahead is Ahead.Rain) }, "en $place", rows, source, listOfNotNull(text, against).joinToString(" "),
      weatherCondition = InfoAnswer.WeatherCondition.RAIN.takeIf { shown.wet }, rainStrip = (ahead as? Ahead.Rain)?.let { strip(it, now, clock) })
  }

  private class Shown(val text: String, val headline: String?, val rows: List<InfoAnswer.Row>, val openMeteo: Boolean, val wet: Boolean)

  /** The row «Después». */
  private fun row(after: After, now: Long, clock: PlaceClock) = when (after) {
    is After.Dry -> if (after.least) "seco al menos hasta ${the(clock.hour(least(after.until, clock)))} ${clock.time(least(after.until, clock))}" else "seco hasta ~${clock.time(clock.rounded(after.until, 10))}"
    is After.Pause -> "vuelve ~${clock.time(clock.rounded(after.back, 10))}"
  }

  /** Only when the rain is seen to come back: without it, the row is enough. */
  private fun spoken(after: After?, now: Long, clock: PlaceClock): String = when {
    after is After.Pause -> " Volvería ${moment(after.back, now, clock)}."
    after is After.Dry && !after.least -> " Después, " + (if (after.until - after.from <= HOUR) "unos ${minutes(after.until - after.from)} minutos secos." else "seco hasta ${hour(after.until, clock)}.")
    else -> ""
  }
  private fun hour(at: Long, clock: PlaceClock) = clock.rounded(at, 10).let { "cerca de ${the(clock.hour(it))} ${clock.time(it)}" }

  private fun rain(stop: Boolean, rain: Ahead.Rain, after: After?, now: Long, clock: PlaceClock): Shown {
    val end = rain.end
    val intensity = HourlyRain.intensity(rain.peak.toBigDecimal())
    val least = (end as? End.After)?.let { least(it.at, clock) }?.let { "al menos hasta ${the(clock.hour(it))} ${clock.time(it)}" }
    val noEnd = "No hay datos suficientes para decir cuándo para."
    val text = when {
      rain.raining -> (if (stop) "" else "Ya está lloviendo. ") + when (end) {
        is End.At -> "Pararía ${moment(end.at, now, clock)}."
        is End.After -> "Sigue $least."
        End.Unknown -> noEnd
      }
      stop -> "Ahora no llueve. Empezaría ${moment(rain.start, now, clock)}" + when (end) {
        is End.At -> if (end.at - rain.start <= HOUR) ", y duraría unos ${minutes(end.at - rain.start)} minutos." else ", y pararía ${moment(end.at, now, clock)}."
        is End.After -> ", y seguiría $least."
        End.Unknown -> ". $noEnd"
      }
      else -> moment(rain.start, now, clock).replaceFirstChar(Char::uppercase) + ". Lluvia $intensity" + when (end) {
        is End.At -> if (end.at - rain.start <= HOUR) ", unos ${minutes(end.at - rain.start)} minutos." else ". Pararía ${moment(end.at, now, clock)}."
        is End.After -> ", $least."
        End.Unknown -> ". $noEnd"
      }
    }
    val from = if (rain.raining) "ahora" else short(rain.start, now, clock)
    val until = until(end, now, clock)
    return Shown(text + spoken(after, now, clock), if (stop) until.takeIf { end != End.Unknown } else from, listOfNotNull(InfoAnswer.Row("Desde", from), InfoAnswer.Row("Hasta", until),
      after?.let { InfoAnswer.Row("Después", row(it, now, clock)) },
      InfoAnswer.Row("Intensidad", intensity),
      rain.millimetres?.let { InfoAnswer.Row("Cantidad", if (end is End.After && it >= TRACE) "al menos ${HourlyRain.mm(it)}" else amount(it)) },
      strongest(rain, now, clock)?.let { InfoAnswer.Row("Más fuerte", it) }), openMeteo = false, wet = true)
  }

  private fun dry(stop: Boolean, dry: Ahead.Dry, weather: FallbackWeather?, days: List<OpenMeteoDay>?, now: Long, clock: PlaceClock, sure: Boolean): Shown {
    val span = hours(dry.until, now)
    val known = weather?.takeIf { hourly(it, now) }
    val spell = known?.let { HourlyRain.spell(it.hours, now) }
    val chance = spell?.maxPercent?.let { " ($it$NBSP%)" } ?: ""
    // An hour mostly inside what Rainbow says will be dry.
    if (spell != null && spell.start.atMillis + HOUR / 2 < dry.until) {
      val at = if (spell.ongoing) "ahora" else "cerca de ${HourlyRain.at(spell.start.atMillis, now, clock)}"
      return Shown("Rainbow no ve lluvia en $span, pero Open-Meteo la da como probable $at$chance.", null,
        listOf(InfoAnswer.Row("Rainbow", "sin lluvia en $span"), InfoAnswer.Row("Open-Meteo", "probable $at$chance")), openMeteo = true, wet = false)
    }
    val no = if (!sure) "Rainbow no marca lluvia ${if (stop) "ahora ni " else ""}en $span, pero no se sabe de qué hora son sus datos."
      else (if (stop) "Ahora no llueve. " else "") + "En $span, no."
    val none = if (sure) "Sin lluvia en $span" else "Rainbow no marca lluvia en $span, con datos de hora desconocida"
    val calm = "sin lluvia".takeIf { sure }
    if (spell != null) {
      // The two-hour span must not go back into the hours just called dry.
      val certain = (spell.start.probability ?: 0) >= HourlyRain.SURE_PERCENT || spell.start.atMillis - HOUR < dry.until
      return Shown("$no Después, es probable ${HourlyRain.around(spell.start, certain, now, clock)}$chance.",
        HourlyRain.short(spell.start.atMillis, now, clock), HourlyRain.spellRows(spell, now, clock), openMeteo = true, wet = true)
    }
    if (known == null) return Shown("$no Open-Meteo no dio datos para después.", calm, listOf(InfoAnswer.Row(null, none)),
      openMeteo = false, wet = false)
    val later = later(known, days, now)
    return Shown("$no ${later.text}", later.headline ?: calm, listOf(InfoAnswer.Row(null, none), InfoAnswer.Row("Después", later.row)), openMeteo = true, wet = false)
  }

  /** Some of the next hours of [weather] has data on the rain. */
  private fun hourly(weather: FallbackWeather, now: Long): Boolean =
    HourlyRain.window(weather.hours, now, now + HourlyRain.HORIZON_HOURS * HOUR).any { HourlyRain.wet(it) != null }

  /** Whether the daily forecast is needed: nothing probable before. */
  fun needsDays(ahead: Ahead?, weather: FallbackWeather, now: Long): Boolean =
    ahead !is Ahead.Rain && hourly(weather, now) && HourlyRain.spell(weather.hours, now) == null

  /** [text] is a whole sentence; [row] says it in a card. [headline]: the day with rain. */
  class Later(val text: String, val row: String, val headline: String?)

  /** What comes after the dry hours of [weather]: the first day with probable rain, without an hour, or how far there is none. */
  fun later(weather: FallbackWeather, days: List<OpenMeteoDay>?, now: Long): Later {
    val clock = PlaceClock(weather.utcOffsetSeconds)
    val ahead = HourlyRain.window(weather.hours, now, now + HourlyRain.HORIZON_HOURS * HOUR)
    val end = ahead.last().atMillis + HOUR
    val gaps = if (ahead.any { HourlyRain.wet(it) == null }) ", en las horas con datos" else ""
    val after = days.orEmpty().filter { it.date >= clock.date(end) }.sortedBy { it.date }
    after.firstOrNull { (it.rainPercent ?: 0) >= HourlyRain.RAIN_PERCENT }?.let {
      val name = SmnWeatherText.dayName(it.date, long = true)
      val percent = "(${it.rainPercent}$NBSP%)"
      return Later("El primer día con lluvia probable es el $name $percent, según Open-Meteo.", "probable el $name $percent", name)
    }
    val last = after.takeWhile { it.rainPercent != null }.lastOrNull()?.let { "el ${SmnWeatherText.dayName(it.date, long = true)}" }
      ?: HourlyRain.at(end, now, clock)
    return Later("Según Open-Meteo, tampoco es probable hasta $last$gaps.", "no es probable hasta $last$gaps", null)
  }
}
