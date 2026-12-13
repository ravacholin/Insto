package com.example.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import com.example.ui.components.MenuOption
import com.example.ui.theme.Ash
import com.example.ui.theme.Fog
import com.example.ui.theme.Graphite
import com.example.ui.theme.Paper
import com.example.ui.theme.InstoIndication
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.Iron
import com.example.ui.theme.Steel
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.theme.scrollFade
import com.example.ui.theme.carbonWell
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * What the tabs and the compact line need from the sections that read it (1.64.0): the sections write it after they
 * compose, the tab row and the line under it read it. Nothing here is read again from disk.
 */
@Stable
internal class InicioBadges {
  /** Rows in «Para decidir» (Hoy's number). */
  var decisions by mutableIntStateOf(0)
  /** Instinct questions waiting, as Hoy or Instinct read them last. */
  var questions by mutableIntStateOf(0)
  /** The current temperature as HOY shows it («28°»), or null. */
  var temperature by mutableStateOf<String?>(null)
  /** What AHORA has in progress. */
  var running by mutableIntStateOf(0)
}

/**
 * Inicio's three greys (1.65.0), on top of the global scheme (Theme.kt does not change): [primary] for what is read,
 * [secondary] for what explains it, [meta] only for metadata (times, counts, transport, section labels). Ash on Ink is
 * about 6:1, so it holds 4,5:1 even at labelSmall. [rule] draws the section rules, [hairline] separates flat rows.
 */
internal object InicioInk {
  // 1.81.0: Carbon's semantic inks (InstoCarbon.Content), under Inicio's names.
  val primary = com.example.ui.theme.InstoCarbon.Content.primary
  val secondary = com.example.ui.theme.InstoCarbon.Content.secondary
  val meta = com.example.ui.theme.InstoCarbon.Content.tertiary
  val rule = com.example.ui.theme.InstoCarbon.hairline
  val hairline = Iron
}

/**
 * Inicio's rhythm (1.65.0): [inline] 4, [compact] 8, [row] 12 between rows of a section, [section] 40 between
 * sections. [gutter] is added to the panel's own 16 dp so Inicio's margin is 24 dp; [hours] is the hanging time column.
 */
/**
 * Inicio's density (1.78.0): with little on the page the sections breathe; as it fills, the air between them closes, so
 * a busy day still reads as one page instead of a long scroll. In dp, by the number of rows of the tab. Pure.
 */
internal object InicioDensity {
  /** Up to this many rows the page keeps all its air. */
  const val ROOMY = 10
  /** Past this many rows the page is at its tightest. */
  const val DENSE = 18

  fun sectionGap(rows: Int): Float = when {
    rows <= ROOMY -> 40f
    rows <= DENSE -> 32f
    else -> 24f
  }

  fun rowGap(rows: Int): Float = if (rows > DENSE) 8f else 12f
}

internal object InicioSpacing {
  // 1.81.0: the steps of Carbon's one scale (InstoCarbon.Space); [hours] is Inicio's own hanging column.
  val inline = com.example.ui.theme.InstoCarbon.Space.xs
  val compact = com.example.ui.theme.InstoCarbon.Space.s
  val row = com.example.ui.theme.InstoCarbon.Space.m
  val section = com.example.ui.theme.InstoCarbon.Space.section
  val gutter = com.example.ui.theme.InstoCarbon.Space.s
  val hours = 48.dp
}

/**
 * The delay, in milliseconds, after which the rule of the section label in this row starts drawing (1.65.0): the
 * row's own turn in Inicio's cascade. Null: the rule is there whole (its turn passed, reduced motion, outside Inicio).
 */
internal val LocalInicioRuleDelay = staticCompositionLocalOf<Int?> { null }

/**
 * A section's label in mono, with its optional count: «PARA DECIDIR · 3», read «Para decidir, 3 pendientes».
 *
 * 1.65.0: with a [number] (Inicio's tabs) it is a 1 dp rule in Steel across the column, 12 dp of air and «02 — PARA
 * DECIDIR · 3» in Ash; the rule draws from the left in [InstoMotion.Medium] when its row enters ([LocalInicioRuleDelay]).
 * TalkBack still reads «Para decidir, 3 pendientes», without the number. Without a number (the options sheet, the
 * search) it stays as it was.
 */
@Composable
internal fun SectionLabel(text: String, count: InicioText.Count? = null, modifier: Modifier = Modifier, number: Int? = null) {
  if (number == null) {
    Text(InicioText.label(text, count), style = MaterialTheme.typography.labelMedium,
      color = MaterialTheme.colorScheme.onSurfaceVariant,
      modifier = modifier.semantics {
        heading()
        if (count != null) contentDescription = InicioText.spokenLabel(text, count)
      })
    return
  }
  val delay = LocalInicioRuleDelay.current
  val reduced = rememberReducedMotion()
  val drawn = remember { Animatable(if (delay == null || reduced) 1f else 0f) }
  LaunchedEffect(drawn) {
    if (drawn.value < 1f) drawn.animateTo(1f, tween(InstoMotion.Medium, delayMillis = delay ?: 0, easing = InstoMotion.Emphasized))
  }
  Column(modifier.fillMaxWidth().clearAndSetSemantics {
    heading()
    contentDescription = InicioText.spokenLabel(text, count)
  }) {
    // 1.82.0 (Carbon Main): the rule carries an index mark (16 × 2 dp of Paper) where it starts, as a scale's zero;
    // both draw from the left on the row's turn.
    Canvas(Modifier.fillMaxWidth().height(2.dp).testTag("inicio_section_rule")) {
      val shown = drawn.value
      if (shown <= 0f) return@Canvas
      val line = 1.dp.toPx()
      drawRect(InicioInk.rule, Offset(0f, size.height - line), Size(size.width * shown, line))
      drawRect(Paper, size = Size(minOf(16.dp.toPx(), size.width * shown), size.height))
    }
    // The number as a figure, the name as a kicker, the count as a datum on the right: an instrument's legend.
    Row(Modifier.fillMaxWidth().padding(top = InicioSpacing.row), verticalAlignment = Alignment.CenterVertically) {
      Text(InicioText.sectionNumber(number), style = com.example.ui.theme.InstoCarbon.figure(15f), color = InicioInk.primary,
        maxLines = 1)
      Box(Modifier.padding(horizontal = InicioSpacing.row).width(8.dp).height(1.dp).background(Steel))
      Text(text, style = com.example.ui.theme.InstoCarbon.kicker(), color = InicioInk.meta, maxLines = 1,
        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
      count?.let {
        Text(it.shown, style = com.example.ui.theme.InstoCarbon.datum(), color = InicioInk.secondary, maxLines = 1,
          modifier = Modifier.padding(start = InicioSpacing.compact))
      }
    }
  }
}

/** A label inside a section (a list's name, «Notas sueltas»): mono in Ash, a heading, no rule. */
@Composable
internal fun InicioSubLabel(text: String, modifier: Modifier = Modifier) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = InicioInk.meta,
    modifier = modifier.semantics { heading() })
}

/** Inicio's secondary text in Fog (what [com.example.ui.components.SettingsDescription] is elsewhere, in Ash). */
@Composable
internal fun InicioDescription(text: String, modifier: Modifier = Modifier) {
  Text(text, modifier, style = MaterialTheme.typography.bodyMedium, color = InicioInk.secondary)
}

/**
 * An empty section (1.65.0): a «—» in displaySmall and Steel, and under it the sentence in bodySmall and Fog, to the
 * left. TalkBack reads only the sentence.
 */
@Composable
internal fun InicioEmpty(text: String, modifier: Modifier = Modifier) {
  // 1.82.0 (Carbon Main): an empty slot, sunk into the page (a well waiting for what will come), the sentence inside
  // with a short zero mark before it. TalkBack reads only the sentence.
  Row(modifier.fillMaxWidth().heightIn(min = 56.dp).carbonWell(com.example.ui.theme.InstoCarbon.field)
    .padding(horizontal = InicioSpacing.row + InicioSpacing.inline, vertical = InicioSpacing.row)
    .testTag("inicio_empty"), verticalAlignment = Alignment.CenterVertically) {
    Box(Modifier.width(12.dp).height(1.dp).background(Steel).clearAndSetSemantics {})
    Text(text, style = MaterialTheme.typography.bodyMedium, color = InicioInk.secondary,
      modifier = Modifier.padding(start = InicioSpacing.row))
  }
}

/**
 * The hanging time column's width: [InicioText.HANGING_WIDTH] mono characters at labelMedium, measured at the
 * person's font size, plus [InicioSpacing.row] of air before the text; never narrower than [InicioSpacing.hours].
 * A fixed 48 dp no longer held «18:05» once the font grew. Rows and their details indent by the same width.
 */
@Composable
internal fun rememberHoursWidth(): androidx.compose.ui.unit.Dp {
  val measurer = rememberTextMeasurer()
  val style = MaterialTheme.typography.labelMedium
  val density = LocalDensity.current
  return remember(measurer, style, density.density, density.fontScale) {
    val text = measurer.measure("0".repeat(InicioText.HANGING_WIDTH), style, softWrap = false, maxLines = 1)
    maxOf(with(density) { text.size.width.toDp() } + InicioSpacing.row, InicioSpacing.hours)
  }
}

/** A 1 dp hairline in Iron over the row: flat rows are told apart by it, never by a box. */
internal fun Modifier.inicioHairline(): Modifier = drawBehind {
  drawRect(InicioInk.hairline, size = Size(size.width, 1.dp.toPx()))
}

/**
 * A row with a hanging time (1.65.0): a [rememberHoursWidth] column with [time] in mono and Ash, aligned to the
 * first line of [body]; a long time («ayer 18:05») breaks in two lines inside the column, never widening it, and a
 * line is never cut nor wrapped mid-word. TalkBack reads [description] (text, time, state, in that order) as one
 * node; [trailing] (buttons) stays apart.
 */
@Composable
internal fun InicioTimedRow(
  time: String,
  description: String,
  modifier: Modifier = Modifier,
  trailing: (@Composable RowScope.() -> Unit)? = null,
  body: @Composable ColumnScope.() -> Unit,
) {
  Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
    Row(Modifier.weight(1f).clearAndSetSemantics { contentDescription = description }) {
      Column(Modifier.width(rememberHoursWidth()).alignByBaseline()) {
        InicioText.hangingLines(time).forEach { line ->
          Text(line, style = MaterialTheme.typography.labelMedium, color = InicioInk.meta, maxLines = 1,
            softWrap = false)
        }
      }
      Column(Modifier.weight(1f).alignByBaseline(), verticalArrangement = Arrangement.spacedBy(2.dp)) { body() }
    }
    trailing?.invoke(this)
  }
}

/**
 * A place kept for text still on its way (1.64.0): [lines] static bars in Iron (the first one in Steel), each in a
 * slot as tall as [style]'s line height, so the text that arrives takes the same room. [widths] are fractions of the
 * width, used in turn. No shimmer. TalkBack reads «Cargando».
 */
@Composable
internal fun InicioPlaceholder(
  lines: Int, widths: List<Float>, style: TextStyle, modifier: Modifier = Modifier,
) {
  val slot = with(LocalDensity.current) { style.lineHeight.toDp() }
  Column(modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = "Cargando" }) {
    repeat(lines) { index ->
      val color = if (index == 0) Steel else Iron
      Box(Modifier.fillMaxWidth(widths[index % widths.size].coerceIn(0.05f, 1f)).height(slot).drawBehind {
        val bar = size.height * 0.62f
        drawRect(color, Offset(0f, (size.height - bar) / 2f), Size(size.width, bar))
      })
    }
  }
}

/**
 * [placeholder] until [ready], then [content]: the place goes with a short fade ([InstoMotion.Short]) while the text
 * comes in at the same spot. With reduced motion, a direct change.
 */
@Composable
internal fun InicioReveal(ready: Boolean, placeholder: @Composable () -> Unit, content: @Composable () -> Unit) {
  if (rememberReducedMotion()) {
    if (ready) content() else placeholder()
    return
  }
  Crossfade(ready, animationSpec = tween(InstoMotion.Short), label = "inicio_reveal") { shown ->
    if (shown) content() else placeholder()
  }
}

/**
 * Inicio's own menu (1.64.0): a flat sheet in Graphite ([com.example.ui.theme.CarbonSheet] since 1.81.0) with the clock sheet's corner (1.77.0: the pill's 28 dp and its
 * mono kicker for the title), one 56 dp row per option in
 * bodyLarge, the destructive one in Signal. Back, a swipe down or a touch outside closes it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InicioOptionsSheet(title: String, options: List<MenuOption>, onDismiss: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  val state = rememberModalBottomSheetState(skipPartiallyExpanded = true)
  val scope = rememberCoroutineScope()
  val reduced = rememberReducedMotion()
  // 1.81.0: Carbon's sheet (CarbonSheet), the shell this one was drawn by hand with.
  com.example.ui.theme.CarbonSheet(onDismissRequest = onDismiss, sheetState = state) {
    Column(Modifier.fillMaxWidth().navigationBarsPadding().padding(bottom = 8.dp).testTag("inicio_options")) {
      Text(title.uppercase(), style = com.example.ui.theme.InstoCarbon.kicker(), color = colors.onSurfaceVariant, maxLines = 2,
        modifier = Modifier.padding(horizontal = 24.dp, vertical = 8.dp).clearAndSetSemantics { heading(); contentDescription = title })
      options.forEach { option ->
        Text(option.label, style = MaterialTheme.typography.bodyLarge,
          color = when {
            !option.enabled -> colors.onSurfaceVariant.copy(alpha = 0.4f)
            option.danger -> colors.error
            else -> colors.onSurface
          },
          modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .clickable(enabled = option.enabled, role = Role.Button) {
              if (reduced) {
                onDismiss()
                option.onClick()
              } else scope.launch { state.hide() }.invokeOnCompletion {
                onDismiss()
                option.onClick()
              }
            }
            .padding(horizontal = 24.dp).wrapContentHeight(Alignment.CenterVertically)
            .then(if (option.tag != null) Modifier.testTag(option.tag) else Modifier))
      }
    }
  }
}

/**
 * Words in a row with a 1 dp line under the selected one (1.64.0, the tabs and Bitácora's filters): each word is
 * measured in SemiBold, with its [badges] number as a superscript, so the line keeps its width; the row scrolls to keep
 * the selected one in view. [position] is read only while drawing (the pager's offset, or an animated index).
 */
@Composable
internal fun InicioWords(
  labels: List<String>,
  selected: Int,
  position: () -> Float,
  tag: (Int) -> String,
  onSelect: (Int) -> Unit,
  modifier: Modifier = Modifier,
  badges: (Int) -> Int = { 0 },
  spacing: androidx.compose.ui.unit.Dp = 14.dp,
) {
  val colors = MaterialTheme.colorScheme
  val reduced = rememberReducedMotion()
  val scroll = rememberScrollState()
  val density = LocalDensity.current
  val bounds = remember { mutableStateMapOf<Int, Rect>() }
  val measurer = rememberTextMeasurer()
  val style = MaterialTheme.typography.labelLarge
  val badgeStyle = MaterialTheme.typography.labelSmall
  val current by rememberUpdatedState(selected)
  LaunchedEffect(scroll, reduced, density) {
    snapshotFlow { bounds[current] to scroll.viewportSize }.collectLatest { (word, viewport) ->
      if (word == null || viewport == 0) return@collectLatest
      val inset = with(density) { 16.dp.toPx() }
      val left = (word.left - inset).toInt()
      val right = (word.right + inset).toInt()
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
    modifier.fillMaxWidth()
      .scrollFade(scroll, horizontal = true).horizontalScroll(scroll)
      .drawBehind {
        val at = position()
        val start = at.toInt().coerceIn(labels.indices)
        val first = bounds[start] ?: return@drawBehind
        val next = bounds[start + 1] ?: first
        val fraction = (at - start).coerceIn(0f, 1f)
        val x = androidx.compose.ui.util.lerp(first.left, next.left, fraction)
        val width = androidx.compose.ui.util.lerp(first.width, next.width, fraction)
        val line = 1.dp.toPx()
        drawRect(colors.onSurface, Offset(x, size.height - line), Size(width, line))
      },
    horizontalArrangement = Arrangement.spacedBy(spacing),
  ) {
    labels.forEachIndexed { index, label ->
      val active = index == selected
      val badge = badges(index)
      val width = remember(label, badge, style, badgeStyle, measurer) {
        val word = measurer.measure(label, style.copy(fontWeight = FontWeight.SemiBold), maxLines = 1).size.width
        val number = if (badge > 0) measurer.measure(badge.toString(), badgeStyle, maxLines = 1).size.width +
          with(density) { 2.dp.roundToPx() } else 0
        word + number
      }
      Box(
        Modifier.width(with(density) { width.toDp() } + 12.dp).heightIn(min = 48.dp)
          .onGloballyPositioned { coordinates ->
            val x = coordinates.positionInParent().x
            bounds[index] = Rect(x, 0f, x + coordinates.size.width, 0f)
          }
          .semantics {
            this.selected = active
            if (badge > 0) stateDescription = InicioText.pending(badge)
          }
          .clickable(interactionSource = remember { MutableInteractionSource() },
            indication = remember { InstoIndication() }, role = Role.Tab) { onSelect(index) }
          .padding(vertical = 10.dp).testTag(tag(index)),
        contentAlignment = Alignment.Center,
      ) {
        Row(verticalAlignment = Alignment.Top) {
          Text(label, style = style, maxLines = 1, softWrap = false,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) colors.onSurface else colors.onSurfaceVariant)
          // 1.78.0: a count that changes rolls vertically, as the timers' digits (the tab's state says it once).
          if (badge > 0) com.example.ui.theme.RollingDigits(badge.toString(), badgeStyle, colors.onSurfaceVariant,
            modifier = Modifier.padding(start = 2.dp).clearAndSetSemantics {})
        }
      }
    }
  }
}

/** [InicioWords]'s line following [selected] with [InstoMotion.Medium], or at once with reduced motion. */
@Composable
internal fun animatedWordPosition(selected: Int): State<Float> {
  val reduced = rememberReducedMotion()
  return animateFloatAsState(selected.toFloat(),
    if (reduced) tween(0) else tween(InstoMotion.Medium, easing = InstoMotion.Emphasized), label = "inicio_word")
}

/** How long the line sweeps after a pull: the refreshes start at once and land in their places on their own. */
private const val REFRESH_SWEEP_MILLIS = 900L

/**
 * One tab's page with «tirar para actualizar» (1.64.0): pulling runs exactly [actions] (what that tab's «Actualizar»
 * buttons ran before). The indicator is Insto's: a 1 dp line in onSurface, right under the tabs, that grows from the
 * left while pulling and sweeps while it updates (still, full width, with reduced motion). TalkBack gets an
 * «Actualizar» action on the page. A tab with nothing to update is a plain box.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun InicioRefreshPage(actions: List<() -> Unit>, content: @Composable () -> Unit) {
  if (actions.isEmpty()) {
    Box(Modifier.fillMaxSize()) { content() }
    return
  }
  val scope = rememberCoroutineScope()
  val state = rememberPullToRefreshState()
  var refreshing by remember { mutableStateOf(false) }
  val current by rememberUpdatedState(actions)
  val refresh: () -> Unit = {
    if (!refreshing) {
      refreshing = true
      current.forEach { it() }
      scope.launch {
        delay(REFRESH_SWEEP_MILLIS)
        refreshing = false
      }
    }
  }
  PullToRefreshBox(
    isRefreshing = refreshing,
    onRefresh = refresh,
    state = state,
    modifier = Modifier.fillMaxSize().semantics {
      customActions = listOf(CustomAccessibilityAction("Actualizar") { refresh(); true })
    },
    indicator = { InicioRefreshLine(state, refreshing, Modifier.align(Alignment.TopStart)) },
  ) { content() }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun InicioRefreshLine(state: PullToRefreshState, refreshing: Boolean, modifier: Modifier) {
  val color = MaterialTheme.colorScheme.onSurface
  val reduced = rememberReducedMotion()
  val sweep = if (refreshing && !reduced) {
    rememberInfiniteTransition(label = "inicio_refresh")
      .animateFloat(0f, 1f, infiniteRepeatable(tween(InstoMotion.Long * 2, easing = LinearEasing)), label = "sweep")
  } else null
  Canvas(modifier.fillMaxWidth().height(1.dp).testTag("inicio_refresh_line")) {
    if (refreshing) {
      val progress = sweep?.value
      if (progress == null) drawRect(color)
      else {
        val length = size.width * 0.3f
        drawRect(color, Offset((size.width + length) * progress - length, 0f), Size(length, size.height))
      }
    } else {
      val pulled = state.distanceFraction.coerceIn(0f, 1f)
      if (pulled > 0f) drawRect(color, size = Size(size.width * pulled, size.height))
    }
  }
}

/** The time, changed on each minute boundary (no ticking every second); only while [active]. */
@Composable
internal fun rememberMinuteClock(active: Boolean, resumed: Int, timeChanged: Int): State<Long> {
  val now = remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(active, resumed, timeChanged) {
    if (!active) return@LaunchedEffect
    while (true) {
      val at = System.currentTimeMillis()
      now.longValue = at
      delay(60_000L - at % 60_000L)
    }
  }
  return now
}
