package com.example.phone

/** «Seguir escuchando después de responder» (1.40.0), in Voz e IA. Stored by name in the assistant's preferences. */
enum class FollowUpMode(val label: String) {
  NEVER("Nunca"),
  /** The default: with headphones, or with the screen off or the lock screen showing. */
  PRIVATE("Con auriculares o bloqueado"),
  ALWAYS("Siempre");

  companion object {
    fun of(stored: String?): FollowUpMode = entries.firstOrNull { it.name == stored } ?: PRIVATE
  }
}

/**
 * When the panel's microphone reopens by itself for a short follow-up (pure). Only after an answer read aloud or a
 * question of the panel (a clarification, a draft missing a datum, the choice of a contact); never after a message, a
 * call, something sent to Instinct, a shared text or an error, nor while an alarm rings. At most [MAX_STREAK] times in
 * a row; a touch on the screen or closing the panel ends it.
 */
object FollowUpPolicy {
  /** How long the reopened microphone waits for a voice; the silence wait of a started recording is not shortened. */
  const val LISTEN_MILLIS = 6_000L
  const val MAX_STREAK = 3

  enum class Trigger { SPOKEN_ANSWER, QUESTION }

  data class Facts(
    val headphones: Boolean,
    /** The screen is off or the lock screen is showing. */
    val locked: Boolean,
    val alarm: Boolean,
    /** The panel shows an error. */
    val error: Boolean,
    /** What came last was a message, a call, Instinct or a shared text. */
    val excluded: Boolean,
    /** Times the microphone reopened in a row without a touch. */
    val streak: Int,
    val panelOpen: Boolean = true,
  )

  @Suppress("UNUSED_PARAMETER")
  fun reopen(mode: FollowUpMode, trigger: Trigger, facts: Facts): Boolean {
    if (mode == FollowUpMode.NEVER || !facts.panelOpen) return false
    if (facts.alarm || facts.error || facts.excluded || facts.streak >= MAX_STREAK) return false
    return when (mode) {
      FollowUpMode.ALWAYS -> true
      FollowUpMode.PRIVATE -> facts.headphones || facts.locked
      FollowUpMode.NEVER -> false
    }
  }
}

/**
 * What the last answer was about, for a short follow-up within [FollowUpResolver.CONTEXT_MILLIS] (in memory only):
 * the weather ([weather] with its day and place), the agenda, a list, or an action a voice correction can change.
 */
data class FollowUpContext(
  val kind: Kind,
  val at: Long,
  /** The weather query that was answered. */
  val weather: PhoneCommand.Platform? = null,
  val listKey: String? = null,
) {
  enum class Kind { WEATHER, AGENDA, LIST, ACTION }

  companion object {
    fun weather(command: PhoneCommand.Platform, at: Long) = FollowUpContext(Kind.WEATHER, at, weather = command)
    fun agenda(at: Long) = FollowUpContext(Kind.AGENDA, at)
    fun list(key: String, at: Long) = FollowUpContext(Kind.LIST, at, listKey = key)
    fun action(at: Long) = FollowUpContext(Kind.ACTION, at)
  }
}

/** What a follow-up becomes: a weather query to run, a request to route as if it had been said whole, or nothing. */
sealed interface FollowUp {
  data class Weather(val command: PhoneCommand.Platform) : FollowUp
  data class Request(val text: String) : FollowUp
}

/**
 * Short follow-ups with context (pure): «¿y mañana?», «¿y el finde?», «¿y en Rosario?» after the weather; «¿y mañana?»,
 * «¿y el lunes?» after the agenda; «¿falta mucho para que pare?» after an answer about the rain; «agregá también café» after a list. A correction of an alarm, a timer or a temporary
 * mode («mejor a las 8», «que sean veinte») is read by [ActionCorrectionParser] on the usual path. Without a valid
 * context, or for anything else, null: the phrase follows the usual path.
 */
object FollowUpResolver {
  const val CONTEXT_MILLIS = 120_000L

  private val lead = Regex("^(?:y que tal|y como (?:va a estar|esta|viene)|y el tiempo|y el clima|y|e)\\b\\s*")
  /** Arguments of the rain query whose answer is about something else. */
  private val notRain = setOf("alerts", "storms", "laundry")
  private val days = Regex("^(?:para |el |la )?(hoy|manana|pasado manana|finde|fin de semana|lunes|martes|miercoles|jueves|viernes|sabado|domingo)$")
  private val place = Regex("^(?:en|para) ([a-z][a-z ]{1,40})$")

  fun resolve(text: String, context: FollowUpContext?, now: Long): FollowUp? {
    if (context == null || now - context.at !in 0..CONTEXT_MILLIS) return null
    if (text.length > 80 || RequestSafetyPolicy.refusal(text) != null) return null
    val s = PhoneCommandParser.normalize(text)
    // «Agregá también café» after a list is read by the notes themselves ([NotesCommandParser] with the list's context).
    if (context.kind == FollowUpContext.Kind.LIST) return null
    context.weather?.takeIf { it.action == PlatformAction.WEATHER_RAIN && it.argument !in notRain && WeatherIntentParser.asksWhenItStops(text) }?.let {
      return FollowUp.Weather(it.copy(argument = if (WeatherIntentParser.rainHere(it.argument)) WeatherIntentParser.stopHere(it.argument!!) else "stop"))
    }
    val leadMatch = lead.find(s) ?: return null
    if (leadMatch.value.isBlank()) return null
    val rest = s.substring(leadMatch.range.last + 1).trim()
    return when (context.kind) {
      FollowUpContext.Kind.WEATHER -> weather(rest, context.weather ?: return null, now)
      FollowUpContext.Kind.AGENDA -> days.matchEntire(rest)?.groupValues?.get(1)?.takeIf { it !in setOf("finde", "fin de semana") }
        ?.let { day -> FollowUp.Request(if (day in setOf("hoy", "manana", "pasado manana")) "¿qué tengo $day?" else "¿qué tengo el $day?") }
      else -> null
    }
  }

  private fun weather(rest: String, last: PhoneCommand.Platform, now: Long): FollowUp? {
    val lastPlace = last.content?.takeIf { it.isNotBlank() }
    // 1.106.0: any of the next days or the weekend, for the place just asked.
    WeatherDays.parse(rest.removePrefix("la "), java.util.Calendar.getInstance().apply { timeInMillis = now })?.let { day ->
      return when (day) {
        is WeatherDays.Day.At -> FollowUp.Weather(WeatherIntentParser.forecastCommand(day.argument, lastPlace))
        // A day out of reach: the usual answer says why.
        is WeatherDays.Day.Not -> FollowUp.Request("pronóstico ${if (rest.startsWith("para ")) rest else "para $rest"}")
      }
    }
    val named = place.matchEntire(rest)?.groupValues?.get(1)?.trim() ?: return null
    if (!WeatherIntentParser.validPlace(named)) return null
    return FollowUp.Weather(when (last.action) {
      PlatformAction.WEATHER_FORECAST -> WeatherIntentParser.forecastCommand(last.argument ?: WeatherIntentParser.TODAY, named)
      PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN ->
        last.copy(content = named, argument = if (WeatherIntentParser.rainHere(last.argument)) last.argument?.substringBefore(':')?.removeSuffix("_here") else last.argument)
      else -> return null
    })
  }
}
