package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.unit.dp
import com.example.phone.InfoAnswer.WeatherCondition

/** Decorative pictogram. The original SMN description is already part of the answer's accessibility text. */
@Composable
internal fun WeatherConditionIcon(condition: WeatherCondition, color: Color) {
  val path = remember(condition) {
    val cloud = "M7 19 H23 A4 4 0 0 0 23 11 H21 A6 6 0 0 0 9 12 H7 A3.5 3.5 0 0 0 7 19 Z"
    val outline = when (condition) {
      WeatherCondition.CLEAR ->
        "M21 16 A5 5 0 1 0 11 16 A5 5 0 1 0 21 16 Z M16 4 V7 M16 25 V28 M4 16 H7 M25 16 H28 " +
          "M7.5 7.5 L9.6 9.6 M22.4 22.4 L24.5 24.5 M7.5 24.5 L9.6 22.4 M22.4 9.6 L24.5 7.5"
      WeatherCondition.PARTLY_CLOUDY ->
        "$cloud M7 9 A4 4 0 0 1 13 6 M9 3 L9.5 4 M3 6 L4 7"
      WeatherCondition.CLOUDY -> cloud
      WeatherCondition.RAIN ->
        "$cloud M10 22 L8 26 M17 22 L15 26 M24 22 L22 26"
      WeatherCondition.THUNDERSTORM ->
        "$cloud M17 19 L12 24 H17 L14 29"
      WeatherCondition.WIND ->
        "M4 11 H21 A3 3 0 1 0 18 8 M4 16 H26 A3 3 0 1 1 23 19 M4 22 H15 A3 3 0 1 1 12 25"
      WeatherCondition.FOG ->
        "$cloud M5 23 H27 M8 27 H24"
      WeatherCondition.SNOW ->
        "$cloud M10 24 H10.1 M16 27 H16.1 M22 24 H22.1"
    }
    PathParser().parsePathString(outline).toPath()
  }

  Canvas(Modifier.size(40.dp)) {
    val viewportScale = size.minDimension / 32f
    scale(viewportScale, viewportScale, pivot = Offset.Zero) {
      drawPath(path, color, style = Stroke(width = 1.5f, cap = StrokeCap.Round, join = StrokeJoin.Round))
    }
  }
}
