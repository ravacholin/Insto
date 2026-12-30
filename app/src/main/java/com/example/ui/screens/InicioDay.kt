package com.example.ui.screens

import android.Manifest
import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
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
import androidx.compose.ui.semantics.onClick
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
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.phone.BriefingDay
import com.example.phone.DayBriefing
import com.example.phone.DayBriefingSources
import com.example.phone.InfoAnswer
import com.example.phone.LiveUpdates
import com.example.phone.NetworkMoves
import com.example.phone.WeatherIntentParser
import com.example.phone.weather.DeviceWeatherQueries
import com.example.phone.weather.SmnWeatherReply
import com.example.phone.weather.WeatherCard
import com.example.phone.weather.WeatherLocationStore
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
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
  /** 1.106.0: when [reply] was read, for one kept from another opening ([CoverWeather]); null for this opening's. */
  val kept: Long? = null,
) {
  fun received(result: SmnWeatherReply?, at: Long): InicioForecast {
    if (result?.answered == true && result.source != WeatherSource.SAVED) return InicioForecast(result, at)
    val previous = reply ?: result?.takeIf { it.answered }
    val failure = result?.text?.takeUnless { result.answered } ?: "No se pudo actualizar el pronóstico."
    return InicioForecast(previous, at, failure, kept)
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
  /** 1.106.0: pulling Hoy down asks the weather again, past the caches. */
  val refreshWeather: () -> Unit = {},
)

private const val WEATHER_INTERVAL = 30 * 60_000L
/** 1.105.0: the measurement is hourly and a card may read it any minute: 30 minutes left the cover an hour behind it. */
private const val TEMPERATURE_INTERVAL = 10 * 60_000L
/** Coming back to Insto Main asks again after this; what is still valid comes from the service's cache. */
private const val RETURN_INTERVAL = 60_000L

/** The same question as «¿qué temperatura hace?», read like the forecasts (cached reading first, every 10 minutes). */
private val CURRENT_TEMPERATURE = com.example.phone.PhoneCommand.Platform(com.example.phone.PlatformAction.WEATHER_TEMPERATURE)

/**
 * 1.65.0: «¿cómo viene la lluvia hora por hora?», read like the forecasts: through [DeviceWeatherQueries], every 30
 * minutes, from the same cached Open-Meteo download the forecasts' rain line already uses. Only its hours are drawn.
 */
private val HOURLY_RAIN = com.example.phone.PhoneCommand.Platform(com.example.phone.PlatformAction.WEATHER_RAIN, argument = "hourly")

@Composable
internal fun rememberDay(
  active: Boolean, resumed: Int, date: LocalDate, signals: InicioSignals,
  /** What «Mi día» keeps (Ajustes › Inicio y Mi día). */
  parts: Set<DayBriefing.Part> = DayBriefing.Part.entries.toSet(),
): DayView {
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
  // 1.106.0: the last good cover, read before anything is asked and only for the place still in use.
  val store = remember(context) { WeatherLocationStore(context, CoverWeather.FILE) }
  var kept by remember(date, location) { mutableStateOf<CoverWeather?>(null) }
  LaunchedEffect(store, active, date, location) {
    if (active) kept = withContext(Dispatchers.IO) { runCatching { CoverWeather.load(store, weather.coverPlace().first) }.getOrNull() }
  }
  val asks = rememberWeatherSignals(context, active)
  val today = rememberForecast(weather, active, date, location, asks,
    WeatherIntentParser.forecastCommand(WeatherIntentParser.TODAY), kept?.forecast(date))
  val tomorrow = rememberForecast(weather, active, date, location, asks,
    WeatherIntentParser.forecastCommand(WeatherIntentParser.TOMORROW), kept?.forecast(date.plusDays(1)))
  val current = rememberForecast(weather, active, date, location, asks, CURRENT_TEMPERATURE,
    remember(kept) { kept?.current(System.currentTimeMillis()) }, TEMPERATURE_INTERVAL)
  val rain = rememberForecast(weather, active, date, location, asks, HOURLY_RAIN)
  LaunchedEffect(store, current, today, tomorrow) {
    withContext(Dispatchers.IO) {
      runCatching {
        val (key, label) = weather.coverPlace()
        // A place that has just changed does not take the readings of the one before.
        if (weather.locationUpdates.value == location)
          CoverWeather.of(key, label, current, listOf(today, tomorrow), System.currentTimeMillis(), CoverWeather.load(store, key))?.let { CoverWeather.save(store, it) }
      }
    }
  }
  // «Tu día» is a card: a kept reading stays on the cover.
  val briefed = today.reply.takeIf { today.kept == null }
  val answer = remember(local, briefed, parts) {
    local?.let { DayBriefingPanel.build(BriefingDay.TODAY, it.first, briefed, parts) }
  }
  return DayView(answer, local?.second, localError, today, tomorrow, current, local?.first, rain, { refreshLocal++ },
    { asks.pulls.update { it + 1 } })
}

/** What makes the cover ask its weather before its time: a validated network that came back, and pulling Hoy down. */
private class WeatherSignals(val online: () -> Boolean) {
  val back = MutableStateFlow(0)
  val pulls = MutableStateFlow(0)
}

/** The network callback is registered only while Insto Main is visible. */
@Composable
private fun rememberWeatherSignals(context: Context, active: Boolean): WeatherSignals {
  val manager = remember(context) { context.getSystemService(ConnectivityManager::class.java) }
  val signals = remember(manager) { WeatherSignals { manager.validated(manager?.activeNetwork) } }
  DisposableEffect(manager, active) {
    if (!active || manager == null) return@DisposableEffect onDispose {}
    val moves = NetworkMoves(null, signals.online())
    val callback = object : ConnectivityManager.NetworkCallback() {
      override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
        if (moves.seen(null, capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED))?.backOnline == true)
          signals.back.update { it + 1 }
      }

      override fun onLost(network: Network) { moves.lost() }
    }
    val registered = runCatching { manager.registerDefaultNetworkCallback(callback) }.isSuccess
    onDispose { if (registered) runCatching { manager.unregisterNetworkCallback(callback) } }
  }
  return signals
}

private fun ConnectivityManager?.validated(network: Network?): Boolean =
  runCatching { this?.getNetworkCapabilities(network)?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) }.getOrNull() == true

@Composable
private fun rememberForecast(
  weather: DeviceWeatherQueries, active: Boolean, date: LocalDate, location: Long, signals: WeatherSignals,
  command: com.example.phone.PhoneCommand.Platform, kept: InicioForecast? = null, interval: Long = WEATHER_INTERVAL,
): InicioForecast {
  var forecast by remember(date, location) { mutableStateOf(InicioForecast()) }
  // 1.105.0: whatever the weather card or «Mi día» just read for this place is what the cover shows.
  LaunchedEffect(weather, active, date, location, command) {
    if (active) weather.answers.collect { (asked, reply) ->
      if (asked == command) forecast = forecast.received(reply, SystemClock.elapsedRealtime())
    }
  }
  LaunchedEffect(weather, active, date, location, command) {
    if (!active) return@LaunchedEffect
    keepReading(interval, RETURN_INTERVAL, { forecast }, signals.online, signals.back, signals.pulls, SystemClock::elapsedRealtime) { refresh ->
      val result = try {
        if (refresh) weather.refresh(command) else weather.answer(command)
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        null
      }
      forecast.received(result, SystemClock.elapsedRealtime()).also { forecast = it }
    }
  }
  // Until this opening's first reading arrives; a failure keeps it, still marked as kept.
  return if (kept != null && forecast.reply?.takeIf { it.source != WeatherSource.SAVED } == null) kept.copy(completedAt = forecast.completedAt, error = forecast.error)
    else forecast
}

/**
 * HOY as Inicio's front page (1.64.0): the day and date big, the current temperature in mono on the right (its digits
 * roll when it changes), the day's headline and today's and tomorrow's weather (or a holiday) under it. Touching the
 * date opens the whole day. Every place is kept while its datum is on its way, so nothing moves when it arrives.
 *
 * 1.67.0, an asymmetric editorial cover: «JUEVES · DICIEMBRE» spaced wide in mono over the day's number (88–110 sp);
 * on the right, the temperature as the second dominant element (half the number, mono), the place and today's range
 * under it. The headline says what the rest of the day looks like ([InicioCover.headline]) in headlineSmall, with its
 * detail in Fog. While the list scrolls, the cover recedes ([scroll], read only while drawing). The weather is said
 * once: the range on the cover, «Mañana» in a line, and «Tu día» without its «Clima» row ([InicioCover.tuDia]).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DayHeader(
  viewModel: MainViewModel, shown: DayView, date: LocalDate, reading: String?, clock: State<Long>,
  running: List<com.example.ui.NowStrip.Item>,
  /** 1.66.0: what touching a part of the day opens ([InicioLinks]); Inicio runs it through the session. */
  onAction: (com.example.phone.InfoAction) -> Unit = viewModel::runInicioAction,
  /** 1.66.0: something is running; the cover yields room to AHORA (the number steps down, the agenda keeps 2). */
  activity: Boolean = false,
  /** 1.67.0: how many pixels of the cover the list has scrolled past (0 at the top); null keeps it still. */
  scroll: (() -> Float)? = null,
  /** What the person keeps on the cover (Ajustes › Inicio y Mi día). */
  layout: com.example.ui.InicioLayout.Settings = com.example.ui.InicioLayout.Settings(),
) {
  fun shows(part: com.example.ui.InicioLayout.Part) = layout.shows(part)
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
  val todayForecast = shown.todayForecast.reply?.forecast
  // 1.106.0: a kept reading is drawn in grey with its age, and not at all once it is too old.
  val temperature = reading.takeUnless { shown.current.kept?.let { now - it > CoverWeather.MAX_AGE } == true }
  val keptAt = shown.current.kept?.takeIf { temperature != null } ?: shown.todayForecast.kept
  val range = remember(todayForecast) { InicioCover.range(todayForecast?.minCelsius, todayForecast?.maxCelsius) }
  // The place asked, as the weather card names it (not the forecast's or the station's own name).
  val placeName = shown.current.reply?.place ?: shown.todayForecast.reply?.place ?: todayForecast?.place
  val place = remember(placeName) { InicioCover.shortPlace(placeName) }
  var coverHeight by remember { mutableIntStateOf(1) }
  Column(Modifier.fillMaxWidth()
    .then(if (reduced) Modifier else Modifier.animateContentSize(tween(InstoMotion.Short, easing = InstoMotion.Emphasized)))
    .testTag("inicio_day"), verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
    // The asymmetric cover: the date (kicker over the monumental number) opens the whole day; the temperature, hung to
    // the right on the number's baseline with the place and the range under it, opens Insto's weather card.
    Row(Modifier.fillMaxWidth()
      .onSizeChanged { coverHeight = it.height.coerceAtLeast(1) }
      .graphicsLayer {
        if (reduced || scroll == null) return@graphicsLayer
        val passed = (scroll() / coverHeight).coerceIn(0f, 1f)
        val scale = 1f - COVER_SHRINK * passed
        scaleX = scale
        scaleY = scale
        alpha = 1f - COVER_FADE * passed
        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 1f)
      }, verticalAlignment = Alignment.Bottom) {
      Column(Modifier.weight(1f).heightIn(min = 48.dp)
        .clickable(role = Role.Button, onClickLabel = if (open) "Achicar" else "Ver el día completo") { open = !open }) {
        Text(InicioText.dayKicker(date), style = type.labelMedium.copy(letterSpacing = KICKER_SPACING),
          color = InicioInk.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
          modifier = Modifier.clearAndSetSemantics {})
        Text(date.dayOfMonth.toString(), style = inicioDayNumberStyle(numberSize), color = InicioInk.primary, maxLines = 1,
          softWrap = false,
          modifier = Modifier.testTag("inicio_day_number").semantics {
            heading()
            contentDescription = InicioText.spokenDate(date)
          })
      }
      if (shows(com.example.ui.InicioLayout.Part.COVER_WEATHER)) Column(Modifier.heightIn(min = 48.dp).padding(bottom = 12.dp)
        .clickable(role = Role.Button, onClickLabel = InicioLinks.weather.label) { onAction(InicioLinks.weather) }
        .testTag("inicio_weather_open"), horizontalAlignment = Alignment.End) {
        CurrentTemperature(temperature, stale = shown.current.error != null || shown.current.kept != null, loading = shown.current.loading,
          size = numberSize * TEMPERATURE_RATIO)
        place?.let {
          Text(it.uppercase(java.util.Locale.forLanguageTag("es")), style = type.labelMedium.copy(letterSpacing = KICKER_SPACING),
            color = InicioInk.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis,
            textAlign = androidx.compose.ui.text.style.TextAlign.End,
            modifier = Modifier.padding(top = InicioSpacing.inline).widthIn(max = 180.dp).testTag("inicio_weather_place"))
        }
        range?.let {
          Text(it, style = type.labelMedium, color = InicioInk.meta, maxLines = 1,
            modifier = Modifier.padding(top = 2.dp).testTag("inicio_weather_range"))
        }
        keptAt?.let {
          Text(CoverWeather.age(it, now), style = type.labelMedium, color = InicioInk.meta, maxLines = 1,
            modifier = Modifier.padding(top = 2.dp).testTag("inicio_weather_age"))
        }
      }
    }
    val headline = remember(shown.sources, date, now) { InicioCover.headline(shown.sources, date, zone, now) }
    // The day's headline: the event going on or next opens in the calendar; otherwise the calendar itself.
    val headlineAction = agenda.firstNotNullOfOrNull { (it as? InicioAgenda.Entry.Event)?.event }?.let(InicioLinks::event)
      ?: InicioLinks.calendar
    if (shows(com.example.ui.InicioLayout.Part.COVER_HEADLINE)) InicioReveal(ready = headline != null || shown.localError, placeholder = {
      InicioPlaceholder(2, listOf(0.85f, 0.5f), type.headlineSmall, Modifier.padding(top = InicioSpacing.row))
    }) {
      Column(Modifier.fillMaxWidth().padding(top = InicioSpacing.row).heightIn(min = 48.dp)
        .clickable(enabled = headline != null, role = Role.Button, onClickLabel = headlineAction.label) {
          onAction(headlineAction)
        }.testTag("inicio_day_headline"), verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
        Text(headline?.title ?: "Datos del día no disponibles", style = type.headlineSmall, color = InicioInk.primary,
          maxLines = 2, overflow = TextOverflow.Ellipsis)
        headline?.detail?.let {
          Text(it, style = type.bodyLarge, color = InicioInk.secondary, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
      }
    }
    if (shows(com.example.ui.InicioLayout.Part.COVER_RULE)) DayRule(date, clock, shown.sources, running, Modifier.padding(vertical = InicioSpacing.compact)) { x, tolerance ->
      onAction(InicioAgenda.pointed(x, date, zone, events, shown.sources?.nextAlarm, tolerance))
    }
    if (shows(com.example.ui.InicioLayout.Part.COVER_RAIN)) DayRain(date, shown.rain.reply?.hours.orEmpty())
    // «Lo próximo» only shows the day; opened, «Tu día» lists the same events and the alarm with their actions, so the
    // rows step aside instead of saying it twice.
    if (agenda.isNotEmpty() && !open && shows(com.example.ui.InicioLayout.Part.COVER_NEXT)) AgendaRows(agenda, more, onAction)
    if (shows(com.example.ui.InicioLayout.Part.COVER_FORECAST)) Column(Modifier.fillMaxWidth().padding(vertical = InicioSpacing.inline).testTag("inicio_forecast"),
      verticalArrangement = Arrangement.spacedBy(2.dp)) {
      // Today's line only when the cover has no range to show (no forecast numbers): the weather is said once.
      if (range == null) ForecastLine(shown.todayForecast, "Hoy · ") { onAction(InicioLinks.weather) }
      val holiday = shown.holiday
      if (holiday != null) Text(holiday, style = type.bodySmall, color = InicioInk.secondary,
        maxLines = 1, overflow = TextOverflow.Ellipsis)
      else ForecastLine(shown.tomorrowForecast, "Mañana · ", InicioLinks.weatherTomorrow.label) {
        onAction(InicioLinks.weatherTomorrow)
      }
    }
    if (open) {
      if (shown.localError) Text("No se pudieron actualizar los datos locales.", color = colors.error)
      // «Tu día» is not the panel's card: its rows go through [onAction] (Inicio's own path), not runInfoAction, which
      // only runs what the panel's shown card offers and would drop these touches.
      shown.today?.let { today ->
        val card = remember(today) { InicioCover.tuDia(today) }
        AnswerCard(card, onClose = { open = false }, onAction = onAction, marksActions = true)
      }
      ForecastSource(shown.current, shown.todayForecast, shown.tomorrowForecast)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
        TextButton(onClick = shown.refreshLocal, modifier = Modifier.heightIn(min = 48.dp)) { Text("Actualizar agenda") }
        TextButton(onClick = { onAction(InicioLinks.refreshWeather) },
          modifier = Modifier.heightIn(min = 48.dp)) { Text(InicioLinks.refreshWeather.label) }
      }
    }
  }
}

/** How much the cover shrinks and fades once it has scrolled away (1.67.0). */
private const val COVER_SHRINK = 0.22f
private const val COVER_FADE = 0.6f

/** The temperature is the cover's second dominant element: about half the day's number. */
private const val TEMPERATURE_RATIO = 0.52f

/** The kicker and the place, spaced wide like a masthead. */
private val KICKER_SPACING = 2.4.sp

/**
 * «Lo próximo» (1.66.0): today's events still ahead and the next alarm, one 48 dp row each with the time hanging in
 * mono. Touching an event opens that event in the calendar; touching the alarm opens the clock's alarms.
 */
@Composable
internal fun AgendaRows(
  entries: List<InicioAgenda.Entry>, more: Int, onAction: (com.example.phone.InfoAction) -> Unit = {},
) {
  val type = MaterialTheme.typography
  Column(Modifier.fillMaxWidth().testTag("inicio_agenda")) {
    entries.forEach { entry ->
      androidx.compose.runtime.key(entry.key) {
        val action = InicioAgenda.action(entry)
        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).inicioHairline()
          .clickable(role = Role.Button, onClickLabel = action.label) { onAction(action) }
          .clearAndSetSemantics {
            contentDescription = entry.spoken
            role = Role.Button
            onClick(action.label) { onAction(action); true }
          }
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
  forecast: InicioForecast, prefix: String?, openLabel: String = InicioLinks.weather.label, onOpen: () -> Unit,
) {
  val type = MaterialTheme.typography
  InicioReveal(ready = !forecast.loading, placeholder = { InicioPlaceholder(1, listOf(0.7f), type.bodySmall) }) {
    Text((prefix ?: "") + forecast.line(), style = type.bodySmall, color = if (forecast.kept == null) InicioInk.secondary else InicioInk.meta,
      maxLines = 1, overflow = TextOverflow.Ellipsis,
      modifier = Modifier.fillMaxWidth().clickable(role = Role.Button, onClickLabel = openLabel, onClick = onOpen))
  }
}

/**
 * «28°» in JetBrains Mono at [size] (1.67.0: about half the day's number), rolling when it changes. Its width is kept
 * («00°») while it loads or when there is none, so the date never moves. A reading that is not fresh (a saved one,
 * the source failed) goes grey.
 */
@Composable
private fun CurrentTemperature(
  temperature: String?, stale: Boolean, loading: Boolean, size: androidx.compose.ui.unit.TextUnit,
  modifier: Modifier = Modifier,
) {
  val style = MaterialTheme.typography.headlineLarge.copy(fontFamily = com.example.ui.theme.JetBrainsMono,
    fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, fontSize = size, lineHeight = size * 1.05f,
    letterSpacing = (-0.04f * size.value).sp)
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

/**
 * Under «Tu día» (1.67.0): where the forecast comes from and when it was published, once («SMN · medición de las
 * 14:00 (27,6 °C) · pronóstico: SMN»), and a failed update in Signal. The forecast itself is already on the cover.
 */
@Composable
private fun ForecastSource(current: InicioForecast, today: InicioForecast, tomorrow: InicioForecast) {
  if (today.loading) {
    InicioPlaceholder(1, listOf(0.5f), MaterialTheme.typography.labelSmall, Modifier.padding(top = InicioSpacing.inline))
    return
  }
  val reply = today.reply?.takeIf { today.kept == null }
  // The weather card's own foot, word for word: the cover and the card never name different sources.
  val line = remember(current.reply, current.kept, reply) { WeatherCard.source(current.reply?.takeIf { current.kept == null }, reply) }
  line?.let {
    Text(it, modifier = Modifier.padding(top = InicioSpacing.inline).testTag("inicio_forecast_source"),
      style = MaterialTheme.typography.labelSmall, color = InicioInk.meta)
  }
  listOfNotNull(today.error?.takeIf { reply != null }?.let { "Hoy · dato anterior · $it" },
    tomorrow.error?.takeIf { tomorrow.reply != null }?.let { "Mañana · dato anterior · $it" }).forEach {
    Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
  }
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
