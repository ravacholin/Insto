package com.example.phone

import java.util.Calendar
import java.util.TimeZone

/**
 * «Otra vez», «lo mismo que ayer»: a short, complete phrase that asks to run again something the panel already did.
 * Read locally and deterministically, never by a model. Anything more («otra vez la alarma pero a las 8», «no lo
 * hagas otra vez») is not a repetition: it follows the usual path. Not the voice correction of 1.38.0
 * ([ActionCorrection]), which changes one value of the last action.
 */
sealed interface RepeatRequest {
  /** «Otra vez», «de nuevo», «lo mismo»: the last finished panel action. */
  data object Last : RepeatRequest
  /** «Lo de ayer» (around this time of day) or «lo mismo que anoche» ([night], 18:00 to 04:00). */
  data class Yesterday(val night: Boolean) : RepeatRequest
}

object ActionRepeatParser {
  private val lead = Regex("^(?:(?:che|dale|bueno|a ver) )+")
  private val courtesy = Regex(" (?:por favor|porfa|por fa)$")
  private val last = setOf(
    "otra vez", "de nuevo", "repetilo", "repetila", "repeti", "repeti lo ultimo", "repeti la ultima", "repetir lo ultimo",
    "lo mismo", "hace lo mismo", "hacelo otra vez", "hacelo de nuevo", "lo mismo otra vez", "otra vez lo mismo",
    "repetilo otra vez", "lo mismo de nuevo",
  )
  private val yesterday = setOf("lo mismo que ayer", "lo mismo de ayer", "lo de ayer", "hace lo mismo que ayer", "hace lo de ayer")
  private val lastNight = setOf("lo mismo que anoche", "lo mismo de anoche", "lo de anoche", "hace lo mismo que anoche", "hace lo de anoche")

  fun parse(text: String): RepeatRequest? {
    val s = PhoneCommandParser.normalize(text).replace(lead, "").replace(courtesy, "").trim()
    return when (s) {
      in last -> RepeatRequest.Last
      in yesterday -> RepeatRequest.Yesterday(night = false)
      in lastNight -> RepeatRequest.Yesterday(night = true)
      else -> null
    }
  }
}

/** Which recorded panel action a repetition runs again, and which never do. Pure: the caller reads the history. */
object ActionRepeatPolicy {
  const val LAST_WINDOW_MILLIS = 12 * 3_600_000L
  const val YESTERDAY_WINDOW_MILLIS = 90 * 60_000L
  const val NIGHT_FROM_HOUR = 18
  const val NIGHT_UNTIL_HOUR = 4
  const val MAX_CHOICES = 3
  const val REFUSED = "Eso no lo repito; pedímelo de nuevo."
  const val NOTHING = "No encuentro nada para repetir."

  fun prompt(summary: String) = "Repetir: $summary"

  sealed interface Selection {
    data class One(val entry: PanelHistory.Entry) : Selection
    /** Several different actions fit: offered to tap, never chosen alone. At most [MAX_CHOICES], closest first. */
    data class Choices(val entries: List<PanelHistory.Entry>) : Selection
    /** The action that fits is one that is never repeated (a call, a message, a file, Instinct, a failure). */
    data object Refused : Selection
    /**
     * The last thing was a chained request (1.39.0): every one of its steps, in order. Only when all of them are in
     * the history, ended well and can be repeated; otherwise the chain is [Refused].
     */
    data class Chain(val entries: List<PanelHistory.Entry>) : Selection
    data object Nothing : Selection
  }

  /**
   * Whether [command] may be run again by voice. Calls, messages, files, deleting events, Instinct's orders and
   * anything sent to Instinct never are; most of them are not even in the history ([PanelHistoryPolicy.recordable]).
   */
  fun repeatable(command: PhoneCommand): Boolean = PanelHistoryPolicy.recordable(command) && when (command) {
    is PhoneCommand.Platform -> command.action !in setOf(PlatformAction.INSTINCT_CAPABILITY, PlatformAction.DIALER_OPEN,
      PlatformAction.FILES_BROWSE, PlatformAction.CALENDAR_DELETE)
    else -> true
  }

  /** Ended in «Hecho» or «Se lo pasé a la app»: never «No se pudo» nor «No pude confirmarlo». */
  fun finished(entry: PanelHistory.Entry): Boolean =
    entry.verdict == OutcomeVerdict.VERIFIED || entry.verdict == OutcomeVerdict.NOT_OBSERVABLE

  /**
   * [entries]: the panel's history. [otherAt]: when the panel last did something the history does not keep (a message,
   * a call, a request sent to Instinct), if known; when it is newer than every entry, «otra vez» refers to it.
   */
  fun select(request: RepeatRequest, entries: List<PanelHistory.Entry>, now: Long, zone: TimeZone = TimeZone.getDefault(),
    otherAt: Long? = null): Selection = when (request) {
    RepeatRequest.Last -> last(entries, now, otherAt)
    is RepeatRequest.Yesterday -> yesterday(request.night, entries, now, zone)
  }

  private fun last(entries: List<PanelHistory.Entry>, now: Long, otherAt: Long?): Selection {
    val newest = entries.filter { it.at <= now }.maxByOrNull { it.at }
    val other = otherAt?.takeIf { it <= now && now - it <= LAST_WINDOW_MILLIS }
    if (other != null && (newest == null || other >= newest.at)) return Selection.Refused
    if (newest == null || now - newest.at > LAST_WINDOW_MILLIS) return Selection.Nothing
    newest.chain?.let { chain -> return chain(chain, entries) }
    return if (finished(newest) && repeatable(newest.command)) Selection.One(newest) else Selection.Refused
  }

  /** A whole chain, or [Selection.Refused] when a step is missing, failed or is never repeated. */
  private fun chain(chain: PanelHistory.ChainStep, entries: List<PanelHistory.Entry>): Selection {
    val steps = entries.filter { it.chain?.id == chain.id }.sortedBy { it.chain!!.index }.distinctBy { it.chain!!.index }
    if (steps.size != chain.size || steps.any { !finished(it) || !repeatable(it.command) }) return Selection.Refused
    return Selection.Chain(steps)
  }

  private fun yesterday(night: Boolean, entries: List<PanelHistory.Entry>, now: Long, zone: TimeZone): Selection {
    val today = startOfDay(now, zone)
    val yesterday = (today.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, -1) }
    val target = (Calendar.getInstance(zone).apply { timeInMillis = now }).let { at ->
      (yesterday.clone() as Calendar).apply {
        set(Calendar.HOUR_OF_DAY, at.get(Calendar.HOUR_OF_DAY)); set(Calendar.MINUTE, at.get(Calendar.MINUTE))
      }.timeInMillis
    }
    val window = if (night) {
      val from = (yesterday.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, NIGHT_FROM_HOUR) }.timeInMillis
      val until = (today.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, NIGHT_UNTIL_HOUR) }.timeInMillis
      from until minOf(until, now + 1)
    } else {
      maxOf(yesterday.timeInMillis, target - YESTERDAY_WINDOW_MILLIS) until
        minOf(today.timeInMillis, target + YESTERDAY_WINDOW_MILLIS + 1)
    }
    // A step of a chain is never repeated alone: «lo de ayer» offers single actions only.
    val candidates = entries.filter { it.at in window && finished(it) && it.chain == null }
    if (candidates.isEmpty()) return Selection.Nothing
    val reference = if (night) now else target
    val repeatable = candidates.filter { repeatable(it.command) }
      .sortedWith(compareBy<PanelHistory.Entry> { Math.abs(it.at - reference) }.thenByDescending { it.at })
      .distinctBy { it.command }
    return when {
      repeatable.isEmpty() -> Selection.Refused
      repeatable.size == 1 -> Selection.One(repeatable.single())
      else -> Selection.Choices(repeatable.take(MAX_CHOICES))
    }
  }

  private fun startOfDay(now: Long, zone: TimeZone): Calendar = Calendar.getInstance(zone).apply {
    timeInMillis = now
    set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
  }
}

/**
 * When the panel last finished something the history does not keep or that is never repeated (a message, a call, a
 * request sent to Instinct): process-wide and in memory only, so «otra vez» right after it is refused instead of
 * repeating an older action.
 */
object ActionRepeatMemory {
  @Volatile var otherAt: Long? = null
    private set

  fun markOther(at: Long = System.currentTimeMillis()) { otherAt = at }
  fun clear() { otherAt = null }
}
