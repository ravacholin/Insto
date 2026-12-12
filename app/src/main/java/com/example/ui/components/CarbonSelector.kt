package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.ui.PhaseHaptic
import com.example.ui.playHapticNow
import com.example.ui.theme.Ash
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.Ink
import com.example.ui.theme.Paper
import com.example.ui.theme.carbonWell
import com.example.ui.theme.rememberReducedMotion

/**
 * Carbon's segmented selector (1.78.0): the options side by side in a well ([carbonWell]), and one raised indicator
 * ([InstoCarbon.raised], its top light and contact line) that slides to the chosen one on the profile's spring
 * ([InstoMotion.settle]), interruptible: a second choice mid-way redirects it from where it is. The choice is made at
 * once; the indicator only follows. A selector's tick per change ([PhaseHaptic.SEGMENT], from Carbon Fluid). Each
 * option is a radio button for TalkBack, inside one selectable group; 48 dp to touch, two lines when the type is large.
 */
@Composable
fun <T> CarbonSegmented(
  options: List<T>,
  selected: T,
  onSelect: (T) -> Unit,
  label: (T) -> String,
  modifier: Modifier = Modifier,
  tag: (T) -> String? = { null },
) {
  val index = options.indexOf(selected).coerceAtLeast(0)
  val reduced = rememberReducedMotion()
  val position = remember { Animatable(index.toFloat()) }
  LaunchedEffect(index, reduced) {
    if (reduced) position.snapTo(index.toFloat())
    else position.animateTo(index.toFloat(), InstoMotion.settle(stiffness = 700f))
  }
  val view = LocalView.current
  val shape = InstoCarbon.field
  Row(
    modifier.fillMaxWidth().carbonWell(shape)
      .drawBehind {
        if (options.isEmpty()) return@drawBehind
        val inset = 4.dp.toPx()
        val width = (size.width - inset * 2) / options.size
        val left = inset + width * position.value
        val top = inset
        val height = size.height - inset * 2
        val radius = CornerRadius(InstoCarbon.CHOICE_RADIUS.dp.toPx())
        drawRoundRect(InstoCarbon.raised, Offset(left, top), Size(width, height), radius)
        // The light from above on its upper edge and its contact line at the foot: it is what the finger moved.
        val r = radius.x
        drawLine(Brush.horizontalGradient(0f to Color.Transparent, 0.5f to Paper.copy(alpha = InstoCarbon.LIGHT_INTERACTIVE),
          1f to Color.Transparent, startX = left + r, endX = left + width - r),
          Offset(left + r, top + 0.5f), Offset(left + width - r, top + 0.5f), strokeWidth = 1f)
        drawLine(Ink.copy(alpha = InstoCarbon.CONTACT_ALPHA), Offset(left + r, top + height - 0.5f),
          Offset(left + width - r, top + height - 0.5f), strokeWidth = 1f)
      }
      .padding(4.dp)
      .selectableGroup(),
    horizontalArrangement = Arrangement.spacedBy(0.dp),
  ) {
    options.forEachIndexed { i, option ->
      val chosen = i == index
      Box(
        Modifier.weight(1f).heightIn(min = 48.dp)
          .selectable(chosen, role = Role.RadioButton) {
            if (!chosen) {
              view.playHapticNow(PhaseHaptic.SEGMENT)
              onSelect(option)
            }
          }
          .then(tag(option)?.let { Modifier.testTag(it) } ?: Modifier)
          .padding(horizontal = 8.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center,
      ) {
        Text(label(option), style = MaterialTheme.typography.labelLarge, color = if (chosen) Paper else Ash,
          textAlign = TextAlign.Center, maxLines = 2)
      }
    }
  }
}
