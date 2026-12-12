package com.example.ui.theme

import android.provider.Settings
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.InfiniteAnimationPolicy
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/**
 * Movimiento de Insto: corto, seco y con una sola curva. Nada rebota salvo lo que se toca; las
 * cosas entran desde abajo como si se apoyaran, y lo que trabaja se ve como una línea que recorre
 * el contorno, nunca como un spinner de colores.
 */
object InstoMotion {
  /** Arranca rápido y se apoya despacio: la curva de todo lo que entra. */
  val Emphasized = CubicBezierEasing(0.2f, 0f, 0f, 1f)
  /** Para lo que sale: acelera y se va. */
  val Exit = CubicBezierEasing(0.3f, 0f, 1f, 1f)

  /** The house clock at [MotionProfile.FLUID], for constants that must be known at compile time. */
  const val SHORT_MS = 140
  const val MEDIUM_MS = 240
  const val LONG_MS = 420
  const val STAGGER_MS = 45

  /**
   * 1.78.0 (Carbon Interaction): the motion profile chosen in Ajustes ([MotionProfiles]). A plain copy, read when an
   * animation is set up, so a change of profile applies to the next movement and recomposes nothing by itself.
   */
  @Volatile var profile: MotionProfile = MotionProfile.DEFAULT
    internal set

  /** [millis] at the profile's pace. */
  fun scaled(millis: Int): Int = (millis * profile.durationScale).toInt()

  val Short: Int get() = scaled(SHORT_MS)
  val Medium: Int get() = scaled(MEDIUM_MS)
  val Long: Int get() = scaled(LONG_MS)
  /** Entre bloque y bloque cuando una pantalla aparece en cascada. */
  val Stagger: Int get() = scaled(STAGGER_MS)

  /**
   * The house spring (1.78.0) for what settles where the finger left it (a press, a reorder, a sheet): critically
   * damped in Pure, a touch of give in Fluid, a small overshoot in Kinetic. [stiffness] keeps its meaning.
   */
  fun <T> settle(stiffness: Float = androidx.compose.animation.core.Spring.StiffnessMediumLow) =
    spring<T>(dampingRatio = profile.damping, stiffness = stiffness)

  /** [Exit] for Android's view animations (the launch splash's exit, 1.42.0): the same curve, not a new one. */
  val ExitInterpolator = android.animation.TimeInterpolator { Exit.transform(it) }
}

/**
 * Animaciones decorativas que se repiten (el brillo del contorno, la línea que barre) se apagan si
 * la persona quitó las animaciones del sistema. Las transiciones cortas siguen: Compose ya las
 * acelera con la misma escala.
 */
@Composable
fun rememberReducedMotion(): Boolean {
  val context = LocalContext.current
  return remember(context) { isReducedMotion(context) }
}

/** [rememberReducedMotion] outside Compose (the panel's activity decides its exit with it, 1.42.0). */
fun isReducedMotion(context: android.content.Context): Boolean = runCatching {
  Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
}.getOrDefault(false)

/**
 * Entrada en cascada: sube 14 dp y aparece, [index] bloques después del primero. Una sola vez. [delayMillis] lo usa
 * [cascadeIn] para descontar lo que ya pasó desde que arrancó la cascada.
 */
fun Modifier.revealIn(
  index: Int,
  distance: Dp = 14.dp,
  delayMillis: Int = index * InstoMotion.Stagger,
  /** 1.74.0: the pill's own reveals are shorter ([com.example.ui.screens.PillMotion.RESIZE]). */
  durationMillis: Int = InstoMotion.Long,
): Modifier = composed {
  val progress = remember { Animatable(0f) }
  val distancePx = with(LocalDensity.current) { distance.toPx() }
  val gate = LocalRevealGate.current
  LaunchedEffect(Unit) {
    // The Home waits for the launch splash to start leaving (1.42.0), so both read as one movement.
    gate?.let { open -> snapshotFlow { open.value }.first { it } }
    progress.animateTo(
      1f,
      tween(durationMillis, delayMillis = delayMillis, easing = InstoMotion.Emphasized),
    )
  }
  graphicsLayer {
    val p = progress.value
    alpha = p
    translationY = (1f - p) * distancePx
  }
}

/**
 * Cuándo puede empezar una cascada [revealIn] (1.42.0): null, en el acto (el panel, Ajustes); en el Inicio, cuando el
 * splash de arranque empieza a irse ([com.example.MainActivity]). Lo que ya empezó no vuelve a esperar.
 */
val LocalRevealGate = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Boolean>?> { null }

/**
 * Una cascada que se juega una sola vez por [Cascade] (1.42.0): las filas de una tarjeta o los chips de una fila entran
 * con [revealIn], [InstoMotion.Stagger] entre cada uno, contados desde que la cascada empezó. Un elemento que se compone
 * tarde (al volver a la vista en una lista perezosa, al rotar, al agregarse a una lista ya abierta) ve que su turno ya
 * pasó y aparece quieto. Solo los primeros [MAX_DELAYED] esperan; del siguiente en adelante, sin demora. Nada con
 * las animaciones apagadas.
 */
@androidx.compose.runtime.Immutable
class Cascade internal constructor(private val startedAt: Long, private val active: Boolean) {
  /** The delay left for the element at [index] at [now], or null when it shows still. */
  internal fun delayFor(index: Int, now: Long): Int? {
    if (!active || index < 0 || index >= MAX_DELAYED) return null
    val elapsed = (now - startedAt).coerceAtLeast(0L)
    val turn = index * InstoMotion.Stagger
    if (elapsed >= turn + InstoMotion.Long) return null
    return (turn - elapsed).coerceAtLeast(0L).toInt()
  }

  companion object {
    /** Cuántos elementos esperan su turno; del noveno en adelante aparecen sin demora. */
    const val MAX_DELAYED = 8

    /** A cascade that never plays: everything still. */
    val Still = Cascade(0L, active = false)

    /** For tests: one that started at [startedAt] (uptime milliseconds). */
    internal fun startedAt(startedAt: Long) = Cascade(startedAt, active = true)
  }
}

/**
 * The cascade of the card or row identified by [key] (a card's id, an answer's sentence, a list's key): it starts the
 * first time that key is composed, and the start survives recompositions and rotations, so it never plays twice.
 */
@Composable
fun rememberCascade(key: Any): Cascade {
  // 1.78.0: Carbon Pure plays no cascade either.
  val reduced = rememberReducedMotion() || !rememberMotionProfile().cascades
  val startedAt = androidx.compose.runtime.saveable.rememberSaveable(key.toString()) {
    android.os.SystemClock.uptimeMillis()
  }
  return remember(startedAt, reduced) { if (reduced) Cascade.Still else Cascade.startedAt(startedAt) }
}

/** [revealIn] at [index] of [cascade], only while its turn has not passed (see [Cascade]). */
fun Modifier.cascadeIn(cascade: Cascade, index: Int, distance: Dp = 14.dp): Modifier = composed {
  val delay = remember(cascade) { cascade.delayFor(index, android.os.SystemClock.uptimeMillis()) }
  if (delay == null) Modifier else Modifier.revealIn(index, distance, delayMillis = delay)
}

/**
 * Al apretar, el bloque se hunde apenas. Usa el mismo [interaction] que el clic. 1.78.0: by default as deep as the
 * profile's press ([MotionProfile.pressScale]); nothing with reduced motion.
 */
fun Modifier.pressSink(interaction: MutableInteractionSource, pressedScale: Float? = null): Modifier =
  composed {
    val pressed by interaction.collectIsPressedAsState()
    val reduced = rememberReducedMotion()
    val profile = rememberMotionProfile()
    val target = if (reduced) 1f else pressedScale ?: profile.pressScale
    val scale by animateFloatAsState(
      targetValue = if (pressed) target else 1f,
      animationSpec = spring(dampingRatio = profile.damping.coerceAtMost(0.8f), stiffness = 900f),
      label = "press_sink",
    )
    graphicsLayer {
      scaleX = scale
      scaleY = scale
    }
  }

/**
 * Un brillo blanco que recorre el contorno de 1 dp, de izquierda a derecha, cada tanto: «esto
 * espera algo de vos» sin agregar color.
 */
fun Modifier.outlineSheen(
  enabled: Boolean,
  cornerRadius: Dp,
  base: Color,
  highlight: Color = Paper,
  periodMs: Int = 3200,
): Modifier = composed {
  if (!enabled || rememberCalmMotion()) return@composed this
  val transition = rememberInfiniteTransition(label = "outline_sheen")
  val phase by transition.animateFloat(
    initialValue = -0.4f,
    targetValue = 1.4f,
    animationSpec = infiniteRepeatable(
      keyframes {
        durationMillis = periodMs
        -0.4f at 0 using InstoMotion.Emphasized
        1.4f at (periodMs * 0.55f).toInt()
        1.4f at periodMs
      },
      RepeatMode.Restart,
    ),
    label = "outline_sheen_phase",
  )
  drawWithContent {
    drawContent()
    val stroke = 1.dp.toPx()
    val x = size.width * phase
    val spread = size.width * 0.35f
    drawRoundRect(
      brush = Brush.linearGradient(
        colors = listOf(base.copy(alpha = 0f), highlight, base.copy(alpha = 0f)),
        start = Offset(x - spread, 0f),
        end = Offset(x + spread, size.height),
      ),
      topLeft = Offset(stroke / 2, stroke / 2),
      size = Size(size.width - stroke, size.height - stroke),
      cornerRadius = CornerRadius(cornerRadius.toPx()),
      style = Stroke(stroke),
    )
  }
}

/** Un temblor horizontal corto cada vez que cambia [key] (y no es null): el «no» del error. */
fun Modifier.shakeOn(key: Any?, amplitude: Dp = 6.dp): Modifier = composed {
  val offset = remember { Animatable(0f) }
  // 1.78.0: as wide as the profile asks; with reduced motion the error says itself without moving.
  val amplitudePx = with(LocalDensity.current) { amplitude.toPx() } *
    (if (rememberReducedMotion()) 0f else rememberMotionProfile().shake)
  LaunchedEffect(key) {
    if (key == null) return@LaunchedEffect
    offset.snapTo(0f)
    offset.animateTo(
      0f,
      keyframes {
        val k = InstoMotion::scaled
        durationMillis = k(360)
        -amplitudePx at k(45)
        amplitudePx at k(105)
        -amplitudePx * 0.6f at k(165)
        amplitudePx * 0.4f at k(225)
        -amplitudePx * 0.2f at k(285)
      },
    )
  }
  graphicsLayer { translationX = offset.value }
}

/**
 * Línea de 1 dp que reemplaza al divisor. Quieta es un divisor; con [active], un tramo blanco la
 * barre de punta a punta: el panel está trabajando. Cuando [active] pasa a false, el tramo termina
 * su recorrido hasta el borde derecho (apurándose si hace falta, a lo sumo [SCAN_FINISH_MS]) y
 * recién ahí se apaga; si vuelve a true en el camino, sigue barriendo desde donde estaba (1.40.1).
 * Un solo efecto mueve el tramo, así que nunca hay dos barridos a la vez. Todo se lee al dibujar.
 */
@Composable
fun ScanLine(
  active: Boolean,
  base: Color,
  modifier: Modifier = Modifier,
  highlight: Color = Paper,
  /**
   * 1.42.0: the line draws itself once from the centre to both edges ([InstoMotion.Long], Emphasized, after a short
   * delay) when it first appears. A sweep that is already asked for waits for the line to be whole, so there are never
   * two effects at once. Read when the line enters composition; nothing with reduced motion.
   */
  drawIn: Boolean = false,
) {
  // 1.78.0: Carbon Pure does not sweep either: the whole line brightens and dims, as with reduced motion.
  val reduced = rememberCalmMotion()
  val presence = remember { Animatable(0f) }
  val sweep = remember { Animatable(0f) }
  val drawn = remember { Animatable(if (drawIn && !reduced) 0f else 1f) }
  LaunchedEffect(Unit) {
    if (drawn.value < 1f) {
      drawn.animateTo(1f, tween(InstoMotion.Long, delayMillis = InstoMotion.Stagger, easing = InstoMotion.Emphasized))
    }
  }
  LaunchedEffect(active, reduced) {
    // The sweep starts on the line already drawn.
    if (active && drawn.value < 1f) snapshotFlow { drawn.value }.first { it >= 1f }
    if (reduced) {
      // Sin barrido: la línea entera se aclara y se apaga, como siempre.
      sweep.snapTo(0f)
      presence.animateTo(if (active) 1f else 0f, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
      return@LaunchedEffect
    }
    if (active) {
      launch { presence.animateTo(1f, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) }
      // Retoma desde donde esté el tramo (también si estaba terminando su última pasada). Declarado infinito, como
      // rememberInfiniteTransition, para que las pruebas de Compose no esperen a que termine.
      val loop: suspend () -> Unit = {
        while (true) {
          val left = ((1f - sweep.value) * SCAN_PERIOD_MS).toInt()
          if (left > 0) sweep.animateTo(1f, tween(left, easing = LinearEasing))
          sweep.snapTo(0f)
        }
      }
      val policy = coroutineContext[InfiniteAnimationPolicy]
      if (policy != null) policy.onInfiniteOperation(loop) else loop()
    }
    // Ya no trabaja: si había un tramo a la vista, llega al borde derecho y después se apaga.
    if (presence.value > 0f && sweep.value > 0f) {
      val left = ((1f - sweep.value) * SCAN_PERIOD_MS).toInt().coerceAtMost(SCAN_FINISH_MS)
      if (left > 0) sweep.animateTo(1f, tween(left, easing = LinearEasing))
    }
    presence.snapTo(0f)
    sweep.snapTo(0f)
  }
  Canvas(modifier.fillMaxWidth().height(1.dp)) {
    val whole = drawn.value
    if (whole < 1f) {
      // Still drawing itself in: only the base, growing from the centre.
      val width = size.width * whole
      drawRect(base, topLeft = Offset((size.width - width) / 2f, 0f), size = Size(width, size.height))
      return@Canvas
    }
    drawRect(base)
    val shown = presence.value
    if (shown <= 0f) return@Canvas
    if (reduced) {
      drawRect(highlight.copy(alpha = 0.6f * shown))
      return@Canvas
    }
    // El tramo crece al centro y se encoge en las puntas, como un cabezal que acelera y frena.
    val phase = sweep.value
    val eased = InstoMotion.Emphasized.transform(phase)
    val segment = size.width * (0.18f + 0.22f * kotlin.math.sin(phase * kotlin.math.PI).toFloat())
    val head = -segment + (size.width + segment) * eased
    drawRect(
      brush = Brush.horizontalGradient(
        colors = listOf(highlight.copy(alpha = 0f), highlight.copy(alpha = shown)),
        startX = head,
        endX = head + segment,
      ),
      topLeft = Offset(head, 0f),
      size = Size(segment, size.height),
    )
  }
}

/** Una pasada del tramo de [ScanLine] de punta a punta. */
private const val SCAN_PERIOD_MS = 1100
/** Lo más que tarda [ScanLine] en terminar la pasada después de quedar inactiva. */
private const val SCAN_FINISH_MS = 350
