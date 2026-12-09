package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import com.example.ui.LevelHistory

/**
 * The voice wave's clock (1.42.0, shared since 1.55.0): the last [LevelHistory.CAPACITY] levels and the frame time,
 * which only the drawing reads, so a new sample redraws the wave without recomposing anything.
 */
class VoiceWaveClock internal constructor() {
  internal val history = LevelHistory()
  /** When the newest level was taken; -1 before the first. */
  internal var sampledAt = -1L
  internal val frame = mutableLongStateOf(0L)

  /** How far the wave has run towards the next sample, 0..1. */
  internal fun fraction(now: Long): Float =
    if (sampledAt < 0) 0f else ((now - sampledAt).toFloat() / LevelHistory.SAMPLE_MILLIS).coerceIn(0f, 1f)
}

/**
 * Samples [level] every [LevelHistory.SAMPLE_MILLIS] while [capturing], starting from a flat line each time it starts.
 * Null with reduced motion: [VoiceWave] then draws still bars on the current level.
 */
@Composable
fun rememberVoiceWaveClock(capturing: Boolean, reduced: Boolean, level: () -> Float): VoiceWaveClock? {
  if (reduced) return null
  val clock = remember { VoiceWaveClock() }
  val read by rememberUpdatedState(level)
  LaunchedEffect(capturing) {
    if (!capturing) return@LaunchedEffect
    clock.history.reset()
    clock.sampledAt = -1L
    val loop: suspend () -> Unit = {
      while (true) withFrameMillis { now ->
        if (clock.sampledAt < 0 || now - clock.sampledAt >= LevelHistory.SAMPLE_MILLIS) {
          clock.history.push(read())
          // Keeps the cadence; after a long pause (a stalled frame) it starts again from now.
          clock.sampledAt = if (clock.sampledAt < 0 || now - clock.sampledAt > 2 * LevelHistory.SAMPLE_MILLIS) now
            else clock.sampledAt + LevelHistory.SAMPLE_MILLIS
        }
        clock.frame.longValue = now
      }
    }
    // Endless like the scan line's sweep: declared so, for Compose's tests not to wait on it.
    val policy = coroutineContext[InfiniteAnimationPolicy]
    if (policy != null) policy.onInfiniteOperation(loop) else loop()
  }
  return clock
}

/**
 * The live voice wave (the panel's, and the ringing timer's since 1.55.0): the recent past runs right to left in 2 dp
 * bars of [color]. With [clock] null (reduced motion), still bars on the current [level], read while drawing.
 * Decorative for TalkBack.
 */
@Composable
fun VoiceWave(clock: VoiceWaveClock?, level: () -> Float, color: Color, modifier: Modifier = Modifier) {
  Canvas(modifier.clipToBounds().clearAndSetSemantics {}) {
    if (clock != null) {
      // The newest level comes in past the right edge and slides in, the oldest leaves past the left one. The offset
      // between samples follows the frame time, so it never jumps.
      val count = clock.history.capacity
      val step = size.width / (count - 1)
      val shift = clock.fraction(clock.frame.longValue)
      val stroke = 2.dp.toPx()
      for (i in 0 until count) {
        val x = (i + 0.5f - shift) * step
        val half = 2f + size.height * 0.45f * clock.history[i].coerceIn(0f, 1f)
        drawLine(color, Offset(x, size.height / 2 - half), Offset(x, size.height / 2 + half),
          strokeWidth = stroke, cap = StrokeCap.Butt)
      }
      return@Canvas
    }
    // Reduced motion: still bars on the current level.
    val now = level()
    repeat(32) { i ->
      val shape = 0.25f + 0.75f * kotlin.math.abs(kotlin.math.sin(i * 1.7f))
      val half = 2f + size.height * 0.45f * now * shape
      val x = size.width * (i + 0.5f) / 32f
      drawLine(color, Offset(x, size.height / 2 - half),
        Offset(x, size.height / 2 + half), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Butt)
    }
  }
}
