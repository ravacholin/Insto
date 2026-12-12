package com.example.ui.theme

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.dp

/**
 * Oscuro, monocromo y plano: el blanco es el acento, los grises ordenan la jerarquía y el
 * contorno de 1 dp reemplaza a la sombra.
 */
private val InstoColorScheme =
  darkColorScheme(
    primary = Paper,
    onPrimary = Ink,
    primaryContainer = Iron,
    onPrimaryContainer = Paper,
    inversePrimary = Ink,
    secondary = Fog,
    onSecondary = Ink,
    secondaryContainer = Graphite,
    onSecondaryContainer = Paper,
    tertiary = Bone,
    onTertiary = Ink,
    tertiaryContainer = Graphite,
    onTertiaryContainer = Paper,
    background = Ink,
    onBackground = Paper,
    surface = Carbon,
    onSurface = Paper,
    surfaceVariant = Graphite,
    onSurfaceVariant = Ash,
    surfaceTint = Ink,
    inverseSurface = Paper,
    inverseOnSurface = Ink,
    surfaceBright = Iron,
    surfaceDim = Ink,
    surfaceContainerLowest = Ink,
    surfaceContainerLow = Carbon,
    surfaceContainer = Graphite,
    surfaceContainerHigh = Iron,
    surfaceContainerHighest = Steel,
    outline = Slate,
    outlineVariant = Steel,
    scrim = Ink,
    error = Signal,
    onError = Paper,
    errorContainer = SignalContainer,
    onErrorContainer = Signal,
  )

/**
 * Esquinas casi rectas: lo justo para que el borde no se vea dentado. 1.77.0 (Insto Carbon): lo que flota sobre la
 * app (diálogos, hojas) toma las esquinas de la pill.
 */
val AppShapes =
  Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(2.dp),
    large = RoundedCornerShape(2.dp),
    extraLarge = RoundedCornerShape(28.dp),
  )

/** El toque de la casa (1.42.0): uno solo, compartido, para que nada lo vuelva a crear en cada recomposición. */
internal val InstoTouch = InstoIndication()

/**
 * Un `MaterialTheme` anidado (el del panel, por su tipografía) vuelve a proveer el ripple de Material como
 * `LocalIndication`: esto devuelve el toque de la casa adentro.
 */
@Composable
fun WithInstoTouch(content: @Composable () -> Unit) =
  CompositionLocalProvider(LocalIndication provides InstoTouch, content = content)

/**
 * La app es siempre oscura. [darkTheme] queda por compatibilidad con quien lo pase, pero no
 * cambia la paleta.
 *
 * 1.42.0: sin ripple de Material en ningún lado. Todo `clickable` toma [InstoIndication] por `LocalIndication`, y los
 * controles de Material lo toman por los envoltorios de `InstoControls.kt`.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Suppress("UNUSED_PARAMETER")
@Composable
fun PingAssistTheme(
  darkTheme: Boolean = true,
  content: @Composable () -> Unit,
) {
  // 1.78.0: the motion profile is read once per process, before the first animation of any window is set up.
  val context = androidx.compose.ui.platform.LocalContext.current
  androidx.compose.runtime.remember(context) { MotionProfiles.ensureLoaded(context) }
  MaterialTheme(
    colorScheme = InstoColorScheme,
    typography = AppTypography,
    shapes = AppShapes,
  ) {
    CompositionLocalProvider(
      LocalIndication provides InstoTouch,
      LocalRippleConfiguration provides null,
      content = content,
    )
  }
}
