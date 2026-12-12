package com.example.phone

import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import org.json.JSONObject

/**
 * «Hasta que…» (1.48.0): a temporary mode or a scene that ends on a condition instead of a duration. Only triggers that
 * already exist: the end of a calendar event ([SceneSuggestionRules.own] rules), arriving at or leaving «casa» or
 * «trabajo» ([PlaceRules], [PlaceTriggers]) and disconnecting the headphones ([PhoneEvent.HEADPHONES_OFF]). This file is
 * the pure part: the condition, its words, its cap, the grammar and the decision. [UntilWatch] reads the phone.
 */
enum class UntilKind { EVENT_END, ARRIVE, LEAVE, HEADPHONES_OFF }

/**
 * The condition kept with the lease ([ModeLease.until], [SceneLease.until]). [place] is «casa» or «trabajo»; [event]
 * and [eventEnd] are the calendar instance chosen, set once it is bound ([UntilRules.bind]). Nothing else: never a
 * title, an address or a name.
 */
data class UntilCondition(
  val kind: UntilKind,
  val place: String? = null,
  val event: String? = null,
  val eventEnd: Long? = null,
) {
  /** An event's condition knows which event it waits for. */
  val bound: Boolean get() = kind != UntilKind.EVENT_END || (event != null && eventEnd != null)

  /** As the state reminders and Instinct's triggers read it ([ContextCondition.matches]). */
  internal fun context(): ContextCondition = when (kind) {
    UntilKind.EVENT_END -> ContextCondition(ContextSignal.CALENDAR, expected = false)
    UntilKind.ARRIVE -> PlaceRules.arrive(placeOf())
    UntilKind.LEAVE -> PlaceRules.leave(placeOf())
    UntilKind.HEADPHONES_OFF -> ContextCondition(ContextSignal.HEADPHONES, expected = false)
  }

  internal fun placeOf(): Place = Place.alias(place.orEmpty()) ?: Place.HOME

  fun json(): JSONObject = JSONObject().put("kind", kind.name).apply {
    place?.let { put("place", it) }
    event?.let { put("event", it) }
    eventEnd?.let { put("eventEnd", it) }
  }

  companion object {
    /** Strict, like [PhoneCommandCodec]: an unknown field, a place other than casa/trabajo or a half-bound event is refused. */
    fun of(o: JSONObject): UntilCondition {
      require(o.keys().asSequence().all { it in setOf("kind", "place", "event", "eventEnd") }) { "Campos no admitidos" }
      val kind = UntilKind.valueOf(o.getString("kind"))
      val place = if (o.has("place")) o.getString("place") else null
      val event = if (o.has("event")) o.getString("event").also { require(it.isNotBlank() && it.length <= 200) } else null
      val end = if (o.has("eventEnd")) o.getLong("eventEnd").also { require(it > 0) } else null
      when (kind) {
        UntilKind.ARRIVE, UntilKind.LEAVE -> require(place in SceneSuggestion.PLACES && event == null && end == null)
        UntilKind.EVENT_END -> require(place == null && (event == null) == (end == null))
        UntilKind.HEADPHONES_OFF -> require(place == null && event == null && end == null)
      }
      return UntilCondition(kind, place, event, end)
    }

    /** Lenient, for the leases on disk: a condition that does not read is no condition (the cap still ends it). */
    fun read(o: JSONObject?): UntilCondition? = o?.let { runCatching { of(it) }.getOrNull() }
  }
}

/** The cap, the choice of the event and what happens when the phone is read. Pure. */
object UntilRules {
  /** A place or the headphones: 4 hours at most. */
  const val CAP_MILLIS = 4 * 60 * 60_000L
  const val CAP_SECONDS = (CAP_MILLIS / 1000).toInt()
  /** An event: its end plus 15 minutes at most. */
  const val EVENT_GRACE_MILLIS = 15 * 60_000L
  /** «El próximo que empieza en ≤10 min». */
  const val EVENT_SOON_MILLIS = 10 * 60_000L

  /** The cap of a condition that started at [start]: whatever happens, the mode ends then. */
  fun capAt(until: UntilCondition, start: Long): Long =
    if (until.kind == UntilKind.EVENT_END) (until.eventEnd ?: start) + EVENT_GRACE_MILLIS else start + CAP_MILLIS

  /**
   * The events that can end a mode now: the person's own timed ones ([SceneSuggestionRules.own]: never a subscription,
   * an all-day, a declined or a canceled event) in progress or starting within [EVENT_SOON_MILLIS]. By start.
   */
  fun candidates(rows: List<SceneSuggestionRules.CalendarRow>, now: Long): List<SceneSuggestionRules.CalendarRow> =
    rows.filter { SceneSuggestionRules.own(it) && it.end > now && it.begin <= now + EVENT_SOON_MILLIS && it.end > it.begin }
      .distinctBy { it.key }.sortedBy { it.begin }

  sealed interface Binding {
    data class Bound(val until: UntilCondition) : Binding
    /** Two or more fit: chips to choose. */
    data class Choose(val rows: List<SceneSuggestionRules.CalendarRow>) : Binding
    data class Rejected(val message: String) : Binding
  }

  /** Which event [until] waits for, chosen among [rows] (already read from the calendar) at [now]. */
  fun bind(until: UntilCondition, rows: List<SceneSuggestionRules.CalendarRow>?, now: Long): Binding {
    if (until.bound) return Binding.Bound(until)
    if (rows == null) return Binding.Rejected(UntilText.NO_CALENDAR)
    val found = candidates(rows, now)
    return when (found.size) {
      0 -> Binding.Rejected(UntilText.NO_EVENT)
      1 -> Binding.Bound(bindTo(until, found.single()))
      else -> Binding.Choose(found)
    }
  }

  fun bindTo(until: UntilCondition, row: SceneSuggestionRules.CalendarRow) = until.copy(event = row.key, eventEnd = row.end)

  /**
   * Refused before anything changes: the condition already holds («hasta que llegue a casa» at home), so the mode
   * would end at once. [present]: at the condition's place now (null: unknown); [headphones]: connected now.
   */
  fun startProblem(until: UntilCondition, present: Boolean?, headphones: Boolean?): String? = when (until.kind) {
    UntilKind.ARRIVE -> if (present == true) "Ya estás ${until.placeOf().let { if (it == Place.HOME) "en casa" else "en el trabajo" }}. No cambié nada." else null
    UntilKind.LEAVE -> if (present == false) "No estás ${until.placeOf().let { if (it == Place.HOME) "en casa" else "en el trabajo" }} ahora. No cambié nada." else null
    UntilKind.HEADPHONES_OFF -> if (headphones == false) "No veo auriculares conectados. No cambié nada." else null
    UntilKind.EVENT_END -> null
  }

  /** Whether the condition holds, from what the phone says now; null when it cannot be read (then only the cap ends it). */
  fun met(until: UntilCondition, now: Long, eventEnd: Long?, places: Map<Int, Boolean>?, headphones: Boolean?): Boolean? = when (until.kind) {
    UntilKind.EVENT_END -> eventEnd?.let { now >= it }
    UntilKind.ARRIVE, UntilKind.LEAVE -> until.context().matches(ContextSnapshot(places = places))
    UntilKind.HEADPHONES_OFF -> until.context().matches(ContextSnapshot(headphones = headphones))
  }

  enum class Ending { CONDITION, CAP, WAIT }

  /**
   * «Lo que llegue primero». [conditionAt]: when the condition happened, when known (an event's end); a condition seen
   * only after the cap, without knowing when it happened, counts as the cap.
   */
  fun decide(capAt: Long, now: Long, met: Boolean?, conditionAt: Long? = null): Ending = when {
    met == true && (conditionAt ?: now) < capAt -> Ending.CONDITION
    now >= capAt -> Ending.CAP
    met == true -> Ending.CAP
    else -> Ending.WAIT
  }

  /** When to read the phone again (the lease's own alarm): the cap, the event's end, a wifi departure about to count. */
  fun nextCheck(capAt: Long, eventEnd: Long?, placeCheck: Long?, now: Long): Long =
    listOfNotNull(capAt, eventEnd, placeCheck).filter { it > now }.minOrNull() ?: capAt
}

/** The words of «hasta que…» on the card, the «Ahora» strip, the mode's notice and the event chips. */
object UntilText {
  const val NO_EVENT = "No veo ningún evento ahora."
  const val NO_CALENDAR = "Para terminar con un evento, permití que Insto lea el calendario."
  const val SEVERAL = "Veo más de un evento ahora. Pedilo solo, sin otros pasos, para elegir cuál."
  const val CHOOSE = "¿Hasta que termine cuál?"
  const val UNSUPPORTED = "Solo puedo terminar un modo cuando termina un evento, cuando llegás o salís de casa o del trabajo, " +
    "o cuando te sacás los auriculares. Por ejemplo: «no molestar hasta que llegue a casa» o «modo clase hasta que termine la clase»."

  /** «llegues a casa», «salgas del trabajo», «termine el evento», «te saques los auriculares». */
  fun condition(until: UntilCondition): String = when (until.kind) {
    UntilKind.EVENT_END -> "termine el evento"
    UntilKind.ARRIVE -> "llegues ${until.placeOf().at}"
    UntilKind.LEAVE -> "salgas ${until.placeOf().from}"
    UntilKind.HEADPHONES_OFF -> "te saques los auriculares"
  }

  /** «(o 4 h como máximo, 18:40)». */
  fun cap(until: UntilCondition, capAt: Long, zone: TimeZone = TimeZone.getDefault()): String =
    if (until.kind == UntilKind.EVENT_END) "(o 15 min después como máximo, ${clock(capAt, zone)})"
    else "(o 4 h como máximo, ${clock(capAt, zone)})"

  /** «No molestar hasta que llegues a casa (o 4 h como máximo, 18:40).» */
  fun card(label: String, until: UntilCondition, capAt: Long, zone: TimeZone = TimeZone.getDefault()): String =
    "$label hasta que ${condition(until)} ${cap(until, capAt, zone)}."

  /** The «Ahora» strip when the condition can no longer be watched: «No puedo ver cuándo llegás; termina 18:40.» */
  fun blind(until: UntilCondition, capAt: Long, zone: TimeZone = TimeZone.getDefault()): String = "No puedo ver " + when (until.kind) {
    UntilKind.EVENT_END -> "el evento"
    UntilKind.ARRIVE -> "cuándo llegás"
    UntilKind.LEAVE -> "cuándo salís"
    UntilKind.HEADPHONES_OFF -> "cuándo te sacás los auriculares"
  } + "; termina ${clock(capAt, zone)}."

  /** 1.73.0: the check itself failed: «No pude comprobar si veo cuándo llegás; termina 18:40.» Never «watched». */
  fun unchecked(until: UntilCondition, capAt: Long, zone: TimeZone = TimeZone.getDefault()): String =
    "No pude comprobar si veo " + when (until.kind) {
      UntilKind.EVENT_END -> "el evento"
      UntilKind.ARRIVE -> "cuándo llegás"
      UntilKind.LEAVE -> "cuándo salís"
      UntilKind.HEADPHONES_OFF -> "cuándo te sacás los auriculares"
    } + "; termina ${clock(capAt, zone)}."

  /** A chip to choose the event: «Clase · hasta las 18:30». */
  fun choice(row: SceneSuggestionRules.CalendarRow, zone: TimeZone = TimeZone.getDefault()): String =
    "${row.title.ifBlank { "Evento" }.take(40)} · hasta las ${clock(row.end, zone)}"

  fun clock(at: Long, zone: TimeZone = TimeZone.getDefault()): String = Calendar.getInstance(zone).apply { timeInMillis = at }
    .let { "%d:%02d".format(Locale.ROOT, it.get(Calendar.HOUR_OF_DAY), it.get(Calendar.MINUTE)) }
}

/**
 * The grammar, on the canonical request: only «[modo o escena] hasta que [condición conocida]». The left side is read by
 * the usual grammar as a temporary mode or a scene ([mode]); anything else (another action, an unknown left side) is
 * not this form and keeps today's path, where «hasta que» stays refused. A known form with an unknown condition («hasta
 * que llueva») is refused here with examples.
 */
object UntilParser {
  private val shape = Regex("^(.+?) hasta que (.+)$")
  private val event = Regex("^(?:se )?(?:termine|acabe|finalice|termina) (?!de )(?:el |la |mi |esta |este |los |las )?[a-z0-9 ]{1,40}$")
  private val headphones = Regex("^(?:me )?(?:saque|quite|desconecte|saco) (?:los |mis )?(?:auriculares|auris|audifonos|cascos)$|" +
    "^(?:se )?desconecten (?:los |mis )?(?:auriculares|auris|audifonos|cascos)$")

  fun parse(s: String, mode: (String) -> PhoneCommand?): PhoneRoute? {
    val match = shape.matchEntire(s.trim().trimEnd('.', '!')) ?: return null
    val command = mode(match.groupValues[1].trim()) ?: return null
    val until = condition(match.groupValues[2].trim()) ?: return PhoneRoute.Unsupported(UntilText.UNSUPPORTED)
    return attach(command, until)?.let { PhoneRoute.Local(it) }
  }

  /** «termine la clase», «llegue a casa», «salga del trabajo», «me saque los auriculares»; null for anything else. */
  fun condition(text: String): UntilCondition? {
    if (headphones.matches(text)) return UntilCondition(UntilKind.HEADPHONES_OFF)
    PlaceRules.spoken(text)?.let { c ->
      val place = PlaceRules.place(c) ?: return null
      // «Hasta que esté en casa» is arriving there.
      return UntilCondition(if (c.expected || PlaceRules.isPresence(c)) UntilKind.ARRIVE else UntilKind.LEAVE, place.alias)
    }
    if (event.matches(text)) return UntilCondition(UntilKind.EVENT_END)
    return null
  }

  /** The mode with its condition: a temporary mode without a fixed end, or a scene being started. */
  fun attach(command: PhoneCommand, until: UntilCondition): PhoneCommand? = when (command) {
    is PhoneCommand.TemporaryMode -> if (command.deadlineMillis == null && command.until == null)
      command.copy(seconds = UntilRules.CAP_SECONDS, until = until) else null
    is PhoneCommand.Scene -> if (!command.end && command.until == null) command.copy(seconds = 0, until = until) else null
    else -> null
  }

  /**
   * The usual grammar's reading of the left side: a scene by its name ([SceneParser]) or a temporary mode, read as it
   * would be «durante una hora» (the hour is replaced by the cap). Nothing new: the same words that work today.
   */
  fun modeReader(parse: (String) -> PhoneRoute, scenes: List<SceneParser.Entry> = SceneParser.entries): (String) -> PhoneCommand? = { left ->
    (SceneParser.parse(left, scenes) as? PhoneRoute.Local)?.command?.takeIf { it is PhoneCommand.Scene && !it.end && it.seconds == 0 }
      ?: (parse("$left durante una hora") as? PhoneRoute.Local)?.command
        ?.takeIf { it is PhoneCommand.TemporaryMode && it.seconds == 3600 && it.deadlineMillis == null && it.until == null }
  }

  /** Whether [canonical] is exactly this form, with a known condition: [RequestSafetyPolicy] lets only it through. */
  fun accepts(canonical: String): Boolean =
    canonical.contains(" hasta que ") && parse(canonical, modeReader(PhoneCommandParser()::parse)) is PhoneRoute.Local

  /** A command that ends on a condition: never from Instinct, never inside a routine. */
  fun carries(command: PhoneCommand): Boolean =
    command is PhoneCommand.TemporaryMode && command.until != null || command is PhoneCommand.Scene && command.until != null
}
