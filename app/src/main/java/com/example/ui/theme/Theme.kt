package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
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

/** Esquinas casi rectas: lo justo para que el borde no se vea dentado. */
val AppShapes =
  Shapes(
    extraSmall = RoundedCornerShape(0.dp),
    small = RoundedCornerShape(0.dp),
    medium = RoundedCornerShape(2.dp),
    large = RoundedCornerShape(2.dp),
    extraLarge = RoundedCornerShape(4.dp),
  )

/**
 * La app es siempre oscura. [darkTheme] queda por compatibilidad con quien lo pase, pero no
 * cambia la paleta.
 */
@Suppress("UNUSED_PARAMETER")
@Composable
fun PingAssistTheme(
  darkTheme: Boolean = true,
  content: @Composable () -> Unit,
) {
  MaterialTheme(
    colorScheme = InstoColorScheme,
    typography = AppTypography,
    shapes = AppShapes,
    content = content,
  )
}
