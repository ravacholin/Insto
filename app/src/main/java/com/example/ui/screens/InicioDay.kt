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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import com.example.ui.theme.RollingDigits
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

  /** 1.64.0: nothing arrived yet (no reply, no failure): its place is kept with a [InicioPlaceholder]. */
  val loading: Boolean get() = reply == null && error == null

  fun line(): String = DayBriefingPanel.line(reply) ?: error ?: ""
}

internal data class DayView(
  val today: InfoAnswer?,
  val holiday: String?,
  val localError: Boolean,
  val todayForecast: InicioForecast,
  val tomorrowForecast: InicioForecast,
  /** 1.64.0: the current temperature (the SMN's observation), HOY's big number. */
  val current: InicioForecast,
  val refreshLocal: () -> Unit,
  val refreshToday: () -> Unit,
  val refreshTomorrow: () -> Unit,
)

private const val WEATHER_INTERVAL = 30 * 60_000L

/** The same question as «¿qué temperatura hace?», read like the forecasts (cached reading first, every 30 minutes). */
private val CURRENT_TEMPERATURE = com.example.phone.PhoneCommand.Platform(com.example.phone.PlatformAction.WEATHER_TEMPERATURE)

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
  val (today, refreshToday) = rememberForecast(weather, active, date, location,
    WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY))
  val (tomorrow, refreshTomorrow) = rememberForecast(weather, active, date, location,
    WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW))
  val (current, refreshCurrent) = rememberForecast(weather, active, date, location, CURRENT_TEMPERATURE)
  val answer = remember(local, today.reply) {
    local?.let { DayBriefingPanel.build(BriefingDay.TODAY, it.first, today.reply) }
  }
  return DayView(answer, local?.second, localError, today, tomorrow, current, { refreshLocal++ },
    { refreshToday(); refreshCurrent() }, refreshTomorrow)
}

@Composable
private fun rememberForecast(
  weather: DeviceWeatherQueries, active: Boolean, date: LocalDate, location: Long,
  command: com.example.phone.PhoneCommand.Platform,
): Pair<InicioForecast, () -> Unit> {
  var forecast by remember(date, location) { mutableStateOf(InicioForecast()) }
  var refresh by remember(date, location) { mutableIntStateOf(0) }
  var lastManualRefresh by remember(date, location) { mutableIntStateOf(0) }
  LaunchedEffect(weather, active, date, location, command, refresh) {
    if (!active) return@LaunchedEffect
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

/**
 * HOY as Inicio's front page (1.64.0): the day and date big, the current temperature in mono at display size on the
 * right (its digits roll when it changes), the day's headline (agenda or briefing) in up to two lines and today's and
 * tomorrow's weather (or a holiday) under it. Touching it opens the whole day. Every place is kept while its datum is
 * on its way, so nothing moves when it arrives.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayHeader(viewModel: MainViewModel, shown: DayView, date: LocalDate, temperature: String?) {
  val reduced = rememberReducedMotion()
  var open by rememberSaveable { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  Column(Modifier.fillMaxWidth()
    .then(if (reduced) Modifier else Modifier.animateContentSize(tween(InstoMotion.Short, easing = InstoMotion.Emphasized)))
    .testTag("inicio_day")) {
    Column(Modifier.fillMaxWidth().heightIn(min = 48.dp)
      .clickable(role = Role.Button, onClickLabel = if (open) "Achicar" else "Ver el día completo") { open = !open },
      verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
      Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
        Text(InicioText.dayTitle(date), style = type.headlineMedium, maxLines = 2,
          modifier = Modifier.weight(1f).semantics { heading() })
        CurrentTemperature(temperature, stale = shown.current.error != null, loading = shown.current.loading)
      }
      val headline = shown.today?.let { it.headline ?: it.label }
      InicioReveal(ready = headline != null || shown.localError, placeholder = {
        InicioPlaceholder(2, listOf(0.9f, 0.55f), type.titleMedium)
      }) {
        Text(headline ?: "Datos del día no disponibles", style = type.titleMedium, minLines = 2, maxLines = 2,
          overflow = TextOverflow.Ellipsis)
      }
      ForecastLine(shown.todayForecast, null)
      val holiday = shown.holiday
      if (holiday != null) Text(holiday, style = type.bodySmall, color = colors.onSurfaceVariant,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
      else ForecastLine(shown.tomorrowForecast, "Mañana · ")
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

/** One weather line in bodySmall, or its place while the forecast is on its way. */
@Composable
private fun ForecastLine(forecast: InicioForecast, prefix: String?) {
  val type = MaterialTheme.typography
  InicioReveal(ready = !forecast.loading, placeholder = { InicioPlaceholder(1, listOf(0.7f), type.bodySmall) }) {
    Text((prefix ?: "") + forecast.line(), style = type.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
      maxLines = 1, overflow = TextOverflow.Ellipsis)
  }
}

/**
 * «28°» in JetBrains Mono at display size, rolling when it changes. Its width is kept («00°») while it loads or when
 * there is none, so the date never moves. A reading that is not fresh (a saved one, the source failed) goes grey.
 */
@Composable
private fun CurrentTemperature(temperature: String?, stale: Boolean, loading: Boolean) {
  val style = MaterialTheme.typography.displaySmall.copy(fontFamily = com.example.ui.theme.JetBrainsMono)
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val reserved = remember(style, measurer, density) {
    with(density) { measurer.measure("00°", style, maxLines = 1).size.width.toDp() }
  }
  Box(Modifier.padding(start = InicioSpacing.compact).widthIn(min = reserved).testTag("inicio_temperature"),
    contentAlignment = Alignment.BottomEnd) {
    if (temperature == null) {
      if (loading) InicioPlaceholder(1, listOf(1f), style, Modifier.width(reserved))
      else Text("", style = style)
    } else Box(Modifier.clearAndSetSemantics { contentDescription = InicioText.spokenTemperature(temperature) }) {
      RollingDigits(temperature, style, if (stale) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
    }
  }
}

@Composable
private fun ForecastDetails(label: String, forecast: InicioForecast) {
  val reply = forecast.reply
  val context = LocalContext.current
  val configuration = androidx.compose.ui.platform.LocalConfiguration.current
  if (forecast.loading) {
    InicioPlaceholder(1, listOf(0.6f), MaterialTheme.typography.bodySmall, Modifier.padding(top = InicioSpacing.inline))
    return
  }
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
