package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Spacer
import com.example.ui.theme.carbonWell
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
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
import com.example.ui.PhaseHaptic
import com.example.ui.RecentActions
import com.example.ui.components.MenuOption
import com.example.ui.components.TracedTextField
import com.example.ui.playHapticNow
import com.example.ui.theme.Ash
import com.example.ui.theme.Cascade
import com.example.ui.theme.HOLD_TO_CONFIRM_MILLIS
import com.example.ui.theme.HOLD_TO_CONFIRM_STATE
import com.example.ui.theme.cascadeIn
import com.example.ui.theme.InstoGlyphs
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

private val inicioIdleModes = setOf(FloatingMode.IDLE, FloatingMode.TYPING)

/** 1.64.0: the first tab reads «Hoy»; the enum keeps its name, so test tags and requests do not change. */
enum class InicioTab(private val fixed: String?) {
  INICIO("Hoy"), NOTAS("Notas"), RUTINAS("Rutinas"), INSTINCT(null), APRENDER("Aprender");

  /** 1.67.0: the agent's tab reads its current name (the Dot's after the move). */
  val label: String get() = fixed ?: com.example.phone.AgentIdentity.current
}

/** The tabs Inicio shows, in order (Ajustes › Inicio y Mi día). Hoy is never hidden. */
internal object InicioTabs {
  fun part(tab: InicioTab): com.example.ui.InicioLayout.Part? = when (tab) {
    InicioTab.INICIO -> null
    InicioTab.NOTAS -> com.example.ui.InicioLayout.Part.TAB_NOTES
    InicioTab.RUTINAS -> com.example.ui.InicioLayout.Part.TAB_ROUTINES
    InicioTab.INSTINCT -> com.example.ui.InicioLayout.Part.TAB_AGENT
    InicioTab.APRENDER -> com.example.ui.InicioLayout.Part.TAB_LEARN
  }

  fun visible(layout: com.example.ui.InicioLayout.Settings): List<InicioTab> =
    InicioTab.entries.filter { tab -> part(tab)?.let(layout::shows) ?: true }
}

/**
 * Inicio (1.63.0): the pill stretched to the whole screen. The request's own part (field, microphone, chips, the
 * result card, confirmations, the follow-up) is [AssistSurface] itself, on the same session as the pill; above it,
 * Inicio's sections. Nothing here interprets or runs a request: every action goes to the same [MainViewModel].
 *
 * Painted from local data first (Ahora, Para decidir, Bitácora); the SMN and Instinct come after, off the main thread,
 * into places already laid out, so nothing moves.
 *
 * 1.64.0: HOY is the front page, the top bar shows the time, the tabs carry their pending numbers, each tab updates
 * by pulling it down, and once HOY scrolls away a short line under the tabs keeps the day in view.
 */
@Composable
fun InicioScreen(
  viewModel: MainViewModel,
  host: AssistSurfaceHost,
  ownerId: String,
  hasMic: MutableState<Boolean>,
  autoSendEnabled: Boolean,
  motion: PanelMotion,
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
  // Ajustes › Inicio y Mi día: the tabs, sections and parts the person keeps; Hoy is always there, first.
  val layoutRevision by com.example.ui.InicioLayoutStore.updates.collectAsStateWithLifecycle()
  val layoutContext = LocalContext.current
  val layout = remember(layoutRevision, resumed) { com.example.ui.InicioLayoutStore(layoutContext).read() }
  val tabs = remember(layout) { InicioTabs.visible(layout) }
  val pager = rememberPagerState { tabs.size }
  val reduced = rememberReducedMotion()
  val scope = rememberCoroutineScope()
  suspend fun select(tab: InicioTab) {
    val index = tabs.indexOf(tab).takeIf { it >= 0 } ?: return
    if (reduced) pager.scrollToPage(index)
    else pager.animateScrollToPage(index, animationSpec = tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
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
  val settledTab = tabs.getOrNull(settled)
  val expanded by remember(motion, reduced) { derivedStateOf { reduced || motion.progress >= 1f } }
  var entered by rememberSaveable { mutableStateOf(expanded) }
  LaunchedEffect(expanded) { if (expanded) entered = true }
  val showSections = expanded || entered && motion.arrivalTarget != 1f
  val cascade = if (showSections) rememberCascade(settled) else Cascade.Still
  val signals = rememberInicioSignals(visible, resumed)
  val date = rememberInicioDate(visible, resumed, signals.time)
  val clock = rememberMinuteClock(visible, resumed, signals.time)
  val badges = remember { InicioBadges() }
  val missed = rememberMissedCount(visible, resumed)
  val pendingHome by remember(assistant) { derivedStateOf { assistant.value.pendingRequest != null } }
  val proposalsWaiting by remember(assistant) { derivedStateOf { assistant.value.proposalsWaiting } }
  val historyVisible = visible && (settledTab == InicioTab.INICIO || settledTab == InicioTab.RUTINAS)
  DisposableEffect(viewModel, ownerId, historyVisible) {
    viewModel.inicioHistoryVisible(ownerId, historyVisible)
    onDispose { if (historyVisible) viewModel.inicioHistoryVisible(ownerId, false) }
  }
  LaunchedEffect(viewModel, historyVisible, date, resumed) {
    if (!historyVisible) return@LaunchedEffect
    combine(PanelHistory.updates, com.example.phone.ConfiguredRoutineStore.updates) { _, _ -> Unit }
      .collect { viewModel.refreshInicioHistory() }
  }
  val notes = rememberInicioNotes(visible && settledTab == InicioTab.NOTAS && !(searching && query.isNotBlank()), resumed)
  val showInHoy: (String) -> Unit = { key ->
    destination = key
    scope.launch { select(InicioTab.INICIO) }
  }

  val gutter = inicioGutterFor(androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp)
  androidx.compose.runtime.CompositionLocalProvider(LocalInicioGutter provides gutter) {
  InicioAssistantSurface(
    viewModel = viewModel,
    assistant = assistant,
    host = host,
    ownerId = ownerId,
    hasMic = hasMic,
    autoSendEnabled = autoSendEnabled,
    autoFocusText = false,
    motion = motion,
    layout = PanelLayout.FULL,
    fullHeader = {
      Box(Modifier.inicioExpand(motion, reduced).padding(horizontal = LocalInicioGutter.current)) {
        val hoyList = lists[InicioTab.INICIO.ordinal]
        val coverHeight = with(androidx.compose.ui.platform.LocalDensity.current) { CLOCK_HANDOFF.toPx() }
        InicioTopBar(
          // 1.78.0: how far Hoy's cover has gone under the bar (1 on the other tabs, which have no cover); read while
          // drawing, so scrolling recomposes nothing.
          headerProgress = {
            if (tabs.getOrNull(pager.currentPage) != InicioTab.INICIO || hoyList.firstVisibleItemIndex > 0) 1f
            else (hoyList.firstVisibleItemScrollOffset / coverHeight).coerceIn(0f, 1f)
          },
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
          clock = clock,
          date = date,
          // 1.82.0: what the page already counts, read when it changes.
          context = { InicioText.mastheadContext(badges.running, maxOf(badges.decisions, if (pendingHome) 1 else 0)) },
        )
      }
    },
    fullContent = {
      if (searching && query.isNotBlank()) {
        Column(Modifier.fillMaxSize().scrollFade(searchScroll).verticalScroll(searchScroll)
          .padding(horizontal = LocalInicioGutter.current)) {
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
        // 1.66.0: the pages take the room; the sections' navigation goes to the bottom, over the composer.
        Box(Modifier.weight(1f).fillMaxWidth()) {
          HorizontalPager(state = pager, modifier = Modifier.fillMaxSize(),
            key = { tabs[it].name }) { page ->
            val tab = tabs[page]
            val selected = page == settled
            val active = selected && visible
            val rows = InicioRows(layout.hiddenTypes)
            when (tab) {
              InicioTab.INICIO -> MainSection(rows, viewModel, assistant, active, resumed, date, signals, decisionsChanged,
                changed = { decisionsChanged++ }, motion = motion, reduced = reduced, destination = destination,
                badges = badges, clock = clock, list = lists[tab.ordinal], layout = layout)
              InicioTab.NOTAS -> {
                NotesSection(rows, notes)
                DictationsSection(rows, viewModel.recentDictations, active)
              }
              InicioTab.RUTINAS -> RoutinesSection(rows, viewModel, assistant, active, resumed)
              InicioTab.INSTINCT -> InstinctSection(rows, active, resumed, decisionsChanged, clock, badges,
                onOpenSettings, showInHoy)
              InicioTab.APRENDER -> LearnSection(rows, viewModel, assistant, active, resumed)
            }
            InicioRefreshPage(rows.refreshers) {
              InicioList(rows, lists[tab.ordinal], if (active) cascade else Cascade.Still,
                showSections = showSections, active = selected, target = destination, onReached = { reached ->
                  if (destination == reached) destination = null
                })
            }
          }
          if (layout.shows(com.example.ui.InicioLayout.Part.COMPACT_DAY))
            InicioCompactDay(lists[InicioTab.INICIO.ordinal], onHoy = { settledTab == InicioTab.INICIO &&
            tabs.getOrNull(pager.currentPage) == InicioTab.INICIO }, date = date, badges = badges, reduced = reduced)
        }
      }
    },
    fullDock = {
      // 1.66.0: Hoy, Notas, Rutinas, Instinct, Aprender at the thumb. 1.82.0 (Carbon Main): a track on the composer's
      // slab, so the sections and the request are one instrument. While the keyboard is up, or a search shows its
      // results, it steps aside, so the field keeps its place right over the keyboard.
      val keyboard = androidx.compose.foundation.layout.WindowInsets.ime
        .getBottom(androidx.compose.ui.platform.LocalDensity.current) > 0
      if (!keyboard && !(searching && query.isNotBlank())) Box(Modifier.inicioExpand(motion, reduced)) {
        InicioBottomNav(
          labels = remember(tabs) { tabs.map { it.label } },
          selected = pager.currentPage,
          position = { if (reduced) pager.currentPage.toFloat() else pager.currentPage + pager.currentPageOffsetFraction },
          tag = { "inicio_tab_${tabs[it].name.lowercase()}" },
          onSelect = { index ->
            destination = null
            scope.launch { select(tabs[index]) }
          },
          compact = androidx.compose.ui.platform.LocalConfiguration.current.screenWidthDp < 360 ||
            androidx.compose.ui.platform.LocalDensity.current.fontScale > 1.5f,
          badges = { index ->
            when (tabs[index]) {
              InicioTab.INICIO -> maxOf(badges.decisions, if (pendingHome) 1 else 0)
              InicioTab.INSTINCT -> proposalsWaiting + badges.questions
              InicioTab.APRENDER -> missed
              else -> 0
            }
          },
        )
      }
    },
  )
  }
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
  motion: PanelMotion,
  layout: PanelLayout,
  fullHeader: @Composable () -> Unit,
  fullContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit,
  fullDock: @Composable () -> Unit,
) {
  AssistSurface(viewModel, assistant.value, host, ownerId, hasMic, autoSendEnabled, autoFocusText,
    motion, layout, fullHeader = fullHeader, fullContent = fullContent, fullDock = fullDock)
}

/** «Lo que no entendí» still to review (Aprender's number): the store's own small file, read when Inicio is seen. */
@Composable
private fun rememberMissedCount(visible: Boolean, resumed: Int): Int {
  val context = LocalContext.current.applicationContext
  val store = remember(context) { com.example.phone.MissedRequestStore.of(context) }
  LaunchedEffect(store, visible, resumed) {
    if (visible) withContext(Dispatchers.IO) { runCatching { store.read() } }
  }
  val state by store.updates.collectAsStateWithLifecycle()
  return state?.takeIf { it.enabled }?.fresh() ?: 0
}

@Composable
private fun InicioTopBar(
  headerProgress: () -> Float,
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
  clock: State<Long>,
  /** 1.82.0: the masthead's date and its context line («2 en curso · 1 por decidir»). */
  date: LocalDate,
  context: () -> String,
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
      if (!reduced) motion.dragProgress = PanelMotion.easeBack(dragged / 160.dp.toPx()) * PanelMotion.DRAG_PREVIEW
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
      CollapseHandle(motion, reduced)
    }
    // 1.82.0 (Carbon Main): the masthead. The time as an instrument's figure; beside it the date and what the page
    // holds (running, waiting), in mono; the keys sunk in one well on the right, as the pill's tools sit in its slab.
    Row(Modifier.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
      if (searching) {
        TracedTextField(value = query, onValueChange = onQuery, maxLines = 1,
          placeholder = { Text("Buscar en notas, bitácora, rutinas, ajustes…") },
          modifier = Modifier.weight(1f).testTag("inicio_search_field"))
        Spacer(Modifier.width(com.example.ui.theme.InstoCarbon.Space.s))
      } else {
        InicioClock(clock, headerProgress, reduced, Modifier)
        Spacer(Modifier.width(com.example.ui.theme.InstoCarbon.Space.m))
        val line = context()
        val shownDate = InicioText.mastheadDate(date)
        Column(Modifier.weight(1f).testTag("inicio_masthead")
          .clearAndSetSemantics { contentDescription = "${InicioText.spokenDate(date)}, $line" },
          verticalArrangement = Arrangement.spacedBy(2.dp)) {
          Text(shownDate, style = com.example.ui.theme.InstoCarbon.kicker(), color = InicioInk.meta, maxLines = 1,
            overflow = TextOverflow.Ellipsis)
          Text(line.uppercase(java.util.Locale.forLanguageTag("es")), style = com.example.ui.theme.InstoCarbon.kicker(),
            color = InicioInk.secondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
      }
      Row(Modifier.carbonWell(com.example.ui.theme.InstoCarbon.compact), verticalAlignment = Alignment.CenterVertically) {
        if (searching) IconButton(onClick = onCloseSearch) { InstoGlyphs.Close("Cerrar la búsqueda") }
        else IconButton(onClick = onSearch, modifier = Modifier.testTag("inicio_search")) {
          InstoGlyphs.Search("Buscar", tint = InicioInk.secondary)
        }
        // Modo bancario: the pill's money key, on the same manager and state.
        if (!searching) com.example.ui.BankingModeButton(quiet = InicioInk.secondary, testTag = "inicio_banking_button")
        IconButton(onClick = onSettings, modifier = Modifier.testTag("inicio_settings")) {
          InstoGlyphs.Settings("Ajustes", tint = InicioInk.secondary)
        }
      }
    }
  }
}

/**
 * «↓ PANEL» (1.65.0), where the 32 × 3 dp bar was: labelSmall mono in Ash. While the top bar is dragged down the arrow
 * goes down with it, up to 4 dp in proportion to the drag ([PanelMotion.dragProgress], read only while laying out);
 * with reduced motion the drag is not previewed, so it stays still. Its node is the handle's, which keeps its label.
 */
@Composable
private fun CollapseHandle(motion: PanelMotion, reduced: Boolean) {
  val style = MaterialTheme.typography.labelSmall
  Row(Modifier.clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
    Text("↓", style = style, color = InicioInk.meta, modifier = Modifier.offset {
      val pulled = if (reduced) 0f else (motion.dragProgress / PanelMotion.DRAG_PREVIEW).coerceIn(0f, 1f)
      androidx.compose.ui.unit.IntOffset(0, (pulled * 4.dp.toPx()).toInt())
    })
    Text(" PANEL", style = style, color = InicioInk.meta)
  }
}

/**
 * The time in mono where «Insto» was (1.64.0); TalkBack reads «Insto, son las 18:05». Only this recomposes.
 *
 * 1.78.0 (Inicio Editorial): the clock takes over from the cover. While the day's monumental number is on screen the
 * clock is a quiet secondary readout; as the cover goes under the bar ([progress], 0 to 1) it grows by an eighth from
 * its left edge and turns to the primary ink, so the page always has one headline. Drawn only (two layers crossfade);
 * still, in the secondary ink, with reduced motion.
 */
@Composable
private fun InicioClock(clock: State<Long>, progress: () -> Float, reduced: Boolean, modifier: Modifier) {
  val shown = InicioText.clock(clock.value, ZoneId.systemDefault())
  // 1.82.0 (Carbon Main): an instrument's figure, as AHORA's timers.
  val style = com.example.ui.theme.InstoCarbon.figure(24f)
  Box(modifier.testTag("inicio_clock")
    .clearAndSetSemantics { contentDescription = InicioText.clockDescription(shown) }
    .graphicsLayer {
      if (reduced) return@graphicsLayer
      val k = InstoMotion.Emphasized.transform(progress())
      val scale = 1f + CLOCK_GROWTH * k
      scaleX = scale
      scaleY = scale
      transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
    }) {
    Text(shown, style = style, color = InicioInk.secondary,
      modifier = Modifier.graphicsLayer { alpha = if (reduced) 1f else 1f - progress() })
    if (!reduced) Text(shown, style = style, color = InicioInk.primary,
      modifier = Modifier.graphicsLayer { alpha = progress() })
  }
}

/** How much the clock grows once it leads (1.78.0). */
private const val CLOCK_GROWTH = 0.125f
/** How much of the cover has to go under the bar for the clock to lead. */
private val CLOCK_HANDOFF = 160.dp

/**
 * 1.64.0: once HOY's front page leaves the view, a fixed line under the tabs keeps the day («Jue 10 · 28° · 2 en
 * curso»); touching it goes back to the top. Only on Hoy. Its visibility is derived from the list's first item, so
 * scrolling does not recompose anything until it crosses that edge.
 */
@Composable
private fun InicioCompactDay(
  list: LazyListState, onHoy: () -> Boolean, date: LocalDate, badges: InicioBadges, reduced: Boolean,
) {
  val scope = rememberCoroutineScope()
  val away by remember(list) { derivedStateOf { list.firstVisibleItemIndex > 0 } }
  val shown = away && onHoy()
  val density = androidx.compose.ui.platform.LocalDensity.current
  val shift = with(density) { 8.dp.roundToPx() }
  AnimatedVisibility(shown,
    enter = if (reduced) EnterTransition.None else fadeIn(tween(InstoMotion.Short)) +
      slideInVertically(tween(InstoMotion.Short, easing = InstoMotion.Emphasized)) { -shift },
    exit = if (reduced) ExitTransition.None else fadeOut(tween(InstoMotion.Short)) +
      slideOutVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit)) { -shift }) {
    val colors = MaterialTheme.colorScheme
    // 32 dp of line; the touch keeps the 48 dp minimum.
    Box(Modifier.fillMaxWidth().heightIn(min = 48.dp)
      .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null,
        onClickLabel = "Volver arriba", role = Role.Button) {
        scope.launch { if (reduced) list.scrollToItem(0) else list.animateScrollToItem(0) }
      }.testTag("inicio_compact_day")) {
      Box(Modifier.fillMaxWidth().height(32.dp).background(colors.background)
        .drawBehind { drawRect(InicioInk.rule, androidx.compose.ui.geometry.Offset(0f, size.height - 1.dp.toPx()),
          androidx.compose.ui.geometry.Size(size.width, 1.dp.toPx())) }
        .padding(horizontal = LocalInicioGutter.current),
        contentAlignment = Alignment.CenterStart) {
        Text(InicioText.compactLine(date, badges.temperature, badges.running), style = MaterialTheme.typography.labelMedium,
          color = InicioInk.meta, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
  }
}

/**
 * A tab's rows, in order. 1.65.0: a row either opens a section ([section]: 40 dp above it, its label numbered in the
 * tab) or goes inside the one above ([row]: [InicioSpacing.row] after it when [Row.gap], nothing when the next row opens
 * a section).
 */
internal class InicioRows(
  /** Row types the person hid (Ajustes › Inicio y Mi día): such a row is never added, nor counted as a section. */
  private val hidden: Set<String> = emptySet(),
) {
  data class Row(
    val key: String, val cascade: Boolean, val gap: Boolean, val aliases: List<String>,
    val type: String, val starts: Boolean = false, val content: @Composable () -> Unit,
  )
  val items = mutableListOf<Row>()
  /** What pulling this tab down runs (1.64.0): the same refreshes its «Actualizar» buttons ran. */
  val refreshers = mutableListOf<() -> Unit>()

  fun row(
    key: String, cascade: Boolean = true, gap: Boolean = true, aliases: List<String> = emptyList(),
    type: String = key.substringBefore(':'), content: @Composable () -> Unit,
  ) {
    if (type in hidden) return
    items += Row(key, cascade, gap, aliases, type, starts = false, content = content)
  }

  /**
   * A row that opens a section (1.65.0): [content] gets the section's number in this tab, counted over the sections
   * actually shown ([InicioText.sectionNumbers]), for its [SectionLabel].
   */
  fun section(
    key: String, cascade: Boolean = true, gap: Boolean = true, aliases: List<String> = emptyList(),
    type: String = key.substringBefore(':'), content: @Composable (Int) -> Unit,
  ) {
    if (type in hidden) return
    val number = InicioText.sectionNumbers(items.map { it.starts } + true).last() ?: 1
    items += Row(key, cascade, gap, aliases, type, starts = true) { content(number) }
  }

  fun onRefresh(action: () -> Unit) {
    refreshers += action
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
  // 1.78.0: the air between sections follows how much the tab holds ([InicioDensity]).
  val sectionGap = InicioDensity.sectionGap(rows.items.size).dp
  val rowGap = InicioDensity.rowGap(rows.items.size).dp
  LazyColumn(
    Modifier.fillMaxSize().scrollFade(list),
    state = list,
    // 1.64.0: the gap under the tabs belongs to the list, so the refresh line sits right under them.
    // 1.65.0: the gutter too, so Inicio's text keeps 24 dp from the edge while the list scrolls to it.
    contentPadding = PaddingValues(start = LocalInicioGutter.current, top = 8.dp, end = LocalInicioGutter.current,
      bottom = InicioSpacing.section),
  ) {
    itemsIndexed(rows.items, key = { _, row -> row.key }, contentType = { _, row -> row.type }) { index, row ->
      // 1.78.0: a row whose place changes (a decision that rises, AHORA that appears above) travels there on the
      // profile's spring, and one that comes or goes fades, so the page reorders in view instead of jumping. The list
      // keeps the row being read by its key, so an update above it does not move what is under the eye.
      val reveal = remember(cascade, row.key, showSections) {
        showSections && row.cascade && index < Cascade.MAX_DELAYED && revealed.add(row.key)
      }
      // 1.65.0: a section's rule draws on its row's turn of the cascade, once per entry, like the row itself.
      val ruleDelay = remember(cascade, reveal) {
        if (reveal) cascade.delayFor(index, android.os.SystemClock.uptimeMillis()) else null
      }
      val nextStarts = rows.items.getOrNull(index + 1)?.starts ?: false
      Box(
        Modifier.fillMaxWidth()
          .then(if (reduced) Modifier else Modifier.animateItem(
            fadeInSpec = tween(InstoMotion.Medium, easing = InstoMotion.Emphasized),
            placementSpec = InstoMotion.settle(stiffness = androidx.compose.animation.core.Spring.StiffnessMediumLow),
            fadeOutSpec = tween(InstoMotion.Short, easing = InstoMotion.Exit)))
          .padding(top = if (row.starts && index > 0) sectionGap else 0.dp,
            bottom = if (row.gap && !nextStarts) rowGap else 0.dp)
          .then(if (reveal) Modifier.cascadeIn(cascade, index) else Modifier)
          .then(if (row.cascade && !showSections) Modifier.graphicsLayer { alpha = 0f } else Modifier)
          .drawBehind { if (marked == row.key && !reduced) drawRect(highlight, alpha = tint.value) },
      ) {
        androidx.compose.runtime.CompositionLocalProvider(LocalInicioRuleDelay provides ruleDelay) { row.content() }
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

// ---- Hoy ----

@Composable
@NonRestartableComposable
private fun MainSection(
  rows: InicioRows, viewModel: MainViewModel, assistant: State<FloatingAssistantState>, active: Boolean,
  resumed: Int, date: LocalDate, signals: InicioSignals, decisionsChanged: Int, changed: () -> Unit,
  motion: PanelMotion, reduced: Boolean, destination: String?, badges: InicioBadges, clock: State<Long>,
  list: LazyListState? = null,
  layout: com.example.ui.InicioLayout.Settings = com.example.ui.InicioLayout.Settings(),
) {
  val day = rememberDay(active, resumed, date, signals, layout.briefing)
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
  val temperature = InicioText.temperature(day.current.reply?.display?.headline)
  // The compact line has no room for an age: a kept reading stays on the cover.
  SideEffect { badges.temperature = temperature.takeIf { day.current.kept == null } }
  val items by remember(assistant) { derivedStateOf { assistant.value.now } }
  val now = remember(items) { items.filter { it.kind != NowStrip.Kind.PENDING } }
  rows.row("day", cascade = false, gap = false) {
    // 1.65.0: the day's own rule and rain read what HOY and AHORA already have; nothing new is read for them.
    Box(Modifier.inicioExpand(motion, reduced)) {
      // 1.67.0: the cover recedes as the list leaves it; read while drawing, so scrolling recomposes nothing.
      val scroll = list?.let { state ->
        remember(state) {
          { if (state.firstVisibleItemIndex == 0) state.firstVisibleItemScrollOffset.toFloat() else Float.MAX_VALUE }
        }
      }
      DayHeader(viewModel, day, date, temperature, clock, now, activity = now.isNotEmpty(), scroll = scroll,
        layout = layout)
    }
  }
  RecoveredDictationRow(rows, viewModel.recentDictations, active)
  val pending by remember(assistant) { derivedStateOf { assistant.value.pendingRequest } }
  LaunchedEffect(active) {
    if (active) com.example.phone.LiveUpdates.updates.collect { viewModel.refreshNowStrip() }
  }
  SideEffect { badges.running = now.size }
  val status by viewModel.nowLoadState.collectAsStateWithLifecycle()
  rows.onRefresh(viewModel::refreshNowStrip)
  // 1.106.0: pulling Hoy down also asks the weather again.
  rows.onRefresh(day.refreshWeather)
  // 1.64.0: AHORA only when something is in progress, its place while loading, a line when it failed.
  // 1.73.0: a line per pass that lists the sources it could not read; their last rows stay, marked «sin actualizar».
  if (status.load != com.example.ui.NowPanel.LoadState.READY || now.isNotEmpty()) rows.section("now") { number ->
    Column(verticalArrangement = Arrangement.spacedBy(InicioSpacing.row)) {
      SectionLabel("AHORA", InicioText.count(now.size) { "$it en curso" }, number = number)
      if (status.load == com.example.ui.NowPanel.LoadState.LOADING)
        InicioPlaceholder(2, listOf(0.8f, 0.5f), MaterialTheme.typography.bodyMedium)
      status.notice?.let { InicioDescription(it) }
      val idle by remember(assistant) { derivedStateOf { assistant.value.mode in inicioIdleModes } }
      val context = LocalContext.current
      // 1.66.0: instruments; touching one opens it (the clock sheet for a timer or the stopwatch, the reminders).
      InicioNowPanel(now, enabled = idle, onAct = { item -> viewModel.runNowItem(item) {} }, onOpen = { item ->
        if (com.example.clock.ClockSheet.opens(item.kind)) runCatching {
          com.example.clock.ClockSheetActivity.intent(context, item).send()
        } else InicioLinks.forNow(item.kind)?.let(viewModel::runInicioAction)
      })
    }
  }
  DecisionRows(rows, viewModel, pending, decisions, changed, badges)
  val followUp by remember(assistant) {
    derivedStateOf { assistant.value.let { if (it.followUp) it.transcript ?: it.status.orEmpty() else null } }
  }
  if (followUp != null) rows.row("follow_up") {
    Text("Seguimos con lo anterior: «$followUp»",
      style = MaterialTheme.typography.bodySmall, color = InicioInk.secondary,
      modifier = Modifier.testTag("inicio_follow_up"))
  }
  LastAnswerRow(rows, viewModel, assistant)
  RoutedActivitySection(rows, assistant, active, resumed)
  LogSection(rows, viewModel, assistant, history, active, destination, clock)
}

/**
 * 1.84.0: «Actividad reciente», what left for ChatGPT or the agent ([RoutedActivityCards]). The section exists only
 * while the record holds something; it is read again when the panel's destination or phase changes.
 */
@Composable
private fun RoutedActivitySection(rows: InicioRows, assistant: State<FloatingAssistantState>, active: Boolean, resumed: Int) {
  val context = LocalContext.current.applicationContext
  val turn by remember(assistant) { derivedStateOf { assistant.value.destinationLabel to assistant.value.mode } }
  val revision = resumed + turn.hashCode()
  var present by remember { mutableStateOf(false) }
  LaunchedEffect(active, revision) {
    if (!active) return@LaunchedEffect
    present = withContext(Dispatchers.IO) {
      runCatching {
        com.example.phone.RoutedRequests.of(context).list().any(com.example.phone.RouteActivity::showInRecent)
      }.getOrDefault(false)
    }
  }
  if (!present) return
  rows.section("routed_activity") { number ->
    Column(verticalArrangement = Arrangement.spacedBy(InicioSpacing.row)) {
      SectionLabel("ACTIVIDAD RECIENTE", number = number)
      RoutedActivityCards(active, revision, onEmpty = { empty -> if (empty) present = false })
    }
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
 *
 * 1.64.0: the whole row runs; its options (rename, pin, delete) open in Inicio's sheet with a long press. Nothing is
 * shown for what does not exist yet: how to create them is in Aprender › Para empezar.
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
  var options by remember { mutableStateOf<Pair<String, List<MenuOption>>?>(null) }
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
  rows.onRefresh { local++ }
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
  rows.section("routines_header") { number ->
    Column(verticalArrangement = Arrangement.spacedBy(InicioSpacing.compact)) {
      SectionLabel("RUTINAS Y ESCENAS", number = number)
      home?.message?.let { InicioDescription(it) }
    }
  }
  val loaded = loadedRoutines && loadedScenes
  if (routineError || sceneError) rows.row("routines_status_load") {
    InicioDescription(when {
      routineError && sceneError -> "No se pudieron actualizar rutinas ni escenas."
      routineError -> "No se pudieron actualizar las rutinas."
      else -> "No se pudieron actualizar las escenas."
    })
  }
  if (!loaded && !routineError && !sceneError) rows.row("routines_loading") {
    InicioPlaceholder(4, listOf(0.5f, 0.8f, 0.45f, 0.7f), MaterialTheme.typography.titleMedium)
  }
  if (loaded && !routineError && !sceneError && routines.isEmpty() && scenes.isEmpty()) rows.row("routines_empty") {
    InicioEmpty("Todavía no hay rutinas ni escenas.")
  }
  fun optionsFor(name: String, pinned: Boolean, onRename: () -> Unit, onPin: () -> Unit, onDelete: () -> Unit) {
    options = name to listOf(
      MenuOption("Renombrar", tag = "inicio_run_rename", onClick = onRename),
      MenuOption(if (pinned) "Ya fijada" else "Fijar en Inicio", enabled = !pinned, tag = "inicio_run_pin", onClick = onPin),
      MenuOption("Eliminar", danger = true, tag = "inicio_run_delete", onClick = onDelete),
    )
  }
  // 1.66.0: a library of typographic modules, in a grid that adapts to the width and the text size.
  val configuration = androidx.compose.ui.platform.LocalConfiguration.current
  val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale
  val columns = InicioText.libraryColumns(configuration.screenWidthDp, fontScale)
  @Composable fun routineModule(routine: com.example.phone.ConfiguredRoutine) {
    val sensitive = routine.commands.any { com.example.phone.ConfirmHoldPolicy.requiresHold(it) }
    val pinned = home?.quick.orEmpty().any { it.id == routine.id }
    NamedRun(
      name = routine.name,
      detail = routine.commands.joinToString(" · ") { com.example.phone.CompoundChainPolicy.label(it) },
      count = routine.commands.size,
      sensitive = sensitive, enabled = idle, renaming = renaming == routine.id,
      onRun = { viewModel.runStructured(PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, argument = routine.name)) },
      onOptions = {
        optionsFor(routine.name, pinned, onRename = { renaming = routine.id },
          onPin = { viewModel.pinInicioRoutine(routine.id) },
          onDelete = { io("Borré «${routine.name}».") { changeInicioRoutine(context, routine.id, name = null) } })
      },
      onRenamed = { name ->
        renaming = null
        val wanted = com.example.phone.RoutineDemonstration.clean(name)
        if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
          changeInicioRoutine(context, routine.id, name = wanted)
        }
      },
    )
  }
  @Composable fun sceneModule(scene: com.example.phone.SceneDefinition) {
    NamedRun(
      name = scene.name, detail = "Escena", count = scene.steps.size, sensitive = false, enabled = idle,
      renaming = renaming == scene.id,
      onRun = { viewModel.runStructured(PhoneCommand.Scene(scene.name)) },
      onOptions = {
        optionsFor(scene.name, pinned = false, onRename = { renaming = scene.id },
          onPin = { viewModel.pinInicioScene(scene.id) },
          onDelete = { io("Borré «${scene.name}».") { changeInicioScene(context, scene.id, name = null) } })
      },
      onRenamed = { name ->
        renaming = null
        val wanted = name.trim().take(60)
        if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
          changeInicioScene(context, scene.id, name = wanted)
        }
      },
    )
  }
  routines.chunked(columns).forEach { chunk ->
    rows.row("routines_grid:${chunk.first().id}", aliases = chunk.map { routineKey(it.id) }, type = "routine") {
      LibraryRow(columns) { chunk.forEach { routine -> cell { routineModule(routine) } } }
    }
  }
  if (scenes.isNotEmpty()) rows.section("scenes_header") { number -> SectionLabel("ESCENAS", number = number) }
  scenes.chunked(columns).forEach { chunk ->
    rows.row("scenes_grid:${chunk.first().id}", aliases = chunk.map { sceneKey(it.id) }, type = "scene") {
      LibraryRow(columns) { chunk.forEach { scene -> cell { sceneModule(scene) } } }
    }
  }
  message?.takeIf { inverse == null }?.let { text -> rows.row("routines_status") { InicioDescription(text) } }
  options?.let { (title, list) -> InicioOptionsSheet(title, list) { options = null } }
}

/**
 * One routine or scene (1.64.0): the whole row runs it. On the right a ▶ in mono; a sensitive one ([sensitive]) is held
 * instead, with the same Paper fill as [com.example.ui.theme.HoldToConfirmButton] crossing the whole row, and its glyph
 * reads «⏵ mantener». A long press opens [onOptions]; on a held row (where pressing is the confirmation) a short touch
 * opens them. TalkBack: a button that runs at once (as the hold button does) plus an «Opciones» action. Disabled: 40 %
 * and no touch. Renaming stays in place.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NamedRun(
  name: String, detail: String, count: Int, sensitive: Boolean, enabled: Boolean, renaming: Boolean,
  onRun: () -> Unit, onOptions: () -> Unit, onRenamed: (String) -> Unit,
) {
  if (renaming) {
    var value by remember(name) { mutableStateOf(name) }
    Row(verticalAlignment = Alignment.CenterVertically) {
      TracedTextField(value, { value = it }, Modifier.weight(1f), maxLines = 1)
      TextButton(onClick = { onRenamed(value) }) { Text("Guardar") }
    }
    return
  }
  val colors = MaterialTheme.colorScheme
  val view = LocalView.current
  val reduced = rememberReducedMotion()
  val scope = rememberCoroutineScope()
  val interaction = remember { MutableInteractionSource() }
  val progress = remember { Animatable(0f) }
  val run by rememberUpdatedState(onRun)
  val open by rememberUpdatedState(onOptions)
  val options = listOf(CustomAccessibilityAction("Opciones de $name") { open(); true })
  val touch = when {
    !enabled -> Modifier.semantics { disabled() }
    sensitive -> Modifier
      .indication(interaction, InstoIndication())
      .semantics {
        role = Role.Button
        stateDescription = HOLD_TO_CONFIRM_STATE
        onClick(label = "Ejecutar $name") { run(); true }
        customActions = options
      }
      .pointerInput(Unit) {
        awaitEachGesture {
          val down = awaitFirstDown(requireUnconsumed = false)
          val press = PressInteraction.Press(down.position)
          interaction.tryEmit(press)
          var ticks = 0
          var done = false
          val fill = scope.launch {
            progress.snapTo(0f)
            progress.animateTo(1f, tween(HOLD_TO_CONFIRM_MILLIS, easing = LinearEasing)) {
              val step = (value * 3).toInt().coerceAtMost(2)
              while (ticks < step) { ticks++; view.playHapticNow(PhaseHaptic.TICK) }
            }
            done = true
            view.playHapticNow(PhaseHaptic.DOUBLE)
            run()
          }
          val up = waitForUpOrCancellation()
          interaction.tryEmit(if (up != null) PressInteraction.Release(press) else PressInteraction.Cancel(press))
          if (!done) {
            val tapped = up != null && progress.value < 0.3f
            fill.cancel()
            if (tapped) open()
          }
          scope.launch {
            if (reduced) progress.snapTo(0f)
            else progress.animateTo(0f, tween(InstoMotion.Short, easing = InstoMotion.Exit))
          }
        }
      }
    else -> Modifier.combinedClickable(
      interactionSource = interaction, indication = InstoIndication(), role = Role.Button,
      onClickLabel = "Ejecutar $name", onLongClickLabel = "Opciones de $name", onLongClick = { open() },
      onClick = { run() },
    )
  }
  @Composable fun content(ink: Boolean) {
    val strong = if (ink) colors.onPrimary else InicioInk.primary
    val soft = if (ink) colors.onPrimary else InicioInk.secondary
    val meta = if (ink) colors.onPrimary else InicioInk.meta
    // 1.66.0, a module: the name protagonist, how many actions in mono, the run mark at its foot.
    Column(Modifier.fillMaxWidth().padding(vertical = InicioSpacing.row), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Text(name, style = MaterialTheme.typography.titleLarge, color = strong, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text(detail, style = MaterialTheme.typography.bodySmall, color = soft, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text(InicioText.actions(count), style = MaterialTheme.typography.labelSmall, color = meta, maxLines = 1,
          modifier = Modifier.weight(1f))
        Text(if (sensitive) "⏵ mantener" else "▶", style = MaterialTheme.typography.labelMedium, color = soft, maxLines = 1)
      }
    }
  }
  Box(Modifier.fillMaxWidth().heightIn(min = 112.dp).inicioHairline().alpha(if (enabled) 1f else 0.4f).then(touch)
    .testTag("inicio_run"), contentAlignment = Alignment.TopStart) {
    content(ink = false)
    if (sensitive) Box(Modifier.matchParentSize().clearAndSetSemantics {}.drawWithContent {
      val filled = size.width * progress.value
      if (filled <= 0f) return@drawWithContent
      clipRect(right = filled) {
        drawRect(colors.primary)
        this@drawWithContent.drawContent()
      }
    }, contentAlignment = Alignment.TopStart) { content(ink = true) }
  }
}

/** A row of the library's grid: [columns] equal cells, the last ones empty when the row is short. */
internal class LibraryCells {
  val cells = mutableListOf<@Composable () -> Unit>()
  fun cell(content: @Composable () -> Unit) { cells += content }
}

@Composable
private fun LibraryRow(columns: Int, build: LibraryCells.() -> Unit) {
  val cells = LibraryCells().apply(build).cells
  Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InicioSpacing.row)) {
    cells.forEach { cell -> Box(Modifier.weight(1f)) { cell() } }
    repeat(columns - cells.size) { Box(Modifier.weight(1f)) }
  }
}

// ---- Instinct ----

/** What Instinct's section shows, read off the main thread. */
private data class InstinctView(
  val summary: InstinctSummary?,
  val questions: List<com.example.phone.InstinctQuestionNotifications.Open>,
  val orders: List<com.example.phone.ExecutionRecord>,
  val doorbellActive: Boolean,
  /** The doorbell is switched on but cannot be used (no endpoint, the mailbox off): the only Signal here. */
  val doorbellError: Boolean,
)

/**
 * Instinct (1.63.0): the doorbell's state, the last orders of the mailbox with their result, and the autonomy levels
 * (a link to their setting). Nothing is sent by WhatsApp from here.
 *
 * 1.64.0: one mono status line on top (doorbell, orders, the last one) opens the autonomy levels; the questions are
 * answered only in Hoy › Para decidir, and here a line leads there; order times are relative.
 */
@Composable
@NonRestartableComposable
private fun InstinctSection(
  rows: InicioRows, active: Boolean, resumed: Int, revision: Int, clock: State<Long>, badges: InicioBadges,
  onOpenSettings: (String?) -> Unit, onShowInHoy: (String) -> Unit,
) {
  val context = LocalContext.current.applicationContext
  var view by remember { mutableStateOf<InstinctView?>(null) }
  var failed by remember { mutableStateOf(false) }
  var refresh by remember { mutableIntStateOf(0) }
  LaunchedEffect(active, resumed, revision, refresh) {
    if (!active) return@LaunchedEffect
    com.example.phone.InstinctExecutionJournal.updates.collectLatest {
      val result = withContext(Dispatchers.IO) {
        runCatching {
          val doorbell = com.example.phone.InstinctDoorbell
          val usable = runCatching { doorbell.active(context) }.getOrDefault(false)
          val switchedOn = runCatching { doorbell.settings(context).enabled() }.getOrDefault(false)
          InstinctView(
            loadInstinctSummary(context),
            com.example.phone.InstinctQuestionNotifications.openStrict(context),
            com.example.phone.InstinctExecutions.journal(context).recent(20)
              .filter { it.transport != com.example.phone.ExecutionTransport.PANEL && it.transport != com.example.phone.ExecutionTransport.UNDO }
              .take(10),
            doorbellActive = usable,
            doorbellError = switchedOn && !usable,
          )
        }
      }
      result.onSuccess { view = it }
      failed = result.isFailure
    }
  }
  rows.onRefresh { refresh++ }
  val shown = view
  SideEffect { if (shown != null) badges.questions = shown.questions.size }
  rows.row("instinct_status", gap = false) {
    Column {
      if (shown == null && !failed) InicioPlaceholder(1, listOf(0.85f), MaterialTheme.typography.labelMedium,
        Modifier.heightIn(min = 48.dp).padding(vertical = 16.dp))
      else if (shown != null) InstinctStatusLine(shown, clock) { onOpenSettings(SettingsKeys.PROPOSALS) }
      if (failed) InicioDescription("No se pudieron actualizar los datos de ${com.example.phone.AgentIdentity.current}.")
    }
  }
  if (shown == null) {
    if (!failed) rows.row("instinct_loading") {
      InicioPlaceholder(4, listOf(0.9f, 0.4f, 0.75f, 0.4f), MaterialTheme.typography.bodyMedium)
    }
    return
  }
  rows.row("doorbell_muted", gap = false) { DoorbellMutedCard(Modifier.padding(bottom = InicioSpacing.row)) }
  // 1.80.0: what happened to the requests sent to the agent, from verified evidence only.
  rows.row("dot_tracking", gap = false) { DotTrackingCards(active, resumed + revision + refresh) }
  val questions = shown.questions
  if (questions.isNotEmpty()) {
    rows.section("questions_header", gap = false) { number ->
      SectionLabel("PREGUNTAS", InicioText.count(questions.size) { if (it == 1) "1 esperando" else "$it esperando" },
        number = number)
    }
    rows.row("questions_link") {
      Text("${InicioText.questionsWaiting(questions.size)} · Ver en Hoy", style = MaterialTheme.typography.bodyLarge,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
          .clickable(role = Role.Button, onClickLabel = "Ver en Hoy") { onShowInHoy("decide:question:${questions.first().id}") }
          .padding(vertical = 12.dp).testTag("inicio_questions_link"))
    }
  }
  rows.section("instinct_orders") { number -> SectionLabel("ÚLTIMAS ÓRDENES", number = number) }
  if (shown.orders.isEmpty()) rows.row("instinct_orders_empty") { InicioEmpty("Todavía no hay órdenes de ${com.example.phone.AgentIdentity.current}.") }
  shown.orders.forEach { row ->
    rows.row("order:${row.executionId}", gap = false) { OrderRow(row, clock) }
  }
}

/**
 * One Instinct order (1.65.0): the relative time hanging on the left, the order in bodyMedium and its transport and
 * result in labelSmall, Ash; flat, over a hairline. TalkBack: the order, the time, the state.
 */
@Composable
internal fun OrderRow(row: com.example.phone.ExecutionRecord, clock: State<Long>) {
  val time = InicioText.relative(row.updatedAt, clock.value, ZoneId.systemDefault())
  val state = row.result ?: row.state.name.lowercase()
  val meta = "${InicioText.transport(row.transport)} · $state" + (row.reason?.let { " · $it" } ?: "")
  InicioTimedRow(time, description = listOf(row.line.take(80), time, meta).joinToString(", "),
    modifier = Modifier.inicioHairline().padding(vertical = InicioSpacing.row).testTag("inicio_order")) {
    Text(row.line.take(80), style = MaterialTheme.typography.bodyMedium, color = InicioInk.primary, maxLines = 2,
      overflow = TextOverflow.Ellipsis)
    Text(meta, style = MaterialTheme.typography.labelSmall, color = InicioInk.meta, maxLines = 2,
      overflow = TextOverflow.Ellipsis)
  }
}

/** «● timbre activo · órdenes activadas · última hace 4 min»: touching it opens the autonomy levels. */
@Composable
private fun InstinctStatusLine(shown: InstinctView, clock: State<Long>, onOpen: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val line = InicioText.instinctStatus(shown.doorbellActive, shown.doorbellError, shown.summary?.enabled == true,
    shown.orders.firstOrNull()?.updatedAt, clock.value, ZoneId.systemDefault())
  Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
    .clickable(role = Role.Button, onClickLabel = "Niveles de autonomía", onClick = onOpen)
    .padding(vertical = 12.dp).testTag("inicio_autonomy"), verticalAlignment = Alignment.CenterVertically) {
    Text("●", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(end = 8.dp).clearAndSetSemantics {},
      color = when {
        shown.doorbellError -> colors.error
        shown.doorbellActive -> colors.onSurface
        else -> Ash
      })
    Text(line, style = MaterialTheme.typography.labelMedium, color = InicioInk.meta)
  }
}

// ---- Aprender ----

/**
 * Aprender (1.63.0): «Lo que no entendí» (teach with one touch) and the catalog of «¿Qué podés hacer?», headed by the
 * examples built from this phone's data ([FloatingAssistantState.examples], the same as the pill's chips). An example
 * goes to the field, as typed; nothing runs by itself.
 *
 * 1.64.0: «Para empezar» on top, only while there are no routines or no scenes: how to make them (it was in Rutinas).
 */
@Composable
@NonRestartableComposable
private fun LearnSection(
  rows: InicioRows, viewModel: MainViewModel, assistant: State<FloatingAssistantState>, active: Boolean, resumed: Int,
) {
  val context = LocalContext.current
  var message by remember { mutableStateOf<String?>(null) }
  var missing by remember { mutableStateOf(emptySet<com.example.ui.UserCapabilityCatalog.Requirement>()) }
  var starters by remember { mutableStateOf<Pair<Boolean, Boolean>?>(null) }
  LaunchedEffect(active, resumed) {
    if (active) missing = withContext(Dispatchers.IO) { com.example.ui.PhoneReadiness.missing(context) }
  }
  LaunchedEffect(active, resumed) {
    if (!active) return@LaunchedEffect
    val app = context.applicationContext
    starters = withContext(Dispatchers.IO) {
      runCatching {
        com.example.phone.RoutineDemonstration.demonstratedStrict(PanelHistory.routines(app)).isEmpty() to
          com.example.phone.SceneStore(app).readStrict().isEmpty()
      }.getOrNull()
    }
  }
  starters?.takeIf { it.first || it.second }?.let { (noRoutines, noScenes) ->
    rows.section("starters_header") { number -> SectionLabel("PARA EMPEZAR", number = number) }
    if (noRoutines) rows.row("starter_routines") {
      InicioDescription("Rutinas: hacé algunas cosas con Insto y decí «guardá eso como modo cine».")
    }
    if (noScenes) rows.row("starter_scenes") {
      InicioDescription("Escenas: se arman en Ajustes › Escenas.")
    }
  }
  rows.section("missed_header") { number -> SectionLabel("APRENDIZAJE", number = number) }
  if (active) rows.row("missed_requests") {
    // 1.85.0 (docs/APRENDIZAJE.md): «Enseñar» opens the unified editor; «Lo aprendido» lists and edits every rule.
    Column {
      MissedRequestsSection(onTeach = { entry ->
        context.startActivity(com.example.ui.RoutingLearningAccess.intent(context, entry.text, entry.interpretation, entry.target,
          review = false))
      }, onMessage = { message = it }, empty = { InicioEmpty("Todavía no hay pedidos para revisar.") })
      Text("Lo aprendido · ver y editar", style = MaterialTheme.typography.bodyMedium, color = InicioInk.primary,
        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button, onClickLabel = "Ver lo aprendido") {
          context.startActivity(android.content.Intent(context, com.example.speech.GroqSettingsActivity::class.java)
            .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_PROVIDER, com.example.speech.GroqSettingsActivity.SECTION_PHRASES))
        }.padding(vertical = 12.dp).testTag("inicio_learned_rules"))
    }
  }
  message?.let { text -> rows.row("learn_status") { InicioDescription(text) } }
  val examples by remember(assistant) { derivedStateOf { assistant.value.examples } }
  if (examples.isNotEmpty()) {
    rows.section("examples_header") { number -> SectionLabel("PROBÁ CON TUS DATOS", number = number) }
    examples.forEachIndexed { index, example ->
      rows.row("example:$index") {
        Text("«$example»", style = MaterialTheme.typography.bodyMedium, color = InicioInk.primary,
          modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(onClickLabel = "Probar") {
            viewModel.prefillFloatingText(example, requestFocus = true)
          }.padding(vertical = 8.dp))
      }
    }
  }
  rows.section("capabilities_header") { number -> SectionLabel("¿QUÉ PODÉS HACER?", number = number) }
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
