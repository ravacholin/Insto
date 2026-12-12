package com.example.ui.theme

import android.graphics.RuntimeShader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.unit.dp
import kotlin.math.exp

/**
 * The voice light's follower (1.49.0): the microphone level, smoothed so the light rises quickly with the voice
 * ([RISE_MILLIS]) and falls slowly after it ([FALL_MILLIS]); a level this close to 0 is 0, so silence turns it off for
 * good. Pure, for the tests.
 */
object VoiceLevel {
  /** Time constant of the rise, about one syllable. */
  const val RISE_MILLIS = 60f
  /** Time constant of the fall: the light lingers a moment after the voice. */
  const val FALL_MILLIS = 260f
  /** Below this the light is off. */
  const val FLOOR = 0.002f

  /**
   * The recorder's level never goes under 0.08 ([com.example.audio.VoiceRecorderManager.sampleNormalizedAmplitude]):
   * below this it is room noise, and the light stays off.
   */
  const val NOISE_FLOOR = 0.1f
  /** A normal voice gives about 0.15–0.45: this gain brings it near the top, so the light reaches its alpha. */
  const val GAIN = 3f

  /**
   * The microphone's level as the light's (1.49.1): the room's noise off, a normal voice near 1. Without it a voice
   * lit the panel at a few hundredths of alpha, which nobody could see.
   */
  fun voice(raw: Float): Float = ((raw - NOISE_FLOOR) / (1f - NOISE_FLOOR) * GAIN).coerceIn(0f, 1f)

  fun follow(current: Float, target: Float, elapsedMillis: Long): Float {
    val goal = target.coerceIn(0f, 1f)
    if (elapsedMillis <= 0L) return current
    val tau = if (goal > current) RISE_MILLIS else FALL_MILLIS
    val next = current + (goal - current) * (1f - exp(-elapsedMillis / tau))
    return if (next < FLOOR) 0f else next.coerceIn(0f, 1f)
  }
}

/** Where the light rises from: the panel and its microphone button, registered only (1.49.0). */
class VoiceLightAnchor {
  internal var panel: LayoutCoordinates? = null
  internal var mic: LayoutCoordinates? = null
}

/** Registers the microphone button (whichever one the panel shows) as the light's origin. */
fun Modifier.voiceLightOrigin(anchor: VoiceLightAnchor?): Modifier =
  if (anchor == null) this else this.onGloballyPositioned { anchor.mic = it }

/**
 * The smoothed level, 0..1, while the panel listens or records: a frame loop that only runs then (declared infinite,
 * like the wave's clock) and, once capture ends, what is left goes down to 0 in [InstoMotion.Medium] with
 * [InstoMotion.Exit]. Read only while drawing. Null with reduced motion.
 */
@Composable
fun rememberVoiceLight(capturing: Boolean, reduced: Boolean, level: () -> Float): State<Float>? {
  if (reduced) return null
  val light = remember { Animatable(0f) }
  val read by rememberUpdatedState(level)
  LaunchedEffect(capturing) {
    if (!capturing) {
      if (light.value > 0f) light.animateTo(0f, tween(InstoMotion.Medium, easing = InstoMotion.Exit))
      return@LaunchedEffect
    }
    var last = -1L
    val loop: suspend () -> Unit = {
      while (true) {
        val now = withFrameMillis { it }
        val next = VoiceLevel.follow(light.value, VoiceLevel.voice(read()), if (last < 0) 0L else now - last)
        last = now
        if (next != light.value) light.snapTo(next)
      }
    }
    val policy = coroutineContext[InfiniteAnimationPolicy]
    if (policy != null) policy.onInfiniteOperation(loop) else loop()
  }
  return light.asState()
}

/**
 * «Luz de voz» (1.49.0): behind the panel's content, a faint white light, a wide flat ellipse rising from the bottom
 * edge under the microphone, follows the voice; on top, a still film grain over the whole panel. Paper only, at most
 * [LIGHT_ALPHA] and [GRAIN_ALPHA]: a whisper. AGSL; if the shader does not compile, nothing is
 * drawn. The shader is made once; each frame only sets its uniforms. The grain does not move, so
 * at rest nothing redraws.
 */
fun Modifier.voiceLight(light: State<Float>?, anchor: VoiceLightAnchor?, grain: Float = 1f): Modifier {
  if (light == null || anchor == null) return this
  return voiceLight33(light, anchor, grain)
}

/**
 * [grain] scales the still grain (1.74.0): the pill draws its own, finer one in its graphite slab
 * ([com.example.ui.screens.graphiteSlab]), so it passes 0 and the light stays a light.
 */
private fun Modifier.voiceLight33(light: State<Float>, anchor: VoiceLightAnchor, grain: Float): Modifier = composed {
  // Made once per panel; a shader that does not compile leaves the panel as it was.
  val shader = remember { runCatching { RuntimeShader(VOICE_LIGHT_AGSL) }.getOrNull() } ?: return@composed Modifier
  val brush = remember(shader) { ShaderBrush(shader) }
  Modifier.onGloballyPositioned { anchor.panel = it }.drawBehind {
    val origin = runCatching {
      val panel = anchor.panel?.takeIf { it.isAttached }
      val mic = anchor.mic?.takeIf { it.isAttached }
      if (panel != null && mic != null) panel.localPositionOf(mic, Offset(mic.size.width / 2f, 0f)).x else null
    }.getOrNull() ?: (size.width / 2f)
    runCatching {
      shader.setFloatUniform("size", size.width, size.height)
      // 1.49.1: the centre a little above the bottom edge, so the field and the buttons do not hide the light.
      shader.setFloatUniform("origin", origin, size.height - LIGHT_LIFT.toPx())
      shader.setFloatUniform("level", light.value)
      shader.setFloatUniform("grain", grain)
      drawRect(brush)
    }
  }
}

/** How far above the panel's bottom edge the light's centre sits (1.49.1). */
private val LIGHT_LIFT = 64.dp

/** The light's peak alpha (also in [VOICE_LIGHT_AGSL]). */
private const val LIGHT_ALPHA = 0.12f
/** The grain's peak alpha (also in [VOICE_LIGHT_AGSL]): if it looks dirty on a phone, lower it; never raise it. */
internal const val GRAIN_ALPHA = 0.03f

/**
 * The grain's still per-pixel hash of `p` (AGSL), 0..1: one grain for the voice light and the pill's slab (1.74.0).
 */
internal const val GRAIN_HASH = "fract(sin(dot(floor(p), float2(12.9898, 78.233))) * 43758.5453)"

/** Premultiplied white: the ellipse's glow times the level, plus a still per-pixel hash for the grain. */
private val VOICE_LIGHT_AGSL = """
  uniform float2 size;
  uniform float2 origin;
  uniform float level;
  uniform float grain;
  half4 main(float2 p) {
    float2 d = (p - origin) / float2(size.x * 0.70, size.y * 0.55);
    float glow = exp(-dot(d, d) * 2.4) * level * $LIGHT_ALPHA;
    float n = $GRAIN_HASH;
    float a = clamp(glow + n * $GRAIN_ALPHA * grain, 0.0, 1.0);
    return half4(a, a, a, a);
  }
""".trimIndent()
