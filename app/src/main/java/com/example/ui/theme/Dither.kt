package com.example.ui.theme

import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.asComposeRenderEffect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * «Disolución en tramado» (1.49.0): [progress] 0 is the content whole, 1 gone, through a 1-bit ordered (Bayer) dither
 * whose cells go out from the top left to the bottom right while they grow from 1 px to [MAX_CELL]. If the shader
 * does not compile, nothing changes. The shader is made once; each frame only
 * sets its uniforms and makes a new render effect (cheap). At 0, no render effect at all: nothing is paid at rest.
 */
fun Modifier.dither(progress: State<Float>?): Modifier {
  if (progress == null) return this
  return dither33(progress)
}

private fun Modifier.dither33(progress: State<Float>): Modifier = composed {
  val shader = remember { runCatching { RuntimeShader(DITHER_AGSL) }.getOrNull() } ?: return@composed Modifier
  Modifier.graphicsLayer {
    val p = progress.value.coerceIn(0f, 1f)
    renderEffect = if (p <= 0f || size.width <= 0f || size.height <= 0f) null else runCatching {
      shader.setFloatUniform("size", size.width, size.height)
      shader.setFloatUniform("progress", p)
      shader.setFloatUniform("cell", 1f + (MAX_CELL.toPx() - 1f) * p)
      RenderEffect.createRuntimeShaderEffect(shader, "content").asComposeRenderEffect()
    }.getOrNull()
  }
}

/**
 * The same 4×4 ordered (Bayer) threshold as [DITHER_AGSL]'s `bayer4`, on the CPU (1.65.0): for a cell at ([x], [y]),
 * a value in 0..1; a cell is inked when its threshold is under the density wanted. Inicio's rain fills its bars with it,
 * so the dissolve and the rain share one grain.
 */
internal fun bayer4(x: Int, y: Int): Float {
  fun bayer2(ax: Float, ay: Float): Float {
    val fx = kotlin.math.floor(ax)
    val fy = kotlin.math.floor(ay)
    val v = fx / 2f + fy * fy * 0.75f
    return v - kotlin.math.floor(v)
  }
  return bayer2(0.5f * x, 0.5f * y) * 0.25f + bayer2(x.toFloat(), y.toFloat())
}

/** The largest dither cell, at the end of the dissolve. */
private val MAX_CELL = 3.dp

/**
 * Premultiplied: each cell samples the content at its centre and goes out (1 bit: whole or nothing) when its Bayer
 * threshold, skewed by the sweep, falls under [progress]. If text reads as grey smudges on a phone, quantize the
 * luminance of `col` to 1 bit before the step.
 */
private val DITHER_AGSL = """
  uniform shader content;
  uniform float2 size;
  uniform float progress;
  uniform float cell;
  float bayer2(float2 a) { a = floor(a); return fract(a.x / 2.0 + a.y * a.y * 0.75); }
  float bayer4(float2 a) { return bayer2(0.5 * a) * 0.25 + bayer2(a); }
  half4 main(float2 p) {
    float2 c = floor(p / cell);
    half4 col = content.eval(c * cell + cell * 0.5);
    float sweep = (p.x / size.x + p.y / size.y) * 0.5;
    float t = bayer4(c) * 0.7 + sweep * 0.3;
    return col * step(progress, t);
  }
""".trimIndent()
