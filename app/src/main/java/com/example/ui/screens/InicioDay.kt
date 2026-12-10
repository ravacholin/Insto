package com.example.ui.screens

import android.Manifest
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.CalendarContract
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.phone.BriefingDay
import com.example.phone.DayBriefing
import com.example.phone.DayBriefingSources
import com.example.phone.InfoAnswer
import com.example.phone.LiveUpdates
import com.example.phone.WeatherIntentParser
import com.example.phone.weather.DeviceWeatherQueries
import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherSource
import com.example.ui.DayBriefingPanel
import com.example.ui.MainViewModel
import com.example.ui.components.AnswerCard
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.TextButton
import com.example.ui.theme.rememberReducedMotion
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class InicioSignals(val alarm: Int, val calendar: Int, val time: Int)

@Composable
internal fun rememberInicioSignals(active: Boolean, resumed: Int): InicioSignals {
  val context = LocalContext.current.applicationContext
  var alarm by remember { mutableIntStateOf(0) }
  var calendar by remember { mutableIntStateOf(0) }
  var time by remember { mutableIntStateOf(0) }
  DisposableEffect(context, active, resumed) {
    if (!active) return@DisposableEffect onDispose {}
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED) alarm++ else time++
      }
    }
    val filter = IntentFilter(AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED).apply {
      addAction(Intent.ACTION_TIME_CHANGED)
      addAction(Intent.ACTION_TIMEZONE_CHANGED)
    }
    ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
    val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
      override fun onChange(selfChange: Boolean) { calendar++ }
    }
    val observed = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED &&
      runCatching { context.contentResolver.registerContentObserver(CalendarContract.CONTENT_URI, true, observer) }.isSuccess
    onDispose {
      if (observed) context.contentResolver.unregisterContentObserver(observer)
      context.unregisterReceiver(receiver)
    }
  }
  return InicioSignals(alarm, calendar, time)
}

internal data class InicioForecast(
  val reply: SmnWeatherReply? = null,
  val completedAt: Long? = null,
  val error: String? = null,
) {
  fun received(result: SmnWeatherReply?, at: Long): InicioForecast {
    if (result?.answered == true && result.source != WeatherSource.SAVED) return InicioForecast(result, at)
    val previous = reply ?: result?.takeIf { it.answered }
    val failure = result?.text?.takeUnless { result.answered } ?: "No se pudo actualizar el pronóstico."
    return InicioForecast(previous, at, failure)
  }

  fun line(): String = DayBriefingPanel.line(reply) ?: error ?: "Cargando pronóstico…"
}

internal data class DayView(
  val today: InfoAnswer?,
  val holiday: String?,
  val localError: Boolean,
  val todayForecast: InicioForecast,
  val tomorrowForecast: InicioForecast,
  val refreshLocal: () -> Unit,
  val refreshToday: () -> Unit,
  val refreshTomorrow: () -> Unit,
)

private const val WEATHER_INTERVAL = 30 * 60_000L

@Composable
internal fun rememberDay(active: Boolean, resumed: Int, date: LocalDate, signals: InicioSignals): DayView {
  val context = LocalContext.current.applicationContext
  val weather = remember(context) { DeviceWeatherQueries.of(context) }
  val clockRevision by LiveUpdates.updates.collectAsStateWithLifecycle()
  val location by weather.locationUpdates.collectAsStateWithLifecycle()
  var local by remember(date) { mutableStateOf<Pair<DayBriefing.Sources, String?>?>(null) }
  var localError by remember(date) { mutableStateOf(false) }
  var refreshLocal by remember { mutableIntStateOf(0) }
  LaunchedEffect(active, resumed, date, signals, clockRevision, refreshLocal) {
    if (!active) return@LaunchedEffect
    val result = withContext(Dispatchers.IO) {
      runCatching { DayBriefingSources.read(context) to holidayLine(context, date) }
    }
    result.onSuccess { local = it }
    localError = result.isFailure
  }
  val (today, refreshToday) = rememberForecast(weather, active, date, location, WeatherIntentParser.TODAY)
  val (tomorrow, refreshTomorrow) = rememberForecast(weather, active, date, location, WeatherIntentParser.TOMORROW)
  val answer = remember(local, today.reply) {
    local?.let { DayBriefingPanel.build(BriefingDay.TODAY, it.first, today.reply) }
  }
  return DayView(answer, local?.second, localError, today, tomorrow, { refreshLocal++ }, refreshToday, refreshTomorrow)
}

@Composable
private fun rememberForecast(
  weather: DeviceWeatherQueries, active: Boolean, date: LocalDate, location: Long, day: String,
): Pair<InicioForecast, () -> Unit> {
  var forecast by remember(date, location) { mutableStateOf(InicioForecast()) }
  var refresh by remember(date, location) { mutableIntStateOf(0) }
  var lastManualRefresh by remember(date, location) { mutableIntStateOf(0) }
  LaunchedEffect(weather, active, date, location, day, refresh) {
    if (!active) return@LaunchedEffect
    val command = WeatherIntentParser.forecastCommand(day)
    while (true) {
      forecast.completedAt?.let { at ->
        delay((at + WEATHER_INTERVAL - SystemClock.elapsedRealtime()).coerceAtLeast(0))
      }
      val manual = refresh != lastManualRefresh
      val result = try {
        if (manual) weather.refresh(command) else weather.answer(command)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      if (manual) lastManualRefresh = refresh
      forecast = forecast.received(result, SystemClock.elapsedRealtime())
    }
  }
  return forecast to {
    forecast = forecast.copy(completedAt = null)
    refresh++
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayHeader(viewModel: MainViewModel, shown: DayView) {
  val reduced = rememberReducedMotion()
  var open by rememberSaveable { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  Column(Modifier.fillMaxWidth()
    .then(if (reduced) Modifier else Modifier.animateContentSize(tween(InstoMotion.Short, easing = InstoMotion.Emphasized)))
    .testTag("inicio_day")) {
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)
      .clickable(role = Role.Button, onClickLabel = if (open) "Achicar" else "Ver el día completo") { open = !open },
      verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
      SectionLabel("HOY")
      Text(shown.today?.let { it.headline ?: it.label }
        ?: if (shown.localError) "Datos del día no disponibles" else "Cargando el día…",
        style = MaterialTheme.typography.titleMedium, minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(shown.todayForecast.line(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(shown.holiday ?: "Mañana · ${shown.tomorrowForecast.line()}",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (open) {
      if (shown.localError) Text("No se pudieron actualizar los datos locales.", color = colors.error)
      shown.today?.let { AnswerCard(it, onClose = { open = false }, onAction = viewModel::runInfoAction) }
      ForecastDetails("Hoy", shown.todayForecast)
      ForecastDetails("Mañana", shown.tomorrowForecast)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
        TextButton(onClick = shown.refreshLocal, modifier = Modifier.heightIn(min = 48.dp)) { Text("Actualizar agenda") }
        TextButton(onClick = shown.refreshToday, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clima de hoy") }
        TextButton(onClick = shown.refreshTomorrow, modifier = Modifier.heightIn(min = 48.dp)) { Text("Clima de mañana") }
      }
    }
  }
}

@Composable
private fun ForecastDetails(label: String, forecast: InicioForecast) {
  val reply = forecast.reply
  val context = LocalContext.current
  val configuration = androidx.compose.ui.platform.LocalConfiguration.current
  val info = remember(label, forecast, configuration) {
    buildList {
      add("$label · ${forecast.line()}")
      reply?.source?.label?.let(::add)
      reply?.observedAtMillis?.let {
        val date = java.util.Date(it)
        add("Publicado " + android.text.format.DateFormat.getDateFormat(context).format(date) + " " +
          android.text.format.DateFormat.getTimeFormat(context).format(date))
      }
      if (reply != null && forecast.error != null) add("Dato anterior · ${forecast.error}")
    }
  }
  Text(info.joinToString(" · "), modifier = Modifier.padding(top = InicioSpacing.inline),
    style = MaterialTheme.typography.bodySmall,
    color = if (forecast.error != null) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
}

/** Today or tomorrow as a holiday or a non-working day, from the cached list only (no network here). */
private fun holidayLine(context: android.content.Context, today: LocalDate): String? {
  val list = com.example.phone.HolidayStore.read(context, today.year).list
  com.example.phone.Holidays.on(list, today).firstOrNull()?.let { return "Hoy: ${it.name} (${it.kind.label.lowercase()})" }
  val tomorrow = today.plusDays(1)
  val tomorrowList = if (tomorrow.year == today.year) list else com.example.phone.HolidayStore.read(context, tomorrow.year).list
  com.example.phone.Holidays.on(tomorrowList, tomorrow).firstOrNull()?.let { return "Mañana: ${it.name} (${it.kind.label.lowercase()})" }
  return null
}

/** One thing waiting for the person in «Para decidir». */
