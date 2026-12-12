package com.example.ui

import android.os.Build
import android.view.View
import kotlinx.coroutines.delay

/**
 * Plays [haptic] through the view, so the system's touch-feedback setting decides (1.42.0). Two constants (the double
 * tick of success before Android 11) go 90 ms apart, as before.
 */
suspend fun View.playHaptic(haptic: PhaseHaptic) {
  if (!AssistPhases.allowed(haptic, com.example.ui.theme.InstoMotion.profile)) return
  AssistPhases.feedback(haptic, Build.VERSION.SDK_INT).forEachIndexed { index, constant ->
    if (index > 0) delay(90)
    performHapticFeedback(constant)
  }
}

/**
 * [playHaptic] for single touches (toggles, the back gesture's threshold), outside a coroutine. 1.78.0: the motion
 * profile decides the touches that only accompany a movement ([AssistPhases.allowed]).
 */
fun View.playHapticNow(haptic: PhaseHaptic) {
  if (!AssistPhases.allowed(haptic, com.example.ui.theme.InstoMotion.profile)) return
  AssistPhases.feedback(haptic, Build.VERSION.SDK_INT).firstOrNull()?.let(::performHapticFeedback)
}
