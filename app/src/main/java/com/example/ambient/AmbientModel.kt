package com.example.ambient

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.pow
import org.json.JSONArray
import org.json.JSONObject

/**
 * A circumstance of the phone, coarse and never content: no title, address, network name or app. Read on demand
 * ([AmbientSignals]) when the panel opens and when an action ends; never watched.
 */
enum class Tag(val id: String, val phrase: String, val contextual: Boolean) {
  HEADPHONES("hp", "con auriculares", true),
  MEDIA("media", "con música sonando", true),
  HOME("home", "en casa", true),
  WORK("work", "en el trabajo", true),
  MEETING("meeting", "antes de una reunión", true),
  CLASS("class", "antes de una clase", true),
  EVENT("event", "antes de un evento", true),
  CHARGING("charging", "cargando", false),
  LOW_BATTERY("lowbat", "con poca batería", false);

  companion object {
    fun of(id: String): Tag? = entries.firstOrNull { it.id == id }
  }
}

/** What the phone is doing now, as [Tag]s, at [at] in [zone]. */
data class Circumstances(val at: Long, val zone: TimeZone = TimeZone.getDefault(), val tags: Set<Tag> = emptySet()) {
  /** For the panel's cache: what changes the suggestions besides the clock. */
  fun signature(): String = tags.map { it.id }.sorted().joinToString(",")
}

/**
 * Insto Ambient's learning (1.47.0): a small, local, deterministic and explainable statistic of which actions the
 * person does in which circumstances. Pure: the caller reads and writes its [State] ([AmbientStore]).
 *
 * - **Evidence** is only what the person did on their own ([Origin.SPONTANEOUS]). An action run from a suggestion is
 *   [Origin.SUGGESTED]: it is feedback, never evidence, so insisting on a suggestion cannot teach a habit.
 * - Each observation weighs by **recency** (half-life [HALF_LIFE_DAYS]), **hour affinity** (a triangle of
 *   [TIME_WINDOW_MINUTES] around the time it happened), **kind of day** (weekdays and weekends apart: the other kind weighs 0.15) and **tags**
 *   (an action done with headphones counts more when they are connected, less when not).
 * - **Recurrence**: distinct days with weight. **Confidence** grows with days and evidence.
 * - **Negative evidence**: dismissals (half-life [NEGATIVE_HALF_LIFE_DAYS]) and suggestions shown and left alone.
 *   Enough recent dismissals ([SUPPRESS_DISMISSALS]) hide it until they fade: a changed routine comes back.
 * - Acceptances add to the relevance only of what already qualifies on its own evidence ([score]).
 */
object AmbientModel {
  const val HALF_LIFE_DAYS = 14.0
  const val NEGATIVE_HALF_LIFE_DAYS = 21.0
  const val IGNORED_HALF_LIFE_DAYS = 7.0
  const val HORIZON_DAYS = 60
  const val TIME_WINDOW_MINUTES = 90
  /** Distinct days needed when a tag of the moment matches the habit's; without one, the old three days. */
  const val MIN_DAYS_CONTEXTUAL = 2
  const val MIN_DAYS = 3
  const val MIN_RELEVANCE = 1.0
  const val MIN_CONFIDENCE = 0.3
  /** Decayed dismissals that hide a suggestion until they fade. Three recent ones do. */
  const val SUPPRESS_DISMISSALS = 2.5
  const val SNOOZE_MILLIS = 12 * 3_600_000L
  /** An action within this time after accepting its suggestion is that suggestion's, not a habit. */
  const val SUGGESTED_WINDOW_MILLIS = 10 * 60_000L
  // Storage budget: at most [MAX_KEYS] actions, [MAX_OBSERVATIONS] observations and [MAX_FEEDBACK] of each feedback.
  const val MAX_KEYS = 80
  const val MAX_OBSERVATIONS = 40
  const val MAX_FEEDBACK = 12
  private const val DAY = 86_400_000L
  private val keyShape = Regex("[a-z0-9_.:-]{1,80}")

  enum class Origin { SPONTANEOUS, SUGGESTED }

  data class Observation(val at: Long, val tags: Set<Tag>, val origin: Origin)

  data class Feedback(
    val accepted: List<Long> = emptyList(),
    val dismissed: List<Long> = emptyList(),
    /** Decayed count of times it was shown and left alone, as of [ignoredAt]. */
    val ignored: Double = 0.0,
    val ignoredAt: Long = 0L,
    val snoozedUntil: Long = 0L,
  )

  data class KeyState(val observations: List<Observation> = emptyList(), val feedback: Feedback = Feedback())

  data class State(val keys: Map<String, KeyState> = emptyMap()) {
    val size: Int get() = keys.size
  }

  /** Why and how much: [reason] is the explanation the chip offers. */
  data class Score(val key: String, val relevance: Double, val confidence: Double, val days: Int, val tags: Set<Tag>, val reason: String)

  fun validKey(key: String) = keyShape.matches(key)

  // ------------------------------------------------------------------ learning

  fun observe(state: State, key: String, at: Long, tags: Set<Tag>, origin: Origin): State {
    if (!validKey(key)) return state
    val current = state.keys[key] ?: KeyState()
    val observations = (current.observations + Observation(at, tags, origin))
      .filter { at - it.at <= HORIZON_DAYS * DAY }.sortedBy { it.at }.takeLast(MAX_OBSERVATIONS)
    return bounded(state.copy(keys = state.keys + (key to current.copy(observations = observations))))
  }

  fun accept(state: State, key: String, at: Long): State = feedback(state, key) {
    it.copy(accepted = (it.accepted + at).takeLast(MAX_FEEDBACK), snoozedUntil = 0L)
  }

  /** «Ahora no»: hidden for [SNOOZE_MILLIS] and counted as a dismissal. */
  fun dismiss(state: State, key: String, at: Long, snooze: Boolean = true): State = feedback(state, key) {
    it.copy(dismissed = (it.dismissed + at).takeLast(MAX_FEEDBACK), snoozedUntil = if (snooze) at + SNOOZE_MILLIS else it.snoozedUntil)
  }

  /** Shown on a panel and left alone: weak negative evidence. */
  fun ignore(state: State, keys: Collection<String>, at: Long): State = keys.fold(state) { acc, key ->
    feedback(acc, key) { it.copy(ignored = decayed(it.ignored, at - it.ignoredAt, IGNORED_HALF_LIFE_DAYS) + 1.0, ignoredAt = at) }
  }

  private fun feedback(state: State, key: String, change: (Feedback) -> Feedback): State {
    if (!validKey(key)) return state
    val current = state.keys[key] ?: KeyState()
    return bounded(state.copy(keys = state.keys + (key to current.copy(feedback = change(current.feedback)))))
  }

  /** Over [MAX_KEYS], the key with the oldest activity goes first. */
  private fun bounded(state: State): State {
    if (state.keys.size <= MAX_KEYS) return state
    val keep = state.keys.entries.sortedByDescending { lastActivity(it.value) }.take(MAX_KEYS)
    return State(keep.associate { it.key to it.value })
  }

  private fun lastActivity(state: KeyState): Long = maxOf(state.observations.maxOfOrNull { it.at } ?: 0L,
    state.feedback.accepted.maxOrNull() ?: 0L, state.feedback.dismissed.maxOrNull() ?: 0L, state.feedback.ignoredAt)

  /** Removes what is older than the horizon, and keys left with nothing. */
  fun prune(state: State, now: Long): State = State(state.keys.mapValues { (_, value) ->
    val limit = now - HORIZON_DAYS * DAY
    value.copy(observations = value.observations.filter { it.at >= limit },
      feedback = value.feedback.copy(accepted = value.feedback.accepted.filter { it >= limit },
        dismissed = value.feedback.dismissed.filter { it >= limit }))
  }.filterValues { it.observations.isNotEmpty() || it.feedback.dismissed.isNotEmpty() || it.feedback.snoozedUntil > now })

  // ------------------------------------------------------------------ scoring

  /** Hidden now: snoozed, or dismissed again and again lately. Applies to the rules' chips too. */
  fun suppressed(state: State, key: String, now: Long): Boolean {
    val feedback = state.keys[key]?.feedback ?: return false
    return feedback.snoozedUntil > now || negative(feedback, now) >= SUPPRESS_DISMISSALS
  }

  private fun negative(feedback: Feedback, now: Long): Double =
    feedback.dismissed.filter { it <= now }.sumOf { decay(now - it, NEGATIVE_HALF_LIFE_DAYS) }

  /** The keys learned that qualify now, best first. */
  fun ranked(state: State, now: Circumstances): List<Score> =
    state.keys.keys.mapNotNull { score(state, it, now) }.sortedWith(compareByDescending<Score> { it.relevance }.thenByDescending { it.confidence })

  /** [key]'s score at [now], or null when it does not qualify. */
  fun score(state: State, key: String, now: Circumstances): Score? {
    val keyState = state.keys[key] ?: return null
    if (suppressed(state, key, now.at)) return null
    val minute = minuteOfDay(now.at, now.zone)
    val weekend = weekend(now.at, now.zone)
    var evidence = 0.0
    val days = HashSet<String>()
    val matched = HashSet<Tag>()
    for (o in keyState.observations) {
      if (o.origin != Origin.SPONTANEOUS || o.at > now.at || now.at - o.at > HORIZON_DAYS * DAY) continue
      val time = 1.0 - circular(minuteOfDay(o.at, now.zone), minute).toDouble() / TIME_WINDOW_MINUTES
      if (time <= 0) continue
      val day = if (weekend(o.at, now.zone) == weekend) 1.0 else 0.15
      val tags = tagFactor(o.tags, now.tags)
      val weight = decay(now.at - o.at, HALF_LIFE_DAYS) * time * day * tags
      if (weight < 0.05) continue
      evidence += weight
      days += dayOf(o.at, now.zone)
      o.tags.filter { it.contextual && it in now.tags }.let(matched::addAll)
    }
    if (evidence <= 0) return null
    val feedback = keyState.feedback
    val accepted = feedback.accepted.filter { it <= now.at }.sumOf { decay(now.at - it, HALF_LIFE_DAYS) }
    val ignored = decayed(feedback.ignored, now.at - feedback.ignoredAt, IGNORED_HALF_LIFE_DAYS)
    // Acceptances never qualify an action by themselves: at most they double the evidence it already has.
    val relevance = evidence + 0.5 * minOf(accepted, evidence) - negative(feedback, now.at) - 0.2 * ignored
    val confidence = days.size / (days.size + 2.0) * (evidence / (evidence + 1.0))
    val minDays = if (matched.isNotEmpty()) MIN_DAYS_CONTEXTUAL else MIN_DAYS
    if (days.size < minDays || relevance < MIN_RELEVANCE || confidence < MIN_CONFIDENCE) return null
    return Score(key, relevance, confidence, days.size, matched, reason(days.size, matched))
  }

  /** «Lo hiciste 4 días a esta hora, con auriculares.» */
  fun reason(days: Int, tags: Set<Tag>): String =
    "Lo hiciste $days días cerca de esta hora" + tags.sortedBy { it.ordinal }.joinToString("") { ", " + it.phrase } + "."

  /** An observation's tags against now's: matches weigh more, missing ones less. */
  internal fun tagFactor(observed: Set<Tag>, now: Set<Tag>): Double {
    var factor = 1.0
    for (tag in observed) if (tag.contextual) factor *= if (tag in now) 1.25 else 0.4
    for (tag in now) if (tag.contextual && tag !in observed) factor *= 0.8
    return factor
  }

  private fun decay(age: Long, halfLifeDays: Double): Double = 0.5.pow(age.coerceAtLeast(0L).toDouble() / (halfLifeDays * DAY))
  private fun decayed(value: Double, age: Long, halfLifeDays: Double) = if (value <= 0) 0.0 else value * decay(age, halfLifeDays)
  private fun circular(a: Int, b: Int): Int = abs(a - b).let { minOf(it, 24 * 60 - it) }
  private fun calendar(at: Long, zone: TimeZone) = Calendar.getInstance(zone).apply { timeInMillis = at }
  private fun minuteOfDay(at: Long, zone: TimeZone) = calendar(at, zone).let { it.get(Calendar.HOUR_OF_DAY) * 60 + it.get(Calendar.MINUTE) }
  private fun weekend(at: Long, zone: TimeZone) = calendar(at, zone).get(Calendar.DAY_OF_WEEK).let { it == Calendar.SATURDAY || it == Calendar.SUNDAY }
  private fun dayOf(at: Long, zone: TimeZone) = calendar(at, zone).let {
    "%04d-%02d-%02d".format(Locale.ROOT, it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
  }

  // ------------------------------------------------------------------ storage

  /** Keys, times and tags only: never a text, an app's name or a place. */
  fun encode(state: State): String = JSONObject().put("v", 1).put("keys", JSONObject().apply {
    state.keys.forEach { (key, value) ->
      put(key, JSONObject()
        .put("o", JSONArray(value.observations.map { o ->
          JSONArray().put(o.at).put(o.tags.joinToString(",") { it.id }).put(if (o.origin == Origin.SUGGESTED) 1 else 0)
        }))
        .put("a", JSONArray(value.feedback.accepted))
        .put("d", JSONArray(value.feedback.dismissed))
        .put("i", value.feedback.ignored).put("ia", value.feedback.ignoredAt).put("s", value.feedback.snoozedUntil))
    }
  }).toString()

  /** A damaged or foreign file reads as an empty state: learning starts over, nothing breaks. */
  fun decode(text: String?): State {
    if (text.isNullOrBlank()) return State()
    return runCatching {
      val keys = JSONObject(text).getJSONObject("keys")
      val out = LinkedHashMap<String, KeyState>()
      for (key in keys.keys()) {
        if (!validKey(key)) continue
        val o = keys.getJSONObject(key)
        val observations = o.optJSONArray("o")?.let { array ->
          (0 until array.length()).mapNotNull { i ->
            val row = array.optJSONArray(i) ?: return@mapNotNull null
            val at = row.optLong(0, -1L).takeIf { it > 0 } ?: return@mapNotNull null
            val tags = row.optString(1).split(',').mapNotNull(Tag::of).toSet()
            Observation(at, tags, if (row.optInt(2) == 1) Origin.SUGGESTED else Origin.SPONTANEOUS)
          }
        }.orEmpty().takeLast(MAX_OBSERVATIONS)
        fun longs(name: String) = o.optJSONArray(name)?.let { a -> (0 until a.length()).map { a.optLong(it) }.filter { it > 0 } }.orEmpty()
          .takeLast(MAX_FEEDBACK)
        out[key] = KeyState(observations, Feedback(longs("a"), longs("d"), o.optDouble("i", 0.0).takeIf { it.isFinite() && it >= 0 } ?: 0.0,
          o.optLong("ia"), o.optLong("s")))
      }
      bounded(State(out))
    }.getOrDefault(State())
  }
}

/** The few readings of a calendar event's title Ambient uses: only the kind, never the title itself. */
object AmbientRules {
  private val classWords = Regex("\\b(?:clase|clases|curso|taller|seminario|examen|parcial|lecci[oó]n|class|lesson)\\b", RegexOption.IGNORE_CASE)
  private val meetingWords = Regex("\\b(?:reuni[oó]n|meet|meeting|zoom|teams|llamada|call|entrevista|consulta|turno|sesi[oó]n)\\b",
    RegexOption.IGNORE_CASE)

  fun eventTag(title: String?): Tag = when {
    title == null -> Tag.EVENT
    classWords.containsMatchIn(title) -> Tag.CLASS
    meetingWords.containsMatchIn(title) -> Tag.MEETING
    else -> Tag.EVENT
  }
}
