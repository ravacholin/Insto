package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.ActionTrace
import com.example.phone.BriefingDay
import com.example.phone.InfoAnswer
import com.example.phone.PanelHistory
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.ui.AssistSurface
import com.example.ui.AssistSurfaceHost
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import com.example.ui.NowStrip
import com.example.ui.RecentActions
import com.example.ui.components.SettingsDescription
import com.example.ui.components.TracedTextField
import com.example.ui.theme.Cascade
import com.example.ui.theme.cascadeIn
import com.example.ui.theme.HoldToConfirmButton
import com.example.ui.theme.InstoIndication
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.rememberCascade
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.theme.IconButton
import com.example.ui.theme.TextButton
import com.example.ui.theme.scrollFade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Inicio's sections (1.63.0): plain words in a row, like the rest of Insto; the active one is kept across rotation. */
enum class InicioTab(val label: String) {
  INICIO("Inicio"), NOTAS("Notas"), RUTINAS("Rutinas"), INSTINCT("Instinct"), APRENDER("Aprender")
}

/**
 * Inicio (1.63.0): the pill stretched to the whole screen. The request's own part (field, microphone, chips, the
 * result card, confirmations, the follow-up) is [AssistSurface] itself, on the same session as the pill; above it,
 * Inicio's sections. Nothing here interprets or runs a request: every action goes to the same [MainViewModel].
 *
 * Painted from local data first (Ahora, Para decidir, Bitácora); the SMN and Instinct come after, off the main thread,
 * into places already laid out, so nothing moves.
 */
@Composable
fun InicioScreen(
  viewModel: MainViewModel,
  state: FloatingAssistantState,
  host: AssistSurfaceHost,
  ownerId: String,
  hasMic: MutableState<Boolean>,
  autoSendEnabled: Boolean,
  motion: PanelMotion,
  simpleMode: Boolean,
  /** Inicio was reached from the pill: a swipe down from the top (or back) returns there. */
  canCollapse: Boolean,
  onCollapse: () -> Unit,
  onOpenSettings: (String?) -> Unit,
  /** A revision that changes when Inicio comes back to the front: its local sections read again. */
  resumed: Int,
  /** A section to open, from a search result or a request («abrí mis notas»). */
  tabRequest: MutableState<InicioTab?>,
) {
  val pager = rememberPagerState { InicioTab.entries.size }
  val reduced = rememberReducedMotion()
  val scope = rememberCoroutineScope()
  suspend fun select(tab: InicioTab) {
    if (reduced) pager.scrollToPage(tab.ordinal)
    else pager.animateScrollToPage(tab.ordinal, animationSpec = tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
  }
  LaunchedEffect(tabRequest.value) {
    tabRequest.value?.let {
      select(it)
      tabRequest.value = null
    }
  }
  var query by rememberSaveable { mutableStateOf("") }
  var searching by rememberSaveable { mutableStateOf(false) }
  var destination by rememberSaveable { mutableStateOf<String?>(null) }
  // One saveable scroll position per tab (1.63.0).
  val lists = InicioTab.entries.map { rememberLazyListState() }
  val searchScroll = rememberScrollState()
  var decisionsChanged by remember { mutableIntStateOf(0) }
  val settled = pager.settledPage
  var lastResult by remember { mutableLongStateOf(state.resultCard?.id ?: 0L) }
  LaunchedEffect(state.resultCard?.id) { state.resultCard?.id?.let { lastResult = it } }
  val expanded by remember(motion, reduced) { derivedStateOf { reduced || motion.progress >= 1f } }
  var entered by rememberSaveable { mutableStateOf(expanded) }
  LaunchedEffect(expanded) { if (expanded) entered = true }
  val showSections = expanded || entered && motion.arrivalTarget != 1f
  val cascade = if (showSections) rememberCascade(settled) else Cascade.Still
  val date = rememberInicioDate(resumed)
  val homeVisible = settled == InicioTab.INICIO.ordinal && !(searching && query.isNotBlank())
  val day = rememberDay(homeVisible, resumed, date)
  val notes = rememberInicioNotes(settled == InicioTab.NOTAS.ordinal && !(searching && query.isNotBlank()), resumed)

  AssistSurface(
    viewModel = viewModel,
    state = state,
    host = host,
    ownerId = ownerId,
    hasMic = hasMic,
    autoSendEnabled = autoSendEnabled,
    autoFocusText = false,
    simpleMode = simpleMode,
    motion = motion,
    layout = PanelLayout.FULL,
    fullHeader = {
      Box(Modifier.inicioExpand(motion, reduced)) {
        InicioTopBar(
          searching = searching,
          query = query,
          onQuery = { query = it },
          onSearch = { searching = true; destination = null },
          onCloseSearch = { searching = false; query = "" },
          onSettings = { onOpenSettings(null) },
          canCollapse = canCollapse,
          onCollapse = onCollapse,
          motion = motion,
          reduced = reduced,
        )
      }
    },
    fullContent = {
      if (searching && query.isNotBlank()) {
        Column(Modifier.fillMaxSize().scrollFade(searchScroll).verticalScroll(searchScroll)) {
          GlobalSearchResults(query, onOpen = { hit ->
            searching = false; query = ""
            when (hit) {
              is SearchHit.Section -> {
                destination = hit.key
                scope.launch { select(hit.tab) }
              }
              is SearchHit.Setting -> onOpenSettings(hit.key)
              is SearchHit.Example -> viewModel.prefillFloatingText(hit.text, requestFocus = true)
            }
          })
        }
      } else {
        Box(Modifier.inicioExpand(motion, reduced)) {
          InicioTabs(pager) { tab ->
            destination = null
            scope.launch { select(tab) }
          }
        }
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().padding(top = 8.dp),
          key = { InicioTab.entries[it].name }) { page ->
          val tab = InicioTab.entries[page]
          val active = page == settled
          val rows = InicioRows()
          when (tab) {
            InicioTab.INICIO -> MainSection(rows, viewModel, state, active, resumed, date, day, decisionsChanged,
              changed = { decisionsChanged++ }, motion = motion, reduced = reduced)
            InicioTab.NOTAS -> NotesSection(rows, notes)
            InicioTab.RUTINAS -> RoutinesSection(rows, viewModel, state, active, resumed, lastResult)
            InicioTab.INSTINCT -> InstinctSection(rows, active, Triple(resumed, lastResult, decisionsChanged),
              onOpenSettings) { decisionsChanged++ }
            InicioTab.APRENDER -> LearnSection(rows, viewModel, state, active, resumed)
          }
          InicioList(rows, lists[page], if (active) cascade else Cascade.Still,
            showSections = showSections, active = active, target = destination, onReached = { reached ->
              if (destination == reached) destination = null
            })
        }
      }
    },
  )
}

@Composable
private fun InicioTopBar(
  searching: Boolean,
  query: String,
  onQuery: (String) -> Unit,
  onSearch: () -> Unit,
  onCloseSearch: () -> Unit,
  onSettings: () -> Unit,
  canCollapse: Boolean,
  onCollapse: () -> Unit,
  motion: PanelMotion,
  reduced: Boolean,
) {
  val collapseNow by rememberUpdatedState(onCollapse)
  val scope = rememberCoroutineScope()
  // 1.63.0: only the top bar tracks the downward return gesture.
  val collapse = if (!canCollapse) Modifier else Modifier.pointerInput(motion, reduced) {
    var dragged = 0f
    var reset: kotlinx.coroutines.Job? = null
    fun settle() {
      if (reduced) return
      reset = scope.launch {
        val preview = motion.progress
        motion.arrivalTarget = null
        motion.dragProgress = 0f
        motion.expand.snapTo(preview)
        motion.expand.animateTo(1f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
      }
    }
    detectVerticalDragGestures(
      onDragStart = { reset?.cancel(); dragged = 0f },
      onDragEnd = { if (dragged > 64.dp.toPx()) collapseNow() else settle() },
      onDragCancel = { settle() },
    ) { change, amount ->
      dragged += amount
      if (!reduced) motion.dragProgress = PanelMotion.easeBack(dragged / 160.dp.toPx()) * 0.3f
      change.consume()
    }
  }
  Column(collapse.fillMaxWidth().testTag("inicio_top_bar")) {
    if (canCollapse) Box(
      Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = remember { InstoIndication() },
        onClickLabel = "Volver al panel", onClick = onCollapse,
      ).testTag("inicio_collapse_handle"),
      contentAlignment = Alignment.Center,
    ) {
      HorizontalDivider(Modifier.width(32.dp), thickness = 3.dp, color = MaterialTheme.colorScheme.outline)
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
      if (searching) {
        TracedTextField(value = query, onValueChange = onQuery, maxLines = 1,
          placeholder = { Text("Buscar en notas, bitácora, rutinas, ajustes…") },
          modifier = Modifier.weight(1f).testTag("inicio_search_field"))
        IconButton(onClick = onCloseSearch) { Icon(Icons.Filled.Close, "Cerrar la búsqueda") }
      } else {
        Text("Insto", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        IconButton(onClick = onSearch, modifier = Modifier.testTag("inicio_search")) {
          Icon(Icons.Filled.Search, "Buscar", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      IconButton(onClick = onSettings, modifier = Modifier.testTag("inicio_settings")) {
        Icon(Icons.Filled.Settings, "Ajustes", tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
private fun InicioTabs(pager: PagerState, onSelect: (InicioTab) -> Unit) {
  val colors = MaterialTheme.colorScheme
  val reduced = rememberReducedMotion()
  val scroll = rememberScrollState()
  val density = LocalDensity.current
  val bounds = remember { mutableStateMapOf<Int, Rect>() }
  val measurer = rememberTextMeasurer()
  val style = MaterialTheme.typography.labelLarge
  LaunchedEffect(pager, scroll, reduced, density) {
    snapshotFlow { bounds[pager.currentPage] to scroll.viewportSize }.collectLatest { (tab, viewport) ->
      if (tab == null || viewport == 0) return@collectLatest
      val inset = with(density) { 16.dp.toPx() }
      val left = (tab.left - inset).toInt()
      val right = (tab.right + inset).toInt()
      val to = when {
        left < scroll.value -> left
        right > scroll.value + viewport -> right - viewport
        else -> scroll.value
      }.coerceIn(0, scroll.maxValue)
      if (reduced) scroll.scrollTo(to)
      else scroll.animateScrollTo(to, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
    }
  }
  Row(
    Modifier.fillMaxWidth().padding(vertical = 4.dp)
      .scrollFade(scroll, horizontal = true).horizontalScroll(scroll)
      .drawBehind {
        val position = if (reduced) pager.currentPage.toFloat() else pager.currentPage + pager.currentPageOffsetFraction
        val start = position.toInt().coerceIn(InicioTab.entries.indices)
        val first = bounds[start] ?: return@drawBehind
        val next = bounds[start + 1] ?: first
        val fraction = (position - start).coerceIn(0f, 1f)
        val x = androidx.compose.ui.util.lerp(first.left, next.left, fraction)
        val width = androidx.compose.ui.util.lerp(first.width, next.width, fraction)
        val line = 1.dp.toPx()
        drawRect(colors.onSurface, Offset(x, size.height - line), Size(width, line))
      },
    horizontalArrangement = Arrangement.spacedBy(14.dp),
  ) {
    InicioTab.entries.forEachIndexed { index, tab ->
      val active = index == pager.currentPage
      val width = remember(tab, style, measurer) {
        measurer.measure(tab.label, style.copy(fontWeight = FontWeight.SemiBold), maxLines = 1).size.width
      }
      Box(
        Modifier.width(with(density) { width.toDp() }).heightIn(min = 40.dp)
          .onGloballyPositioned { coordinates ->
            val at = coordinates.positionInParent().x
            bounds[index] = Rect(at, 0f, at + coordinates.size.width, 0f)
          }
          .semantics { selected = active }
          .clickable(interactionSource = remember { MutableInteractionSource() },
            indication = remember { InstoIndication() }, role = Role.Tab) { onSelect(tab) }
          .padding(vertical = 10.dp).testTag("inicio_tab_${tab.name.lowercase()}"),
        contentAlignment = Alignment.Center,
      ) {
        Text(tab.label, style = style, maxLines = 1, softWrap = false,
          fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
          color = if (active) colors.onSurface else colors.onSurfaceVariant)
      }
    }
  }
}

internal class InicioRows {
  data class Row(
    val key: String, val cascade: Boolean, val gap: Boolean, val aliases: List<String>, val content: @Composable () -> Unit,
  )
  val items = mutableListOf<Row>()

  fun row(
    key: String, cascade: Boolean = true, gap: Boolean = true, aliases: List<String> = emptyList(), content: @Composable () -> Unit,
  ) {
    items += Row(key, cascade, gap, aliases, content)
  }
}

@Composable
private fun InicioList(
  rows: InicioRows, list: LazyListState, cascade: Cascade, showSections: Boolean, active: Boolean,
  target: String?, onReached: (String) -> Unit,
) {
  val reduced = rememberReducedMotion()
  val highlight = MaterialTheme.colorScheme.surfaceVariant
  val surface = MaterialTheme.colorScheme.surface
  val outline = MaterialTheme.colorScheme.outline
  val shape = MaterialTheme.shapes.medium
  val logStart = rows.items.indexOfFirst { it.key == LOG_HEADER }
  val logEnd = rows.items.indexOfFirst { it.key == LOG_FOOTER }
  val targetIndex = rows.items.indexOfFirst { it.key == target || target in it.aliases }
  val revealed = remember(cascade) { hashSetOf<String>() }
  var marked by remember { mutableStateOf<String?>(null) }
  val tint = remember { Animatable(0f) }
  LaunchedEffect(active, target, targetIndex, reduced) {
    if (!active || target == null || targetIndex < 0) return@LaunchedEffect
    snapshotFlow { list.layoutInfo.totalItemsCount }.first { it == rows.items.size }
    if (reduced) list.scrollToItem(targetIndex)
    else list.animateScrollToItem(targetIndex)
    if (!reduced) marked = rows.items[targetIndex].key
    onReached(target)
  }
  LaunchedEffect(marked, reduced) {
    if (marked == null) return@LaunchedEffect
    if (!reduced) {
      tint.snapTo(1f)
      tint.animateTo(0f, tween(1200, easing = InstoMotion.Exit))
    }
    marked = null
  }
  LazyColumn(
    Modifier.fillMaxSize().scrollFade(list).drawBehind {
      if (logStart < 0) return@drawBehind
      // 1.63.0: one Bitácora surface across independent lazy rows.
      val entries = list.layoutInfo.visibleItemsInfo
      val first = entries.firstOrNull { it.index in logStart..logEnd } ?: return@drawBehind
      val last = entries.last { it.index in logStart..logEnd }
      val top = if (first.index == logStart) first.offset.toFloat() else -size.height
      val bottom = if (last.index == logEnd) (last.offset + last.size).toFloat() else 2 * size.height
      val border = 1.dp.toPx()
      if (bottom <= top + border || size.width <= border) return@drawBehind
      translate(left = border / 2, top = top + border / 2) {
        val card = shape.createOutline(Size(size.width - border, bottom - top - border), layoutDirection, this)
        drawOutline(card, surface)
        drawOutline(card, outline, style = Stroke(border))
      }
    },
    state = list,
  ) {
    itemsIndexed(rows.items, key = { _, row -> row.key }) { index, row ->
      val reveal = remember(cascade, row.key, showSections) {
        showSections && row.cascade && index < Cascade.MAX_DELAYED && revealed.add(row.key)
      }
      Box(
        Modifier.fillMaxWidth()
          .then(if (row.gap) Modifier.padding(bottom = 16.dp) else Modifier)
          .then(if (reveal) Modifier.cascadeIn(cascade, index) else Modifier)
          .then(if (row.cascade && !showSections) Modifier.graphicsLayer { alpha = 0f } else Modifier)
          .drawBehind { if (marked == row.key && !reduced) drawRect(highlight, alpha = tint.value) },
      ) {
        row.content()
      }
    }
  }
}

private fun Modifier.inicioExpand(motion: PanelMotion, reduced: Boolean): Modifier =
  if (reduced) this else graphicsLayer {
    val progress = motion.progress
    val start = if (motion.arrivalTarget == 1f) PanelMotion.TO_HOME else 0.65f
    alpha = ((progress - start) / (1f - start)).coerceIn(0f, 1f)
    translationY = (1f - alpha) * 12.dp.toPx()
  }

// ---- Inicio ----

@Composable
@NonRestartableComposable
private fun MainSection(
  rows: InicioRows, viewModel: MainViewModel, state: FloatingAssistantState, active: Boolean,
  resumed: Int, date: LocalDate, day: DayView?, decisionsChanged: Int, changed: () -> Unit,
  motion: PanelMotion, reduced: Boolean,
) {
  val history = rememberInicioHistory(active, resumed, date)
  val decisions = rememberDecisions(active, resumed, date, decisionsChanged, history?.unverified.orEmpty())
  rows.row("day", cascade = false, gap = false) {
    Box(Modifier.inicioExpand(motion, reduced).padding(bottom = 16.dp)) { DayHeader(viewModel, day) }
  }
  val decisionScope = rememberCoroutineScope()
  rows.row("decisions", gap = false) { DecideStrip(viewModel, state, decisions, decisionScope, changed) }
  val now = state.now.filter { it.kind != NowStrip.Kind.PENDING }
  if (now.isNotEmpty()) rows.row("now") {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      SectionLabel("AHORA")
      com.example.ui.components.NowStripView(now, expanded = true, actions = com.example.ui.components.NowStripActions(
        onToggle = {}, onAct = { item -> viewModel.runNowItem(item) {} }, onDiscard = viewModel::discardNowItem),
        enabled = state.mode == FloatingMode.IDLE || state.mode == FloatingMode.TYPING)
    }
  }
  if (state.followUp) rows.row("follow_up") {
    Text("Seguimos con lo anterior: «${state.transcript ?: state.status.orEmpty()}»",
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.testTag("inicio_follow_up"))
  }
  LogSection(rows, viewModel, state, history?.recent)
}

@Composable
private fun SectionLabel(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** 1.63.0: a local midnight boundary, including short and long days. */
@Composable
private fun rememberInicioDate(resumed: Int): LocalDate {
  var date by remember { mutableStateOf(LocalDate.now()) }
  LaunchedEffect(resumed) {
    while (true) {
      val zone = ZoneId.systemDefault()
      val now = Instant.now()
      date = now.atZone(zone).toLocalDate()
      val midnight = date.plusDays(1).atStartOfDay(zone).toInstant()
      delay((midnight.toEpochMilli() - now.toEpochMilli()).coerceAtLeast(1L))
    }
  }
  return date
}

private data class DayView(val today: InfoAnswer, val tomorrow: String?, val holiday: String?, val weatherLoaded: Boolean)
private data class DayWeather(
  val date: LocalDate,
  val readAt: Long,
  val today: com.example.phone.weather.SmnWeatherReply?,
  val tomorrow: com.example.phone.weather.SmnWeatherReply?,
)

private const val WEATHER_INTERVAL = 30 * 60_000L

@Composable
private fun rememberDay(active: Boolean, resumed: Int, date: LocalDate): DayView? {
  val context = LocalContext.current.applicationContext
  var view by remember { mutableStateOf<DayView?>(null) }
  var forecast by remember { mutableStateOf<DayWeather?>(null) }
  LaunchedEffect(active, resumed, date) {
    if (!active) return@LaunchedEffect
    while (true) {
      val (sources, holiday) = withContext(Dispatchers.IO) {
        runCatching { com.example.phone.DayBriefingSources.read(context) }.getOrDefault(com.example.phone.DayBriefing.Sources()) to
          runCatching { holidayLine(context, date) }.getOrNull()
      }
      fun shown(weather: DayWeather?) = DayView(com.example.ui.DayBriefingPanel.build(BriefingDay.TODAY, sources, weather?.today),
        com.example.ui.DayBriefingPanel.line(weather?.tomorrow), holiday, weather != null)
      val cached = forecast?.takeIf { it.date == date }
      if (view == null) view = shown(cached)
      val elapsed = android.os.SystemClock.elapsedRealtime()
      val fresh = cached?.takeIf { elapsed - it.readAt < WEATHER_INTERVAL }
      val current = fresh ?: coroutineScope {
        val weather = com.example.phone.weather.DeviceWeatherQueries.of(context)
        suspend fun read(day: String): com.example.phone.weather.SmnWeatherReply? = try {
          weather.answer(com.example.phone.WeatherIntentParser.forecastCommand(day))
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
          throw cancelled
        } catch (_: Exception) {
          null
        }
        val today = async { read(com.example.phone.WeatherIntentParser.TODAY) }
        val tomorrow = async { read(com.example.phone.WeatherIntentParser.TOMORROW) }
        val todayReply = today.await()
        val tomorrowReply = tomorrow.await()
        DayWeather(date, android.os.SystemClock.elapsedRealtime(), todayReply, tomorrowReply)
      }
      forecast = current
      view = shown(current)
      delay((WEATHER_INTERVAL - (android.os.SystemClock.elapsedRealtime() - current.readAt)).coerceAtLeast(1L))
    }
  }
  return view
}

/** Compact briefing (1.63.0); the three summary lines keep their height while data is refreshed. */
@Composable
private fun DayHeader(viewModel: MainViewModel, shown: DayView?) {
  val reduced = rememberReducedMotion()
  var open by rememberSaveable { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  Column(
    Modifier.fillMaxWidth()
      .then(if (reduced) Modifier else Modifier.animateContentSize(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)))
      .clickable(
      interactionSource = remember { MutableInteractionSource() },
      indication = remember { com.example.ui.theme.InstoIndication() },
      onClickLabel = if (open) "Achicar" else "Ver el día completo",
    ) { open = !open }.testTag("inicio_day"),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    SectionLabel("HOY")
    Column(Modifier.heightIn(min = 64.dp)) {
      Text(shown?.today?.let { it.headline ?: it.label } ?: "…", style = MaterialTheme.typography.titleMedium,
        color = if (shown == null) colors.onSurfaceVariant else colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
      val first = shown?.today?.rows?.firstOrNull()
      val summary = listOfNotNull(shown?.today?.caption,
        first?.let { listOfNotNull(it.lead, it.text).joinToString(" ").trim() }).joinToString(" · ")
      Text(summary.ifBlank { if (shown?.weatherLoaded == true) "Sin pronóstico del SMN por ahora." else "Esperando al SMN…" },
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(listOfNotNull(shown?.holiday, shown?.tomorrow?.let { "Mañana: $it" }).joinToString(" · ").ifBlank { " " },
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    if (open && shown != null) {
      com.example.ui.components.AnswerCard(shown.today, onClose = { open = false }, onAction = viewModel::runInfoAction)
    }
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
private data class Decision(
  val title: String, val detail: String?, val actions: List<Pair<String, () -> Unit>>,
)

private const val UNVERIFIED_KEEP = 24 * 3_600_000L

private class DecisionDismissals(context: android.content.Context) {
  private val file = java.io.File(context.noBackupFilesDir, "inicio-dismissals.json")

  /** 1.63.0: discard only the local decisions that have no owner of their own. */
  fun read(now: Long, dismissal: Pair<String, Long>? = null): Map<String, Long> =
    synchronized(com.example.phone.DurableFiles.lockFor(file)) {
      val saved = com.example.phone.DurableFiles.readOrSetAside(file, emptyMap<String, Long>()) { text ->
        val json = org.json.JSONObject(text)
        json.keys().asSequence().associateWith { json.getLong(it) }
      }
      val current = (if (dismissal == null) saved else saved + dismissal).filterValues { it > now }
      if (current != saved) com.example.phone.DurableFiles.writeSetting(file,
        current.takeIf { it.isNotEmpty() }?.let { org.json.JSONObject(it).toString() })
      current
    }
}

/** The local facts «Para decidir» is built from, read off the main thread. */
private data class DecideSources(
  val questions: List<com.example.phone.InstinctQuestionNotifications.Open> = emptyList(),
  val proposals: List<com.example.phone.ProposalBook.Proposal> = emptyList(),
  val unverified: List<PanelHistory.Entry> = emptyList(),
  val workdayWithoutAlarm: LocalDate? = null,
  val dismissed: Map<String, Long> = emptyMap(),
)

@Composable
private fun rememberDecisions(
  active: Boolean, resumed: Int, date: LocalDate, changed: Int, history: List<PanelHistory.Entry>,
): DecideSources {
  val context = LocalContext.current.applicationContext
  var local by remember { mutableStateOf(DecideSources()) }
  var alarmChanged by remember { mutableIntStateOf(0) }
  DisposableEffect(active, context) {
    if (!active) return@DisposableEffect onDispose {}
    val receiver = object : android.content.BroadcastReceiver() {
      override fun onReceive(context: android.content.Context, intent: android.content.Intent) { alarmChanged++ }
    }
    androidx.core.content.ContextCompat.registerReceiver(context, receiver,
      android.content.IntentFilter(android.app.AlarmManager.ACTION_NEXT_ALARM_CLOCK_CHANGED),
      androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED)
    onDispose { context.unregisterReceiver(receiver) }
  }
  LaunchedEffect(active, resumed, date, changed, alarmChanged) {
    if (!active) return@LaunchedEffect
    local = withContext(Dispatchers.IO) {
      DecideSources(
        questions = runCatching { com.example.phone.InstinctQuestionNotifications.open(context) }.getOrDefault(emptyList()),
        proposals = runCatching { com.example.phone.InstinctProposalCenter.book.pending() }.getOrDefault(emptyList()),
        workdayWithoutAlarm = date.takeIf { workdayWithoutAlarm(context, it.plusDays(1)) },
        dismissed = runCatching { DecisionDismissals(context).read(System.currentTimeMillis()) }.getOrDefault(emptyMap()),
      )
    }
  }
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(active, resumed, history) {
    if (!active) return@LaunchedEffect
    while (true) {
      now = System.currentTimeMillis()
      val next = history.asSequence().map { it.at + UNVERIFIED_KEEP }.filter { it > now }.minOrNull() ?: break
      delay(next - now)
    }
  }
  return local.copy(
    unverified = history.filter { now - it.at < UNVERIFIED_KEEP && "u:${it.id}" !in local.dismissed }.take(3),
    workdayWithoutAlarm = local.workdayWithoutAlarm?.takeIf { it == date },
  )
}

/** Tomorrow is a working day (Monday to Friday and no holiday in the cached list) and no alarm rings tomorrow. */
private fun workdayWithoutAlarm(context: android.content.Context, tomorrow: LocalDate): Boolean = runCatching {
  if (tomorrow.dayOfWeek == java.time.DayOfWeek.SATURDAY || tomorrow.dayOfWeek == java.time.DayOfWeek.SUNDAY) return false
  val list = com.example.phone.HolidayStore.read(context, tomorrow.year).list
  if (com.example.phone.Holidays.on(list, tomorrow).any { it.kind.holiday }) return false
  val next = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.triggerTime
  val zone = java.time.ZoneId.systemDefault()
  next == null || java.time.Instant.ofEpochMilli(next).atZone(zone).toLocalDate() != tomorrow
}.getOrDefault(false)

/**
 * «Para decidir» (1.63.0): only when something needs the person; each item is solved or dismissed right here. Nothing
 * is notified and nothing is sent by WhatsApp from here.
 */
@Composable
private fun DecideStrip(
  viewModel: MainViewModel, state: FloatingAssistantState, sources: DecideSources, scope: kotlinx.coroutines.CoroutineScope, changed: () -> Unit,
) {
  val context = LocalContext.current.applicationContext
  fun background(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { runCatching(block) }; changed() }
  fun dismiss(key: String, until: Long) {
    background { DecisionDismissals(context).read(System.currentTimeMillis(), key to until) }
  }
  val items = buildList {
    sources.questions.forEach { open ->
      val q = open.question
      val choices: List<Pair<String, () -> Unit>> =
        if (open.preview) listOf("Ver" to { background { com.example.phone.InstinctQuestionNotifications.approve(context, open.id) } })
        else q.options.mapIndexed { i, label -> label to { background { com.example.phone.InstinctQuestionNotifications.answer(context, open.id, i) } } }
      add(Decision("Instinct pregunta: ${q.text}", null,
        choices + ("Descartar" to { background { com.example.phone.InstinctQuestionNotifications.discard(context, open.id) } })))
    }
    sources.proposals.forEach { p ->
      add(Decision("Propuesta de Instinct: ${p.summary}", p.order.take(80),
        listOf("Confirmar" to { viewModel.confirmInstinctProposalFromNotification(p.id, p.token); changed() },
          "Descartar" to { background { com.example.phone.InstinctProposalCenter.discard(context, p.id) } })))
    }
    state.pendingRequest?.let { pending ->
      add(Decision(pending.text, "Quedó sin hacer, sin conexión.",
        listOf("Hacer ahora" to { viewModel.runPendingRequest(pending.id) {} }, "Descartar" to { viewModel.discardPendingRequest(pending.id) })))
    }
    sources.unverified.forEach { entry ->
      add(Decision(entry.summary, "No pude confirmar si se hizo.",
        listOf("Revisar" to { viewModel.checkRecentAction(entry.id) },
          "Descartar" to { dismiss("u:${entry.id}", entry.at + UNVERIFIED_KEEP) })))
    }
    sources.workdayWithoutAlarm?.takeIf { "alarm:$it" !in sources.dismissed }?.let { date ->
      add(Decision("Mañana es laborable y no hay alarma", null,
        listOf("Poner una" to { viewModel.prefillFloatingText("poné una alarma mañana a las ", requestFocus = true) },
          "Descartar" to { dismiss("alarm:$date", date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()) })))
    }
  }
  if (items.isEmpty()) return
  Column(Modifier.fillMaxWidth().padding(bottom = 16.dp).testTag("inicio_decide"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SectionLabel("PARA DECIDIR")
    items.forEach { d ->
      Column(Modifier.fillMaxWidth()) {
        Text(d.title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        d.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          d.actions.forEach { (label, act) -> TextButton(onClick = act, modifier = Modifier.heightIn(min = 48.dp)) { Text(label) } }
        }
      }
    }
  }
}

private const val LOG_HEADER = "log_header"
private const val LOG_FOOTER = "log_footer"

private data class InicioHistory(val recent: RecentActions, val unverified: List<PanelHistory.Entry>)

@Composable
private fun rememberInicioHistory(active: Boolean, resumed: Int, date: LocalDate): InicioHistory? {
  val context = LocalContext.current.applicationContext
  var history by remember { mutableStateOf<InicioHistory?>(null) }
  LaunchedEffect(active, resumed, date) {
    if (!active) return@LaunchedEffect
    PanelHistory.updates.collectLatest {
      history = withContext(Dispatchers.IO) {
        runCatching {
          val entries = PanelHistory.recent(context)
          InicioHistory(com.example.ui.RecentActionsModel.build(entries, PanelHistory.quickActions(context), System.currentTimeMillis()),
            entries.take(20).filter { it.verdict == com.example.phone.OutcomeVerdict.INDETERMINATE })
        }.getOrNull()
      }
    }
  }
  return history
}

/** 1.63.0: lazy day headings and group rows, with the same controls as the pill. */
@Composable
@NonRestartableComposable
private fun LogSection(rows: InicioRows, viewModel: MainViewModel, state: FloatingAssistantState, recent: RecentActions?) {
  var editing by remember { mutableStateOf<RecentActions.Group?>(null) }
  val readiness = viewModel.structuredReadiness(state)
  val blocked = remember(readiness) { readiness.reason() }
  val callbacks = com.example.ui.rememberRecentCallbacks(viewModel)
  val shown = recent?.copy(blocked = blocked) ?: return
  rows.row(LOG_HEADER, gap = false) {
    Column(Modifier.fillMaxWidth().testTag("overlay_recent").padding(horizontal = 12.dp).padding(top = 8.dp),
      verticalArrangement = Arrangement.spacedBy(6.dp)) {
      com.example.ui.components.RecentActionsHeading(shown, callbacks, log = true)
      Column { com.example.ui.components.RecentActionsQuickRows(shown, callbacks) }
    }
  }
  shown.days.forEach { day ->
    rows.row("log:day:${day.label}", gap = false) {
      Box(Modifier.padding(horizontal = 12.dp)) { com.example.ui.components.RecentActionsDay(day.label) }
    }
    day.groups.forEach { group ->
      rows.row(group.id, gap = false, aliases = group.ids) {
        Column(Modifier.padding(horizontal = 12.dp).padding(bottom = 6.dp)) {
          com.example.ui.components.RecentActionsRow(group, blocked == null, callbacks, leaving = false) { editing = group }
          WhyDetail(group, onRetry = { callbacks.onRepeat(group.id) })
        }
      }
    }
  }
  rows.row(LOG_FOOTER, gap = false) {
    Box(Modifier.padding(horizontal = 12.dp).padding(bottom = 8.dp)) {
      com.example.ui.components.RecentActionsClear(shown, callbacks)
    }
  }
  com.example.ui.components.RecentActionsEdit(editing, blocked == null, callbacks, onDismiss = { editing = null })
}

/** What «¿Por qué?» shows of one row, read when opened. */
private data class Why(val heard: String?, val resolver: ActionTrace.Resolver?, val action: String, val params: List<String>,
  val check: String, val reason: String?)

/**
 * «¿Por qué?» (1.63.0), collapsed: what Insto understood, who resolved it (the phone, or Gemini/Groq), the action and
 * its parameters, how it checked the result and, when it failed, why and a one-touch retry. From the journal's row and
 * [ActionTrace]; no AI is asked.
 */
@Composable
internal fun WhyDetail(group: RecentActions.Group, onRetry: () -> Unit) {
  val context = LocalContext.current.applicationContext
  var open by rememberSaveable(group.id) { mutableStateOf(false) }
  var why by remember(group.id) { mutableStateOf<Why?>(null) }
  LaunchedEffect(open, group.id) {
    if (!open || why != null) return@LaunchedEffect
    why = withContext(Dispatchers.IO) { runCatching { readWhy(context, group) }.getOrNull() }
  }
  val colors = MaterialTheme.colorScheme
  Column(Modifier.padding(start = 30.dp)) {
    Text(if (open) "Ocultar ¿por qué?" else "¿Por qué?", style = MaterialTheme.typography.labelSmall,
      color = colors.onSurfaceVariant,
      modifier = Modifier.heightIn(min = 32.dp).clickable(onClickLabel = "¿Por qué?") { open = !open }.padding(vertical = 8.dp)
        .testTag("inicio_why"))
    val reduced = rememberReducedMotion()
    AnimatedVisibility(open, enter = if (reduced) EnterTransition.None else fadeIn() + expandVertically(),
      exit = if (reduced) ExitTransition.None else fadeOut() + shrinkVertically()) {
      val w = why
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (w == null) Text("…", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        else {
          @Composable fun line(label: String, value: String) =
            Text("$label: $value", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
          line("Entendí", w.heard?.let { "«$it»" } ?: "no quedó registrado")
          line("Lo resolví", w.resolver?.label ?: "no quedó registrado")
          line("Acción", w.action + if (w.params.isNotEmpty()) " (${w.params.joinToString(", ")})" else "")
          line("Comprobación", w.check)
          w.reason?.let { line("Motivo", it) }
          if (group.status == RecentActions.Status.FAILED || group.status == RecentActions.Status.UNKNOWN)
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reintentar") }
        }
      }
    }
  }
}

private fun readWhy(context: android.content.Context, group: RecentActions.Group): Why {
  val trace = ActionTrace.read(context, group.id)
  val row = com.example.phone.InstinctExecutions.journal(context).get(group.id)
  val entry = PanelHistory.entry(context, group.id)
  val params = group.fields.map { "${it.label}: ${it.value}" }
  val check = when (group.status) {
    RecentActions.Status.DONE -> "leí el estado del teléfono después y coincidía"
    RecentActions.Status.HANDED_OFF -> "se lo pasé a la app; ese resultado no se puede leer desde acá"
    RecentActions.Status.FAILED -> "leí el estado del teléfono después y no cambió"
    RecentActions.Status.UNKNOWN -> "no pude leer el estado del teléfono"
  }
  return Why(trace?.heard, trace?.resolver, entry?.summary ?: group.title, params, check,
    row?.reason?.takeIf { group.status != RecentActions.Status.DONE })
}

// ---- Rutinas y escenas ----

private fun routineKey(id: String) = "routine:$id"
private fun sceneKey(id: String) = "scene:$id"

/**
 * What «Guardá eso como…» saved and the named scenes (1.63.0): run with one touch (held when a step is sensitive, as
 * the panel's confirmations), rename, delete. Running goes through the session, like saying its name.
 */
@Composable
@NonRestartableComposable
private fun RoutinesSection(
  rows: InicioRows, viewModel: MainViewModel, state: FloatingAssistantState, active: Boolean, resumed: Int, result: Long,
) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var routines by remember { mutableStateOf<List<com.example.phone.ConfiguredRoutine>>(emptyList()) }
  var scenes by remember { mutableStateOf<List<com.example.phone.SceneDefinition>>(emptyList()) }
  var local by remember { mutableIntStateOf(0) }
  var renaming by remember { mutableStateOf<String?>(null) }
  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(active, resumed, result, local) {
    if (!active) return@LaunchedEffect
    val (savedRoutines, savedScenes) = withContext(Dispatchers.IO) {
      runCatching { com.example.phone.RoutineDemonstration.demonstrated(PanelHistory.routines(context)) }.getOrDefault(emptyList()) to
        runCatching { com.example.phone.SceneStore(context).read() }.getOrDefault(emptyList())
    }
    routines = savedRoutines
    scenes = savedScenes
  }
  val idle = state.mode == FloatingMode.IDLE || state.mode == FloatingMode.TYPING
  fun io(done: String, block: () -> Boolean) = scope.launch {
    val ok = withContext(Dispatchers.IO) { runCatching(block).getOrDefault(false) }
    if (ok) runCatching { com.example.phone.InstinctCatalogPublisher.changed(context) }
    message = if (ok) done else "No se pudo guardar el cambio."
    local++
  }
  rows.row("routines_header") { SectionLabel("RUTINAS") }
  if (routines.isEmpty()) rows.row("routines_empty") {
    SettingsDescription("Hacé algunas cosas con Insto y decí «guardá eso como modo cine».")
  }
  routines.forEach { routine ->
    rows.row(routineKey(routine.id)) {
      val sensitive = routine.commands.any { com.example.phone.ConfirmHoldPolicy.requiresHold(it) }
      NamedRun(
        name = routine.name,
        detail = routine.commands.joinToString(" · ") { com.example.phone.CompoundChainPolicy.label(it) },
        sensitive = sensitive, enabled = idle, renaming = renaming == routine.id,
        onRun = { viewModel.runStructured(PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, argument = routine.name)) },
        onRename = { renaming = routine.id },
        onRenamed = { name ->
          renaming = null
          val wanted = com.example.phone.RoutineDemonstration.clean(name)
          if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
            com.example.phone.RoutineDemonstration.update(PanelHistory.routines(context), routine.id) { it.copy(name = wanted) }
          }
        },
        onDelete = { io("Borré «${routine.name}».") { com.example.phone.RoutineDemonstration.update(PanelHistory.routines(context), routine.id) { null } } },
      )
    }
  }
  rows.row("scenes_header") { SectionLabel("ESCENAS") }
  if (scenes.isEmpty()) rows.row("scenes_empty") {
    SettingsDescription("Todavía no hay escenas. Se arman en Ajustes › Escenas.")
  }
  scenes.forEach { scene ->
    rows.row(sceneKey(scene.id)) {
      NamedRun(
        name = scene.name, detail = "${scene.steps.size} pasos", sensitive = false, enabled = idle,
        renaming = renaming == scene.id,
        onRun = { viewModel.runStructured(PhoneCommand.Scene(scene.name)) },
        onRename = { renaming = scene.id },
        onRenamed = { name ->
          renaming = null
          val wanted = name.trim()
          if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
            val store = com.example.phone.SceneStore(context)
            store.save(store.read().map { if (it.id == scene.id) it.copy(name = wanted) else it }); true
          }
        },
        onDelete = { io("Borré «${scene.name}».") {
          val store = com.example.phone.SceneStore(context)
          store.save(store.read().filterNot { it.id == scene.id }); true
        } },
      )
    }
  }
  message?.let { text -> rows.row("routines_status") { SettingsDescription(text) } }
}

@Composable
private fun NamedRun(
  name: String, detail: String, sensitive: Boolean, enabled: Boolean, renaming: Boolean,
  onRun: () -> Unit, onRename: () -> Unit, onRenamed: (String) -> Unit, onDelete: () -> Unit,
) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    if (renaming) {
      var value by remember(name) { mutableStateOf(name) }
      Row(verticalAlignment = Alignment.CenterVertically) {
        TracedTextField(value, { value = it }, Modifier.weight(1f), maxLines = 1)
        TextButton(onClick = { onRenamed(value) }) { Text("Guardar") }
      }
    } else {
      Text(name, style = MaterialTheme.typography.titleMedium)
      Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      if (sensitive) HoldToConfirmButton("Ejecutar", onConfirm = { if (enabled) onRun() }, shape = MaterialTheme.shapes.small)
      else com.example.ui.theme.OutlinedButton(onClick = onRun, enabled = enabled, shape = MaterialTheme.shapes.small,
        modifier = Modifier.heightIn(min = 48.dp)) { Text("Ejecutar") }
      TextButton(onClick = onRename) { Text("Renombrar") }
      TextButton(onClick = onDelete) { Text("Borrar") }
    }
  }
}

// ---- Instinct ----

/** What Instinct's section shows, read off the main thread. */
private data class InstinctView(
  val summary: InstinctSummary?,
  val questions: List<com.example.phone.InstinctQuestionNotifications.Open>,
  val orders: List<com.example.phone.ExecutionRecord>,
  val doorbell: String,
)

/**
 * Instinct (1.63.0): the doorbell's state, the questions waiting (answered here), the last orders of the mailbox with
 * their result, and the autonomy levels (a link to their setting). Nothing is sent by WhatsApp from here.
 */
@Composable
@NonRestartableComposable
private fun InstinctSection(
  rows: InicioRows, active: Boolean, revision: Any, onOpenSettings: (String?) -> Unit, changed: () -> Unit,
) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var view by remember { mutableStateOf<InstinctView?>(null) }
  LaunchedEffect(active, revision) {
    if (!active) return@LaunchedEffect
    view = withContext(Dispatchers.IO) {
      runCatching {
        InstinctView(
          runCatching { loadInstinctSummary(context) }.getOrNull(),
          com.example.phone.InstinctQuestionNotifications.open(context),
          com.example.phone.InstinctExecutions.journal(context).recent(10)
            .filter { it.transport != com.example.phone.ExecutionTransport.PANEL && it.transport != com.example.phone.ExecutionTransport.UNDO },
          runCatching { com.example.phone.InstinctDoorbell.status(context) }.getOrDefault("Sin datos del timbre."),
        )
      }.getOrNull()
    }
  }
  val shown = view
  if (shown == null) {
    rows.row("instinct_loading") { Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant) }
    return
  }
  rows.row("doorbell_header") { SectionLabel("TIMBRE") }
  rows.row("doorbell_status") { Text(shown.doorbell, style = MaterialTheme.typography.bodyMedium) }
  rows.row("doorbell_muted", gap = false) { DoorbellMutedCard() }
  rows.row("questions_header") { SectionLabel("PREGUNTAS") }
  if (shown.questions.isEmpty()) rows.row("questions_empty") { SettingsDescription("No hay preguntas sin responder.") }
  shown.questions.forEach { open ->
    rows.row("question:${open.id}") {
      Column {
        Text(open.question.text, style = MaterialTheme.typography.bodyLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          fun act(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { runCatching(block) }; changed() }
          if (open.preview) TextButton(onClick = { act { com.example.phone.InstinctQuestionNotifications.approve(context, open.id) } }) { Text("Ver") }
          else open.question.options.forEachIndexed { i, label ->
            TextButton(onClick = { act { com.example.phone.InstinctQuestionNotifications.answer(context, open.id, i) } }) { Text(label) }
          }
          TextButton(onClick = { act { com.example.phone.InstinctQuestionNotifications.discard(context, open.id) } }) { Text("Descartar") }
        }
      }
    }
  }
  rows.row("instinct_orders") { SectionLabel("ÚLTIMAS ÓRDENES") }
  if (shown.orders.isEmpty()) rows.row("instinct_orders_empty") { SettingsDescription("Todavía no hay órdenes de Instinct.") }
  shown.orders.forEach { row ->
    val time = orderTime(row.updatedAt)
    rows.row("order:${row.executionId}") {
      Column {
        Text(row.line.take(80), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text("$time · ${row.result ?: row.state.name.lowercase()}" + (row.reason?.let { " · $it" } ?: ""),
          style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
          overflow = TextOverflow.Ellipsis)
      }
    }
  }
  rows.row("autonomy_header") { SectionLabel("AUTONOMÍA") }
  rows.row("autonomy_status") {
    Text(if (shown.summary?.enabled == true) "Órdenes de Instinct: activadas" else "Órdenes de Instinct: desactivadas",
      style = MaterialTheme.typography.bodyMedium)
  }
  rows.row("autonomy_link") {
    TextButton(onClick = { onOpenSettings(SettingsKeys.PROPOSALS) }, modifier = Modifier.testTag("inicio_autonomy")) {
      Text("Niveles de autonomía")
    }
  }
}

/** «10/12 18:30»: when a mailbox order last changed. */
private fun orderTime(millis: Long): String =
  java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(millis))

// ---- Aprender ----

/**
 * Aprender (1.63.0): «Lo que no entendí» (teach with one touch) and the catalog of «¿Qué podés hacer?», headed by the
 * examples built from this phone's data ([FloatingAssistantState.examples], the same as the pill's chips). An example
 * goes to the field, as typed; nothing runs by itself.
 */
@Composable
@NonRestartableComposable
private fun LearnSection(
  rows: InicioRows, viewModel: MainViewModel, state: FloatingAssistantState, active: Boolean, resumed: Int,
) {
  val context = LocalContext.current
  var message by remember { mutableStateOf<String?>(null) }
  var missing by remember { mutableStateOf(emptySet<com.example.ui.UserCapabilityCatalog.Requirement>()) }
  LaunchedEffect(active, resumed) {
    if (active) missing = withContext(Dispatchers.IO) { com.example.ui.PhoneReadiness.missing(context) }
  }
  rows.row("missed_header") { SectionLabel("LO QUE NO ENTENDÍ") }
  if (active) rows.row("missed_requests") {
    MissedRequestsSection(onTeach = { entry ->
      context.startActivity(android.content.Intent(context, com.example.speech.GroqSettingsActivity::class.java)
        .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_PROVIDER, com.example.speech.GroqSettingsActivity.SECTION_PHRASES)
        .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_TEACH, entry.text)
        .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_TEACH_CANONICAL, entry.canonical))
    }, onMessage = { message = it })
  }
  message?.let { text -> rows.row("learn_status") { SettingsDescription(text) } }
  if (state.examples.isNotEmpty()) {
    rows.row("examples_header") { SectionLabel("PROBÁ CON TUS DATOS") }
    state.examples.forEachIndexed { index, example ->
      rows.row("example:$index") {
        Text("«$example»", style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.heightIn(min = 40.dp).clickable(onClickLabel = "Probar") {
            viewModel.prefillFloatingText(example, requestFocus = true)
          }.padding(vertical = 8.dp))
      }
    }
  }
  rows.row("capabilities_header") { SectionLabel("¿QUÉ PODÉS HACER?") }
  rows.row("capabilities") {
    com.example.ui.CapabilitiesCatalog(opened = null, missing = missing,
      onExample = { viewModel.prefillFloatingText(it, requestFocus = true) },
      onFix = { requirement ->
        com.example.ui.PhoneReadiness.fixFor(requirement)?.let { com.example.ui.PhoneReadiness.open(context, it) }
      })
  }
}

// ---- Búsqueda global ----

/** One result of Inicio's search, by kind. */
private sealed interface SearchHit {
  data class Section(val tab: InicioTab, val key: String? = null) : SearchHit
  data class Setting(val key: String) : SearchHit
  data class Example(val text: String) : SearchHit
}

/** What the search looks into, read once per query off the main thread. Local only: no network, no AI. */
private data class SearchEntry(val text: String, val key: String)
private data class SearchCorpus(
  val notes: List<SearchEntry>, val log: List<SearchEntry>, val routines: List<SearchEntry>,
)

/**
 * The global search (1.63.0): notes, lists, the log, routines and scenes, capabilities ([com.example.ui.UserCapabilityCatalog])
 * and Ajustes ([com.example.ui.SettingsIndex], the same search as Ajustes). Grouped by kind; a touch opens its section.
 */
@Composable
private fun GlobalSearchResults(query: String, onOpen: (SearchHit) -> Unit) {
  val context = LocalContext.current.applicationContext
  var corpus by remember { mutableStateOf<SearchCorpus?>(null) }
  LaunchedEffect(Unit) {
    corpus = withContext(Dispatchers.IO) {
      val book = runCatching { com.example.phone.NotesStore.of(context).read() }.getOrNull()
      SearchCorpus(
        notes = book?.let { b ->
          b.lists.flatMap { list ->
            listOf(SearchEntry("Lista ${list.name}", noteListKey(list.key))) +
              list.items.map { SearchEntry(it.text, noteItemKey(list.key, it.id)) }
          } + b.notes.map { SearchEntry(it.text, noteKey(it.id)) }
        }.orEmpty(),
        log = runCatching {
          val entries = PanelHistory.recent(context)
          val summaryById = entries.associate { it.id to it.summary }
          com.example.ui.RecentActionsModel.build(entries, emptyList(), System.currentTimeMillis()).days.flatMap { day ->
            day.groups.flatMap { group -> group.ids.mapNotNull { summaryById[it] }.distinct().map { SearchEntry(it, group.id) } }
          }
        }.getOrDefault(emptyList()),
        routines = runCatching { com.example.phone.RoutineDemonstration.demonstrated(PanelHistory.routines(context))
          .map { SearchEntry(it.name, routineKey(it.id)) } }.getOrDefault(emptyList()) +
          runCatching { com.example.phone.SceneStore(context).read()
            .map { SearchEntry(it.name, sceneKey(it.id)) } }.getOrDefault(emptyList()),
      )
    }
  }
  val words = com.example.ui.SettingsIndex.normalized(query).split(' ').filter { it.isNotBlank() }
  fun matches(text: String) = com.example.ui.SettingsIndex.normalized(text).let { hay -> words.all { hay.contains(it) } }
  val c = corpus
  val groups = buildList {
    if (c != null) {
      add(Triple("Notas y listas", c.notes.filter { matches(it.text) }, InicioTab.NOTAS))
      add(Triple("Bitácora", c.log.filter { matches(it.text) }, InicioTab.INICIO))
      add(Triple("Rutinas y escenas", c.routines.filter { matches(it.text) }, InicioTab.RUTINAS))
    }
  }
  Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.testTag("inicio_search_results")) {
    groups.filter { it.second.isNotEmpty() }.forEach { (title, hits, target) ->
      SectionLabel(title.uppercase())
      hits.take(8).forEach { hit -> ResultLine(hit.text) { onOpen(SearchHit.Section(target, hit.key)) } }
    }
    val capabilities = com.example.ui.UserCapabilityCatalog.search(query)
    if (capabilities.isNotEmpty()) {
      SectionLabel("CAPACIDADES")
      capabilities.take(6).forEach { hit ->
        ResultLine("${hit.capability.title} · ${hit.capability.examples.firstOrNull().orEmpty()}") {
          onOpen(hit.capability.examples.firstOrNull()?.let { SearchHit.Example(it) } ?: SearchHit.Section(InicioTab.APRENDER))
        }
      }
    }
    val settings = com.example.ui.SettingsIndex.search(query)
    if (settings.isNotEmpty()) {
      SectionLabel("AJUSTES")
      settings.take(8).forEach { hit ->
        ResultLine(hit.setting?.title?.let { "${hit.section.title} › $it" } ?: hit.section.title) {
          onOpen(SearchHit.Setting(hit.section.key))
        }
      }
    }
    if (c != null && groups.all { it.second.isEmpty() } && capabilities.isEmpty() && settings.isEmpty())
      Text("No encontré nada con «${query.trim()}».", style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun ResultLine(text: String, onClick: () -> Unit) {
  Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onClick).padding(vertical = 10.dp))
}
