package com.example.ui.theme

import androidx.compose.foundation.BorderStroke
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
  control: @Composable (Modifier) -> Unit,
) {
  val minimum = LocalMinimumInteractiveComponentSize.current
  val wrapped = modifier.then(MinimumTouchSize(minimum)).indication(source, InstoIndication(shape))
  CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) { control(wrapped) }
}

@Composable
fun Button(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = ButtonDefaults.shape,
  colors: ButtonColors = ButtonDefaults.buttonColors(),
  elevation: ButtonElevation? = ButtonDefaults.buttonElevation(),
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
  shape: Shape = ButtonDefaults.textShape,
  colors: ButtonColors = ButtonDefaults.textButtonColors(),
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
  shape: Shape = ButtonDefaults.outlinedShape,
  colors: ButtonColors = ButtonDefaults.outlinedButtonColors(),
  elevation: ButtonElevation? = null,
  border: BorderStroke? = ButtonDefaults.outlinedButtonBorder(enabled),
  contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
  interactionSource: MutableInteractionSource? = null,
  content: @Composable RowScope.() -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
    M3OutlinedButton(onClick, it, enabled, shape, colors, elevation, border, contentPadding, source, content)
  }
}

@Composable
fun FilledTonalButton(
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  shape: Shape = ButtonDefaults.filledTonalShape,
  colors: ButtonColors = ButtonDefaults.filledTonalButtonColors(),
  elevation: ButtonElevation? = ButtonDefaults.filledTonalButtonElevation(),
  border: BorderStroke? = null,
  contentPadding: PaddingValues = ButtonDefaults.ContentPadding,
  interactionSource: MutableInteractionSource? = null,
  content: @Composable RowScope.() -> Unit,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  Pressable(modifier, source, shape) {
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
  shape: Shape = AssistChipDefaults.shape,
  colors: ChipColors = AssistChipDefaults.assistChipColors(),
  elevation: ChipElevation? = AssistChipDefaults.assistChipElevation(),
  border: BorderStroke? = AssistChipDefaults.assistChipBorder(enabled),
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
  shape: Shape = SuggestionChipDefaults.shape,
  colors: ChipColors = SuggestionChipDefaults.suggestionChipColors(),
  elevation: ChipElevation? = SuggestionChipDefaults.suggestionChipElevation(),
  border: BorderStroke? = SuggestionChipDefaults.suggestionChipBorder(enabled),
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
  shape: Shape = FilterChipDefaults.shape,
  colors: SelectableChipColors = FilterChipDefaults.filterChipColors(),
  elevation: SelectableChipElevation? = FilterChipDefaults.filterChipElevation(),
  border: BorderStroke? = FilterChipDefaults.filterChipBorder(enabled, selected),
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
  colors: SwitchColors = SwitchDefaults.colors(),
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
