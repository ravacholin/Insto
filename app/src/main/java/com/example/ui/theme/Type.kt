package com.example.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import com.example.R

val PlusJakartaSans =
  FontFamily(
    // Un archivo estático por peso: con un único TTF, Android sintetizaba la negrita y
    // SemiBold/Bold quedaban casi iguales.
    Font(R.font.plus_jakarta_sans_regular, FontWeight.Normal),
    Font(R.font.plus_jakarta_sans_medium, FontWeight.Medium),
    Font(R.font.plus_jakarta_sans_semibold, FontWeight.SemiBold),
    Font(R.font.plus_jakarta_sans_bold, FontWeight.Bold),
  )

val JetBrainsMono =
  FontFamily(
    Font(R.font.jetbrains_mono, FontWeight.Normal),
    Font(R.font.jetbrains_mono, FontWeight.Medium),
    Font(R.font.jetbrains_mono, FontWeight.Bold),
  )

/**
 * Grotesca apretada para los títulos, regular para leer y monoespaciada con aire para las
 * etiquetas: la jerarquía sale del peso y del tamaño, no del color.
 */
val AppTypography =
  Typography(
    displayLarge = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Bold,
      fontSize = 56.sp, lineHeight = 58.sp, letterSpacing = (-2).sp),
    displayMedium = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Bold,
      fontSize = 44.sp, lineHeight = 46.sp, letterSpacing = (-1.5).sp),
    displaySmall = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Bold,
      fontSize = 34.sp, lineHeight = 36.sp, letterSpacing = (-1).sp),
    headlineLarge = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Bold,
      fontSize = 32.sp, lineHeight = 34.sp, letterSpacing = (-1).sp),
    headlineMedium = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Bold,
      fontSize = 28.sp, lineHeight = 30.sp, letterSpacing = (-0.8).sp),
    headlineSmall = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Bold,
      fontSize = 24.sp, lineHeight = 28.sp, letterSpacing = (-0.5).sp),
    titleLarge = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.SemiBold,
      fontSize = 20.sp, lineHeight = 24.sp, letterSpacing = (-0.3).sp),
    titleMedium = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.SemiBold,
      fontSize = 16.sp, lineHeight = 22.sp, letterSpacing = (-0.1).sp),
    titleSmall = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.SemiBold,
      fontSize = 14.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Normal,
      fontSize = 16.sp, lineHeight = 24.sp),
    bodyMedium = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Normal,
      fontSize = 14.sp, lineHeight = 20.sp),
    bodySmall = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.Normal,
      fontSize = 12.sp, lineHeight = 17.sp),
    labelLarge = TextStyle(fontFamily = PlusJakartaSans, fontWeight = FontWeight.SemiBold,
      fontSize = 14.sp, lineHeight = 20.sp, letterSpacing = 0.2.sp),
    labelMedium = TextStyle(fontFamily = JetBrainsMono, fontWeight = FontWeight.Medium,
      fontSize = 12.sp, lineHeight = 16.sp, letterSpacing = 0.6.sp),
    labelSmall = TextStyle(fontFamily = JetBrainsMono, fontWeight = FontWeight.Normal,
      fontSize = 11.sp, lineHeight = 14.sp, letterSpacing = 1.2.sp),
  )

/**
 * The floating panel is read at arm's length, often in the car or over another app: no text there goes below 13 sp.
 * Every small and medium style grows by about two points and the monospaced labels lose part of their tracking,
 * which made them wide without making them legible. Titles and display sizes stay as they are.
 */
fun overlayTypography(base: Typography): Typography = base.copy(
  titleMedium = base.titleMedium.copy(fontSize = 18.sp, lineHeight = 24.sp),
  titleSmall = base.titleSmall.copy(fontSize = 16.sp, lineHeight = 22.sp),
  bodyLarge = base.bodyLarge.copy(fontSize = 17.sp, lineHeight = 25.sp),
  bodyMedium = base.bodyMedium.copy(fontSize = 16.sp, lineHeight = 23.sp),
  bodySmall = base.bodySmall.copy(fontSize = 15.sp, lineHeight = 21.sp),
  labelLarge = base.labelLarge.copy(fontSize = 16.sp, lineHeight = 22.sp),
  labelMedium = base.labelMedium.copy(fontSize = 14.sp, lineHeight = 19.sp, letterSpacing = 0.3.sp),
  labelSmall = base.labelSmall.copy(fontSize = 13.sp, lineHeight = 17.sp, letterSpacing = 0.4.sp),
)
