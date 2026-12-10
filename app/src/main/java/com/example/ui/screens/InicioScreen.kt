package com.example.ui.screens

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
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.DropdownMenu
import com.example.ui.theme.DropdownMenuItem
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
import androidx.compose.runtime.State
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableIntStateOf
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.currentStateAsState
import androidx.lifecycle.compose.LocalLifecycleOwner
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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/** Inicio's sections (1.63.0): plain words in a row, like the rest of Insto; the active one is kept across rotation. */
internal object InicioSpacing {
  val inline = 4.dp
  val compact = 8.dp
  val section = 16.dp
}

private val inicioIdleModes = setOf(FloatingMode.IDLE, FloatingMode.TYPING)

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
  val assistant = viewModel.floatingAssistant.collectAsStateWithLifecycle()
  val lifecycleState by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
  val visible = lifecycleState.isAtLeast(Lifecycle.State.STARTED)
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
  val expanded by remember(motion, reduced) { derivedStateOf { reduced || motion.progress >= 1f } }
  var entered by rememberSaveable { mutableStateOf(expanded) }
  LaunchedEffect(expanded) { if (expanded) entered = true }
  val showSections = expanded || entered && motion.arrivalTarget != 1f
  val cascade = if (showSections) rememberCascade(settled) else Cascade.Still
  val signals = rememberInicioSignals(visible, resumed)
  val date = rememberInicioDate(visible, resumed, signals.time)
  val pendingHome by remember(assistant) { derivedStateOf { assistant.value.pendingRequest != null } }
  val pendingInstinct by remember(assistant) { derivedStateOf { assistant.value.proposalsWaiting > 0 } }
  val historyVisible = visible && (settled == InicioTab.INICIO.ordinal || settled == InicioTab.RUTINAS.ordinal)
  DisposableEffect(viewModel, ownerId, historyVisible) {
    viewModel.inicioHistoryVisible(ownerId, historyVisible)
    onDispose { if (historyVisible) viewModel.inicioHistoryVisible(ownerId, false) }
  }
  LaunchedEffect(viewModel, historyVisible, date, resumed) {
    if (!historyVisible) return@LaunchedEffect
    combine(PanelHistory.updates, com.example.phone.ConfiguredRoutineStore.updates) { _, _ -> Unit }
      .collect { viewModel.refreshInicioHistory() }
  }
  val notes = rememberInicioNotes(visible && settled == InicioTab.NOTAS.ordinal && !(searching && query.isNotBlank()), resumed)

  InicioAssistantSurface(
    viewModel = viewModel,
    assistant = assistant,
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
          GlobalSearchResults(query, visible, onOpen = { hit ->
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
          InicioTabs(pager, pendingHome, pendingInstinct) { tab ->
            destination = null
            scope.launch { select(tab) }
          }
        }
        HorizontalPager(state = pager, modifier = Modifier.fillMaxSize().padding(top = 8.dp),
          key = { InicioTab.entries[it].name }) { page ->
          val tab = InicioTab.entries[page]
          val selected = page == settled
          val active = selected && visible
          val rows = InicioRows()
          when (tab) {
            InicioTab.INICIO -> MainSection(rows, viewModel, assistant, active, resumed, date, signals, decisionsChanged,
              changed = { decisionsChanged++ }, motion = motion, reduced = reduced, destination = destination)
            InicioTab.NOTAS -> NotesSection(rows, notes)
            InicioTab.RUTINAS -> RoutinesSection(rows, viewModel, assistant, active, resumed)
            InicioTab.INSTINCT -> InstinctSection(rows, active, resumed, decisionsChanged,
              onOpenSettings) { decisionsChanged++ }
            InicioTab.APRENDER -> LearnSection(rows, viewModel, assistant, active, resumed)
          }
          InicioList(rows, lists[page], if (active) cascade else Cascade.Still,
            showSections = showSections, active = selected, target = destination, onReached = { reached ->
              if (destination == reached) destination = null
            })
        }
      }
    },
  )
}

/** Keeps high-frequency assistant state reads inside the existing composer. */
@Composable
private fun InicioAssistantSurface(
  viewModel: MainViewModel,
  assistant: State<FloatingAssistantState>,
  host: AssistSurfaceHost,
  ownerId: String,
  hasMic: MutableState<Boolean>,
  autoSendEnabled: Boolean,
  autoFocusText: Boolean,
  simpleMode: Boolean,
  motion: PanelMotion,
  layout: PanelLayout,
  fullHeader: @Composable () -> Unit,
  fullContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
) {
  AssistSurface(viewModel, assistant.value, host, ownerId, hasMic, autoSendEnabled, autoFocusText, simpleMode,
    motion, layout, fullHeader = fullHeader, fullContent = fullContent)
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
private fun InicioTabs(pager: PagerState, pendingHome: Boolean, pendingInstinct: Boolean, onSelect: (InicioTab) -> Unit) {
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
      val pending = when (tab) {
        InicioTab.INICIO -> pendingHome
        InicioTab.INSTINCT -> pendingInstinct
        else -> false
      }
      val width = remember(tab, style, measurer) {
        measurer.measure(tab.label, style.copy(fontWeight = FontWeight.SemiBold), maxLines = 1).size.width
      }
      Box(
        Modifier.width(with(density) { width.toDp() } + 12.dp).heightIn(min = 48.dp)
          .onGloballyPositioned { coordinates ->
            val at = coordinates.positionInParent().x
            bounds[index] = Rect(at, 0f, at + coordinates.size.width, 0f)
          }
          .drawBehind {
            if (pending) drawCircle(colors.onSurfaceVariant, radius = 2.dp.toPx(),
              center = Offset(size.width - 2.dp.toPx(), size.height / 2))
          }
          .semantics {
            selected = active
            if (pending) stateDescription = "Tiene pendientes"
          }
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
    val key: String, val cascade: Boolean, val gap: Boolean, val aliases: List<String>,
    val type: String, val content: @Composable () -> Unit,
  )
  val items = mutableListOf<Row>()

  fun row(
    key: String, cascade: Boolean = true, gap: Boolean = true, aliases: List<String> = emptyList(),
    type: String = key.substringBefore(':'), content: @Composable () -> Unit,
  ) {
    items += Row(key, cascade, gap, aliases, type, content)
  }
}

@Composable
private fun InicioList(
  rows: InicioRows, list: LazyListState, cascade: Cascade, showSections: Boolean, active: Boolean,
  target: String?, onReached: (String) -> Unit,
) {
  val reduced = rememberReducedMotion()
  val highlight = MaterialTheme.colorScheme.surfaceVariant
  val targetIndex = if (target == null) -1 else rows.items.indexOfFirst { it.key == target || target in it.aliases }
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
    Modifier.fillMaxSize().scrollFade(list),
    state = list,
  ) {
    itemsIndexed(rows.items, key = { _, row -> row.key }, contentType = { _, row -> row.type }) { index, row ->
      val reveal = remember(cascade, row.key, showSections) {
        showSections && row.cascade && index < Cascade.MAX_DELAYED && revealed.add(row.key)
      }
      Box(
        Modifier.fillMaxWidth()
          .then(if (row.gap) Modifier.padding(bottom = InicioSpacing.section) else Modifier)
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
  rows: InicioRows, viewModel: MainViewModel, assistant: State<FloatingAssistantState>, active: Boolean,
  resumed: Int, date: LocalDate, signals: InicioSignals, decisionsChanged: Int, changed: () -> Unit,
  motion: PanelMotion, reduced: Boolean, destination: String?,
) {
  val day = rememberDay(active, resumed, date, signals)
  val history by viewModel.inicioHistory.collectAsStateWithLifecycle()
  val unverified = remember(history?.days) {
    history?.days.orEmpty().flatMap { day ->
      day.groups.flatMap { group ->
        group.runs.filter { it.status == RecentActions.Status.UNKNOWN }.map { UnverifiedAction(it.id, group.title, it.at) }
      }
    }.sortedByDescending { it.at }
  }
  val offered by remember(assistant) { derivedStateOf { assistant.value.proposalsWaiting } }
  val decisions = rememberDecisions(active, resumed, date, decisionsChanged, signals.alarm, offered, unverified)
  rows.row("day", cascade = false, gap = false) {
    Box(Modifier.inicioExpand(motion, reduced).padding(bottom = 16.dp)) { DayHeader(viewModel, day) }
  }
  val pending by remember(assistant) { derivedStateOf { assistant.value.pendingRequest } }
  LaunchedEffect(active) {
    if (active) com.example.phone.LiveUpdates.updates.collect { viewModel.refreshNowStrip() }
  }
  val items by remember(assistant) { derivedStateOf { assistant.value.now } }
  val now = remember(items) { items.filter { it.kind != NowStrip.Kind.PENDING } }
  rows.row("now") {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
      SectionHeading("AHORA", onRefresh = viewModel::refreshNowStrip)
      val status by viewModel.nowLoadState.collectAsStateWithLifecycle()
      when (status) {
        com.example.ui.NowPanel.LoadState.LOADING -> SettingsDescription("Cargando actividad…")
        com.example.ui.NowPanel.LoadState.UNAVAILABLE -> SettingsDescription("No se pudo actualizar la actividad.")
        com.example.ui.NowPanel.LoadState.READY -> if (now.isEmpty()) SettingsDescription("Nada en curso.")
      }
      val idle by remember(assistant) { derivedStateOf { assistant.value.mode in inicioIdleModes } }
      com.example.ui.components.NowStripView(now, expanded = true, actions = com.example.ui.components.NowStripActions(
        onToggle = {}, onAct = { item -> viewModel.runNowItem(item) {} }, onDiscard = viewModel::discardNowItem),
        enabled = idle, flat = true)
    }
  }
  DecisionRows(rows, viewModel, pending, decisions, changed)
  val followUp by remember(assistant) {
    derivedStateOf { assistant.value.let { if (it.followUp) it.transcript ?: it.status.orEmpty() else null } }
  }
  if (followUp != null) rows.row("follow_up") {
    Text("Seguimos con lo anterior: «$followUp»",
      style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = Modifier.testTag("inicio_follow_up"))
  }
  LastAnswerRow(rows, viewModel, assistant)
  LogSection(rows, viewModel, assistant, history, active, destination)
}

@Composable
internal fun SectionLabel(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.semantics { heading() })
}

@Composable
internal fun SectionHeading(text: String, onRefresh: () -> Unit) {
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.weight(1f)) { SectionLabel(text) }
    IconButton(onClick = onRefresh) { Icon(Icons.Filled.Refresh, "Actualizar ${text.lowercase()}") }
  }
}

/** 1.63.0: a local midnight boundary, including short and long days. */
@Composable
private fun rememberInicioDate(visible: Boolean, resumed: Int, timeChanged: Int): LocalDate {
  var date by remember { mutableStateOf(LocalDate.now()) }
  LaunchedEffect(visible, resumed, timeChanged) {
    if (!visible) return@LaunchedEffect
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

// ---- Rutinas y escenas ----

internal fun routineKey(id: String) = "routine:$id"
internal fun sceneKey(id: String) = "scene:$id"

/**
 * What «Guardá eso como…» saved and the named scenes (1.63.0): run with one touch (held when a step is sensitive, as
 * the panel's confirmations), rename, delete. Running goes through the session, like saying its name.
 */
@Composable
@NonRestartableComposable
private fun RoutinesSection(
  rows: InicioRows, viewModel: MainViewModel, assistant: State<FloatingAssistantState>, active: Boolean, resumed: Int,
) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var routines by remember { mutableStateOf<List<com.example.phone.ConfiguredRoutine>>(emptyList()) }
  var scenes by remember { mutableStateOf<List<com.example.phone.SceneDefinition>>(emptyList()) }
  var local by remember { mutableIntStateOf(0) }
  var renaming by remember { mutableStateOf<String?>(null) }
  var message by remember { mutableStateOf<String?>(null) }
  var inverse by remember { mutableStateOf<(() -> Boolean)?>(null) }
  var saving by remember { mutableStateOf(false) }
  var loadedRoutines by remember { mutableStateOf(false) }
  var loadedScenes by remember { mutableStateOf(false) }
  var routineError by remember { mutableStateOf(false) }
  var sceneError by remember { mutableStateOf(false) }
  val home by viewModel.inicioHistory.collectAsStateWithLifecycle()
  LaunchedEffect(active, resumed, local) {
    if (!active) return@LaunchedEffect
    com.example.phone.ConfiguredRoutineStore.updates.collectLatest {
      val result = withContext(Dispatchers.IO) {
        runCatching { com.example.phone.RoutineDemonstration.demonstratedStrict(PanelHistory.routines(context)) }
      }
      result.onSuccess { routines = it }
      routineError = result.isFailure
      loadedRoutines = true
    }
  }
  LaunchedEffect(active, resumed, local) {
    if (!active) return@LaunchedEffect
    com.example.phone.SceneStore.updates.collectLatest {
      val result = withContext(Dispatchers.IO) { runCatching { com.example.phone.SceneStore(context).readStrict() } }
      result.onSuccess { scenes = it }
      sceneError = result.isFailure
      loadedScenes = true
    }
  }
  val idle by remember(assistant) { derivedStateOf { assistant.value.mode in inicioIdleModes } }
  fun io(done: String, change: () -> (() -> Boolean)?) {
    if (saving) return
    saving = true
    scope.launch {
      try {
        val undo = withContext(Dispatchers.IO) { runCatching(change).getOrNull() }
        if (undo != null) inverse = undo
        message = if (undo != null) done else "No se pudo guardar el cambio."
      } finally { saving = false }
    }
  }
  if (inverse != null) rows.row("library_undo") {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(message.orEmpty(), style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
      TextButton(enabled = !saving, onClick = {
        val undo = inverse ?: return@TextButton
        if (saving) return@TextButton
        saving = true
        scope.launch {
          try {
            val restored = withContext(Dispatchers.IO) { runCatching(undo).getOrDefault(false) }
            inverse = null
            message = if (restored) "Cambio deshecho." else "El cambio ya no se puede deshacer."
          } finally { saving = false }
        }
      }) { Text("Deshacer") }
    }
  }
  rows.row("routines_header") {
    SectionHeading("RUTINAS Y ESCENAS", onRefresh = { local++ })
    home?.message?.let { SettingsDescription(it) }
  }
  if (routineError || scenes.isEmpty() && !loadedScenes || !loadedRoutines || sceneError) rows.row("routines_status_load") {
    SettingsDescription(when {
      routineError && sceneError -> "No se pudieron actualizar rutinas ni escenas."
      routineError -> "No se pudieron actualizar las rutinas."
      sceneError -> "No se pudieron actualizar las escenas."
      else -> "Cargando rutinas y escenas…"
    })
  }
  if (loadedRoutines && !routineError && routines.isEmpty()) rows.row("routines_empty") {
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
        onPin = { viewModel.pinInicioRoutine(routine.id) },
        pinned = home?.quick.orEmpty().any { it.id == routine.id },
        onRenamed = { name ->
          renaming = null
          val wanted = com.example.phone.RoutineDemonstration.clean(name)
          if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
            changeInicioRoutine(context, routine.id, name = wanted)
          }
        },
        onDelete = { io("Borré «${routine.name}».") { changeInicioRoutine(context, routine.id, name = null) } },
      )
    }
  }
  rows.row("scenes_header") { SectionLabel("ESCENAS") }
  if (loadedScenes && !sceneError && scenes.isEmpty()) rows.row("scenes_empty") {
    SettingsDescription("Todavía no hay escenas. Se arman en Ajustes › Escenas.")
  }
  scenes.forEach { scene ->
    rows.row(sceneKey(scene.id)) {
      NamedRun(
        name = scene.name, detail = "${scene.steps.size} pasos", sensitive = false, enabled = idle,
        renaming = renaming == scene.id,
        onRun = { viewModel.runStructured(PhoneCommand.Scene(scene.name)) },
        onRename = { renaming = scene.id },
        onPin = { viewModel.pinInicioScene(scene.id) },
        pinned = false,
        onRenamed = { name ->
          renaming = null
          val wanted = name.trim().take(60)
          if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
            changeInicioScene(context, scene.id, name = wanted)
          }
        },
        onDelete = { io("Borré «${scene.name}».") {
          changeInicioScene(context, scene.id, name = null)
        } },
      )
    }
  }
  message?.takeIf { inverse == null }?.let { text -> rows.row("routines_status") { SettingsDescription(text) } }
}

@Composable
private fun NamedRun(
  name: String, detail: String, sensitive: Boolean, enabled: Boolean, renaming: Boolean,
  onRun: () -> Unit, onRename: () -> Unit, onPin: () -> Unit, pinned: Boolean,
  onRenamed: (String) -> Unit, onDelete: () -> Unit,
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
    var menu by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
      if (sensitive) HoldToConfirmButton("Ejecutar", onConfirm = { if (enabled) onRun() }, shape = MaterialTheme.shapes.small)
      else com.example.ui.theme.OutlinedButton(onClick = onRun, enabled = enabled, shape = MaterialTheme.shapes.small,
        modifier = Modifier.heightIn(min = 48.dp)) { Text("Ejecutar") }
      Box {
        IconButton(onClick = { menu = true }) {
          Icon(Icons.Filled.MoreVert, "Opciones de $name")
        }
        DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
          DropdownMenuItem(text = { Text("Renombrar") }, onClick = { menu = false; onRename() })
          DropdownMenuItem(text = { Text(if (pinned) "Ya fijada" else "Fijar en Inicio") }, enabled = !pinned,
            onClick = { menu = false; onPin() })
          DropdownMenuItem(text = { Text("Eliminar") }, onClick = { menu = false; onDelete() })
        }
      }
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
  rows: InicioRows, active: Boolean, resumed: Int, revision: Int, onOpenSettings: (String?) -> Unit, changed: () -> Unit,
) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var view by remember { mutableStateOf<InstinctView?>(null) }
  var failed by remember { mutableStateOf(false) }
  var refresh by remember { mutableIntStateOf(0) }
  LaunchedEffect(active, resumed, revision, refresh) {
    if (!active) return@LaunchedEffect
    com.example.phone.InstinctExecutionJournal.updates.collectLatest {
      val result = withContext(Dispatchers.IO) {
        runCatching {
          InstinctView(
            loadInstinctSummary(context),
            com.example.phone.InstinctQuestionNotifications.openStrict(context),
            com.example.phone.InstinctExecutions.journal(context).recent(20)
              .filter { it.transport != com.example.phone.ExecutionTransport.PANEL && it.transport != com.example.phone.ExecutionTransport.UNDO }
              .take(10),
            com.example.phone.InstinctDoorbell.status(context),
          )
        }
      }
      result.onSuccess { view = it }
      failed = result.isFailure
    }
  }
  rows.row("doorbell_header", gap = false) {
    Column {
      SectionHeading("INSTINCT") { refresh++ }
      if (failed) SettingsDescription("No se pudieron actualizar los datos de Instinct.")
    }
  }
  val shown = view
  if (shown == null) {
    if (!failed) rows.row("instinct_loading") { SettingsDescription("Cargando Instinct…") }
    return
  }
  rows.row("instinct_doorbell", gap = false) { SectionLabel("TIMBRE") }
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
    rows.row("order:${row.executionId}") {
      Column {
        Text(row.line.take(80), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
        val time = remember(row.updatedAt) { orderTime(row.updatedAt) }
        Text("$time · ${row.transport.code} · ${row.result ?: row.state.name.lowercase()}" + (row.reason?.let { " · $it" } ?: ""),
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
  rows: InicioRows, viewModel: MainViewModel, assistant: State<FloatingAssistantState>, active: Boolean, resumed: Int,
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
  val examples by remember(assistant) { derivedStateOf { assistant.value.examples } }
  if (examples.isNotEmpty()) {
    rows.row("examples_header") { SectionLabel("PROBÁ CON TUS DATOS") }
    examples.forEachIndexed { index, example ->
      rows.row("example:$index") {
        Text("«$example»", style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.heightIn(min = 48.dp).clickable(onClickLabel = "Probar") {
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
@Composable
internal fun ResultLine(text: String, onClick: () -> Unit) {
  Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
    modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClick = onClick).padding(vertical = 10.dp))
}
