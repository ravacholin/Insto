package com.example.phone

/**
 * An answer with data for the floating panel (weather, agenda, health): what it shows first and big ([headline]),
 * what it shows as detail ([rows]) and where the data comes from ([source]). [spoken] is the full sentence, the same
 * text the panel had before: TalkBack reads it and the panel's status keeps it. Pure: nothing here touches Android.
 *
 * [actions] (and a row's [Row.action]) operate on the data shown, deterministically: each one is a structured command
 * built from that data (a day, a real event id, the query itself), run like any local order, never text for an AI
 * to interpret again. Few of them, only the pertinent ones ([InfoActions]).
 */
data class InfoAnswer(
  val kind: Kind,
  /** What was asked, short: «Temperatura», «Probabilidad de lluvia», «Tu agenda». */
  val label: String,
  /** The datum itself, big: «24,3 °C», «20–40 %». Null when there is no published number to show. */
  val headline: String? = null,
  /** One line under the headline: where or when it applies («en Buenos Aires», «esta tarde, de 12 a 18 h»). */
  val caption: String? = null,
  val rows: List<Row> = emptyList(),
  /** «SMN · medición de las 12:00»; null when it says nothing new. */
  val source: String? = null,
  val spoken: String,
  val actions: List<InfoAction> = emptyList(),
  val weatherCondition: WeatherCondition? = null,
  /** The sky was read after sunset: a clear or partly cloudy sky shows the moon instead of the sun. */
  val weatherAtNight: Boolean = false,
  /** What touching the datum itself (label, headline, caption, pictogram) does: the weather opens the SMN app. */
  val openAction: InfoAction? = null,
  val weatherLocation: WeatherLocationCard? = null,
  /**
   * A message to review before it goes (1.46.0, «avisale a X que llego»): the card shows [draftAction]'s text in an
   * editable field and its button sends what the field holds, the only way it is sent.
   */
  val draft: String? = null,
  val draftAction: InfoAction.SendDraft? = null,
  /** How the rain goes, stretch by stretch (1.118.0). */
  val rainStrip: com.example.phone.nowcast.RainStrip? = null,
  /** Where the card shows the radar (1.120.0). The image is read by the card itself. */
  val radar: com.example.phone.nowcast.RadarAsk? = null,
  /** The [card] this one completes (1.126.0), when it is not the first of its request. */
  val completes: String? = null,
) {
  /** Which card it is, however many times it is completed: it is animated and read aloud once. */
  val card: String get() = completes ?: spoken
  /** Whether this only completes [other], which was already shown. */
  fun completes(other: InfoAnswer?): Boolean = other != null && completes != null && completes == other.card

  enum class Kind { TEMPERATURE, RAIN, FORECAST, AGENDA, TEXT }

  enum class WeatherCondition { CLEAR, PARTLY_CLOUDY, CLOUDY, RAIN, THUNDERSTORM, WIND, FOG, SNOW }

  /** A detail line: an optional [lead] (a name or an hour), the [text] and an optional [note] below it. */
  data class Row(val lead: String?, val text: String, val note: String? = null, val action: InfoAction? = null)

  companion object {
    /** Non-breaking space: «24,3 °C» and «40 %» never break apart. */
    const val NBSP = " "

    /** A plain answer, one row per line of [text], for answers without a number of their own. */
    fun text(label: String, text: String, source: String? = null): InfoAnswer = InfoAnswer(
      Kind.TEXT, label, rows = text.lines().map { it.trim() }.filter { it.isNotEmpty() }.map { Row(null, it) },
      source = source, spoken = text,
    )

    fun celsius(value: String) = "$value${NBSP}°C"
    fun percent(value: Int) = "$value$NBSP%"
    fun percentRange(min: Int, max: Int) = if (min == max) percent(min) else "$min–$max$NBSP%"
  }
}

/** An action on the data of an [InfoAnswer] or a result card. Typed, so nothing is ever re-read from text. */
sealed interface InfoAction {
  val label: String

  /** A structured command, run as a new local request: its checks, permissions and confirmations apply. */
  data class Run(override val label: String, val command: PhoneCommand, val refreshWeather: Boolean = false) : InfoAction

  /** One calendar event by its real id (never looked up again by title): handed to the calendar app. */
  data class OpenEvent(override val label: String, val eventId: Long, val beginMillis: Long, val endMillis: Long) : InfoAction

  /** The person's reminders, answered on the panel as «¿Qué recordatorios tengo?» (1.39.0, the day's briefing). */
  data class ShowReminders(override val label: String) : InfoAction

  /** «Enviar» under an editable draft (1.46.0): [command] carries the text as the field holds it when touched. */
  data class SendDraft(override val label: String, val command: PhoneCommand.Arrival) : InfoAction

  /** «Otro…» (1.46.0): [text] goes to the panel's field to be finished and sent, as if typed; nothing runs. */
  data class Prefill(override val label: String, val text: String) : InfoAction
}

/** Metadata for the weather panel. Location and station describe different places. */
data class WeatherLocationCard(
  val mode: String,
  val location: String,
  val station: String?,
  val observationAge: String?,
  val expires: String?,
  val note: String?,
  val explicitPlace: String? = null,
) {
  val refresh get() = InfoAction.Run("Actualizar ubicación", WeatherIntentParser.locationCommand("refresh"))
  val modes get() = listOf(
    InfoAction.Run("Habitual", WeatherIntentParser.locationCommand("habitual")),
    InfoAction.Run("Adaptativo", WeatherIntentParser.locationCommand("adaptive")),
    InfoAction.Run("Viaje hasta desactivarlo", WeatherIntentParser.locationCommand("travel")),
    InfoAction.Run("Viaje por 24 horas", WeatherIntentParser.locationCommand("travel", "86400")),
    InfoAction.Run("Viaje por 7 días", WeatherIntentParser.locationCommand("travel", "604800")),
    InfoAction.Run("Desactivar Viaje", WeatherIntentParser.locationCommand("end")),
  ) + listOfNotNull(explicitPlace?.let {
    InfoAction.Run("Guardar esta localidad como habitual", WeatherIntentParser.locationCommand("save_home", it))
  })
}
