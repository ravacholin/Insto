package com.example.ui.theme

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import com.example.ui.playHapticNow
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonElevation
import androidx.compose.material3.CheckboxColors
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.ChipColors
import androidx.compose.material3.ChipElevation
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButtonColors
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MenuDefaults
import androidx.compose.material3.MenuItemColors
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.SelectableChipElevation
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import kotlin.math.roundToInt
import androidx.compose.material3.AssistChip as M3AssistChip
import androidx.compose.material3.Button as M3Button
import androidx.compose.material3.Checkbox as M3Checkbox
import androidx.compose.material3.DropdownMenuItem as M3DropdownMenuItem
import androidx.compose.material3.FilledIconButton as M3FilledIconButton
import androidx.compose.material3.FilledTonalButton as M3FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton as M3FilledTonalIconButton
import androidx.compose.material3.FilterChip as M3FilterChip
import androidx.compose.material3.IconButton as M3IconButton
import androidx.compose.material3.IconToggleButton as M3IconToggleButton
import androidx.compose.material3.OutlinedButton as M3OutlinedButton
import androidx.compose.material3.SuggestionChip as M3SuggestionChip
import androidx.compose.material3.Switch as M3Switch
import androidx.compose.material3.TextButton as M3TextButton

/*
 * Material 3's controls with Insto's touch (1.42.0). Material draws `ripple()` itself and never reads
 * `LocalIndication`; the theme turns the ripple off (`LocalRippleConfiguration` null) and these wrappers put
 * [InstoIndication] on the same interaction source, over the control's visible shape. Same names and parameters as
 * Material's, same defaults, so a call site only changes its import: colors, shapes, sizes, semantics and touch
 * targets stay Material's.
 *
 * The indicator must cover the control as drawn, not its 48 dp touch target: Material enlarges the control around
 * its visible box ([androidx.compose.material3.minimumInteractiveComponentSize]) inside its own modifier chain, out of
 * reach from here. So the wrapper takes that job: it lays out the same minimum around the control itself
 * ([MinimumTouchSize]), draws the indicator inside it, and asks Material for no minimum of its own.
 */

/** Material's minimum touch size outside, the indicator inside it, and no second minimum within the control. */
@Composable
private fun Pressable(
  modifier: Modifier,
  source: InteractionSource,
  shape: Shape,
  /** 1.81.0: drawn on the control's visible box (inside the touch target), under its content: a secondary's plate. */
  decoration: Modifier = Modifier,
  control: @Composable (Modifier) -> Unit,
) {
  val minimum = LocalMinimumInteractiveComponentSize.current
  val wrapped = modifier.then(MinimumTouchSize(minimum)).then(decoration).indication(source, InstoIndication(shape))
  CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) { control(wrapped) }
}

/**
 * Carbon 3.0's controls (1.81.0): three levels of action and one look for every chip and switch, set here as the
 * defaults of the wrappers below, so every call site takes them by importing the wrapper.
 * - Primary ([Button]): the selective inversion, Paper with Ink letters. One per context, where one action leads.
 * - Secondary ([OutlinedButton], [FilledTonalButton]): a graphite plate standing on the page (top light, contact line),
 *   Paper letters. No outline.
 * - Tertiary ([TextButton]): only its words.
 * All of them in the control's cut ([InstoCarbon.control]). Signal is passed by the call site, only for a destructive
 * action or an error.
 */
object CarbonControls {
  val shape: Shape get() = InstoCarbon.control

  @Composable
  fun primaryColors(): ButtonColors = ButtonDefaults.buttonColors(containerColor = Paper, contentColor = Ink,
    disabledContainerColor = Iron, disabledContentColor = Slate)

  @Composable
  fun secondaryColors(): ButtonColors = ButtonDefaults.buttonColors(containerColor = androidx.compose.ui.graphics.Color.Transparent,
    contentColor = Paper, disabledContainerColor = androidx.compose.ui.graphics.Color.Transparent, disabledContentColor = Slate)

  @Composable
  fun tertiaryColors(): ButtonColors = ButtonDefaults.textButtonColors(contentColor = Paper, disabledContentColor = Slate)

  /** A secondary's plate in [shape]: interactive while [enabled], only a faint light when not; none with [plate] false. */
  /** The secondary edge: graphite controls carry it so they stay visible on a graphite plate. */
  val hairline = BorderStroke(1.dp, Steel)

  fun secondaryPlate(shape: Shape, enabled: Boolean, plate: Boolean): Modifier =
    // The hairline keeps the edge when the plate sits on another graphite plate (a card, the dictation sheet).
    if (plate) Modifier.carbonPlate(shape, interactive = enabled).border(hairline, shape) else Modifier

  @Composable
  fun chipColors(): ChipColors = AssistChipDefaults.assistChipColors(containerColor = Graphite, labelColor = Paper,
    leadingIconContentColor = Fog, trailingIconContentColor = Fog, disabledContainerColor = Carbon,
    disabledLabelColor = Slate)

  @Composable
  fun suggestionColors(): ChipColors = SuggestionChipDefaults.suggestionChipColors(containerColor = Graphite,
    labelColor = Paper, iconContentColor = Fog, disabledContainerColor = Carbon, disabledLabelColor = Slate)

  /** A filter chip is a choice: unselected, a hairline on the page; selected, the raised step without a line. */
  @Composable
  fun filterColors(): SelectableChipColors = FilterChipDefaults.filterChipColors(
    containerColor = androidx.compose.ui.graphics.Color.Transparent, labelColor = Fog, iconColor = Ash,
    selectedContainerColor = InstoCarbon.raised, selectedLabelColor = Paper, selectedLeadingIconColor = Paper,
    selectedTrailingIconColor = Paper, disabledLabelColor = Slate)

  fun filterBorder(selected: Boolean): BorderStroke? = if (selected) null else BorderStroke(1.dp, InstoCarbon.hairline)

  /** On: a Paper track with an Ink thumb. Off: a sunken track ([InstoCarbon.well]) with an Ash thumb and a hairline. */
  @Composable
  fun switchColors(): SwitchColors = SwitchDefaults.colors(
    checkedThumbColor = Ink, checkedTrackColor = Paper, checkedBorderColor = Paper, checkedIconColor = Paper,
    uncheckedThumbColor = Ash, uncheckedTrackColor = InstoCarbon.well, uncheckedBorderColor = Slate,
    disabledCheckedThumbColor = Graphite, disabledCheckedTrackColor = Slate, disabledCheckedBorderColor = Slate,
    disabledUncheckedThumbColor = Slate, disabledUncheckedTrackColor = Carbon, disabledUncheckedBorderColor = Steel)
}

@Composable
fun Button(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = CarbonControls.shape,
  colors: ButtonColors = CarbonControls.primaryColors(),
  elevation: ButtonElevation? = null,
  border: BorderStroke? = null,
  contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
  interactionSource: MutableInteractionSource? = null,
  content: @Composable RowScope.() -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3Button(onClick, it, enabled, shape, colors, elevation, border, contentPadding, source, content)
  }
}

@Composable
fun TextButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = CarbonControls.shape,
  colors: ButtonColors = CarbonControls.tertiaryColors(),
  elevation: ButtonElevation? = null,
  border: BorderStroke? = null,
  contentPadding: PaddingValues = ButtonDefaults.TextButtonContentPadding,
  interactionSource: MutableInteractionSource? = null,
  content: @Composable RowScope.() -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3TextButton(onClick, it, enabled, shape, colors, elevation, border, contentPadding, source, content)
  }
}

@Composable
fun OutlinedButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = CarbonControls.shape,
  colors: ButtonColors = CarbonControls.secondaryColors(),
  elevation: ButtonElevation? = null,
  border: BorderStroke? = null,
  contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
  interactionSource: MutableInteractionSource? = null,
  content: @Composable RowScope.() -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  // 1.81.0: the secondary action is a graphite plate, not an outline (an explicit [border] still draws).
  Pressable(modifier, source, shape, CarbonControls.secondaryPlate(shape, enabled, border == null)) {
    M3OutlinedButton(onClick, it, enabled, shape, colors, elevation, border, contentPadding, source, content)
  }
}

@Composable
fun FilledTonalButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = CarbonControls.shape,
  colors: ButtonColors = CarbonControls.secondaryColors(),
  elevation: ButtonElevation? = null,
  border: BorderStroke? = null,
  contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
  interactionSource: MutableInteractionSource? = null,
  content: @Composable RowScope.() -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  // 1.81.0: the same secondary as [OutlinedButton]: one secondary, not two.
  Pressable(modifier, source, shape, CarbonControls.secondaryPlate(shape, enabled, true)) {
    M3FilledTonalButton(onClick, it, enabled, shape, colors, elevation, border, contentPadding, source, content)
  }
}

@Composable
fun IconButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  colors: IconButtonColors = IconButtonDefaults.iconButtonColors(),
  interactionSource: MutableInteractionSource? = null,
  shape: Shape = IconButtonDefaults.standardShape,
  content: @Composable () -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3IconButton(onClick, it, enabled, colors, source, shape, content)
  }
}

@Composable
fun IconToggleButton(
  checked: Boolean,
  onCheckedChange: (Boolean) -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  colors: IconToggleButtonColors = IconButtonDefaults.iconToggleButtonColors(),
  interactionSource: MutableInteractionSource? = null,
  shape: Shape = IconButtonDefaults.standardShape,
  content: @Composable () -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3IconToggleButton(checked, onCheckedChange, it, enabled, colors, source, shape, content)
  }
}

@Composable
fun FilledIconButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = IconButtonDefaults.filledShape,
  colors: IconButtonColors = IconButtonDefaults.filledIconButtonColors(),
  interactionSource: MutableInteractionSource? = null,
  content: @Composable () -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3FilledIconButton(onClick, it, enabled, shape, colors, source, content)
  }
}

@Composable
fun FilledTonalIconButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = IconButtonDefaults.filledShape,
  colors: IconButtonColors = IconButtonDefaults.filledTonalIconButtonColors(),
  interactionSource: MutableInteractionSource? = null,
  content: @Composable () -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3FilledTonalIconButton(onClick, it, enabled, shape, colors, source, content)
  }
}

@Composable
fun AssistChip(
  onClick: () -> Unit,
  label: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  leadingIcon: @Composable (() -> Unit)? = null,
  trailingIcon: @Composable (() -> Unit)? = null,
  shape: Shape = CarbonControls.shape,
  colors: ChipColors = CarbonControls.chipColors(),
  elevation: ChipElevation? = null,
  border: BorderStroke? = CarbonControls.hairline,
  interactionSource: MutableInteractionSource? = null,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3AssistChip(onClick, label, it, enabled, leadingIcon, trailingIcon, shape, colors, elevation, border, source)
  }
}

@Composable
fun SuggestionChip(
  onClick: () -> Unit,
  label: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  icon: @Composable (() -> Unit)? = null,
  shape: Shape = CarbonControls.shape,
  colors: ChipColors = CarbonControls.suggestionColors(),
  elevation: ChipElevation? = null,
  border: BorderStroke? = CarbonControls.hairline,
  interactionSource: MutableInteractionSource? = null,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3SuggestionChip(onClick, label, it, enabled, icon, shape, colors, elevation, border, source)
  }
}

@Composable
fun FilterChip(
  selected: Boolean,
  onClick: () -> Unit,
  label: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  leadingIcon: @Composable (() -> Unit)? = null,
  trailingIcon: @Composable (() -> Unit)? = null,
  shape: Shape = CarbonControls.shape,
  colors: SelectableChipColors = CarbonControls.filterColors(),
  elevation: SelectableChipElevation? = null,
  border: BorderStroke? = CarbonControls.filterBorder(selected),
  interactionSource: MutableInteractionSource? = null,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3FilterChip(selected, onClick, label, it, enabled, leadingIcon, trailingIcon, shape, colors, elevation, border, source)
  }
}

@Composable
fun DropdownMenuItem(
  text: @Composable () -> Unit,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  leadingIcon: @Composable (() -> Unit)? = null,
  trailingIcon: @Composable (() -> Unit)? = null,
  enabled: Boolean = true,
  colors: MenuItemColors = MenuDefaults.itemColors(),
  contentPadding: PaddingValues = MenuDefaults.DropdownMenuItemContentPadding,
  interactionSource: MutableInteractionSource? = null,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  // A menu row is already 48 dp tall: the minimum changes nothing, the outline is the row's rectangle.
  Pressable(modifier, source, InstoIndication.PressShape) {
    M3DropdownMenuItem(text, onClick, it, leadingIcon, trailingIcon, enabled, colors, contentPadding, source)
  }
}

/**
 * Material's switch; with [onCheckedChange] the track takes the indicator. Without it (a whole row toggles, as in
 * `SettingsSwitch`) Material adds no touch target and neither does this: the row shows the touch.
 */
@Composable
fun Switch(
  checked: Boolean,
  onCheckedChange: ((Boolean) -> Unit)?,
  modifier: Modifier = Modifier,
  thumbContent: (@Composable () -> Unit)? = null,
  enabled: Boolean = true,
  colors: SwitchColors = CarbonControls.switchColors(),
  interactionSource: MutableInteractionSource? = null,
) {
  if (onCheckedChange == null) {
    M3Switch(checked, null, modifier, thumbContent, enabled, colors, interactionSource)
    return
  }
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, TrackShape) {
    M3Switch(checked, onCheckedChange, it, thumbContent, enabled, colors, source)
  }
}

/** Material's checkbox; like [Switch], only a checkbox that toggles by itself takes the indicator (and the 48 dp). */
@Composable
fun Checkbox(
  checked: Boolean,
  onCheckedChange: ((Boolean) -> Unit)?,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  colors: CheckboxColors = CheckboxDefaults.colors(),
  interactionSource: MutableInteractionSource? = null,
) {
  if (onCheckedChange == null) {
    M3Checkbox(checked, null, modifier, enabled, colors, interactionSource)
    return
  }
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, InstoIndication.PressShape) {
    M3Checkbox(checked, onCheckedChange, it, enabled, colors, source)
  }
}

private val TrackShape = RoundedCornerShape(50)

/**
 * Material's minimum touch size, laid out by Insto: at least [minimum] wide and tall, the control centred. The same
 * measure as Material's own, so nothing moves; the difference is only where the indicator can sit (inside it).
 */
internal data class MinimumTouchSize(val minimum: Dp) : ModifierNodeElement<MinimumTouchSizeNode>() {
  override fun create() = MinimumTouchSizeNode(minimum)

  override fun update(node: MinimumTouchSizeNode) {
    node.minimum = minimum
  }

  override fun InspectorInfo.inspectableProperties() {
    name = "minimumTouchSize"
    properties["minimum"] = minimum
  }
}

internal class MinimumTouchSizeNode(var minimum: Dp) : Modifier.Node(), LayoutModifierNode {
  override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
    val placeable = measurable.measure(constraints)
    val sizePx = if (minimum.isSpecified && minimum > 0.dp) minimum.roundToPx() else 0
    val width = maxOf(placeable.width, sizePx)
    val height = maxOf(placeable.height, sizePx)
    return layout(width, height) {
      placeable.place(((width - placeable.width) / 2f).roundToInt(), ((height - placeable.height) / 2f).roundToInt())
    }
  }
}

/**
 * «Mantener para confirmar» (1.49.0): the main button of a risky confirmation. It starts outlined (dark, its label and
 * border in Paper); held down, a Paper fill crosses it left to right in [HOLD_TO_CONFIRM_MILLIS], linear (it is a meter,
 * not an entrance), the label of the part already filled in Ink, and once full it looks like the primary button and
 * confirms. A tick at a third and at two thirds, and the success touch when full ([PhaseHaptic]); let go before and
 * the fill goes back in [InstoMotion.Short] with [InstoMotion.Exit] and nothing happens (the first time, the hint under
 * it shakes a little). With reduced motion it still asks to hold, only without the way back. TalkBack: a button whose
 * click confirms at once, described as «Mantené apretado para confirmar»; the hint adds no node. The progress is read
 * only while drawing.
 */
@Composable
fun HoldToConfirmButton(
  label: String,
  onConfirm: () -> Unit,
  modifier: Modifier = Modifier,
  shape: Shape = CarbonControls.shape,
) {
  val colors = androidx.compose.material3.MaterialTheme.colorScheme
  val view = androidx.compose.ui.platform.LocalView.current
  val reduced = rememberReducedMotion()
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  val progress = remember { androidx.compose.animation.core.Animatable(0f) }
  val interaction = remember { MutableInteractionSource() }
  val confirm = androidx.compose.runtime.rememberUpdatedState(onConfirm)
  val confirmed = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
  var shake by remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
  androidx.compose.foundation.layout.Column(modifier, verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(4.dp)) {
    androidx.compose.foundation.layout.Box(
      androidx.compose.ui.Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .pressSink(interaction)
        .indication(interaction, InstoIndication(shape))
        .clip(shape)
        .background(colors.surface)
        .border(1.dp, colors.primary, shape)
        .clearAndSetSemantics {
          role = androidx.compose.ui.semantics.Role.Button
          contentDescription = label
          stateDescription = HOLD_TO_CONFIRM_STATE
          onClick(label = label) {
            if (confirmed.compareAndSet(false, true)) confirm.value()
            true
          }
        }
        .pointerInput(Unit) {
          awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (confirmed.get()) return@awaitEachGesture
            val press = androidx.compose.foundation.interaction.PressInteraction.Press(down.position)
            interaction.tryEmit(press)
            var ticks = (progress.value * 3).toInt().coerceAtMost(2)
            val fill = scope.launch {
              val left = ((1f - progress.value) * HOLD_TO_CONFIRM_MILLIS).toInt()
              progress.animateTo(1f, androidx.compose.animation.core.tween(left, easing = androidx.compose.animation.core.LinearEasing)) {
                val step = (value * 3).toInt().coerceAtMost(2)
                while (ticks < step) { ticks++; view.playHapticNow(com.example.ui.PhaseHaptic.TICK) }
              }
              if (confirmed.compareAndSet(false, true)) {
                view.playHapticNow(com.example.ui.PhaseHaptic.DOUBLE)
                confirm.value()
              }
            }
            val up = waitForUpOrCancellation()
            interaction.tryEmit(if (up != null) androidx.compose.foundation.interaction.PressInteraction.Release(press)
              else androidx.compose.foundation.interaction.PressInteraction.Cancel(press))
            if (!fill.isCompleted && !confirmed.get()) {
              fill.cancel()
              if (shake == null) shake = 1
              scope.launch {
                if (reduced) progress.snapTo(0f)
                else progress.animateTo(0f, androidx.compose.animation.core.tween(InstoMotion.Short, easing = InstoMotion.Exit))
              }
            }
          }
        },
      contentAlignment = androidx.compose.ui.Alignment.Center,
    ) {
      val text = androidx.compose.material3.MaterialTheme.typography.labelLarge
      val padding = ButtonDefaults.ContentPadding
      androidx.compose.material3.Text(label, style = text, color = colors.primary, maxLines = 1, modifier = androidx.compose.ui.Modifier.padding(padding))
      // The same label again in Ink, only over the part already filled.
      androidx.compose.foundation.layout.Box(
        androidx.compose.ui.Modifier.matchParentSize().drawWithContent {
          val filled = size.width * progress.value
          if (filled <= 0f) return@drawWithContent
          clipRect(right = filled) {
            drawRect(colors.primary)
            this@drawWithContent.drawContent()
          }
        },
        contentAlignment = androidx.compose.ui.Alignment.Center,
      ) {
        androidx.compose.material3.Text(label, style = text, color = colors.onPrimary, maxLines = 1, modifier = androidx.compose.ui.Modifier.padding(padding))
      }
    }
    androidx.compose.material3.Text(HOLD_TO_CONFIRM_HINT, style = androidx.compose.material3.MaterialTheme.typography.labelSmall,
      color = colors.onSurfaceVariant, modifier = androidx.compose.ui.Modifier.shakeOn(shake, amplitude = 3.dp).clearAndSetSemantics {})
  }
}

/** How long the main button of a risky confirmation is held (1.49.0). */
const val HOLD_TO_CONFIRM_MILLIS = 650
const val HOLD_TO_CONFIRM_HINT = "Mantené apretado"
const val HOLD_TO_CONFIRM_STATE = "Mantené apretado para confirmar"
