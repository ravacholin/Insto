package com.example.phone.nowcast

import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.abs
import org.json.JSONArray
import org.json.JSONObject

/**
 * The trial's measurements (1.107.0): each prediction that met the rule and whether it rained, and the rain that came
 * without a notice. One record per rain, whatever the sources that spoke of it (1.109.0). In `noBackupFilesDir`, at most
 * [MAX]; never where the phone was.
 */
data class NowcastLog(val records: List<Record> = emptyList(),
  /** How many times each source was asked and answered, by day: at most [DAYS]. */
  val sources: List<SourceDay> = emptyList(),
  /** The notices of a rain about to stop, measured apart (1.120.0). */
  val stops: List<RainStopRecord> = emptyList()) {
  /**
   * What became of a notice, apart from what became of its rain (1.118.0). [PENDING]: decided and not posted yet, or the
   * process died there. [POSTED]: Android took it with its channel open, which is not that anybody saw it. [BLOCKED]: the
   * permission, the app or the channel. [FAILED]: it could not be posted while it was still of use. [SILENCED]: by a
   * scene. [RETRACTED]: taken back. [ABANDONED]: the phone went somewhere else before its rain could come: it is no hit, no miss and nothing taken back.
   */
  enum class Delivery { PENDING, POSTED, BLOCKED, FAILED, SILENCED, RETRACTED, ABANDONED }
  enum class Answer { PENDING, YES, NO, UNKNOWN, NONE }

  /**
   * [PREDICTION]: Rainbow met the rule. [RADAR]: only the radar predicted it. [MANUAL]: the person said it was raining
   * without a notice. [DETECTED]: Rainbow said it was already raining and nothing had been predicted. [HEAVIER]: «Se
   * larga fuerte» (1.116.0), about a rain already falling: it is only counted, never asked about nor joined with another.
   */
  enum class Kind { PREDICTION, RADAR, MANUAL, DETECTED, HEAVIER }

  /**
   * What let Rainbow's notice out: the second check, a strong rate, no time left for a second check, the radar, or the
   * points around (1.112.0). [UNCHECKED]: the points around could not be asked, and a failure must not cost a rain (1.118.0):
   * it is neither strong nor confirmed.
   */
  enum class Reason(val text: String) {
    CONFIRMED("confirmado por la segunda consulta"), STRONG("intensa"), LATE("sin tiempo para confirmar"), RADAR("confirmado por el radar"),
    AROUND("los alrededores coinciden"), UNCHECKED("sin poder consultar los alrededores"),
    /** The experimental notice of the radar alone (1.118.0): Rainbow does not see its rain, or did not answer. */
    ALONE("según el radar")
  }

  /** The checks of a day that needed each source and the ones it answered. For the radar, once it has learned its fixed echoes. */
  data class SourceDay(val day: String, val rainbow: Int = 0, val rainbowAnswered: Int = 0, val radar: Int = 0, val radarAnswered: Int = 0)

  /** How it turned out, when what Rainbow marked as falling and the SMN's nearest station say the same (1.112.0). */
  enum class Auto { YES, NO }
  /** Who says how it turned out (1.118.0). They are never added up: when both do, only the person's counts. */
  enum class Judge { PERSON, AUTO }

  /**
   * What was seen from a prediction until its question. [from]..[to]: the checks with an answer, without a hole of more
   * than [WATCH_GAP]. [rainAt] and [rainTo]: the first and the last one that marked rain. [broken]: the phone went
   * somewhere else, so they are not about one place. [station]: the hours of the SMN's nearest station.
   */
  data class Watch(val from: Long, val to: Long = from, val rainAt: Long? = null, val rainTo: Long? = null, val broken: Boolean = false,
    val station: List<StationRain> = emptyList()) {
    /** [near]: made about where the one before was. After [until] only a dry one says something: that it was dry until then. */
    fun next(at: Long, raining: Boolean, near: Boolean, until: Long): Watch = when {
      broken || !near -> copy(broken = true)
      at > until && raining -> this
      else -> copy(from = if (at - to <= WATCH_GAP) from else at, to = at, rainAt = if (raining) rainAt ?: at else rainAt, rainTo = if (raining) at else rainTo)
    }
  }

  /** What the radar said of this rain, and how old its image was. [startAt] only counts for an arrival. */
  data class RadarSaid(val radar: String, val view: RadarNote.View, val startAt: Long = 0L, val ageMinutes: Int? = null, val quality: RadarQuality? = null)

  data class Record(
    val id: Long,
    /** The start first predicted, the one that is measured; for an omission, when it was already raining. */
    val startAt: Long,
    val kind: Kind = Kind.PREDICTION,
    val peak: Double = 0.0,
    /** Null for what Rainbow did not predict. */
    val reason: Reason? = null,
    /** Asked for the habitual locality, not for where the phone was: counted apart. */
    val home: Boolean = false,
    /** Null for what never had a notice: the radar's own predictions and the omissions. */
    val delivery: Delivery? = Delivery.POSTED,
    val askedAt: Long = 0L,
    val answer: Answer = Answer.PENDING,
    /** Null when no radar was asked. */
    val radar: RadarSaid? = null,
    /** The start its notice came to show, when it moved. */
    val correctedAt: Long? = null,
    /** How many of the five points, this one and the four around, agreed; null when it was not asked. */
    val around: Int? = null,
    /** The version of the rule that made it ([NowcastRules.VERSION]). */
    val rule: Int = NowcastRules.VERSION,
    /** The prediction was taken back before its time, whether or not its notice had been shown. */
    val withdrawn: Boolean = false,
    val auto: Auto? = null,
    val watch: Watch? = null,
    /** Of an omission: why nobody was warned; null when it is not known (1.116.0). */
    val cause: NowcastRules.Cause? = null,
    /** Of a detected omission: «Está empezando a llover» was shown. It was not foreseen all the same. */
    val late: Boolean = false,
    /** The stay it was about ([NowcastState.Episode]): two rains of different ones are never the same. Null up to 1.117.0. */
    val episode: Long? = null,
    /** When its notice was posted, and whether it was tapped (1.118.0). */
    val postedAt: Long? = null,
    val opened: Boolean = false,
    /** How many of the four points around answered; null when they were not asked. */
    val answers: Int? = null,
    /** How much it could be counted on when it was made, with all the sources (1.118.0). Null: it was not calculated. */
    val confidence: NowcastConfidence? = null,
    /** Of a [Kind.HEAVIER]: it was «Viene más fuerte». */
    val worse: Boolean = false,
  ) {
    /** When the rain was last expected: «¿Llovió?» is about this. */
    val expectedAt: Long get() = correctedAt ?: startAt
    /** Whether it rained: what the person says, always, and without that what the two sources agree on. Null: not known. */
    val outcome: Boolean? get() = when {
      delivery == Delivery.ABANDONED -> null
      kind == Kind.MANUAL || answer == Answer.YES -> true
      answer == Answer.NO -> false
      else -> auto?.let { it == Auto.YES }
    }
    val rained: Boolean get() = outcome == true
    /** Who says it: null while it is not known. */
    val judge: Judge? get() = when {
      outcome == null -> null
      kind == Kind.MANUAL || answer == Answer.YES || answer == Answer.NO -> Judge.PERSON
      else -> Judge.AUTO
    }
    /** A notice that did not get to the person before its rain. */
    val undelivered: Boolean get() = postedAt == null && (delivery in UNDELIVERED || delivery == Delivery.SILENCED)
    val takenBack: Boolean get() = withdrawn || delivery == Delivery.RETRACTED
    /** The rain is looked for between these, and then the question comes. */
    internal val since: Long get() = expectedAt - WATCH_BEFORE
    internal val until: Long get() = expectedAt + ASK_AFTER
    private val open: Boolean get() = kind != Kind.MANUAL && answer == Answer.PENDING && askedAt == 0L && auto == null
    internal fun watched(at: Long) = open && at <= until + WATCH_GAP

    /** Rain as soon as both have seen it; dry only once the time is over and nothing is missing. Otherwise the person is asked. */
    internal fun settled(now: Long): Record {
      val seen = watch?.takeIf { open && !it.broken } ?: return this
      val hours = seen.station.filter { it.at in since..until }
      val fell = hours.any { it.wet }
      if (fell && seen.rainAt != null && seen.rainAt <= until && seen.rainTo!! >= since) return copy(auto = Auto.YES)
      if (fell || seen.rainAt != null || now < until || seen.from > since + EDGE || seen.to < until - EDGE) return this
      val due = generateSequence(Math.floorDiv(since + HOUR - 1, HOUR) * HOUR) { it + HOUR }.takeWhile { it <= until }
      return if (due.all { hour -> hours.any { it.at == hour } }) copy(auto = Auto.NO) else this
    }
    /** The radar saw it come. With a low quality it is recorded, and is neither a hit nor a miss (1.119.0). Up to 1.117.0 it was not measured. */
    val radarPredicted: Boolean get() = radar?.view == RadarNote.View.ARRIVAL && radar.quality != RadarQuality.LOW
  }

  /** A check that needed each source: whether it answered, or null when it was not asked. */
  fun asked(day: LocalDate, rainbow: Boolean?, radar: Boolean?): NowcastLog {
    if (rainbow == null && radar == null) return this
    fun one(value: Boolean?) = if (value == true) 1 else 0
    val old = sources.firstOrNull { it.day == day.toString() } ?: SourceDay(day.toString())
    val new = old.copy(rainbow = old.rainbow + one(rainbow != null), rainbowAnswered = old.rainbowAnswered + one(rainbow), radar = old.radar + one(radar != null),
      radarAnswered = old.radarAnswered + one(radar))
    val since = day.minusDays(DAYS - 1L).toString()
    return copy(sources = (sources.filter { it.day != old.day && it.day >= since } + new).sortedBy { it.day })
  }

  fun stopping(record: RainStopRecord) = copy(stops = (stops + record).takeLast(RainStopRecord.MAX))
  fun stopDelivered(id: Long, result: Delivery) = copy(stops = stops.map { if (it.id == id && it.delivery == Delivery.PENDING) it.copy(delivery = result) else it })
  /** A check with an answer, for [stops]. */
  fun stopChecked(at: Long, home: Boolean, episode: Long?, raining: Boolean?) = copy(stops = stops.map { it.checked(at, home, episode, raining) })

  fun plus(record: Record) = copy(records = (records + record).takeLast(MAX))

  private fun change(id: Long, edit: (Record) -> Record) =
    copy(records = records.map { if (it.id == id && it.kind != Kind.MANUAL && it.kind != Kind.HEAVIER) edit(it) else it })
  /** Apart: the same check may have detected a rain, with the same id. */
  private fun changeHeavier(id: Long, edit: (Record) -> Record) =
    copy(records = records.map { if (it.id == id && it.kind == Kind.HEAVIER) edit(it) else it })

  fun heavier(id: Long, startAt: Long, peak: Double, home: Boolean, delivery: Delivery, episode: Long? = null, worse: Boolean = false) =
    plus(Record(id, startAt, Kind.HEAVIER, peak, home = home, delivery = delivery, answer = Answer.NONE, episode = episode, worse = worse))
  fun heavierMoved(id: Long, startAt: Long) = changeHeavier(id) { if (it.expectedAt == startAt) it else it.copy(correctedAt = startAt) }
  fun heavierRetracted(id: Long) = changeHeavier(id) { it.takenBack() }

  /** The last record that is the rain of [at], and of the same place ([Record.episode]). */
  private fun near(at: Long, episode: Long?, which: (Record) -> Boolean) =
    records.lastOrNull { which(it) && it.about(episode) && abs(at - it.startAt) < OMISSION_GAP }
  /** What does not say its place may be about any: up to 1.117.0 it was so. */
  private fun Record.about(place: Long?) = delivery != Delivery.ABANDONED && (episode == null || place == null || episode == place)
  /** A prediction of the radar that the person did not deny. */
  private fun radarOnly(at: Long, episode: Long?) = near(at, episode) { it.kind == Kind.RADAR && it.outcome != false }
  /** The notice of this rain, taken back and still without an outcome: the omission is that same rain (1.116.0). */
  private fun takenBack(at: Long, episode: Long?) = records.lastOrNull {
    it.about(episode) && it.kind == Kind.PREDICTION && it.takenBack && it.outcome == null && abs(at - it.expectedAt) < NowcastRules.SAME_RAIN }

  /**
   * Rainbow's prediction. When it carries the id of a prediction of the radar alone, they become one; when it carries the
   * one of a notice taken back, it is that rain again: one record, still measured by the start it was first given for.
   */
  fun predicted(record: Record): NowcastLog = when (records.firstOrNull { it.id == record.id }?.kind) {
    Kind.RADAR -> change(record.id) { record.copy(radar = it.radar, watch = it.watch ?: record.watch) }
    Kind.PREDICTION -> change(record.id) {
      record.copy(startAt = it.startAt, correctedAt = record.startAt.takeIf { at -> at != it.startAt }, askedAt = it.askedAt, answer = it.answer,
        radar = if (it.radarPredicted) it.radar else record.radar ?: it.radar, watch = it.watch ?: record.watch)
    }
    else -> plus(record)
  }
  /** The radar came to see the rain of a prediction already recorded. */
  fun seconded(id: Long, said: RadarSaid) = change(id) { if (it.radarPredicted) it else it.copy(radar = said) }
  /** The radar's own prediction is notified: it goes on being its record, with a delivery. */
  fun radarAlert(record: Record): NowcastLog = if (records.any { it.id == record.id && it.kind == Kind.RADAR })
    change(record.id) { it.copy(reason = Reason.ALONE, delivery = record.delivery, correctedAt = record.startAt.takeIf { at -> at != it.startAt }) } else plus(record)
  /** How much the prediction could be counted on, once the other sources have answered. */
  fun trusted(id: Long, level: NowcastConfidence) = change(id) { it.copy(confidence = level) }
  /** The notice in force now shows another start. */
  fun moved(id: Long, startAt: Long) = change(id) { if (it.expectedAt == startAt) it else it.copy(correctedAt = startAt) }
  fun retracted(id: Long) = change(id) { it.takenBack() }
  /** Its place was left before its time: nothing is known of its rain, and nothing is asked. What had already begun to fall is not. */
  fun abandoned(id: Long) = copy(records = records.map {
    if (it.id != id || it.kind == Kind.MANUAL || it.kind == Kind.DETECTED || it.takenBack || it.outcome != null) it
      else it.copy(delivery = Delivery.ABANDONED, answer = if (it.answer == Answer.PENDING) Answer.NONE else it.answer)
  })
  private fun Record.takenBack() = copy(withdrawn = true, delivery = if (delivery == Delivery.POSTED || delivery == Delivery.PENDING) Delivery.RETRACTED else delivery)
  /** A notice a scene had silenced is to be posted after all. */
  fun released(id: Long) = change(id) { if (it.delivery == Delivery.SILENCED) it.copy(delivery = Delivery.PENDING) else it }

  // ---- Its delivery --------------------------------------------------------------------------------------------------

  /** How posting it went. What is posted stays so: it may sound again, and that may fail. */
  private fun Record.delivered(result: Delivery, now: Long) = if (delivery !in UNDELIVERED) this
    else copy(delivery = result, postedAt = if (result == Delivery.POSTED) now else postedAt)
  fun delivered(id: Long, result: Delivery, now: Long) = change(id) { it.delivered(result, now) }.changeHeavier(id) { it.delivered(result, now) }
  /** «Está empezando a llover», in the omission it belongs to, which may be older than it. */
  fun lateDelivered(at: Long, episode: Long?, result: Delivery, now: Long): NowcastLog {
    val found = near(at, episode) { it.kind == Kind.MANUAL || it.kind == Kind.DETECTED } ?: return this
    return copy(records = records.map { if (it === found) it.copy(late = it.late || result == Delivery.POSTED, delivery = result, postedAt = if (result == Delivery.POSTED) now else it.postedAt) else it })
  }
  /** It was tapped: whatever was known, it had been posted. */
  fun opened(id: Long): NowcastLog {
    val late = records.lastOrNull { it.late && abs(it.startAt - id) < OMISSION_GAP }
    return copy(records = records.map {
      if (it.id == id && (it.kind == Kind.PREDICTION || it.kind == Kind.HEAVIER || it.kind == Kind.RADAR && it.reason == Reason.ALONE) || it === late && records.none { other -> other.id == id && other.kind == Kind.PREDICTION })
        it.copy(opened = true, delivery = if (it.delivery in UNDELIVERED) Delivery.POSTED else it.delivery) else it
    })
  }
  /** The process died before posting them, and their rain should have begun by now: they are closed without being shown. */
  fun overdue(now: Long) = copy(records = records.map { if (it.delivery == Delivery.PENDING && now >= it.expectedAt) it.copy(delivery = Delivery.FAILED) else it })
  fun asked(id: Long, now: Long) = change(id) { it.copy(askedAt = now) }
  /** Only a question still open takes an answer. */
  fun answered(id: Long, answer: Answer) = change(id) { if (it.answer == Answer.PENDING) it.copy(answer = answer) else it }

  /** The records whose outcome is known, or that became an omission: another notice of that rain is another record. */
  fun answered(): Set<Long> = records.filter { it.answer != Answer.PENDING || it.auto != null || it.kind == Kind.DETECTED }.map { it.id }.toSet()

  /** The notices planned since [from] that the person did not get in time (1.119.0), by why. */
  fun undelivered(from: Long): Map<Delivery, Int> = records.filter { it.id >= from && (it.undelivered && !it.takenBack || it.delivery == Delivery.ABANDONED) }
    .groupingBy { it.delivery!! }.eachCount()

  // ---- How each rain turned out --------------------------------------------------------------------------------------

  /** Whether the SMN's stations say something now for a record. */
  fun watching(now: Long): Boolean = records.any { it.watched(now) && now >= it.since }
  /** A check with an answer. [near]: made about where the one before was, of the same origin. */
  fun checked(at: Long, home: Boolean, raining: Boolean, near: Boolean, falling: Double = 0.0) = copy(records = records.map {
    if (it.home == home && it.kind == Kind.HEAVIER) it.grew(at, falling, near)
    else if (it.home == home && it.watched(at)) it.copy(watch = it.watch?.next(at, raining, near, it.until) ?: Watch(at).next(at, raining, true, it.until)) else it
  })
  /**
   * Whether the heavier rain announced came (1.118.0): a check about its time marks it as falling, or two of them do not.
   * It is Rainbow's own word, every ten minutes: a hint. Without two checks nothing is said.
   */
  private fun Record.grew(at: Long, falling: Double, near: Boolean): Record {
    if (auto != null || takenBack || delivery == Delivery.ABANDONED || at !in expectedAt - GREW_BEFORE..expectedAt + GREW_AFTER || watch?.broken == true) return this
    if (!near) return copy(watch = Watch(at, broken = true))
    if (if (worse) falling >= NowcastRules.WORSE_MM_H else NowcastRules.level(falling) == com.example.phone.weather.HourlyRain.Intensity.HEAVY) return copy(auto = Auto.YES)
    return if (at < expectedAt) this else if (watch == null) copy(watch = Watch(at)) else copy(auto = Auto.NO)
  }
  fun observed(rain: StationRain, home: Boolean, now: Long) = copy(records = records.map {
    if (it.home != home || !it.watched(now) || it.watch == null || rain.at !in it.since..it.until || it.watch.station.any { hour -> hour.at == rain.at }) it
      else it.copy(watch = it.watch.copy(station = it.watch.station + rain))
  })
  fun settled(now: Long) = copy(records = records.map { it.settled(now) })

  /** «Está lloviendo y no me avisó». Null when this same rain was already noted by hand. */
  fun omission(now: Long, said: RadarSaid? = null, cause: NowcastRules.Cause? = null, episode: Long? = null): NowcastLog? {
    // It was foreseen, and what failed was its notice (1.118.0): no omission of the forecast.
    if (foreseenInVain(now, episode) { it.cause != null } != null) return null
    foreseenInVain(now, episode) { it.outcome != false }?.let { found ->
      return change(found.id) { if (it !== found) it else it.copy(answer = Answer.YES, cause = NowcastRules.Cause(NowcastRules.Cause.Kind.UNDELIVERED)) }
    }
    if (near(now, episode) { it.kind == Kind.MANUAL } != null) return null
    near(now, episode) { it.kind == Kind.DETECTED }?.let { found ->
      return if (found.answer == Answer.YES) null else change(found.id) { it.copy(answer = Answer.YES, cause = it.cause ?: cause) }
    }
    (takenBack(now, episode) ?: radarOnly(now, episode))?.let { found ->
      return change(found.id) { it.copy(kind = Kind.MANUAL, startAt = now, correctedAt = null, answer = Answer.NONE, cause = cause) }
    }
    return plus(Record(now, now, Kind.MANUAL, delivery = null, answer = Answer.NONE, radar = said, cause = cause, episode = episode))
  }

  private fun foreseenInVain(now: Long, episode: Long?, which: (Record) -> Boolean) = records.lastOrNull {
    (it.kind == Kind.PREDICTION || it.kind == Kind.RADAR) && it.undelivered && !it.takenBack && it.about(episode) && abs(now - it.expectedAt) < NowcastRules.SAME_RAIN && which(it) }

  /** The omission [omission] noted at [now]. */
  fun noted(now: Long, episode: Long? = null): Record? = foreseenInVain(now, episode) { it.cause != null } ?: near(now, episode) { it.kind == Kind.MANUAL || it.kind == Kind.DETECTED && it.answer == Answer.YES }

  /** Rain already falling that nobody predicted. What was noted by hand is the same rain, already confirmed. */
  fun detected(now: Long, home: Boolean, said: RadarSaid?, cause: NowcastRules.Cause? = null, late: Boolean = false, episode: Long? = null): NowcastLog {
    near(now, episode) { it.kind == Kind.MANUAL || it.kind == Kind.DETECTED }?.let { found ->
      return if (late) copy(records = records.map { if (it === found) it.copy(late = true) else it }) else this
    }
    (takenBack(now, episode) ?: radarOnly(now, episode))?.let { found ->
      return change(found.id) { it.copy(kind = Kind.DETECTED, startAt = now, correctedAt = null, cause = cause, late = late) }
    }
    return plus(Record(now, now, Kind.DETECTED, home = home, delivery = null, radar = said, watch = Watch(now, rainAt = now, rainTo = now),
      cause = cause, late = late, episode = episode))
  }

  /** Closes the questions nobody answered, and those that could not be asked in time. */
  fun expired(now: Long) = copy(records = records.map {
    val late = if (it.askedAt > 0) now - it.askedAt >= ANSWER_WAIT else now - it.expectedAt >= ASK_LIMIT
    if (it.answer == Answer.PENDING && it.auto == null && late) it.copy(answer = Answer.NONE) else it
  })

  /** Turned off: nothing more is asked. */
  fun closed() = copy(records = records.map { if (it.answer == Answer.PENDING) it.copy(answer = Answer.NONE) else it })

  private fun waiting() = records.filter { it.answer == Answer.PENDING && it.askedAt == 0L && it.auto == null }
  fun due(now: Long, zone: ZoneId): List<Record> = waiting().filter { askAt(it, zone) <= now && !quiet(now, zone) }
  fun nextQuestion(zone: ZoneId): Long? = waiting().minOfOrNull { askAt(it, zone) }

  // ---- Summary -----------------------------------------------------------------------------------------------------

  /** [hits] of [answered] predictions, and [foreseen] of [rains]. */
  data class Score(val hits: Int, val answered: Int, val foreseen: Int, val rains: Int) {
    fun hits(): String = "acertó ${share(hits, answered)}"
    /** «acertó 7 de 10 (70 %) · 3 falsos avisos · previó 7 de 9 lluvias · 2 sin prever». */
    fun text(): String = listOfNotNull(if (answered == 0) "todavía sin respuestas" else hits(),
      (answered - hits).takeIf { it > 0 }?.let { plural(it, "falso aviso", "falsos avisos") },
      if (rains == 0) null else "previó $foreseen de $rains ${if (rains == 1) "lluvia" else "lluvias"}${percent(foreseen, rains)}",
      (rains - foreseen).takeIf { it > 0 }?.let { "$it sin prever" }).joinToString(" · ")
  }

  /** Only what the rule in use made: another one may be right more or less often. */
  private fun current() = records.filter { it.rule == NowcastRules.VERSION && it.kind != Kind.HEAVIER }
  private fun group(home: Boolean) = current().filter { it.home == home }
  private fun score(group: List<Record>, by: Judge, predicted: (Record) -> Boolean): Score {
    val known = group.filter { it.judge == by }
    return Score(known.count { predicted(it) && it.rained }, known.count(predicted), known.count { predicted(it) && it.rained }, known.count { it.rained })
  }

  /** A notice taken back is no hit, no miss and no rain foreseen; if it rained anyway, it is a rain nobody warned of. */
  private fun foreseen(record: Record) = record.kind == Kind.PREDICTION && !record.takenBack && record.delivery != Delivery.ABANDONED
  fun rainbow(home: Boolean = false, by: Judge = Judge.PERSON) = score(group(home), by, ::foreseen)
  /** Only what the radar had data for; [id] picks one radar. */
  fun radar(home: Boolean = false, id: String? = null, by: Judge = Judge.PERSON) =
    score(withRadar(home).filter { id == null || it.radar?.radar == id }, by) { it.radarPredicted && it.delivery != Delivery.ABANDONED }
  private fun withRadar(home: Boolean) = group(home).filter { it.radar != null && it.radar.view != RadarNote.View.NONE && it.radar.quality != RadarQuality.LOW }

  /** What the person says: one line per source, and one per radar when there was more than one. */
  fun sources(home: Boolean = false): List<String> {
    val radars = withRadar(home).mapNotNull { it.radar?.radar }.distinct()
    return listOf("Rainbow: ${rainbow(home).text()}", "Radar: ${radar(home).text()}") +
      if (radars.size < 2) emptyList() else radars.map { "Radar de ${RadarSites.name(it)}: ${radar(home, it).text()}" }
  }

  /** What was settled without asking, apart from [sources], with how far the SMN's station was; null when there is nothing. */
  fun automatic(home: Boolean = false): String? {
    val known = group(home).filter { it.judge == Judge.AUTO }
    if (known.isEmpty()) return null
    val far = known.flatMap { it.watch?.station.orEmpty() }.mapNotNull { it.km }
    val station = "la estación del SMN más cercana" + when {
      far.isEmpty() -> ""
      far.min() == far.max() -> ", a ${far.min()} km"
      else -> ", a entre ${far.min()} y ${far.max()} km"
    }
    return "Resultado automático, sin preguntarte. Rainbow: ${rainbow(home, Judge.AUTO).text()}. Radar: ${radar(home, by = Judge.AUTO).text()}. " +
      "Sale de Rainbow y $station: a varios kilómetros es un indicio, no lo que pasó donde estabas."
  }

  /** «Omisiones: 2 anotadas · 1 detectada · 1 sin confirmar». A detected one denied by the person was no rain. */
  fun omissions(home: Boolean = false): String {
    val group = group(home)
    val noted = group.count { it.kind == Kind.MANUAL }
    val detected = group.count { it.kind == Kind.DETECTED && it.rained }
    val open = group.count { it.kind == Kind.DETECTED && it.outcome == null && it.answer != Answer.PENDING }
    return "Omisiones: ${plural(noted, "anotada", "anotadas")} · ${plural(detected, "detectada", "detectadas")} · $open sin confirmar"
  }

  /** «Omisiones: 5 · Rainbow no la vio en 3 · la regla frenó 1 (débil, sin confirmar) · sin consulta en 1»; null when there is none. */
  fun causes(home: Boolean = false): String? {
    val missed = group(home).filter { it.kind == Kind.MANUAL || it.kind == Kind.DETECTED && it.outcome != false }
    if (missed.isEmpty()) return null
    fun count(kind: NowcastRules.Cause.Kind) = missed.count { it.cause?.kind == kind }.takeIf { it > 0 }
    val whys = missed.mapNotNull { it.cause?.why }.groupingBy { it }.eachCount().toList().sortedByDescending { it.second }
    return listOfNotNull("Omisiones: ${grouped(missed.size)}",
      count(NowcastRules.Cause.Kind.UNSEEN)?.let { "Rainbow no la vio en $it" },
      count(NowcastRules.Cause.Kind.RULE)?.let { "la regla frenó $it (${whys.singleOrNull()?.first?.text ?: whys.joinToString("; ") { (why, n) -> "$n: ${why.text}" }})" },
      count(NowcastRules.Cause.Kind.NEAR)?.let { "apareció con menos de 3 minutos en $it" },
      count(NowcastRules.Cause.Kind.RETRACTED)?.let { "con el aviso retirado en $it" },
      count(NowcastRules.Cause.Kind.NO_CHECK)?.let { "sin consulta en $it" },
      count(NowcastRules.Cause.Kind.NO_DATA)?.let { "sin datos útiles en $it" },
      missed.count { it.cause == null }.takeIf { it > 0 }?.let { "causa desconocida en $it" },
      missed.count { it.late }.takeIf { it > 0 }?.let { "avisadas al empezar: $it" }).joinToString(" · ")
  }

  /** «Intensificaciones: 3 avisos · 1 acertado · 1 fallido · 1 retirado»; null when there is none. */
  fun heavierSummary(): String? {
    val all = records.filter { it.rule == NowcastRules.VERSION && it.kind == Kind.HEAVIER }
    if (all.isEmpty()) return null
    fun some(one: String, many: String, which: (Record) -> Boolean) = all.count(which).takeIf { it > 0 }?.let { plural(it, one, many) }
    return listOfNotNull("Intensificaciones: ${plural(all.size, "aviso", "avisos")}", some("acertado", "acertados") { it.auto == Auto.YES && !it.takenBack },
      some("fallido", "fallidos") { it.auto == Auto.NO && !it.takenBack }, some("retirado", "retirados") { it.takenBack },
      some("abandonado", "abandonados") { it.delivery == Delivery.ABANDONED }).joinToString(" · ") +
      if (all.any { it.auto != null }) ". Según lo que después marcó Rainbow." else ""
  }

  /** The predictions that count for nothing, and what the month took: «3 sin respuesta · 1.240 consultas este mes». */
  fun rest(monthQueries: Int): String {
    fun count(answer: Answer) = group(false).count { it.delivery != Delivery.ABANDONED && (it.kind == Kind.PREDICTION || it.kind == Kind.RADAR) && it.answer == answer && it.auto == null }
    val alone = group(false).count { it.auto != null && it.answer != Answer.YES && it.answer != Answer.NO }
    return listOfNotNull("${grouped(count(Answer.NONE))} sin respuesta", count(Answer.UNKNOWN).takeIf { it > 0 }?.let { "$it «no sé»" },
      alone.takeIf { it > 0 }?.let { plural(it, "resuelto", "resueltos") + " sin preguntar" },
      plural(monthQueries, "consulta", "consultas") + " este mes").joinToString(" · ")
  }

  /** What was asked for the habitual locality, apart; null when there is nothing. */
  fun homeSummary(): String? = if (group(true).none { it.answer != Answer.PENDING || it.auto != null }) null
    else "Con la localidad habitual, sin la posición del teléfono. ${(sources(home = true) + listOfNotNull(automatic(home = true)?.removeSuffix(".")) + omissions(home = true) + listOfNotNull(causes(home = true))).joinToString(". ")}."

  /** What became of every notice, apart from its rain; null when there is nothing to say (1.118.0). */
  fun noticeSummary(): String? {
    val all = records.filter { it.rule == NowcastRules.VERSION && it.delivery != null }
    fun some(one: String, many: String, which: (Record) -> Boolean) = all.count(which).takeIf { it > 0 }?.let { plural(it, one, many) }
    val parts = listOfNotNull(
      some("publicado", "publicados") { it.postedAt != null || it.delivery == Delivery.POSTED }?.let { posted -> posted + (some("abierto", "abiertos") { it.opened }?.let { " ($it)" } ?: "") },
      some("bloqueado", "bloqueados") { it.delivery == Delivery.BLOCKED }?.plus(" en los ajustes de notificaciones"),
      some("fallido", "fallidos") { it.delivery == Delivery.FAILED },
      some("silenciado", "silenciados") { it.delivery == Delivery.SILENCED }?.plus(" por una escena"),
      some("abandonado", "abandonados") { it.delivery == Delivery.ABANDONED }?.plus(" porque te fuiste a otro lugar"))
    if (parts.isEmpty()) return null
    val vain = current().count { foreseen(it) && it.undelivered && it.rained }
    return "Entrega de los avisos: " + parts.joinToString(" · ") + "." +
      if (vain == 0) "" else " En $vain ${if (vain == 1) "llovió y el aviso no te llegó: falló la entrega" else "llovió y los avisos no te llegaron: falló la entrega"}, no el pronóstico."
  }

  /**
   * How long before the first sign of rain the notices were posted, whatever the person said of them; null when there is
   * none to measure. The sign is a check of every ten minutes: it is approximate.
   */
  fun lead(): String? {
    val leads = group(false).filter { foreseen(it) && it.outcome != false && it.watch?.broken == false }
      .mapNotNull { record -> record.postedAt?.let { posted -> record.watch?.rainAt?.let { it - posted } } }.sorted()
    if (leads.isEmpty()) return null
    val minutes = Math.round((leads[(leads.size - 1) / 2] + leads[leads.size / 2]) / 2 / NowcastRules.MINUTE.toDouble()).toInt()
    return "Anticipación: ${plural(minutes, "minuto", "minutos")} del aviso a la primera señal de lluvia, en ${plural(leads.size, "aviso", "avisos")}. Es aproximada: se consulta cada 10 minutos."
  }

  /** How many of the checks of the last [DAYS] days each source answered; null when none was asked. */
  fun availability(today: LocalDate): String? {
    val days = sources.filter { it.day > today.minusDays(DAYS.toLong()).toString() }
    fun part(name: String, answered: Int, asked: Int) = if (asked == 0) null else "$name ${grouped(answered)} de ${grouped(asked)}${percent(answered, asked)}"
    return listOfNotNull(part("Rainbow respondió", days.sumOf { it.rainbowAnswered }, days.sumOf { it.rainbow }),
      part("el radar tuvo datos en", days.sumOf { it.radarAnswered }, days.sumOf { it.radar })).takeIf { it.isNotEmpty() }
      ?.joinToString(" · ", "Últimos $DAYS días, por consulta: ", ".")
  }

  /** «3 avisos retirados · llovió en 1»; null when there is none. */
  fun retractedSummary(): String? = current().filter { it.takenBack }.takeIf { it.isNotEmpty() }
    ?.let { gone -> "${plural(gone.size, "aviso retirado", "avisos retirados")} · llovió en ${gone.count { it.rained }}" }

  /** How far the first check that marked rain usually is from the start first predicted; null with fewer than [PERCENT_FROM] rains. */
  fun timing(): String? {
    val errors = group(false).filter { foreseen(it) && it.rained && it.watch?.broken == false }
      .mapNotNull { record -> record.watch?.rainAt?.let { abs(it - record.startAt) } }.sorted()
    if (errors.size < PERCENT_FROM) return null
    val median = (errors[(errors.size - 1) / 2] + errors[errors.size / 2]) / 2
    return "Error típico de la hora: ${plural(Math.round(median / NowcastRules.MINUTE.toDouble()).toInt(), "minuto", "minutos")}, en ${errors.size} lluvias. " +
      "Es aproximado: se consulta cada 10 minutos."
  }

  /** How often each level was right, in amounts and for one [Judge]: «Por confianza: alta, acertó 3 de 4 · baja, acertó 1 de 5»; null without an outcome. */
  fun byConfidence(by: Judge = Judge.PERSON): String? {
    val known = group(false).filter { foreseen(it) && it.judge == by && it.confidence != null }.groupBy { it.confidence!! }.toSortedMap()
    return if (known.isEmpty()) null else known.entries.joinToString(" · ", if (by == Judge.PERSON) "Por confianza: " else "Por confianza, resultado automático: ") { (level, all) ->
      "${level.text}, acertó ${share(all.count { it.rained }, all.size)}" }
  }

  /** What the earlier rules left, in one line; null when there is nothing. */
  fun earlier(): String? = records.filter { it.rule != NowcastRules.VERSION && it.kind != Kind.HEAVIER }.takeIf { it.isNotEmpty() }
    ?.let { old -> "Con las reglas anteriores (${plural(old.size, "registro", "registros")}): ${score(old.filter { !it.home }, Judge.PERSON, ::foreseen).text()}" +
      (score(old.filter { !it.home }, Judge.AUTO, ::foreseen).takeIf { it.answered + it.rains > 0 }?.let { ". Automático: ${it.text()}" } ?: "") }

  // ---- Storage -----------------------------------------------------------------------------------------------------

  fun encode(): String = JSONObject().put("records", JSONArray(records.map {
    JSONObject().put("id", it.id).put("start", it.startAt).put("kind", it.kind.name).put("peak", it.peak).put("reason", it.reason?.name)
      .put("home", it.home).put("delivery", it.delivery?.name).put("postedAt", it.postedAt).put("opened", it.opened).put("askedAt", it.askedAt).put("answer", it.answer.name).put("corrected", it.correctedAt)
      .put("around", it.around).put("rule", it.rule).put("withdrawn", it.withdrawn).put("auto", it.auto?.name)
      .put("cause", it.cause?.kind?.name).put("why", it.cause?.why?.name).put("gap", it.cause?.gap?.name).put("late", it.late).put("episode", it.episode)
      .put("watch", it.watch?.let { seen ->
        JSONObject().put("from", seen.from).put("to", seen.to).put("rainAt", seen.rainAt).put("rainTo", seen.rainTo).put("broken", seen.broken)
          .put("station", JSONArray(seen.station.map { hour -> JSONObject().put("at", hour.at).put("wet", hour.wet).put("km", hour.km) }))
      })
      .put("radar", it.radar?.let { said ->
        JSONObject().put("id", said.radar).put("view", said.view.name).put("start", said.startAt).put("age", said.ageMinutes).put("quality", said.quality?.name)
      }).put("answers", it.answers).put("confidence", it.confidence?.name).put("worse", it.worse)
  })).put("sources", JSONArray(sources.map { JSONObject().put("day", it.day).put("rainbow", it.rainbow).put("rainbowAnswered", it.rainbowAnswered)
    .put("radar", it.radar).put("radarAnswered", it.radarAnswered) })).put("stops", JSONArray(stops.map { it.json() })).toString()

  companion object {
    const val MAX = 200
    const val DAYS = 30
    const val PERCENT_FROM = 10
    /**
     * «¿Llovió?» comes this long after the start last expected, and waits this long for an answer. Until then, and from
     * [WATCH_BEFORE] the start, the rain is looked for (1.112.0; it was 20 minutes): the SMN's stations report by the hour.
     */
    const val ASK_AFTER = 70 * NowcastRules.MINUTE
    const val WATCH_BEFORE = 10 * NowcastRules.MINUTE
    /** The checks come every 10 or 20 minutes: a longer hole is time nobody looked. */
    const val WATCH_GAP = 25 * NowcastRules.MINUTE
    /** How near the ends of that time the first and the last check must be. */
    private const val EDGE = 10 * NowcastRules.MINUTE
    private const val HOUR = 60 * NowcastRules.MINUTE
    const val ANSWER_WAIT = 3 * 60 * NowcastRules.MINUTE
    /** A phone that was off: later than this nobody remembers. */
    const val ASK_LIMIT = 12 * 60 * NowcastRules.MINUTE
    /** The heavier rain is looked for between these, around its time. */
    private const val GREW_BEFORE = 5 * NowcastRules.MINUTE
    private const val GREW_AFTER = 25 * NowcastRules.MINUTE
    const val OMISSION_GAP = 30 * NowcastRules.MINUTE
    private val UNDELIVERED = setOf(Delivery.PENDING, Delivery.BLOCKED, Delivery.FAILED)
    private val QUIET_FROM = LocalTime.of(23, 0)
    private val QUIET_UNTIL = LocalTime.of(7, 0)

    private fun quiet(at: Long, zone: ZoneId) = Instant.ofEpochMilli(at).atZone(zone).toLocalTime().let { it >= QUIET_FROM || it < QUIET_UNTIL }

    /** At night the question waits for the morning. */
    fun askAt(record: Record, zone: ZoneId): Long = awake(record.expectedAt + ASK_AFTER, zone)

    /** [at], or the morning when it falls at night. */
    fun awake(at: Long, zone: ZoneId): Long {
      if (!quiet(at, zone)) return at
      val local = Instant.ofEpochMilli(at).atZone(zone)
      val day = if (local.toLocalTime() >= QUIET_FROM) local.toLocalDate().plusDays(1) else local.toLocalDate()
      return day.atTime(QUIET_UNTIL).atZone(zone).toInstant().toEpochMilli()
    }

    internal fun grouped(n: Int) = n.toString().reversed().chunked(3).joinToString(".").reversed()
    private fun percent(part: Int, whole: Int) = if (whole >= PERCENT_FROM) " (${Math.round(part * 100f / whole)} %)" else ""
    private fun share(part: Int, whole: Int) = "$part de $whole${percent(part, whole)}"
    private fun plural(n: Int, one: String, many: String) = "${grouped(n)} ${if (n == 1) one else many}"

    fun decode(text: String): NowcastLog {
      val rows = JSONObject(text).getJSONArray("records")
      return NowcastLog((0 until rows.length()).map { rows.getJSONObject(it) }.map {
        val kind = if (it.has("kind")) Kind.valueOf(it.getString("kind")) else if (it.optBoolean("omission")) Kind.MANUAL else Kind.PREDICTION
        Record(it.getLong("id"), it.getLong("start"), kind, it.optDouble("peak", 0.0), reason(it, kind),
          it.optBoolean("home"), delivery(it, kind), it.optLong("askedAt"), Answer.valueOf(it.getString("answer")),
          it.optJSONObject("radar")?.let { said ->
            RadarSaid(said.getString("id"), RadarNote.View.valueOf(said.getString("view")), said.optLong("start"), if (said.has("age")) said.getInt("age") else null,
              RadarQuality.entries.firstOrNull { it.name == said.optString("quality") })
          }, if (it.has("corrected")) it.getLong("corrected") else null,
          if (it.has("around")) it.getInt("around") else null,
          // Up to 1.111.0 there was one rule and nothing was watched.
          it.optInt("rule", 1), it.optBoolean("withdrawn"), if (it.has("auto")) Auto.valueOf(it.getString("auto")) else null,
          it.optJSONObject("watch")?.let(::watch),
          // Up to 1.115.0 an omission did not say why.
          cause(it), it.optBoolean("late"),
          if (it.has("episode")) it.getLong("episode") else null, if (it.has("postedAt")) it.getLong("postedAt") else null, it.optBoolean("opened"),
          if (it.has("answers")) it.getInt("answers") else null, NowcastConfidence.entries.firstOrNull { level -> level.name == it.optString("confidence") },
          it.optBoolean("worse"))
      }, JSONObject(text).optJSONArray("sources")?.let { days -> (0 until days.length()).map { days.getJSONObject(it) }.map {
        SourceDay(it.getString("day"), it.optInt("rainbow"), it.optInt("rainbowAnswered"), it.optInt("radar"), it.optInt("radarAnswered")) } }.orEmpty(),
        JSONObject(text).optJSONArray("stops")?.let { all -> (0 until all.length()).map { RainStopRecord.of(all.getJSONObject(it)) } }.orEmpty())
    }

    /** Up to 1.117.0 there was only whether it was shown, and what had no notice said the same as what had no permission. */
    private fun delivery(o: JSONObject, kind: Kind): Delivery? = when (val old = o.optString("notice")) {
      "" -> Delivery.entries.firstOrNull { it.name == o.optString("delivery") }
      "SHOWN" -> Delivery.POSTED
      "NOT_SHOWN" -> if (kind == Kind.PREDICTION || kind == Kind.HEAVIER) Delivery.BLOCKED else null
      else -> Delivery.entries.firstOrNull { it.name == old }
    }

    private fun cause(o: JSONObject): NowcastRules.Cause? = NowcastRules.Cause.Kind.entries.firstOrNull { it.name == o.optString("cause") }?.let { kind ->
      NowcastRules.Cause(kind, NowcastRules.Why.entries.firstOrNull { it.name == o.optString("why") }, NowcastRules.Gap.entries.firstOrNull { it.name == o.optString("gap") })
    }

    private fun watch(o: JSONObject): Watch {
      fun time(key: String) = if (o.has(key)) o.getLong(key) else null
      val hours = o.getJSONArray("station")
      return Watch(o.getLong("from"), o.getLong("to"), time("rainAt"), time("rainTo"), o.getBoolean("broken"),
        (0 until hours.length()).map { hours.getJSONObject(it) }.map { StationRain(it.getLong("at"), it.getBoolean("wet"), if (it.has("km")) it.getInt("km") else null) })
    }

    /** 1.107.0 kept only whether the second check confirmed; without it, the rate was strong. */
    private fun reason(o: JSONObject, kind: Kind): Reason? = when {
      o.has("reason") -> Reason.valueOf(o.getString("reason"))
      o.has("kind") || kind != Kind.PREDICTION -> null
      else -> if (o.optBoolean("confirmed")) Reason.CONFIRMED else Reason.STRONG
    }
  }
}
