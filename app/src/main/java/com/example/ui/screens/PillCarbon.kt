package com.example.ui.screens

import android.graphics.RuntimeShader
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.addOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.ui.CarbonActivity
import com.example.ui.theme.Ash
import com.example.ui.theme.Bone
import com.example.ui.theme.Carbon
import com.example.ui.theme.Fog
import com.example.ui.theme.GRAIN_ALPHA
import com.example.ui.theme.GRAIN_HASH
import com.example.ui.theme.Graphite
import com.example.ui.theme.Ink
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.Paper
import kotlin.math.PI
import kotlin.math.sin

/*
 * Insto Carbon (1.74.0): the pill's materials, type and microphone. Only [PanelLayout.PILL] uses them; Inicio keeps its
 * own. Everything that moves here moves in the draw phase: the voice's level never recomposes the panel.
 */

/** The pill's own clock: openings, resizes and reveals between 120 and 280 ms, on the house curves. */
internal object PillMotion {
  /** The pill rises, grows from 0.96 and settles: [InstoMotion.Emphasized]. 1.78.0: at the profile's pace. */
  val OPEN: Int get() = InstoMotion.scaled(280)
  /** How far it rises while it opens (dp). */
  const val OPEN_RISE = 24f
  /** A change of height, a vertical reveal, the circle's change of size. */
  val RESIZE: Int get() = InstoMotion.Medium
  /** What leaves before the slab: the content is gone at this fraction of the exit. */
  const val CONTENT_EXIT = 0.6f
  /** The microphone: an error's inversion holds this long between its way in and out (never shortened: it says). */
  const val INVERT_HOLD = 360
  /** One turn of the processing arc. */
  const val ARC_TURN = 1100
}

/**
 * The pill's type (1.74.0): the question in an editorial cut, mono capitals for states and operational data.
 * 1.81.0: both are [com.example.ui.theme.InstoCarbon]'s own roles, the same everywhere.
 */
internal object PillType {
  /** «¿Qué necesitás?»: large, SemiBold and tight, like a magazine's deck. Scales with the font size. */
  @Composable
  fun question(): TextStyle = com.example.ui.theme.InstoCarbon.editorial(30f)

  /** A state or a kicker: JetBrains Mono capitals with wide tracking, 13 sp at least (the panel's floor). */
  @Composable
  fun status(): TextStyle = com.example.ui.theme.InstoCarbon.kicker()
}

/**
 * The slab (1.74.0): matte graphite, a gradient from [Graphite] to almost [Ink] too faint to name, the house grain
 * (the voice light's own hash, finer and a little softer), a hairline of light along the upper edge and a faint glow
 * under it. Drawn behind the content in [shape]; geometry, brushes and the shader are cached per size and shape. At
 * rest it draws once. [stretch] (towards Inicio) fades the materials into plain [Carbon], so the handoff shows no seam.
 */
internal fun Modifier.graphiteSlab(shape: Shape, stretch: Float): Modifier = this.then(
  Modifier.drawWithCache {
    val outline = shape.createOutline(size, layoutDirection, this)
    val path = Path().apply { addOutline(outline) }
    val radius = (outline as? androidx.compose.ui.graphics.Outline.Rounded)?.roundRect?.topLeftCornerRadius?.x ?: 0f
    val body = Brush.verticalGradient(0f to SLAB_TOP, 0.45f to Carbon, 1f to SLAB_BOTTOM)
    val glowHeight = 28.dp.toPx()
    val glow = Brush.verticalGradient(0f to Paper.copy(alpha = 0.025f), 1f to Color.Transparent, endY = glowHeight)
    val sheen = Brush.horizontalGradient(
      0f to Color.Transparent, 0.5f to Paper.copy(alpha = SHEEN_ALPHA), 1f to Color.Transparent,
      startX = radius * 0.5f, endX = size.width - radius * 0.5f)
    val grain = slabGrain()?.let { shader ->
      runCatching {
        shader.setFloatUniform("size", size.width, size.height)
        ShaderBrush(shader)
      }.getOrNull()
    }
    val k = (1f - stretch).coerceIn(0f, 1f)
    onDrawBehind {
      drawPath(path, Carbon)
      if (k <= 0f) return@onDrawBehind
      drawPath(path, body, alpha = k)
      clipPath(path) {
        drawRect(glow, size = Size(size.width, glowHeight), alpha = k)
        // A software canvas (a View.draw capture) refuses runtime shaders: then no grain, as the voice light does.
        grain?.let { runCatching { drawRect(it, alpha = k) } }
      }
      drawLine(sheen, Offset(radius * 0.5f, 0.5f), Offset(size.width - radius * 0.5f, 0.5f), strokeWidth = 1f, alpha = k)
    }
  },
)

private val SLAB_TOP = lerp(Graphite, Carbon, 0.45f)
private val SLAB_BOTTOM = lerp(Carbon, Ink, 0.35f)
private const val SHEEN_ALPHA = 0.13f

/**
 * One grain shader for every slab: the voice light's hash ([GRAIN_HASH]) in two octaves, per pixel and per 2 px cell,
 * so it reads as graphite's tooth rather than a screen's noise. Null when AGSL does not compile (the slab stays plain).
 */
private val slabGrainShader: RuntimeShader? by lazy { runCatching { RuntimeShader(SLAB_GRAIN_AGSL) }.getOrNull() }
private fun slabGrain(): RuntimeShader? = slabGrainShader

private val SLAB_GRAIN_AGSL = """
  uniform float2 size;
  float hash(float2 p) { return $GRAIN_HASH; }
  half4 main(float2 p) {
    float fine = hash(p);
    float coarse = hash(floor(p * 0.5) + 31.0);
    float a = (fine * 0.65 + coarse * 0.35) * ${GRAIN_ALPHA * 0.9f};
    return half4(a, a, a, a);
  }
""".trimIndent()

/**
 * 1.78.0, Carbon Alive: the edge follows [activity] ([CarbonEdge]): the voice, transcribing, interpreting, working on
 * the phone, sending to the agent, waiting for you, verifying, confirmed or unconfirmed each have their geometry.
 *
 * The kinetic microphone (1.74.0), the pill's primary button: a white circle whose job ([label], [icon]) is always the
 * one it shows, and whose edge says what Insto is doing ([motion]):
 * - [MicMotion.REST]: solid, still; nothing runs.
 * - [MicMotion.LISTENING]: a ring outside the circle opens and brightens with [level], the voice light's own smoothed
 *   level (no second observer).
 * - [MicMotion.RECORDING]: a black wave under the icon, from the same level.
 * - [MicMotion.PROCESSING]: an arc runs round the edge (no spinner); still, at the top, with reduced motion.
 * - [successKey]: once per confirmed result, a brief white halo and a slight contraction.
 * - [errorKey]: once per error, the circle inverts from its centre (black, white icon) and comes back.
 * The circle animates between [diameter]s. Every level-driven value is read while drawing. Infinite animations exist
 * only while their state does, so at rest nothing runs.
 */
@Composable
internal fun KineticMic(
  label: String,
  icon: ImageVector,
  enabled: Boolean,
  motion: MicMotion,
  level: State<Float>?,
  diameter: Dp,
  reducedMotion: Boolean,
  tag: String,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  successKey: Any? = null,
  errorKey: Any? = null,
  /** 1.78.0, Carbon Alive: what the edge draws; null derives it from [motion] (rest, listening, working). */
  activity: CarbonActivity? = null,
) {
  val interactions = remember { MutableInteractionSource() }
  val pressed by interactions.collectIsPressedAsState()
  val size by animateDpAsState(diameter, if (reducedMotion) tween(0) else
    tween(PillMotion.RESIZE, easing = InstoMotion.Emphasized), label = "pill_mic_size")
  // 1.78.0: as deep as the profile's press (0.94 in Fluid), on the house spring.
  val profile = com.example.ui.theme.rememberMotionProfile()
  val press by animateFloatAsState(if (pressed && !reducedMotion) (1f - (1f - profile.pressScale) * 2.4f).coerceAtLeast(0.91f) else 1f,
    InstoMotion.settle(stiffness = 1_400f), label = "pill_mic_press")
  // At rest a circle that can do nothing dims whole. While Insto listens or works the circle stays white (it is what is
  // going on) and only its icon steps back when its job is not available yet («Listo» before there is audio).
  val dim by animateFloatAsState(if (enabled || motion != MicMotion.REST) 1f else 0.38f,
    tween(InstoMotion.Medium), label = "pill_mic_dim")
  val iconDim by animateFloatAsState(if (enabled || motion == MicMotion.REST) 1f else 0.4f,
    tween(InstoMotion.Medium), label = "pill_mic_icon_dim")
  // Success: a halo that leaves the edge and fades, and the circle drawing in a little; once per confirmed card.
  val halo = remember { Animatable(0f) }
  LaunchedEffect(successKey, reducedMotion) {
    if (successKey == null || reducedMotion) { halo.snapTo(0f); return@LaunchedEffect }
    halo.snapTo(0f)
    halo.animateTo(1f, tween(PillMotion.RESIZE, easing = InstoMotion.Emphasized))
  }
  // Error: the inversion opens from the centre, holds, and closes. Shown even with reduced motion (it says something),
  // only without the iris.
  val invert = remember { Animatable(0f) }
  LaunchedEffect(errorKey, reducedMotion) {
    if (errorKey == null) { invert.snapTo(0f); return@LaunchedEffect }
    if (reducedMotion) {
      invert.snapTo(1f)
      kotlinx.coroutines.delay((InstoMotion.Short + PillMotion.INVERT_HOLD).toLong())
      invert.snapTo(0f)
      return@LaunchedEffect
    }
    invert.snapTo(0f)
    invert.animateTo(1f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
    kotlinx.coroutines.delay(PillMotion.INVERT_HOLD.toLong())
    invert.animateTo(0f, tween(InstoMotion.Medium, easing = InstoMotion.Exit))
  }

  Box(modifier.size(size), contentAlignment = Alignment.Center) {
    // The edge: outside the circle, never clipped by it (the pill's 16 dp margin holds it).
    CarbonEdge(activity ?: CarbonActivity.ofMotion(motion), level, reducedMotion,
      calm = reducedMotion || !com.example.ui.theme.rememberMotionProfile().loops)
    Canvas(Modifier.fillMaxSize()) {
      val h = halo.value
      if (h <= 0f || h >= 1f) return@Canvas
      val r = this.size.minDimension / 2f
      drawCircle(Paper.copy(alpha = 0.55f * (1f - h)), radius = r + 14.dp.toPx() * h, style = Stroke(2.dp.toPx() * (1f - h * 0.5f)))
    }
    Box(
      Modifier.fillMaxSize()
        .graphicsLayer {
          // Contract at the halo's start and come back, on top of the finger's own sink.
          val squeeze = halo.value.let { if (it <= 0f || it >= 1f) 1f else 1f - 0.06f * sin(PI.toFloat() * it) }
          scaleX = press * squeeze
          scaleY = press * squeeze
          alpha = dim
          compositingStrategy = if (invert.value > 0f) CompositingStrategy.Offscreen else CompositingStrategy.Auto
        }
        .clip(CircleShape)
        .drawBehind { drawCircle(Paper) }
        .drawWithContent {
          drawContent()
          // The inversion: a white disc in Difference flips white to black and black to white, inside the circle only.
          val i = invert.value
          if (i > 0f) drawCircle(Paper, radius = this.size.minDimension / 2f * (if (reducedMotion) 1f else i),
            blendMode = BlendMode.Difference)
        }
        .clickable(enabled = enabled, interactionSource = interactions, indication = null, onClick = onClick,
          role = Role.Button)
        .semantics { text = AnnotatedString(label) }
        .testTag(tag),
      contentAlignment = Alignment.Center,
    ) {
      val recording = motion == MicMotion.RECORDING
      val iconLift by animateDpAsState(if (recording) (-8).dp else 0.dp,
        if (reducedMotion) tween(0) else tween(PillMotion.RESIZE, easing = InstoMotion.Emphasized), label = "pill_mic_lift")
      AnimatedContent(
        targetState = icon,
        transitionSpec = {
          if (reducedMotion) EnterTransition.None togetherWith ExitTransition.None
          else (fadeIn(tween(InstoMotion.Medium)) + scaleIn(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized), 0.8f)) togetherWith
            (fadeOut(tween(InstoMotion.Short)) + scaleOut(tween(InstoMotion.Short, easing = InstoMotion.Exit), 0.8f))
        },
        modifier = Modifier.offset(y = iconLift).graphicsLayer { alpha = iconDim },
        label = "pill_mic_icon",
      ) { shown ->
        Icon(shown, null, tint = Ink, modifier = Modifier.size(if (diameter >= PillMetrics.CIRCLE.dp) 32.dp else 26.dp))
      }
      if (recording) RecordingWave(level, Modifier.align(Alignment.BottomCenter).padding(bottom = 16.dp))
    }
  }
}

/**
 * 1.110.0: a quiet companion of [KineticMic], for the way out of what it is doing: a graphite circle with a fine line of
 * light all round, brighter above (the light comes from there), and its icon in Paper. It sinks under the finger like it.
 * 1.117.0: [primary] inverts it (Paper, icon in Ink), the one that leads in a finished dictation.
 */
@Composable
internal fun CarbonSatellite(
  label: String, icon: ImageVector, onClick: () -> Unit, tag: String, reducedMotion: Boolean, modifier: Modifier = Modifier,
  enabled: Boolean = true, primary: Boolean = false, diameter: Dp = PillMetrics.CIRCLE_SMALL.dp,
) {
  val interactions = remember { MutableInteractionSource() }
  SatelliteDisc(icon, interactions, reducedMotion, enabled, primary, diameter,
    modifier.clip(CircleShape)
      .clickable(enabled = enabled, interactionSource = interactions, indication = null, onClick = onClick, role = Role.Button)
      .semantics { text = AnnotatedString(label) }
      .testTag(tag))
}

/**
 * 1.117.0: a satellite with its word under it, where the icon alone would not say enough: where a dictation goes. Circle
 * and word are one target; TalkBack hears [label], which may say more than the [caption] on screen.
 */
@Composable
internal fun CarbonSatelliteAction(
  label: String, caption: String, icon: ImageVector, onClick: () -> Unit, tag: String, reducedMotion: Boolean,
  modifier: Modifier = Modifier, primary: Boolean = false,
) {
  val interactions = remember { MutableInteractionSource() }
  Column(
    modifier.clickable(interactionSource = interactions, indication = null, onClick = onClick, role = Role.Button)
      .semantics { text = AnnotatedString(label) }
      .testTag(tag),
    horizontalAlignment = Alignment.CenterHorizontally,
    verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s),
  ) {
    SatelliteDisc(icon, interactions, reducedMotion, enabled = true, primary, PillMetrics.CIRCLE_SMALL.dp)
    Text(caption, style = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 17.sp), textAlign = androidx.compose.ui.text.style.TextAlign.Center,
      color = if (primary) InstoCarbon.Content.primary else InstoCarbon.Content.secondary,
      maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.clearAndSetSemantics {})
  }
}

@Composable
private fun SatelliteDisc(
  icon: ImageVector, interactions: MutableInteractionSource, reducedMotion: Boolean, enabled: Boolean, primary: Boolean,
  diameter: Dp, modifier: Modifier = Modifier,
) {
  val pressed by interactions.collectIsPressedAsState()
  val press by animateFloatAsState(if (pressed && !reducedMotion) 0.91f else 1f, InstoMotion.settle(stiffness = 1_400f),
    label = "satellite_press")
  Box(
    Modifier.size(diameter)
      .graphicsLayer { scaleX = press; scaleY = press; alpha = if (enabled) 1f else 0.38f }
      .then(modifier)
      .then(if (primary) Modifier.background(if (pressed) Fog else Paper, CircleShape) else Modifier.satelliteGlass(pressed)),
    contentAlignment = Alignment.Center,
  ) { Icon(icon, null, tint = if (primary) Ink else Paper, modifier = Modifier.size(22.dp)) }
}

/** The satellites' material: graphite lit from above, with a fine line of light for an edge. */
private fun Modifier.satelliteGlass(pressed: Boolean = false): Modifier = this
  .background(Brush.verticalGradient(listOf(Paper.copy(alpha = if (pressed) 0.2f else 0.12f), Paper.copy(alpha = 0.05f))), CircleShape)
  .border(1.dp, Brush.verticalGradient(listOf(Paper.copy(alpha = 0.5f), Paper.copy(alpha = 0.18f))), CircleShape)

/** 1.117.0: a satellite stretched to hold words: the quiet tools ([CapsuleAction]) beside the circles. */
@Composable
internal fun CarbonCapsule(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) {
  Row(modifier.clip(CircleShape).satelliteGlass(), verticalAlignment = Alignment.CenterVertically, content = content)
}

/** One tool in a [CarbonCapsule]: its icon, its word, or both; 48 dp to the touch. Without [caption], TalkBack still says [label]. */
@Composable
internal fun CapsuleAction(
  label: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, caption: Boolean = true,
  enabled: Boolean = true,
) {
  val interactions = remember { MutableInteractionSource() }
  val pressed by interactions.collectIsPressedAsState()
  Row(
    modifier.heightIn(min = 48.dp).widthIn(min = 48.dp)
      .background(if (pressed) Paper.copy(alpha = 0.12f) else Color.Transparent)
      .clickable(enabled = enabled, interactionSource = interactions, indication = null, onClick = onClick, role = Role.Button)
      .semantics { text = AnnotatedString(label) }
      .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
      .padding(horizontal = InstoCarbon.Space.l),
    verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s, Alignment.CenterHorizontally),
  ) {
    if (icon != null) Icon(icon, null, tint = Paper, modifier = Modifier.size(18.dp))
    if (caption) Text(label, style = MaterialTheme.typography.labelLarge, color = InstoCarbon.Content.primary, maxLines = 1,
      modifier = Modifier.clearAndSetSemantics {})
  }
}

/**
 * Carbon Alive (1.78.0): the edge outside the circle, one geometry per [CarbonActivity], never clipped by it (the pill's
 * 16 dp margin holds it). One edge at a time, crossfaded over [InstoMotion.Short]; a looping edge owns its clock only
 * while it is composed, so at rest nothing runs. With calm motion ([calm]) each loop holds its still form, which is
 * still unlike the others: the states are told by their shape, not only by their movement. The listening ring follows
 * the voice in every profile; only reduced motion ([reduced]) stills it.
 */
@Composable
private fun CarbonEdge(activity: CarbonActivity, level: State<Float>?, reduced: Boolean, calm: Boolean) {
  androidx.compose.animation.Crossfade(activity, animationSpec = tween(if (reduced) 0 else InstoMotion.Short),
    label = "pill_edge") { shown ->
    when (shown) {
      CarbonActivity.LISTENING -> ListeningRing(level, reduced)
      CarbonActivity.TRANSCRIBING -> TranscribingDial(calm)
      CarbonActivity.INTERPRETING -> InterpretingArcs(calm)
      CarbonActivity.EXECUTING -> ProcessingArc(calm)
      CarbonActivity.SENDING -> SendingWake(calm)
      CarbonActivity.AWAITING -> AwaitingOutline(calm)
      CarbonActivity.VERIFYING -> VerifyingRing(calm)
      CarbonActivity.CONFIRMED -> ConfirmedRing(calm)
      // 1.81.0: delivered and replied are read only by a followed request's card; were they ever here, they are
      // neither success nor error.
      CarbonActivity.UNCERTAIN, CarbonActivity.DELIVERED, CarbonActivity.REPLIED -> UncertainRing()
      CarbonActivity.AVAILABLE, CarbonActivity.ERROR -> Unit
    }
  }
}

/** One clock from 0 to 1 every [period] ms while composed, or null (the still form) when [calm]. */
@Composable
private fun edgeClock(calm: Boolean, period: Int, label: String): State<Float>? =
  if (calm) null else rememberInfiniteTransition(label = label).animateFloat(0f, 1f,
    infiniteRepeatable(tween(period, easing = LinearEasing), RepeatMode.Restart), label = "${label}_t")

/** The edge's radius: [EDGE_GAP] outside the circle. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.edgeRadius(): Float = size.minDimension / 2f + EDGE_GAP.dp.toPx()

private const val EDGE_GAP = 5f

/**
 * Listening: a 1.5 dp ring a few dp outside the circle. With the voice it moves out by up to 6 dp and brightens from
 * 0.22 to 0.8; silent, it rests close. Reduced motion: still, at rest.
 */
@Composable
private fun ListeningRing(level: State<Float>?, reduced: Boolean) {
  Canvas(Modifier.fillMaxSize()) {
    val v = if (reduced) 0f else level?.value ?: 0f
    val r = size.minDimension / 2f
    drawCircle(Paper.copy(alpha = 0.22f + 0.58f * v), radius = r + 5.dp.toPx() + 6.dp.toPx() * v,
      style = Stroke(1.5.dp.toPx()))
  }
}

/**
 * Transcribing: sixteen short ticks round the circle, lit one after the other clockwise like a line being written; a
 * directional sweep, not a spinner. Still: every other tick lit.
 */
@Composable
private fun TranscribingDial(calm: Boolean) {
  val t = edgeClock(calm, TRANSCRIBE_PERIOD, "pill_dial")
  Canvas(Modifier.fillMaxSize()) {
    val p = t?.value
    val r = edgeRadius()
    val tick = 3.dp.toPx()
    val stroke = 1.5.dp.toPx()
    for (i in 0 until DIAL_TICKS) {
      val a = (i / DIAL_TICKS.toFloat()) * 2f * PI.toFloat() - PI.toFloat() / 2f
      val lit = if (p == null) (if (i % 2 == 0) 0.8f else 0.2f) else {
        val head = p * DIAL_TICKS
        val behind = ((head - i) + DIAL_TICKS) % DIAL_TICKS
        (1f - behind / (DIAL_TICKS * 0.6f)).coerceIn(0.15f, 1f)
      }
      val dir = Offset(kotlin.math.cos(a), sin(a))
      drawLine(Paper.copy(alpha = lit), center + dir * r, center + dir * (r + tick), strokeWidth = stroke,
        cap = StrokeCap.Butt)
    }
  }
}

private const val DIAL_TICKS = 16
private const val TRANSCRIBE_PERIOD = 1_200

/** Interpreting: two arcs that turn the opposite way to each other, a long and a short one. Still: top and bottom. */
@Composable
private fun InterpretingArcs(calm: Boolean) {
  val t = edgeClock(calm, PillMotion.ARC_TURN + 500, "pill_twin")
  Canvas(Modifier.fillMaxSize()) {
    val p = t?.value
    val r = edgeRadius()
    val box = Size(r * 2, r * 2)
    val tl = Offset(center.x - r, center.y - r)
    val stroke = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
    drawCircle(Paper.copy(alpha = 0.1f), radius = r, style = Stroke(1.dp.toPx()))
    val a = if (p == null) -120f else p * 360f - 90f
    val b = if (p == null) 60f else -p * 360f + 90f
    drawArc(Paper, a, 70f, useCenter = false, topLeft = tl, size = box, style = stroke)
    drawArc(Paper.copy(alpha = 0.55f), b, 32f, useCenter = false, topLeft = tl, size = box, style = stroke)
  }
}

/**
 * Sending to the agent: waves that leave the circle and rise as they open and fade, one after another: the request is
 * on its way out. Nothing turns round the circle (that is the phone working). Still: two rings, the outer one higher.
 */
@Composable
private fun SendingWake(calm: Boolean) {
  val t = edgeClock(calm, SEND_PERIOD, "pill_wake")
  Canvas(Modifier.fillMaxSize()) {
    val p = t?.value
    val r = size.minDimension / 2f
    val reach = 14.dp.toPx()
    val rise = 6.dp.toPx()
    val stroke = Stroke(1.5.dp.toPx())
    val waves = if (p == null) floatArrayOf(0.25f, 0.75f) else floatArrayOf(p, (p + 0.5f) % 1f)
    waves.forEach { k ->
      val eased = InstoMotion.Emphasized.transform(k)
      val alpha = if (p == null) 0.6f - 0.3f * k else (1f - k) * 0.75f
      drawCircle(Paper.copy(alpha = alpha), radius = r + 3.dp.toPx() + reach * eased,
        center = Offset(center.x, center.y - rise * eased), style = stroke)
    }
  }
}

private const val SEND_PERIOD = 1_400

/** Awaiting you: a ring that breathes slowly with a point at the top, nothing turns. Still: half bright. */
@Composable
private fun AwaitingOutline(calm: Boolean) {
  val t = edgeClock(calm, AWAIT_PERIOD, "pill_await")
  Canvas(Modifier.fillMaxSize()) {
    val p = t?.value
    val r = edgeRadius()
    val k = if (p == null) 0.5f else 0.5f - 0.5f * kotlin.math.cos(2f * PI.toFloat() * p)
    drawCircle(Paper.copy(alpha = 0.25f + 0.45f * k), radius = r, style = Stroke(1.5.dp.toPx()))
    drawCircle(Paper, radius = 2.dp.toPx(), center = Offset(center.x, center.y - r))
  }
}

private const val AWAIT_PERIOD = 1_800

/** Verifying: a dashed ring that turns slowly, Android is being asked. Still: the dashed ring. */
@Composable
private fun VerifyingRing(calm: Boolean) {
  val t = edgeClock(calm, VERIFY_PERIOD, "pill_verify")
  Canvas(Modifier.fillMaxSize()) {
    val r = edgeRadius()
    val dash = 2f * PI.toFloat() * r / 24f
    val turn = (t?.value ?: 0f) * 360f
    drawContext.transform.rotate(turn, center)
    drawCircle(Paper.copy(alpha = 0.8f), radius = r,
      style = Stroke(1.5.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(
        floatArrayOf(dash * 0.5f, dash * 0.5f))))
    drawContext.transform.rotate(-turn, center)
  }
}

private const val VERIFY_PERIOD = 2_400

/** Confirmed: the ring closes once round the circle and settles, faint; finite. Still: closed. */
@Composable
private fun ConfirmedRing(calm: Boolean) {
  val closed = remember { Animatable(if (calm) 1f else 0f) }
  LaunchedEffect(Unit) { closed.animateTo(1f, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) }
  Canvas(Modifier.fillMaxSize()) {
    val r = edgeRadius()
    val k = closed.value
    drawArc(Paper.copy(alpha = 0.9f - 0.55f * k), -90f, 360f * k, useCenter = false,
      topLeft = Offset(center.x - r, center.y - r), size = Size(r * 2, r * 2), style = Stroke(1.5.dp.toPx()))
  }
}

/** Unconfirmed: an open ring, still, with its gap where a check would have closed. Neither success nor error. */
@Composable
private fun UncertainRing() {
  Canvas(Modifier.fillMaxSize()) {
    val r = edgeRadius()
    drawArc(Paper.copy(alpha = 0.5f), -20f, 290f, useCenter = false,
      topLeft = Offset(center.x - r, center.y - r), size = Size(r * 2, r * 2), style = Stroke(1.5.dp.toPx()))
  }
}

/** Working on the phone: a 2 dp arc that runs round the circle's edge, its length breathing; still, a quarter at the top. */
@Composable
private fun ProcessingArc(calm: Boolean) {
  val t = edgeClock(calm, PillMotion.ARC_TURN, "pill_arc")
  Canvas(Modifier.fillMaxSize()) {
    val p = t?.value
    val inset = -5.dp.toPx()
    val stroke = 2.dp.toPx()
    val start = if (p == null) -135f else p * 360f - 90f
    val sweep = if (p == null) 90f else 50f + 60f * (0.5f + 0.5f * sin(p * 2f * PI.toFloat()))
    drawCircle(Paper.copy(alpha = 0.12f), radius = size.minDimension / 2f - inset, style = Stroke(1.dp.toPx()))
    drawArc(Paper, start, sweep, useCenter = false, topLeft = Offset(inset, inset),
      size = Size(size.width - 2 * inset, size.height - 2 * inset), style = Stroke(stroke, cap = StrokeCap.Round))
  }
}

/**
 * Recording: five black bars under the icon. Their heights come from the voice's level, each with its own weight and
 * a small offset that changes with the level itself, so the wave moves with the voice without a clock of its own.
 */
@Composable
private fun RecordingWave(level: State<Float>?, modifier: Modifier = Modifier) {
  Canvas(modifier.size(width = 30.dp, height = 14.dp)) {
    val v = level?.value ?: 0f
    val bar = 2.dp.toPx()
    val gap = (size.width - bar * WAVE_WEIGHTS.size) / (WAVE_WEIGHTS.size - 1)
    WAVE_WEIGHTS.forEachIndexed { i, w ->
      val wobble = 0.75f + 0.25f * sin(v * 23f + i * 1.7f)
      val h = waveBarHeight(size.height, bar, 0.18f + 0.82f * v * w * wobble)
      drawRoundRect(Ink, topLeft = Offset(i * (bar + gap), (size.height - h) / 2f), size = Size(bar, h),
        cornerRadius = CornerRadius(bar / 2f))
    }
  }
}

/**
 * The height of one bar: [share] of [canvas], never thinner than [bar] nor taller than the canvas. While the pill
 * changes size the canvas may be shorter than the bar, or empty: there `coerceIn` had an empty range and threw (1.88.0).
 */
internal fun waveBarHeight(canvas: Float, bar: Float, share: Float): Float =
  (canvas * share).coerceAtLeast(bar).coerceAtMost(canvas.coerceAtLeast(0f))

private val WAVE_WEIGHTS = floatArrayOf(0.45f, 0.8f, 1f, 0.75f, 0.5f)

/**
 * A suggestion in the pill's editorial row (1.74.0): a mono kicker in capitals over the phrase, in two lines at most,
 * no chip, no border. [primary] (the first two) in Bone, the rest in Fog. The phrase is the button's text for
 * TalkBack; the kicker is decoration. 48 dp to touch. A long press, when given, opens [menu].
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun EditorialSuggestion(
  kicker: String,
  label: String,
  primary: Boolean,
  onClick: () -> Unit,
  modifier: Modifier = Modifier,
  onLongClick: (() -> Unit)? = null,
  onLongClickLabel: String? = null,
  menu: @Composable () -> Unit = {},
) {
  val interactions = remember { MutableInteractionSource() }
  val pressed by interactions.collectIsPressedAsState()
  val ink = if (pressed) Paper else if (primary) Bone else Fog
  Box(modifier) {
    Column(
      Modifier.heightIn(min = 48.dp).clip(com.example.ui.theme.InstoCarbon.compact)
        .combinedClickable(interactionSource = interactions, indication = null, role = Role.Button,
          onLongClickLabel = onLongClickLabel, onLongClick = onLongClick, onClick = onClick)
        .padding(vertical = 6.dp),
      verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
      Text(kicker.uppercase(), style = PillType.status(), color = Ash, maxLines = 1, modifier = Modifier.clearAndSetSemantics {})
      Text(label, style = MaterialTheme.typography.bodyLarge, color = ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    menu()
  }
}
