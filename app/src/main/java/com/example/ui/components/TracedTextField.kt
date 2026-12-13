package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.ui.semantics.error
import com.example.ui.theme.Ash
import com.example.ui.theme.Fog
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.Signal
import com.example.ui.theme.Paper
import com.example.ui.theme.Steel
import com.example.ui.theme.rememberReducedMotion

/**
 * The panel's text field (1.42.0): Material's outlined field, built the same way Material builds it ([BasicTextField]
 * with [OutlinedTextFieldDefaults.DecorationBox]: same height, padding, type, shape, label, placeholder, supporting
 * text, semantics and touch), with Insto's own outline. At rest it is Material's: 1 dp in Slate. On focus a 1 dp
 * [Paper] line traces itself over it, from the middle of the top and bottom edges out to the sides until it closes
 * ([InstoMotion.Long], Emphasized), the same language as the scan line drawing in; on losing focus it gathers back
 * ([InstoMotion.Short], Exit). With reduced motion the outline just turns Paper. The cursor is [BasicTextField]'s own
 * (2 dp, a dry on/off blink that holds still while typing) in Paper; selection is Paper handles on Steel.
 */
@Composable
fun TracedTextField(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  label: @Composable (() -> Unit)? = null,
  placeholder: @Composable (() -> Unit)? = null,
  supportingText: @Composable (() -> Unit)? = null,
  maxLines: Int = Int.MAX_VALUE,
  shape: Shape = OutlinedTextFieldDefaults.shape,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
  interactionSource: MutableInteractionSource? = null,
  moveCursorToEnd: Long? = null,
  /** A fill under the text (the pill's graphite field). Transparent: Material's outlined field. */
  container: Color = Color.Transparent,
  /** The outline at rest; null: Material's. Transparent leaves the fill alone, without a border. */
  restOutline: Color? = null,
  /** The colour the outline traces itself in on focus. */
  trace: Color = Paper,
  trailingIcon: @Composable (() -> Unit)? = null,
  /**
   * 1.74.0, the pill: the field reads as cut into the slab: a shade along its upper inner edge and a hairline of light
   * on its lower lip, over [container]. Drawn with the outline, so a label's notch never shifts it.
   */
  sunken: Boolean = false,
  // 1.81.0 (Carbon 3.0): what Material's outlined field offers and [CarbonTextField] passes on.
  singleLine: Boolean = false,
  isError: Boolean = false,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  readOnly: Boolean = false,
  minLines: Int = 1,
  leadingIcon: @Composable (() -> Unit)? = null,
  textStyle: TextStyle = LocalTextStyle.current,
  /**
   * 1.81.0: the label inside the well, over the text (Material's filled layout) instead of on the outline's notch.
   * A well has no outline at rest to notch, so Carbon's fields use it.
   */
  filled: Boolean = false,
) {
  val source = interactionSource ?: remember { MutableInteractionSource() }
  val colors = OutlinedTextFieldDefaults.colors(errorCursorColor = Signal, errorLabelColor = Signal,
    errorSupportingTextColor = Signal, errorTrailingIconColor = Signal)
  val filledColors = TextFieldDefaults.colors(focusedLabelColor = Fog, unfocusedLabelColor = Ash, errorLabelColor = Signal,
    errorSupportingTextColor = Signal, errorTrailingIconColor = Signal, focusedSupportingTextColor = Ash,
    unfocusedSupportingTextColor = Ash, focusedPlaceholderColor = Ash, unfocusedPlaceholderColor = Ash)
  val focused by source.collectIsFocusedAsState()
  val textColor = when {
    !enabled -> colors.disabledTextColor
    focused -> colors.focusedTextColor
    else -> colors.unfocusedTextColor
  }
  val mergedStyle = textStyle.merge(TextStyle(color = textColor))
  // Like Material: with a label, the field leaves room for it to sit on the outline, and TalkBack reads them as one.
  val labelRoom = if (label != null) {
    Modifier.semantics(mergeDescendants = true) {}.then(if (filled) Modifier else Modifier.padding(top = minimizedLabelHalfHeight()))
  } else Modifier
  val errorSemantics = if (isError) Modifier.semantics { error(FIELD_ERROR) } else Modifier
  // 1.44.0: a text put in from outside (a chip, the phrase heard to correct) leaves the cursor at its end; what the
  // person types keeps its own cursor and selection.
  var field by remember { mutableStateOf(TextFieldValue(value, TextRange(value.length))) }
  val seen = remember { arrayOf(value) }
  val lastCursorRequest = remember { arrayOfNulls<Long>(1) }
  if (moveCursorToEnd != null && moveCursorToEnd != lastCursorRequest[0]) {
    lastCursorRequest[0] = moveCursorToEnd
    field = TextFieldValue(value, TextRange(value.length))
  }
  if (value != seen[0]) {
    seen[0] = value
    if (value != field.text) field = TextFieldValue(value, TextRange(value.length))
  }
  CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(handleColor = Paper, backgroundColor = Steel)) {
    BasicTextField(
      value = field,
      onValueChange = {
        field = it
        if (it.text != value) onValueChange(it.text)
      },
      modifier = modifier.then(labelRoom).then(errorSemantics),
      enabled = enabled,
      readOnly = readOnly,
      textStyle = mergedStyle,
      cursorBrush = SolidColor(if (isError) Signal else Paper),
      keyboardOptions = keyboardOptions,
      keyboardActions = keyboardActions,
      interactionSource = source,
      singleLine = singleLine,
      maxLines = if (singleLine) 1 else maxLines,
      minLines = minLines,
      visualTransformation = visualTransformation,
      decorationBox = { innerTextField ->
        val outline: @Composable () -> Unit = {
          TracedOutline(
            focused = focused,
            rest = when {
              isError -> Signal
              restOutline != null -> restOutline
              enabled -> colors.unfocusedIndicatorColor
              else -> colors.disabledIndicatorColor
            },
            shape = shape,
            fill = container,
            trace = if (isError) Signal else trace,
            sunken = sunken,
          )
        }
        if (filled) TextFieldDefaults.DecorationBox(
          value = field.text,
          innerTextField = innerTextField,
          enabled = enabled,
          singleLine = singleLine,
          visualTransformation = visualTransformation,
          interactionSource = source,
          isError = isError,
          label = label,
          placeholder = placeholder,
          leadingIcon = leadingIcon,
          trailingIcon = trailingIcon,
          supportingText = supportingText,
          shape = shape,
          colors = filledColors,
          container = outline,
        ) else OutlinedTextFieldDefaults.DecorationBox(
          value = field.text,
          innerTextField = innerTextField,
          enabled = enabled,
          singleLine = singleLine,
          visualTransformation = visualTransformation,
          interactionSource = source,
          isError = isError,
          label = label,
          placeholder = placeholder,
          leadingIcon = leadingIcon,
          supportingText = supportingText,
          trailingIcon = trailingIcon,
          colors = colors,
          container = outline,
        )
      },
    )
  }
}

/**
 * Carbon's text field (1.81.0, Carbon 3.0): Material's outlined field's parameters, Insto's field. A well cut into
 * the page or the plate ([InstoCarbon.well], shaded under its upper lip, a lip of light below), no outline at rest,
 * the label inside it; on focus a Paper line traces itself round it ([TracedTextField]); with [isError] the line is
 * Signal and stays, and the supporting text says why. Same layout, sizes, keyboard, IME actions, password
 * transformation and semantics as Material's [androidx.compose.material3.OutlinedTextField], so replacing one with
 * this keeps the call site's behaviour.
 */
@Composable
fun CarbonTextField(
  value: String,
  onValueChange: (String) -> Unit,
  modifier: Modifier = Modifier,
  enabled: Boolean = true,
  readOnly: Boolean = false,
  textStyle: TextStyle = LocalTextStyle.current,
  label: @Composable (() -> Unit)? = null,
  placeholder: @Composable (() -> Unit)? = null,
  leadingIcon: @Composable (() -> Unit)? = null,
  trailingIcon: @Composable (() -> Unit)? = null,
  supportingText: @Composable (() -> Unit)? = null,
  isError: Boolean = false,
  visualTransformation: VisualTransformation = VisualTransformation.None,
  keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
  keyboardActions: KeyboardActions = KeyboardActions.Default,
  singleLine: Boolean = false,
  maxLines: Int = if (singleLine) 1 else Int.MAX_VALUE,
  minLines: Int = 1,
  interactionSource: MutableInteractionSource? = null,
  shape: Shape = InstoCarbon.field,
) {
  TracedTextField(
    value = value, onValueChange = onValueChange,
    modifier = modifier.defaultMinSize(minWidth = OutlinedTextFieldDefaults.MinWidth,
      minHeight = OutlinedTextFieldDefaults.MinHeight),
    enabled = enabled, label = label, placeholder = placeholder, supportingText = supportingText, maxLines = maxLines,
    shape = shape, keyboardOptions = keyboardOptions, keyboardActions = keyboardActions,
    interactionSource = interactionSource, container = InstoCarbon.well, restOutline = Color.Transparent,
    trace = Paper, trailingIcon = trailingIcon, sunken = true, singleLine = singleLine, isError = isError,
    visualTransformation = visualTransformation, readOnly = readOnly, minLines = minLines, leadingIcon = leadingIcon,
    textStyle = textStyle, filled = true,
  )
}

/** What TalkBack says of a field marked as wrong, when its supporting text does not say more. */
private const val FIELD_ERROR = "Dato no válido"

/** Half the floating label's line, as Material leaves above an outlined field with a label. */
@Composable
private fun minimizedLabelHalfHeight() = with(LocalDensity.current) {
  val line = MaterialTheme.typography.bodySmall.lineHeight
  (if (line.isSp) line else 16.sp).toDp() / 2
}

/** The outline at rest in [rest], with the Paper trace over it while [focused]. Only drawing. */
@Composable
private fun TracedOutline(
  focused: Boolean,
  rest: Color,
  shape: Shape,
  fill: Color = Color.Transparent,
  trace: Color = Paper,
  sunken: Boolean = false,
) {
  val reduced = rememberReducedMotion()
  val traced = remember { Animatable(if (focused) 1f else 0f) }
  LaunchedEffect(focused, reduced) {
    val target = if (focused) 1f else 0f
    when {
      reduced -> traced.snapTo(target)
      focused -> traced.animateTo(1f, tween(InstoMotion.Long, easing = InstoMotion.Emphasized))
      else -> traced.animateTo(0f, tween(InstoMotion.Short, easing = InstoMotion.Exit))
    }
  }
  Box(Modifier.fillMaxSize().drawWithCache {
    val stroke = 1.dp.toPx()
    val inner = Size((size.width - stroke).coerceAtLeast(0f), (size.height - stroke).coerceAtLeast(0f))
    val outline = shape.createOutline(inner, layoutDirection, this)
    val radius = (outline as? Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val quarters = outlineQuarters(inner, radius).map { PathMeasure().apply { setPath(it, false) } }
    val segment = Path()
    val filled = if (fill.alpha > 0f || sunken) shape.createOutline(size, layoutDirection, this) else null
    // The well (1.74.0): built once per size, like the outline.
    val well = if (sunken && filled != null) Path().apply { addOutline(filled) } else null
    val shade = Brush.verticalGradient(0f to Color.Black.copy(alpha = WELL_SHADE), 1f to Color.Transparent,
      endY = WELL_DEPTH.toPx())
    val lip = (filled as? Outline.Rounded)?.roundRect?.bottomLeftCornerRadius?.x ?: 0f
    onDrawBehind {
      filled?.let { if (fill.alpha > 0f) drawOutline(it, fill) }
      if (well != null) {
        clipPath(well) { drawRect(shade, size = Size(size.width, WELL_DEPTH.toPx())) }
        val y = size.height - 0.5f
        drawLine(Paper.copy(alpha = WELL_LIP), Offset(lip, y), Offset(size.width - lip, y), strokeWidth = 1f)
      }
      translate(stroke / 2, stroke / 2) {
        if (rest.alpha > 0f) drawOutline(outline, rest, style = Stroke(stroke))
        val p = traced.value
        if (p <= 0f) return@translate
        if (p >= 1f) {
          drawOutline(outline, trace, style = Stroke(stroke))
          return@translate
        }
        quarters.forEach { measure ->
          segment.reset()
          measure.getSegment(0f, measure.length * p, segment, true)
          drawPath(segment, trace, style = Stroke(stroke))
        }
      }
    }
  })
}

/** The well's shade at its upper edge, how far down it reaches, and the light on its lower lip (1.74.0). */
private const val WELL_SHADE = 0.5f
private val WELL_DEPTH = 10.dp
private const val WELL_LIP = 0.06f

/**
 * The outline of a [size] box with corners of [radius], as four paths that each start at the middle of the top or
 * bottom edge and run out along it, round the corner and along the side to its middle: drawn together, a line that
 * opens from both centres and closes at the sides.
 */
internal fun outlineQuarters(size: Size, radius: Float): List<Path> {
  val w = size.width
  val h = size.height
  // A field squeezed to less than its stroke (a tall card above it, the panel's own size change) has a negative
  // inner size: coerceIn with an empty range threw and closed Insto (1.45.2). Nothing to round there.
  val r = radius.coerceIn(0f, (minOf(w, h) / 2f).coerceAtLeast(0f))
  val cx = w / 2f
  val cy = h / 2f
  fun quarter(fromY: Float, toX: Float, cornerRect: Rect, start: Float, sweep: Float) = Path().apply {
    moveTo(cx, fromY)
    lineTo(if (toX > cx) toX - r else toX + r, fromY)
    if (r > 0f) arcTo(cornerRect, start, sweep, false)
    lineTo(toX, cy)
  }
  return listOf(
    quarter(0f, w, Rect(w - 2 * r, 0f, w, 2 * r), -90f, 90f),
    quarter(0f, 0f, Rect(0f, 0f, 2 * r, 2 * r), -90f, -90f),
    quarter(h, w, Rect(w - 2 * r, h - 2 * r, w, h), 90f, -90f),
    quarter(h, 0f, Rect(0f, h - 2 * r, 2 * r, h), 90f, 90f),
  )
}
