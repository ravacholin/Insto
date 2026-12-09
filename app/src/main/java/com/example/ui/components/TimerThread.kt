package com.example.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.example.ui.NowStrip
import com.example.ui.theme.Ash
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.Paper
import com.example.ui.theme.RollingDigits
import com.example.ui.theme.Slate
import com.example.ui.theme.rememberReducedMotion

/** A paused time's breath (1.55.0): from 1 to [PAUSED_LOW] and back over [PAUSED_CYCLE_MILLIS]; [PAUSED_STILL] when still. */
private const val PAUSED_CYCLE_MILLIS = 1_600
private const val PAUSED_LOW = 0.4f
private const val PAUSED_STILL = 0.6f

/**
 * The time of a timer or a stopwatch (1.55.0), the same in the strip's rows and in the timer's result card: its digits
 * roll ([RollingDigits]); in a running timer's last [NowStrip.FINAL_MILLIS] they turn from [color] to Paper; paused,
 * they breathe slowly between full and 0.4 opacity (a fixed 0.6 with reduced motion). The breath is drawn in a layer,
 * never recomposed, and nothing of it reaches TalkBack: the node says the same time it said before.
 */
@Composable
fun TimerDigits(item: NowStrip.Item, now: Long, style: TextStyle, color: Color, modifier: Modifier = Modifier) {
  val reduced = rememberReducedMotion()
  val target = if (NowStrip.final(item, now)) Paper else color
  val shown by animateColorAsState(target, if (reduced) snap() else tween(InstoMotion.Medium, easing = InstoMotion.Emphasized),
    label = "timer_digits_color")
  val paused = item.paused != null
  val breath = if (paused && !reduced) rememberInfiniteTransition(label = "timer_paused").animateFloat(
    1f, PAUSED_LOW, infiniteRepeatable(tween(PAUSED_CYCLE_MILLIS / 2, easing = InstoMotion.Emphasized), RepeatMode.Reverse),
    label = "timer_paused_alpha",
  ) else null
  val alpha = Modifier.graphicsLayer {
    alpha = when {
      !paused -> 1f
      breath == null -> PAUSED_STILL
      else -> breath.value
    }
  }
  RollingDigits(NowStrip.time(item, now), style, shown, modifier.then(alpha))
}

/**
 * «El hilo» (1.55.0): under a timer, a 1 dp line across the whole width, Slate behind and Paper for what is left
 * ([NowStrip.left]); Ash and still while paused. [clock] is read only while drawing, so a tick redraws the line and
 * recomposes nothing. Without a known total, nothing is drawn. Decorative: it adds nothing for TalkBack.
 */
fun Modifier.timerThread(item: NowStrip.Item?, clock: () -> Long): Modifier =
  if (item == null || item.kind != NowStrip.Kind.TIMER || item.totalMs == null) this
  else drawWithContent {
    drawContent()
    val left = NowStrip.left(item, clock()) ?: return@drawWithContent
    val h = 1.dp.toPx()
    val y = size.height - h
    drawRect(Slate, topLeft = Offset(0f, y), size = Size(size.width, h))
    if (left > 0f) drawRect(if (item.paused != null) Ash else Paper, topLeft = Offset(0f, y), size = Size(size.width * left, h))
  }
