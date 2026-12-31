package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.dp
import com.example.phone.nowcast.RainStrip

/** The strip of phases of a rain (1.118.0), the same one of its notification: the taller and the more solid, the heavier; an outline where there is no data. */
@Composable
internal fun RainStripView(strip: RainStrip, modifier: Modifier = Modifier) {
  val ink = MaterialTheme.colorScheme.onSurface
  Column(modifier.fillMaxWidth().testTag("rain_strip").clearAndSetSemantics { contentDescription = strip.spoken }, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Canvas(Modifier.fillMaxWidth().height(24.dp).padding(top = 2.dp)) {
      val gap = size.height * RainStrip.GAP
      for (bar in strip.bars()) {
        val edge = if (bar.outline) gap / 2 else 0f
        val left = bar.left * size.width + edge
        val top = size.height * (1 - bar.height) + edge
        drawRoundRect(ink, Offset(left, top), Size(maxOf(bar.right * size.width - gap - edge - left, 1f), size.height - edge - top), CornerRadius(gap), alpha = bar.alpha,
          style = if (bar.outline) Stroke(gap, pathEffect = PathEffect.dashPathEffect(floatArrayOf(gap * 2, gap * 1.5f))) else Fill)
      }
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
      for (end in listOf(strip.from, strip.until)) Text(end, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}
