package com.example.ui.theme

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalContext

/**
 * Insto Carbon 2.0 (1.78.0): how much Insto moves, chosen in Ajustes › Inicio y apariencia › Apariencia. The three share
 * the same materials, curves and states; only the amount of movement changes. Android's own preference wins over all
 * of them: with the system's animations off ([isReducedMotion]) Insto stays still whatever the profile.
 *
 * - [PURE]: minimal movement and immediate answers. Transitions at 0.6 of their time, no cascades, no decorative
 *   loops (a state is told by its still form, as with reduced motion), the lightest press, fewer touches.
 * - [FLUID]: the house clock, unchanged (the default, and what every earlier version did).
 * - [KINETIC]: more expressive. A little more time, a deeper press, springs that settle with a small overshoot,
 *   a wider «no», and a tick on every selector step.
 *
 * Pure values, for the tests: what reads them (durations, the press, the haptics) lives with its own code.
 */
enum class MotionProfile(
  /** What is stored ([MotionProfiles]). Never renamed. */
  val key: String,
  val title: String,
  val summary: String,
  /** Every [InstoMotion] duration is multiplied by this. */
  val durationScale: Float,
  /** The press sink of [InstoIndication], as the largest inset of a block's edge, in dp. */
  val pressDepthDp: Float,
  /** The smallest scale a pressed block takes, however small it is. */
  val pressScale: Float,
  /** Cascades ([Cascade], [revealIn]) play. */
  val cascades: Boolean,
  /** Decorative and state loops (sweeps, the working arc, the sheen) move; otherwise they hold a still form. */
  val loops: Boolean,
  /** The damping ratio of the house springs (the press, a reorder, a settling sheet). Below 1 it overshoots. */
  val damping: Float,
  /** How far an error's shake goes, as a fraction of its usual amplitude. */
  val shake: Float,
) {
  PURE("pure", "Carbon Pure", "Mínimo movimiento y respuesta inmediata. Los estados se distinguen por su forma.",
    durationScale = 0.6f, pressDepthDp = 1f, pressScale = 0.99f, cascades = false, loops = false, damping = 1f,
    shake = 0.5f),
  FLUID("fluid", "Carbon Fluid", "Fluidez equilibrada. Es el movimiento de siempre.",
    durationScale = 1f, pressDepthDp = 2.5f, pressScale = 0.975f, cascades = true, loops = true, damping = 0.85f,
    shake = 1f),
  KINETIC("kinetic", "Carbon Kinetic", "Más expresivo: presión más profunda, resortes y gestos que se sienten.",
    durationScale = 1.12f, pressDepthDp = 4f, pressScale = 0.955f, cascades = true, loops = true, damping = 0.62f,
    shake = 1.3f);

  companion object {
    val DEFAULT = FLUID

    /** The stored [key], or [DEFAULT] for anything unknown (a copy from a newer version, a typo). */
    fun of(key: String?): MotionProfile = entries.firstOrNull { it.key == key } ?: DEFAULT
  }
}

/**
 * Where the profile lives (1.78.0): one small preferences file, read once per process the first time a screen asks
 * ([ensureLoaded], from [PingAssistTheme]) and written when Ajustes changes it. [current] is snapshot state, so the
 * Apariencia page redraws with the choice; [InstoMotion] keeps a plain copy for the code that runs outside Compose
 * (the press indication, the panel's activity).
 */
object MotionProfiles {
  private const val FILE = "insto_appearance"
  private const val KEY = "motion_profile"

  private val state = mutableStateOf(MotionProfile.DEFAULT)
  @Volatile private var loaded = false

  /** The profile in use. Reading it from a composable recomposes it when the profile changes. */
  val current: MotionProfile get() = state.value

  fun ensureLoaded(context: Context) {
    if (loaded) return
    loaded = true
    val stored = runCatching {
      context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, null)
    }.getOrNull()
    apply(MotionProfile.of(stored))
  }

  fun set(context: Context, profile: MotionProfile) {
    loaded = true
    apply(profile)
    runCatching {
      context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putString(KEY, profile.key).apply()
    }
  }

  /** The file was written from outside: a restored copy. */
  fun reload(context: Context) {
    loaded = false
    ensureLoaded(context)
  }

  /** For tests: a profile without storage, or back to the default ([reset]). */
  internal fun use(profile: MotionProfile) {
    loaded = true
    apply(profile)
  }

  internal fun reset() {
    loaded = false
    apply(MotionProfile.DEFAULT)
  }

  private fun apply(profile: MotionProfile) {
    state.value = profile
    InstoMotion.profile = profile
  }
}

/**
 * The profile for this composition, read once per screen ([MotionProfiles.ensureLoaded]) and followed afterwards.
 * With Android's animations off it is always [MotionProfile.PURE]'s stillness on top of [rememberReducedMotion].
 */
@Composable
fun rememberMotionProfile(): MotionProfile {
  val context = LocalContext.current
  MotionProfiles.ensureLoaded(context)
  return MotionProfiles.current
}

/**
 * «Calm» (1.78.0): nothing decorative moves. True with Android's animations off or with [MotionProfile.PURE]: sweeps,
 * the sheen and cascades hold still, and a working state is told by its still form. Transitions still play, at the
 * profile's pace.
 */
@Composable
fun rememberCalmMotion(): Boolean = rememberReducedMotion() || !rememberMotionProfile().loops
