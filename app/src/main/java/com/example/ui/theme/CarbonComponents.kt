package com.example.ui.theme

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.BasicAlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SheetState
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.takeOrElse
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.PopupProperties
import androidx.compose.material3.DropdownMenu as M3DropdownMenu
import androidx.compose.material3.ModalBottomSheet as M3ModalBottomSheet

/*
 * Carbon 3.0 (1.81.0): what floats over Insto (a dialog, a sheet, a menu) and the rule between pieces of information.
 * Material's components keep their behaviour (windows, focus, back, scrim, semantics, drag); Carbon draws them. Call
 * sites use these instead of Material's (CarbonSourceRulesTest keeps it so).
 */

/**
 * A dialog (1.81.0): a graphite slab ([InstoCarbon.slab], [carbonPlate]'s faint top light), the title in the editorial
 * cut, the text in Fog, the actions on the right (the dismissing one first, the confirming one last). It settles in
 * from 0.97 and a few dp below on [InstoMotion.Medium] with [InstoMotion.Emphasized]; with reduced motion it is simply
 * there. Material's [androidx.compose.material3.AlertDialog]'s slots, so replacing one keeps the call site.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CarbonDialog(
  onDismissRequest: () -> Unit,
  confirmButton: @Composable () -> Unit,
  modifier: Modifier = Modifier,
  dismissButton: (@Composable () -> Unit)? = null,
  icon: (@Composable () -> Unit)? = null,
  title: (@Composable () -> Unit)? = null,
  text: (@Composable () -> Unit)? = null,
  properties: DialogProperties = DialogProperties(),
) {
  BasicAlertDialog(onDismissRequest = onDismissRequest, modifier = modifier, properties = properties) {
    val reduced = rememberReducedMotion()
    val shown = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(Unit) {
      if (shown.value < 1f) shown.animateTo(1f, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
    }
    val rise = with(androidx.compose.ui.platform.LocalDensity.current) { 8.dp.toPx() }
    Column(
      Modifier.widthIn(min = 280.dp, max = 560.dp)
        .graphicsLayer {
          val p = shown.value
          alpha = p
          scaleX = 0.97f + 0.03f * p
          scaleY = scaleX
          translationY = (1f - p) * rise
        }
        .clip(InstoCarbon.slab).carbonPlate(InstoCarbon.slab)
        .padding(start = InstoCarbon.Space.xl, end = InstoCarbon.Space.xl, top = InstoCarbon.Space.xl,
          bottom = InstoCarbon.Space.l),
      verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.l),
    ) {
      icon?.let {
        CompositionLocalProvider(LocalContentColor provides InstoCarbon.Content.secondary) {
          Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) { it() }
        }
      }
      title?.let {
        CompositionLocalProvider(LocalContentColor provides InstoCarbon.Content.primary) {
          ProvideTextStyle(InstoCarbon.editorial(22f)) { it() }
        }
      }
      text?.let {
        CompositionLocalProvider(LocalContentColor provides InstoCarbon.Content.secondary) {
          ProvideTextStyle(MaterialTheme.typography.bodyMedium) {
            Box(Modifier.weight(1f, fill = false)) { it() }
          }
        }
      }
      FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s, Alignment.End)) {
        dismissButton?.invoke()
        confirmButton()
      }
    }
  }
}

/**
 * A sheet (1.81.0): Material's modal sheet (drag, scrim, back, insets) as a graphite slab docked to the bottom
 * ([InstoCarbon.dock]) with the pill's handle and a hairline of light on its upper edge. Inicio's options, the contact
 * editor and any new sheet take it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CarbonSheet(
  onDismissRequest: () -> Unit,
  modifier: Modifier = Modifier,
  sheetState: SheetState = rememberModalBottomSheetState(),
  content: @Composable ColumnScope.() -> Unit,
) {
  M3ModalBottomSheet(
    onDismissRequest = onDismissRequest,
    modifier = modifier.drawWithCache {
      val r = InstoCarbon.Radius.SURFACE.dp.toPx()
      val light = Brush.horizontalGradient(0f to Color.Transparent, 0.5f to Paper.copy(alpha = InstoCarbon.LIGHT_INFORMATIONAL),
        1f to Color.Transparent, startX = r, endX = size.width - r)
      onDrawWithContent {
        drawContent()
        drawLine(light, Offset(r, 0.5f), Offset(size.width - r, 0.5f), strokeWidth = 1f)
      }
    },
    sheetState = sheetState,
    shape = InstoCarbon.dock,
    containerColor = Graphite,
    contentColor = InstoCarbon.Content.primary,
    tonalElevation = 0.dp,
    scrimColor = Ink.copy(alpha = 0.6f),
    dragHandle = {
      Box(Modifier.padding(vertical = InstoCarbon.Space.m).size(36.dp, 4.dp).clip(CircleShape).background(Slate))
    },
    content = content,
  )
}

/**
 * A context menu (1.81.0): Material's dropdown (anchoring, focus, dismissal) on a graphite plate with a choice's corners
 * and a hairline, no tonal tint. Its rows are [DropdownMenuItem].
 */
@Composable
fun DropdownMenu(
  expanded: Boolean,
  onDismissRequest: () -> Unit,
  modifier: Modifier = Modifier,
  offset: DpOffset = DpOffset(0.dp, 0.dp),
  properties: PopupProperties = PopupProperties(focusable = true),
  content: @Composable ColumnScope.() -> Unit,
) {
  M3DropdownMenu(
    expanded = expanded,
    onDismissRequest = onDismissRequest,
    modifier = modifier,
    offset = offset,
    scrollState = rememberScrollState(),
    properties = properties,
    shape = InstoCarbon.choice,
    containerColor = Graphite,
    tonalElevation = 0.dp,
    shadowElevation = 6.dp,
    border = BorderStroke(1.dp, InstoCarbon.hairline),
    content = content,
  )
}

/**
 * The rule between pieces of information (1.81.0): [carbonRule]'s 1 dp line that fades at both ends, so it reads as a
 * cut and not as a box. A [color] given by the call site draws a plain line in it, edge to edge.
 */
@Composable
fun HorizontalDivider(modifier: Modifier = Modifier, thickness: Dp = 1.dp, color: Color = Color.Unspecified) {
  val plain = color.takeOrElse { Color.Unspecified }
  Box(
    modifier.fillMaxWidth().height(thickness).then(
      if (plain == Color.Unspecified) Modifier.carbonRule() else Modifier.background(plain)),
  )
}

/**
 * Progress (1.81.0): a 4 dp sunken track ([carbonWell]) filled with Paper from the left as [progress] (0..1) grows.
 * The fill is read while drawing; TalkBack hears it as a progress bar. Not a spinner: what has no measurable progress
 * is told by a [com.example.ui.components.CarbonGlyph].
 */
@Composable
fun CarbonProgress(progress: () -> Float, modifier: Modifier = Modifier) {
  val track = androidx.compose.foundation.shape.RoundedCornerShape(InstoCarbon.Radius.CONTROL.dp)
  Box(
    modifier.fillMaxWidth().height(4.dp)
      .progressSemantics(progress().coerceIn(0f, 1f))
      .carbonWell(track)
      .drawWithCache {
        val corner = androidx.compose.ui.geometry.CornerRadius(InstoCarbon.Radius.CONTROL.dp.toPx())
        onDrawBehind {
          val p = progress().coerceIn(0f, 1f)
          if (p > 0f) drawRoundRect(Paper, size = androidx.compose.ui.geometry.Size(size.width * p, size.height),
            cornerRadius = corner)
        }
      },
  )
}
