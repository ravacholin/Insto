package com.example.ui

import android.app.Application
import com.example.phone.BriefingDay
import com.example.phone.DayBriefing
import com.example.phone.DayBriefingSources
import com.example.phone.InfoAnswer
import com.example.phone.WeatherIntentParser
import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherQueries
import com.example.session.SessionState
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * «¿Cómo viene el día?» on the panel (1.39.0): the sources read off the main thread, the SMN asked at the same time;
 * if the weather takes more than [DayBriefing.WEATHER_WAIT_MILLIS] the card is shown without it and completed when
 * it arrives (same request, same card). No AI, nothing sent but the SMN query the weather already makes.
 */
internal class DayBriefingPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val weather: WeatherQueries,
  private val generation: () -> Long,
  private val state: () -> FloatingAssistantState,
  private val show: (FloatingAssistantState) -> Unit,
  private val transition: (SessionState) -> Unit,
) {
  fun answer(day: BriefingDay) {
    val request = generation()
    show(state().copy(mode = FloatingMode.SENDING, status = "Armando el resumen…", error = null))
    scope.launch {
      val forecast = WeatherIntentParser.forecastCommand(if (day == BriefingDay.TODAY) WeatherIntentParser.TODAY else WeatherIntentParser.TOMORROW)
      val pending = async { runCatching { weather.answer(forecast) }.getOrElse { if (it is CancellationException) throw it; null } }
      val (sources, parts) = withContext(Dispatchers.IO) {
        DayBriefingSources.noteAsked(app)
        DayBriefingSources.read(app) to InicioLayoutStore(app).read().briefing
      }
      val early = withTimeoutOrNull(DayBriefing.WEATHER_WAIT_MILLIS) { pending.await() }
      if (generation() != request) { pending.cancel(); return@launch }
      val first = build(day, sources, early, parts)
      transition(SessionState.COMPLETED)
      show(state().copy(mode = FloatingMode.IDLE, text = "", transcript = null, status = first.spoken, answer = first, error = null))
      if (early != null) return@launch
      val late = withTimeoutOrNull(LATE_WEATHER_MILLIS) { pending.await() } ?: run { pending.cancel(); return@launch }
      if (line(late) == null) return@launch
      // Only over the same card, for the same request.
      if (generation() != request || state().answer !== first) return@launch
      val completed = build(day, sources, late, parts)
      show(state().copy(answer = completed, status = completed.spoken))
    }
  }

  internal companion object {
    const val LATE_WEATHER_MILLIS = 15_000L

    /** The card for [day] (1.63.0: also Inicio's day header, with the same rules and the same words). */
    fun build(
      day: BriefingDay, sources: DayBriefing.Sources, weather: SmnWeatherReply?,
      /** What the person keeps in «Mi día» (Ajustes › Inicio y Mi día). */
      parts: Set<DayBriefing.Part> = DayBriefing.Part.entries.toSet(),
    ): InfoAnswer =
      DayBriefing.build(day, System.currentTimeMillis(), TimeZone.getDefault(),
        sources.copy(weather = line(weather), weatherNotes = weather?.takeIf { it.answered }?.notes.orEmpty()), parts)

    /** The SMN's answer in one line, as the summary says it. */
    fun line(reply: SmnWeatherReply?): String? {
      if (reply == null || !reply.answered) return null
      // 1.105.0: the day as the weather card says it, word for word.
      reply.forecast?.let { return com.example.phone.weather.WeatherCard.dayText(it) }
      val display = reply.display
      return (if (display != null) listOfNotNull(display.headline, display.caption).joinToString(" ").ifBlank { null } else null)
        ?: reply.text.lineSequence().firstOrNull()?.take(140)
    }
  }
}
