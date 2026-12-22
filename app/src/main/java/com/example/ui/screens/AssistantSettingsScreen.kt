package com.example.ui.screens

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ui.playHapticNow
import com.example.ui.theme.scrollFade
import com.example.ui.theme.scrolledUnderLine
import kotlinx.coroutines.launch
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.animation.togetherWith
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.example.ui.theme.carbonPlate
import androidx.compose.foundation.rememberScrollState
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Icon
import com.example.ui.theme.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.PingAssistUiState
import com.example.ui.SettingsIndex
import com.example.ui.components.SettingsCategory
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsTopBar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How long a row opened from a search result stays outlined. */
private const val HIGHLIGHT_MILLIS = 1_500L

/** A category of Ajustes (1.77.0) with what its sections show. */
private class SettingsPage(val group: SettingsIndex.Group, val entries: List<SettingsEntry>)

private fun groupOf(key: String?): String? = key?.let { SettingsIndex.section(it)?.group?.key }

/**
 * Ajustes: the index of [SettingsIndex.groups] with its search, and a page for each. This file only moves between them;
 * what each section shows is in [settingsEntries].
 */
@Composable
internal fun AssistantSettingsScreen(
  uiState: PingAssistUiState,
  initialEntry: String?,
  onBack: () -> Unit,
  onConfigurationImported: () -> Unit,
  onToggleEyesFreeCues: (Boolean) -> Unit,
  onTestAudioCue: () -> Unit,
  onSetDefaultAssistantClick: () -> Unit,
  onClearLogs: () -> Unit,
  healthIssues: Int,
  /** The content of «Puesta a punto» (1.63.0), which belongs to the home. */
  setup: @Composable ColumnScope.() -> Unit,
) {
  val context = LocalContext.current
  // «?clima»: opened by voice with a search typed (1.40.0); otherwise the row to open.
  // 1.53.0: the Centro de salud is its own screen; «health» (the badge of Inicio, a fix, the voice) opens it at once.
  var healthOpen by rememberSaveable { mutableStateOf(initialEntry == SettingsKeys.HEALTH) }
  var expanded by rememberSaveable { mutableStateOf(initialEntry?.takeUnless { it.startsWith("?") || it == SettingsKeys.HEALTH }) }
  var query by rememberSaveable { mutableStateOf(initialEntry?.takeIf { it.startsWith("?") }?.drop(1).orEmpty()) }
  // The row a search result opened: scrolled into view and outlined for a moment (1.40.0).
  var highlighted by remember { mutableStateOf(initialEntry?.takeUnless { it.startsWith("?") || it.isEmpty() || it == SettingsKeys.HEALTH }) }
  var highlightedSetting by remember { mutableStateOf<String?>(null) }
  val reducedMotion = com.example.ui.theme.rememberReducedMotion()
  val rowPositions = remember { mutableMapOf<String, Int>() }
  // Only a tap unfolds a section with animation (1.40.1); the search and a voice request open it at once.
  var animateRows by remember { mutableStateOf(false) }
  // The tapped header stays where it was on screen while the section above folds: its distance from the top of the
  // viewport is kept by scrolling by what it moved, for as long as the fold lasts.
  var anchor by remember { mutableStateOf<Pair<String, Int>?>(null) }
  LaunchedEffect(anchor) {
    if (anchor == null) return@LaunchedEffect
    kotlinx.coroutines.delay(com.example.ui.theme.InstoMotion.Long.toLong() + 100L)
    anchor = null
  }

  // What the rows say without opening them: read again when a section opens or closes, when something in one changes
  // it, and when the screen comes back from another (the keys, Android's settings).
  var revision by remember { mutableIntStateOf(0) }
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { revision++ }
  val inicioRevision by com.example.ui.InicioLayoutStore.updates.collectAsStateWithLifecycle()
  var status by remember { mutableStateOf<SettingsStatus?>(null) }
  LaunchedEffect(expanded, revision, inicioRevision) {
    status = withContext(Dispatchers.IO) { runCatching { SettingsStatus.read(context) }.getOrNull() } ?: status
  }
  val learned by remember { com.example.data.LearnedPhraseStore(context).uiSettings }.collectAsStateWithLifecycle(initialValue = null)
  val entries = settingsEntries(
    uiState = uiState,
    state = status,
    learnedPhrases = learned?.let { if (it.enabled) it.entries.size else -1 },
    healthIssues = healthIssues,
    onChanged = { revision++ },
    onOpenHealth = { healthOpen = true },
    onConfigurationImported = onConfigurationImported,
    onToggleEyesFreeCues = onToggleEyesFreeCues,
    onTestAudioCue = onTestAudioCue,
    onSetDefaultAssistantClick = onSetDefaultAssistantClick,
    onClearLogs = onClearLogs,
    setup = setup,
  )
  val pages = SettingsIndex.groups.map { group ->
    SettingsPage(group, SettingsIndex.sections.filter { it.group == group }.mapNotNull { entries[it.key] })
  }

  // 1.77.0: the page on screen: null is the index (the categories and the search), otherwise a category's key. A
  // section opened from outside (Inicio, the voice, a fix) opens its category with it unfolded.
  var page by rememberSaveable { mutableStateOf(groupOf(expanded)) }
  val toggle: (String, ScrollState) -> Unit = toggle@{ key, scroll ->
    if (key == SettingsKeys.HEALTH) {
      healthOpen = true
      return@toggle
    }
    animateRows = true
    anchor = rowPositions[key]?.let { key to it - scroll.value }
    expanded = if (expanded == key) null else key
  }
  val openGroup: (String) -> Unit = { key ->
    animateRows = false
    // A category opens folded, unless the section open is one of its own.
    if (groupOf(expanded) != key) expanded = null
    page = key
  }
  val backToIndex: () -> Unit = {
    animateRows = false
    page = null
  }

  // Back to Inicio with the predictive gesture (1.42.0): Ajustes follows the finger to the right (up to a fifth of the
  // width, like its own transition) and shrinks to 0.96. Cancelled, it settles back; confirmed, the usual transition
  // (home_settings) takes over from where the finger left it: the offset added here returns to 0 on the same clock and
  // curve as that slide, so the screen keeps moving right without a jump. A dialog on top handles back first.
  // 1.77.0: from a category, the same gesture goes back to the index instead.
  val backShift = remember { androidx.compose.animation.core.Animatable(0f) }
  val backScale = remember { androidx.compose.animation.core.Animatable(0f) }
  val backScope = androidx.compose.runtime.rememberCoroutineScope()
  val backView = androidx.compose.ui.platform.LocalView.current
  androidx.activity.compose.PredictiveBackHandler(enabled = !healthOpen) { events ->
    var armed = false
    try {
      events.collect { event ->
        if (reducedMotion) return@collect
        val p = com.example.ui.screens.PanelMotion.easeBack(event.progress)
        backShift.snapTo(p)
        backScale.snapTo(p)
        com.example.ui.AssistPhases.backThreshold(armed, event.progress)?.let {
          armed = it == com.example.ui.PhaseHaptic.THRESHOLD_ON
          backView.playHapticNow(it)
        }
      }
      val settle = androidx.compose.animation.core.tween<Float>(com.example.ui.theme.InstoMotion.Medium,
        easing = com.example.ui.theme.InstoMotion.Exit)
      if (backShift.value > 0f) backScope.launch {
        if (page != null) launch { backScale.animateTo(0f, settle) }
        backShift.animateTo(0f, settle)
      }
      if (page != null) backToIndex() else onBack()
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
      backScope.launch {
        val settle = androidx.compose.animation.core.tween<Float>(com.example.ui.theme.InstoMotion.Short,
          easing = com.example.ui.theme.InstoMotion.Emphasized)
        launch { backShift.animateTo(0f, settle) }
        backScale.animateTo(0f, settle)
      }
      throw cancelled
    }
  }

  // 1.53.0: a section whose feature has a notice in the Centro de salud says so on its row.
  val attention = rememberHealthAttention()
  val searching = query.isNotBlank()
  val hits = remember(query) { SettingsIndex.search(query) }
  /** Opens [key]'s category with it unfolded and outlined; [setting] says which of its controls was looked for. */
  fun openSection(key: String, setting: String? = null) {
    animateRows = false
    if (key == SettingsKeys.HEALTH) {
      healthOpen = true
      return
    }
    expanded = key
    highlighted = key
    highlightedSetting = setting
    groupOf(key)?.let { page = it }
  }

  if (healthOpen) {
    HealthCenterScreen(onBack = { healthOpen = false }, onOpenSection = { key ->
      healthOpen = false
      openSection(key)
    })
    return
  }

  /** One section's card: unfolds in place, keeps its header still while the one above folds, outlined when found. */
  @Composable
  fun EntryCard(entry: SettingsEntry, scroll: ScrollState) {
    val outline = if (highlighted == entry.key) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color.Transparent
    val color = if (reducedMotion) outline
      else androidx.compose.animation.animateColorAsState(outline, label = "settings_highlight").value
    SettingsCategory(
      entry.title,
      expanded == entry.key,
      { toggle(entry.key, scroll) },
      animate = animateRows,
      status = when {
        highlighted == entry.key && highlightedSetting != null -> "Buscaste: $highlightedSetting"
        entry.key in attention -> "Requiere atención · ${entry.status.orEmpty()}".removeSuffix(" · ")
        else -> entry.status
      },
      modifier = Modifier.testTag("settings_row_${entry.key}")
        .onGloballyPositioned {
          val y = it.positionInParent().y.toInt()
          rowPositions[entry.key] = y
          anchor?.takeIf { (key, _) -> key == entry.key }?.let { (_, onScreen) ->
            val drift = (y - scroll.value - onScreen).toFloat()
            if (drift != 0f) scroll.dispatchRawDelta(drift)
          }
        }
        .border(2.dp, color, com.example.ui.components.SettingsCardShape),
      content = entry.content,
    )
  }

  /** A page: its own bar (the title shows once the big one has scrolled away) over its own scrolling column. */
  @Composable
  fun Page(title: String, scroll: ScrollState, onPageBack: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    val titleShown = remember { androidx.compose.runtime.derivedStateOf { scroll.value > 96 } }
    Column(Modifier.fillMaxSize()) {
      SettingsTopBar(if (titleShown.value) title else "", onBack = onPageBack)
      // 1.42.0: the 1 dp line under the header shows only once the list has gone under it, and the list's edges fade
      // while there is more above or below.
      Box(Modifier.fillMaxSize().scrolledUnderLine(scroll, MaterialTheme.colorScheme.outlineVariant),
        contentAlignment = Alignment.TopCenter) {
        Column(
          Modifier.widthIn(max = 620.dp).fillMaxWidth().navigationBarsPadding()
            .scrollFade(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, bottom = 32.dp),
          verticalArrangement = Arrangement.spacedBy(10.dp),
          content = content,
        )
      }
    }
  }

  val indexScroll = rememberScrollState()
  val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
  Box(Modifier.fillMaxSize().graphicsLayer {
    translationX = backShift.value * size.width / 5f
    val scale = 1f - 0.04f * backScale.value
    scaleX = scale
    scaleY = scale
  }) {
    androidx.compose.animation.AnimatedContent(
      targetState = page,
      transitionSpec = {
        // Forward, the category comes in from the right by a fifth and the index steps back; back, the reverse. The
        // page that leaves goes first, as the pill's content leaves before its slab. Reduced motion: at once.
        val m = com.example.ui.theme.InstoMotion
        val forward = targetState != null
        if (reducedMotion) androidx.compose.animation.EnterTransition.None togetherWith androidx.compose.animation.ExitTransition.None
        else (androidx.compose.animation.slideInHorizontally(androidx.compose.animation.core.tween(PillMotion.OPEN,
            easing = m.Emphasized)) { w -> if (forward) w / 5 else -w / 10 } +
            androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(m.Medium, delayMillis = m.Stagger,
              easing = m.Emphasized))) togetherWith
          (androidx.compose.animation.slideOutHorizontally(androidx.compose.animation.core.tween(m.Short,
            easing = m.Exit)) { w -> if (forward) -w / 10 else w / 5 } +
            androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(m.Short, easing = m.Exit)))
      },
      label = "settings_page",
    ) { shown ->
      val current = shown?.let { key -> pages.firstOrNull { it.group.key == key } }
      if (current == null) {
        Page("Ajustes", indexScroll, onBack) {
          SettingsPageHeader("Insto", "Ajustes", null)
          com.example.ui.components.TracedTextField(
            value = query, onValueChange = { query = it; animateRows = false },
            modifier = Modifier.fillMaxWidth().testTag("settings_search"),
            placeholder = { Text("Buscar en Ajustes") },
            trailingIcon = if (query.isNotEmpty()) ({
              IconButton(onClick = { query = "" }) { Icon(Icons.Filled.Clear, contentDescription = "Borrar búsqueda") }
            }) else ({ Icon(Icons.Filled.Search, contentDescription = null, tint = com.example.ui.theme.Ash) }),
            maxLines = 1,
            shape = com.example.ui.theme.InstoCarbon.field,
            container = com.example.ui.theme.InstoCarbon.well,
            restOutline = androidx.compose.ui.graphics.Color.Transparent,
            trace = com.example.ui.theme.Slate,
            sunken = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
              imeAction = androidx.compose.ui.text.input.ImeAction.Search),
            keyboardActions = androidx.compose.foundation.text.KeyboardActions(onSearch = { focusManager.clearFocus() }),
          )
          if (!searching) {
            pages.forEachIndexed { index, p ->
              val needsLook = p.entries.any { it.key in attention } || (healthIssues > 0 && p.entries.any { it.key == SettingsKeys.HEALTH })
              SettingsGroupCard(index + 1, p.group.title, p.group.summary, needsLook,
                onClick = { openGroup(p.group.key) }, modifier = Modifier.testTag("settings_group_${p.group.key}"))
            }
            // 1.87.0: which build this is.
            SettingsDescription("Insto ${com.example.phone.AppVersion.line}", Modifier.padding(8.dp).testTag("settings_version"))
          } else if (hits.isEmpty()) {
            SettingsDescription("No hay ajustes que coincidan con «${query.trim()}».", Modifier.padding(8.dp))
          } else hits.forEach { hit ->
            TextButton(onClick = {
              query = ""
              openSection(hit.section.key, hit.setting?.title)
            }, modifier = Modifier.fillMaxWidth().testTag("settings_hit_${hit.section.key}")) {
              Column(Modifier.fillMaxWidth()) {
                Text(hit.setting?.title ?: entries[hit.section.key]?.title ?: hit.section.title, style = MaterialTheme.typography.bodyLarge)
                SettingsDescription(hit.section.group.title + if (hit.setting != null) " › ${hit.section.title}" else "")
              }
            }
          }
        }
      } else {
        val scroll = rememberScrollState()
        LaunchedEffect(highlighted) {
          val key = highlighted ?: return@LaunchedEffect
          if (current.entries.none { it.key == key }) return@LaunchedEffect
          kotlinx.coroutines.delay(50)
          rowPositions[key]?.let { y -> if (reducedMotion) scroll.scrollTo(y) else scroll.animateScrollTo(y) }
          kotlinx.coroutines.delay(HIGHLIGHT_MILLIS)
          highlighted = null
          highlightedSetting = null
        }
        Page(current.group.title, scroll, backToIndex) {
          SettingsPageHeader("Ajustes · ${"%02d".format(pages.indexOf(current) + 1)}", current.group.title, current.group.summary)
          current.entries.forEach { entry -> EntryCard(entry, scroll) }
        }
      }
    }
  }
}

/**
 * The top of a page (1.77.0, Insto Carbon): a mono [kicker] in capitals over the [title] in the pill's editorial cut,
 * and the [summary] in Fog. The title is the page's heading for TalkBack; the kicker is decoration.
 */
@Composable
private fun SettingsPageHeader(kicker: String, title: String, summary: String?) {
  Column(Modifier.fillMaxWidth().padding(start = 4.dp, top = 4.dp, bottom = 12.dp),
    verticalArrangement = Arrangement.spacedBy(6.dp)) {
    Text(kicker.uppercase(), style = com.example.ui.theme.InstoCarbon.kicker(), color = com.example.ui.theme.Ash,
      modifier = Modifier.clearAndSetSemantics {})
    Text(title, style = com.example.ui.theme.InstoCarbon.editorial(), color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.semantics { heading() })
    summary?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = com.example.ui.theme.Fog) }
  }
}

/**
 * A category on Ajustes' index (1.77.0): a graphite plate with its number in mono, its name in the editorial cut and
 * what is inside in one or two lines; «Revisar» in the kicker when one of its sections has a notice. 88 dp at least.
 */
@Composable
private fun SettingsGroupCard(
  number: Int,
  title: String,
  summary: String,
  attention: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val shape = com.example.ui.theme.InstoCarbon.card
  Row(
    modifier.fillMaxWidth().clip(shape).carbonPlate(shape, interactive = true)
      .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
      .semantics(mergeDescendants = true) { if (attention) stateDescription = "Requiere atención" }
      .heightIn(min = 88.dp).padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 16.dp),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(12.dp),
  ) {
    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        Text("%02d".format(number), style = com.example.ui.theme.InstoCarbon.kicker(), color = com.example.ui.theme.Ash,
          modifier = Modifier.clearAndSetSemantics {})
        if (attention) {
          Box(Modifier.padding(start = 10.dp).size(6.dp).clip(androidx.compose.foundation.shape.CircleShape)
            .background(com.example.ui.theme.Paper))
          Text("REVISAR", style = com.example.ui.theme.InstoCarbon.kicker(), color = com.example.ui.theme.Paper,
            modifier = Modifier.padding(start = 6.dp).clearAndSetSemantics {})
        }
      }
      Text(title, style = com.example.ui.theme.InstoCarbon.editorial(22f), color = MaterialTheme.colorScheme.onSurface,
        maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
      Text(summary, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
    }
    Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null, tint = com.example.ui.theme.Ash)
  }
}

