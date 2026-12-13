package com.example.ui.screens

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import com.example.ui.theme.carbonWell
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.AssistPhase
import com.example.ui.theme.Ash
import com.example.ui.theme.Fog
import com.example.ui.theme.Ink
import com.example.ui.theme.InstoIndication
import com.example.ui.theme.Paper
import com.example.ui.theme.PlusJakartaSans
import com.example.ui.theme.Steel
import com.example.ui.theme.bayer4

/*
 * Insto Main's own design system (1.66.0). Only [PanelLayout.FULL] uses it: the pill and the floating panel keep theirs.
 * Built on the house palette (Ink, Carbon, Graphite, Steel, Ash, Fog, Paper) and its two faces: Plus Jakarta Sans to
 * read and for titles, JetBrains Mono for data, times and metadata. Flat surfaces, 1 dp rules, corners of 0–8 dp,
 * no shadows and no decorative gradients.
 */

/** Corners: square by default, 2 dp for touch surfaces, 8 dp at most (sheets, the composer's field). */
internal object InicioShape {
  /** 1.81.0: Carbon's roles under Inicio's names. */
  val square = com.example.ui.theme.InstoCarbon.editorialCut
  val hair = com.example.ui.theme.InstoCarbon.control
  val soft = com.example.ui.theme.InstoCarbon.compact
}

/**
 * The selective inversion (1.66.0): Paper with Ink text, only for the one priority action, a relevant decision or a
 * confirmation on screen at a time. Signal stays the only colour, for errors.
 */
internal object InicioInverse {
  val surface = Paper
  val content = Ink
}

/**
 * The margin Inicio adds to the panel's own 16 dp (1.66.0, adaptive): 16 dp in all on a narrow screen (under 360 dp),
 * 24 on a phone, 32 from 600 dp (a tablet, a phone on its side).
 */
internal fun inicioGutterFor(widthDp: Int): Dp = when {
  widthDp < 360 -> 0.dp
  widthDp < 600 -> 8.dp
  else -> 16.dp
}

/** The gutter for this screen, provided once by [InicioScreen]. */
internal val LocalInicioGutter = compositionLocalOf { 8.dp }

/**
 * HOY's monumental number (1.66.0): 88 sp from 320 dp of width up to 110 sp from 600 dp, never wider than a third of
 * the column per digit. The font scale grows it only up to 1.15×, so at 200 % it still fits beside the temperature;
 * TalkBack reads the whole date, not the drawn number.
 */
internal fun inicioDayNumberSize(widthDp: Int, fontScale: Float): TextUnit {
  val base = (88f + (widthDp - 320).coerceIn(0, 280) / 280f * 22f)
  val grown = base * fontScale.coerceIn(1f, 1.15f)
  // Sizes in sp are scaled by the system again: divide it back out.
  return (grown / fontScale.coerceAtLeast(0.5f)).sp
}

internal fun inicioDayNumberStyle(size: TextUnit): TextStyle = TextStyle(
  fontFamily = PlusJakartaSans, fontWeight = FontWeight.Bold, fontSize = size,
  lineHeight = size * 0.92f, letterSpacing = (-0.06f * size.value).sp,
)

/** Instruments' digits (AHORA): mono, tabular, big. */
internal val InicioInstrumentDigits = com.example.ui.theme.InstoCarbon.figure(40f)

// ---- Navegación inferior ----

/**
 * Insto Main's sections (1.82.0, Carbon Main): a track cut into the composer's slab ([carbonWell]) with a raised plate
 * under the selected section that follows the pager ([position], read while drawing), as a selector's indicator rides
 * its track. Each cell: the number in mono over the word; the selected one in Paper and SemiBold. [badges] go as a
 * superscript datum. The words share the width; on a narrow screen or with big text the numbers go first ([compact])
 * and the words shrink to fit (maxLines 1), never under 48 dp of touch. Tabs for TalkBack, with their pending count.
 */
@Composable
internal fun InicioBottomNav(
  labels: List<String>,
  selected: Int,
  position: () -> Float,
  tag: (Int) -> String,
  onSelect: (Int) -> Unit,
  badges: (Int) -> Int,
  modifier: Modifier = Modifier,
  compact: Boolean = false,
) {
  val type = MaterialTheme.typography
  val track = com.example.ui.theme.InstoCarbon.choice
  Row(
    modifier.fillMaxWidth().testTag("inicio_bottom_nav")
      .carbonWell(track)
      .drawWithCache {
        val inset = 4.dp.toPx()
        val corner = androidx.compose.ui.geometry.CornerRadius(com.example.ui.theme.InstoCarbon.Radius.COMPACT.dp.toPx())
        onDrawBehind {
          val count = labels.size
          if (count == 0) return@onDrawBehind
          val cell = size.width / count
          val at = position().coerceIn(0f, (count - 1).toFloat())
          val left = at * cell + inset
          val width = cell - inset * 2
          val top = inset
          val height = size.height - inset * 2
          // The raised plate: Iron, a hairline of light on its upper edge and a contact line at its foot.
          drawRoundRect(com.example.ui.theme.InstoCarbon.raised, Offset(left, top), Size(width, height), corner)
          val light = Brush.horizontalGradient(0f to Color.Transparent,
            0.5f to Paper.copy(alpha = com.example.ui.theme.InstoCarbon.LIGHT_INTERACTIVE * 1.6f), 1f to Color.Transparent,
            startX = left + corner.x, endX = left + width - corner.x)
          drawLine(light, Offset(left + corner.x, top + 0.5f), Offset(left + width - corner.x, top + 0.5f), strokeWidth = 1f)
          drawLine(Ink.copy(alpha = com.example.ui.theme.InstoCarbon.CONTACT_ALPHA),
            Offset(left + corner.x, top + height - 0.5f), Offset(left + width - corner.x, top + height - 0.5f), strokeWidth = 1f)
        }
      },
  ) {
    labels.forEachIndexed { index, label ->
      val active = index == selected
      val badge = badges(index)
      Column(
        Modifier.weight(1f).heightIn(min = 56.dp)
          .semantics {
            this.selected = active
            if (badge > 0) stateDescription = InicioText.pending(badge)
          }
          .clickable(interactionSource = remember { MutableInteractionSource() },
            indication = remember { InstoIndication() }, role = Role.Tab) { onSelect(index) }
          .padding(horizontal = 4.dp, vertical = 8.dp).testTag(tag(index)),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
      ) {
        if (!compact) Text(InicioText.sectionNumber(index + 1), style = type.labelSmall.copy(letterSpacing = 0.8.sp),
          color = if (active) Fog else Ash, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
        Row(verticalAlignment = Alignment.Top) {
          // 1.82.0: on a narrow phone with large text the word shrinks (down to 9 sp) instead of being cut.
          Text(label, style = type.labelLarge, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip,
            autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(
              minFontSize = 9.sp, maxFontSize = type.labelLarge.fontSize, stepSize = 0.5.sp),
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
            color = if (active) Paper else Fog, modifier = Modifier.weight(1f, fill = false))
          if (badge > 0) Text(badge.toString(), style = com.example.ui.theme.InstoCarbon.datum(),
            color = if (active) Paper else Fog, maxLines = 1,
            modifier = Modifier.padding(start = 2.dp).clearAndSetSemantics {})
        }
      }
    }
  }
}

// ---- Compositor ----

/**
 * The full-screen composer's states (1.66.0): one word in mono over the field, so each moment reads apart. From the
 * session's own phase ([AssistPhase]) plus whether something is typed; nothing new is decided here.
 */
internal enum class ComposerState(val label: String) {
  REST("LISTO PARA ESCUCHAR"), TYPING("ESCRIBIENDO"), LISTENING("ESCUCHANDO"), TRANSCRIBING("TRANSCRIBIENDO"),
  PROCESSING("PROCESANDO"), CONFIRMING("CONFIRMÁ"), EXECUTING("EJECUTANDO"), DONE("HECHO"), ERROR("NO SE PUDO");

  /** 1.82.0: what the composer's tool row shows (it is narrower than the old line): at rest only «LISTO». */
  val shown: String get() = if (this == REST) "LISTO" else label

  /** Capturing voice: the waveform is drawn. */
  val capturing: Boolean get() = this == LISTENING

  companion object {
    fun of(phase: AssistPhase?, typed: Boolean, focused: Boolean): ComposerState = when (phase) {
      AssistPhase.LISTENING, AssistPhase.RECORDING -> LISTENING
      AssistPhase.TRANSCRIBING -> TRANSCRIBING
      AssistPhase.THINKING -> PROCESSING
      AssistPhase.EXECUTING -> EXECUTING
      AssistPhase.AWAITING_CONFIRMATION -> CONFIRMING
      AssistPhase.DONE -> if (typed) TYPING else DONE
      AssistPhase.ERROR -> ERROR
      null -> if (typed || focused) TYPING else REST
    }
  }
}

/**
 * The line over Insto Main's field (1.66.0): a 6 dp square mark, the [state] in labelSmall mono and, while capturing,
 * a monochrome waveform of the voice's level (bars of dither, read from [level] only while drawing, so nothing
 * recomposes as it moves). With reduced motion the wave is a still line at the current level. Errors in Signal.
 * TalkBack hears the state once per change (polite live region).
 */
@Composable
internal fun InicioComposerLine(
  state: ComposerState, level: () -> Float, reduced: Boolean, modifier: Modifier = Modifier,
  /** 1.82.0: Carbon Alive's reading of the session; its mark replaces the square while something is going on. */
  activity: com.example.ui.CarbonActivity = com.example.ui.CarbonActivity.AVAILABLE,
) {
  val colors = MaterialTheme.colorScheme
  val ink = when (state) {
    ComposerState.ERROR -> colors.error
    ComposerState.REST -> Ash
    else -> colors.onSurface
  }
  val history = remember { FloatArray(WAVE_BARS) }
  // A brief inversion when something was done (1.66.0): Paper behind, Ink letters, for 600 ms. Not with reduced motion.
  val flash = remember { androidx.compose.animation.core.Animatable(0f) }
  androidx.compose.runtime.LaunchedEffect(state, reduced) {
    if (state == ComposerState.DONE && !reduced) {
      flash.snapTo(1f)
      flash.animateTo(0f, androidx.compose.animation.core.tween(600, easing = com.example.ui.theme.InstoMotion.Exit))
    } else flash.snapTo(0f)
  }
  val inverted = flash.value > 0.4f
  val letters = if (inverted) InicioInverse.content else ink
  Row(modifier.fillMaxWidth().height(20.dp).testTag("inicio_composer_state")
    .drawBehind { if (flash.value > 0f) drawRect(InicioInverse.surface, alpha = flash.value) }
    .semantics { liveRegion = LiveRegionMode.Polite; contentDescription = state.label.lowercase().replaceFirstChar { it.uppercase() } },
    verticalAlignment = Alignment.CenterVertically) {
    // 1.82.0 (Carbon Main): the same mark the pill's microphone edge and the status line draw for what is going on.
    Box(Modifier.width(14.dp).height(14.dp), contentAlignment = Alignment.Center) {
      if (activity == com.example.ui.CarbonActivity.AVAILABLE || inverted)
        Box(Modifier.width(6.dp).height(6.dp).background(if (state == ComposerState.REST) Steel else letters))
      else com.example.ui.components.CarbonGlyph(activity, size = 14.dp, color = letters)
    }
    Text(state.shown, style = com.example.ui.theme.InstoCarbon.kicker(), color = letters, maxLines = 1,
      overflow = TextOverflow.Ellipsis,
      modifier = Modifier.padding(start = 8.dp).clearAndSetSemantics {})
    if (state.capturing) Canvas(Modifier.weight(1f).height(16.dp).padding(start = 12.dp).clearAndSetSemantics {}) {
      val value = level().coerceIn(0f, 1f)
      if (reduced) {
        val h = (value * size.height).coerceAtLeast(1.dp.toPx())
        drawRect(colors.onSurface, Offset(0f, (size.height - h) / 2f), Size(size.width, h.coerceAtMost(1.dp.toPx() * 2)))
        return@Canvas
      }
      // Shift the history one bar per frame drawn; the newest bar on the right.
      System.arraycopy(history, 1, history, 0, WAVE_BARS - 1)
      history[WAVE_BARS - 1] = value
      val step = size.width / WAVE_BARS
      val bar = (step - 1.dp.toPx()).coerceAtLeast(1f)
      val cell = 1.dp.toPx().coerceAtLeast(1f)
      history.forEachIndexed { i, v ->
        val h = (v * size.height).coerceAtLeast(cell)
        val top = (size.height - h) / 2f
        var y = top
        var row = 0
        while (y < top + h) {
          if (bayer4(i, row) < 0.75f) drawRect(colors.onSurface, Offset(i * step, y), Size(bar, cell))
          y += cell; row++
        }
      }
    }
  }
}

private const val WAVE_BARS = 48
