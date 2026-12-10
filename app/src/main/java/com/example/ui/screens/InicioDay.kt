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
import androidx.compose.ui.semantics.role
import androidx.compose.foundation.layout.wrapContentHeight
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
import androidx.compose.runtime.State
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
  /** 1.65.0: what the day's briefing read (agenda, next alarm), for HOY's 24-hour rule; null until it arrives. */
  val sources: DayBriefing.Sources?,
  /** 1.65.0: today's rain hour by hour (Open-Meteo, the same cached hours as the forecasts' rain line). */
  val rain: InicioForecast,
  val refreshLocal: () -> Unit,
  val refreshToday: () -> Unit,
  val refreshTomorrow: () -> Unit,
)

private const val WEATHER_INTERVAL = 30 * 60_000L

/** The same question as «¿qué temperatura hace?», read like the forecasts (cached reading first, every 30 minutes). */
private val CURRENT_TEMPERATURE = com.example.phone.PhoneCommand.Platform(com.example.phone.PlatformAction.WEATHER_TEMPERATURE)

/**
 * 1.65.0: «¿cómo viene la lluvia hora por hora?», read like the forecasts: through [DeviceWeatherQueries], every 30
 * minutes, from the same cached Open-Meteo download the forecasts' rain line already uses. Only its hours are drawn.
 */
private val HOURLY_RAIN = com.example.phone.PhoneCommand.Platform(com.example.phone.PlatformAction.WEATHER_RAIN, argument = "hourly")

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
  val (rain, refreshRain) = rememberForecast(weather, active, date, location, HOURLY_RAIN)
  val answer = remember(local, today.reply) {
    local?.let { DayBriefingPanel.build(BriefingDay.TODAY, it.first, today.reply) }
  }
  return DayView(answer, local?.second, localError, today, tomorrow, current, local?.first, rain, { refreshLocal++ },
    { refreshToday(); refreshCurrent(); refreshRain() }, refreshTomorrow)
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
 * HOY as Inicio's front page (1.64.0): the day and date big, the current temperature in mono on the right (its digits
 * roll when it changes), the day's headline (agenda or briefing) in up to two lines and today's and tomorrow's weather
 * (or a holiday) under it. Touching it opens the whole day. Every place is kept while its datum is on its way, so
 * nothing moves when it arrives.
 *
 * 1.65.0, an editorial cover: «JUEVES · DICIEMBRE» in mono and Fog over the day's number in displayLarge, the
 * temperature in headlineMedium mono on the same baseline at the right; TalkBack reads the date as one heading
 * («Jueves 10 de diciembre»). Under the headline, the day's 24-hour rule and, when rain is likely today, its hours.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayHeader(
  viewModel: MainViewModel, shown: DayView, date: LocalDate, temperature: String?, clock: State<Long>,
  running: List<com.example.ui.NowStrip.Item>,
  /** 1.66.0: what touching a part of the day opens ([InicioLinks]); Inicio runs it through the session. */
  onAction: (com.example.phone.InfoAction) -> Unit = viewModel::runInicioAction,
  /** 1.66.0: something is running; the cover yields room to AHORA (the number steps down, the agenda keeps 2). */
  activity: Boolean = false,
) {
  val reduced = rememberReducedMotion()
  var open by rememberSaveable { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  val type = MaterialTheme.typography
  val configuration = androidx.compose.ui.platform.LocalConfiguration.current
  val density = LocalDensity.current
  val zone = java.time.ZoneId.systemDefault()
  val numberSize = remember(configuration.screenWidthDp, density.fontScale, activity) {
    val size = inicioDayNumberSize(configuration.screenWidthDp, density.fontScale)
    if (activity) size * 0.8f else size
  }
  val events = (shown.sources?.agenda as? DayBriefing.Agenda.Events)?.events.orEmpty()
  val now = clock.value
  val agendaMax = if (activity) 2 else InicioAgenda.MAX
  val agenda = remember(shown.sources, date, now, agendaMax) { InicioAgenda.build(shown.sources, date, zone, now, agendaMax) }
  val more = remember(shown.sources, date, now, agendaMax) { InicioAgenda.hidden(shown.sources, date, zone, now, agendaMax) }
  Column(Modifier.fillMaxWidth()
    .then(if (reduced) Modifier else Modifier.animateContentSize(tween(InstoMotion.Short, easing = InstoMotion.Emphasized)))
    .testTag("inicio_day"), verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
    // 1.66.0, asymmetric cover: the date (kicker over the monumental number) opens the whole day; the temperature,
    // hung to the right on the number's baseline, opens Insto's weather card (the SMN's reading).
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f).heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClickLabel = if (open) "Achicar" else "Ver el día completo") { open = !open }) {
        Text(InicioText.dayKicker(date), style = type.labelMedium, color = InicioInk.secondary, maxLines = 1,
          overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
        Text(date.dayOfMonth.toString(), style = inicioDayNumberStyle(numberSize), color = InicioInk.primary, maxLines = 1,
          softWrap = false,
          modifier = Modifier.testTag("inicio_day_number").semantics {
            heading()
            contentDescription = InicioText.spokenDate(date)
          })
      }
      Column(Modifier.heightIn(min = 48.dp).padding(bottom = 10.dp)
        .clickable(role = Role.Button, onClickLabel = InicioLinks.weather.label) { onAction(InicioLinks.weather) }
        .testTag("inicio_weather_open"), horizontalAlignment = Alignment.End) {
        CurrentTemperature(temperature, stale = shown.current.error != null, loading = shown.current.loading)
        Text("SMN", style = type.labelSmall, color = InicioInk.meta, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
      }
    }
    val headline = shown.today?.let { it.headline ?: it.label }
    // The day's headline: the event going on or next opens in the calendar; otherwise the calendar itself.
    val headlineAction = agenda.firstNotNullOfOrNull { (it as? InicioAgenda.Entry.Event)?.event }?.let(InicioLinks::event)
      ?: InicioLinks.calendar
    InicioReveal(ready = headline != null || shown.localError, placeholder = {
      InicioPlaceholder(2, listOf(0.9f, 0.55f), type.titleLarge)
    }) {
      Text(headline ?: "Datos del día no disponibles", style = type.titleLarge, color = InicioInk.primary,
        minLines = 2, maxLines = 2, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
          .clickable(enabled = headline != null, role = Role.Button, onClickLabel = headlineAction.label) {
            onAction(headlineAction)
          }.testTag("inicio_day_headline"))
    }
    DayRule(date, clock, shown.sources, running, Modifier.padding(vertical = InicioSpacing.compact)) { x, tolerance ->
      onAction(InicioAgenda.pointed(x, date, zone, events, shown.sources?.nextAlarm, tolerance))
    }
    DayRain(date, shown.rain.reply?.hours.orEmpty())
    // «Lo próximo» only shows the day (what opens events is in «Tu día», below); each forecast line opens its day's
    // forecast card.
    if (agenda.isNotEmpty()) AgendaRows(agenda, more)
    Column(Modifier.fillMaxWidth().padding(vertical = InicioSpacing.inline).testTag("inicio_forecast"),
      verticalArrangement = Arrangement.spacedBy(2.dp)) {
      ForecastLine(shown.todayForecast, null) { onAction(InicioLinks.forecastToday) }
      val holiday = shown.holiday
      if (holiday != null) Text(holiday, style = type.bodySmall, color = InicioInk.secondary,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
      else ForecastLine(shown.tomorrowForecast, "Mañana · ", InicioLinks.forecastTomorrow.label) {
        onAction(InicioLinks.forecastTomorrow)
      }
    }
    if (open) {
      if (shown.localError) Text("No se pudieron actualizar los datos locales.", color = colors.error)
      // «Tu día» is not the panel's card: its rows go through [onAction] (Inicio's own path), not runInfoAction, which
      // only runs what the panel's shown card offers and would drop these touches.
      shown.today?.let { AnswerCard(it, onClose = { open = false }, onAction = onAction, marksActions = true) }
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

/**
 * «Lo próximo» (1.66.0): today's events still ahead and the next alarm, one 48 dp row each with the time hanging in
 * mono. They only show the day (1.66.x): nothing here opens anything; the actions are the rows of «Tu día».
 */
@Composable
internal fun AgendaRows(entries: List<InicioAgenda.Entry>, more: Int) {
  val type = MaterialTheme.typography
  Column(Modifier.fillMaxWidth().testTag("inicio_agenda")) {
    entries.forEach { entry ->
      androidx.compose.runtime.key(entry.key) {
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).inicioHairline()
          .clearAndSetSemantics { contentDescription = entry.spoken }
          .padding(vertical = InicioSpacing.compact)
          .testTag(if (entry is InicioAgenda.Entry.Alarm) "inicio_agenda_alarm" else "inicio_agenda_event"),
          verticalAlignment = Alignment.CenterVertically) {
          Text(if (entry is InicioAgenda.Entry.Alarm) "◷" else if ((entry as InicioAgenda.Entry.Event).current) "■" else "□",
            style = type.labelMedium, color = InicioInk.meta, modifier = Modifier.width(20.dp))
          Text(entry.time, style = type.labelMedium, color = InicioInk.secondary, maxLines = 1,
            modifier = Modifier.width(InicioSpacing.hours + 40.dp))
          Text(entry.title, style = type.bodyLarge, color = InicioInk.primary, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        }
      }
    }
    if (more > 0) Text("+$more en el calendario", style = type.labelSmall, color = InicioInk.meta,
      modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .wrapContentHeight(Alignment.CenterVertically).testTag("inicio_agenda_more"))
  }
}

/** One weather line in bodySmall and Fog, or its place while the forecast is on its way; touching it opens [onOpen]. */
@Composable
private fun ForecastLine(
  forecast: InicioForecast, prefix: String?, openLabel: String = InicioLinks.forecastToday.label, onOpen: () -> Unit,
) {
  val type = MaterialTheme.typography
  InicioReveal(ready = !forecast.loading, placeholder = { InicioPlaceholder(1, listOf(0.7f), type.bodySmall) }) {
    Text((prefix ?: "") + forecast.line(), style = type.bodySmall, color = InicioInk.secondary,
      maxLines = 1, overflow = TextOverflow.Ellipsis,
      modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpen))
  }
}

/**
 * «28°» in JetBrains Mono at headlineMedium (1.65.0; displaySmall before), rolling when it changes. Its width is kept
 * («00°») while it loads or when there is none, so the date never moves. A reading that is not fresh (a saved one,
 * the source failed) goes grey.
 */
@Composable
private fun CurrentTemperature(temperature: String?, stale: Boolean, loading: Boolean, modifier: Modifier = Modifier) {
  val style = MaterialTheme.typography.headlineLarge.copy(fontFamily = com.example.ui.theme.JetBrainsMono,
    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium)
  val measurer = rememberTextMeasurer()
  val density = LocalDensity.current
  val reserved = remember(style, measurer, density) {
    with(density) { measurer.measure("00°", style, maxLines = 1).size.width.toDp() }
  }
  Box(modifier.padding(start = InicioSpacing.compact).widthIn(min = reserved).testTag("inicio_temperature"),
    contentAlignment = Alignment.BottomEnd) {
    if (temperature == null) {
      // A plain empty line keeps a baseline, so the number's row aligns the same with or without a reading.
      if (loading) Box { Text("", style = style); InicioPlaceholder(1, listOf(1f), style, Modifier.width(reserved)) }
      else Text("", style = style)
    } else Box(Modifier.clearAndSetSemantics { contentDescription = InicioText.spokenTemperature(temperature) }) {
      RollingDigits(temperature, style, if (stale) InicioInk.meta else InicioInk.primary)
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
    color = if (forecast.error != null) MaterialTheme.colorScheme.error else InicioInk.secondary)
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
