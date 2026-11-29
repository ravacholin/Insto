package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.FloatingMode
import com.example.ui.HandsUi

/**
 * While the marks are on screen the panel is only this bar, at the bottom, so it hides as little as possible: the
 * message, the step waiting for confirmation (with the exact text it would write), the microphone and «Parar».
 */
@Composable
fun ScreenHandsBar(
  hands: HandsUi,
  mode: FloatingMode,
  onMicrophone: () -> Unit,
  onStop: () -> Unit,
  onConfirm: (Boolean) -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val listening = mode == FloatingMode.LISTENING || mode == FloatingMode.RECORDING
  Surface(
    modifier = Modifier.navigationBarsPadding().padding(8.dp).widthIn(max = 560.dp).fillMaxWidth().testTag("hands_bar"),
    shape = MaterialTheme.shapes.large,
    color = colors.surface,
    contentColor = colors.onSurface,
    border = BorderStroke(1.dp, colors.outline),
  ) {
    Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
      hands.pending?.let { pending ->
        Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("hands_pending")) {
          Text(pending.description, style = MaterialTheme.typography.titleSmall,
            color = if (pending.high) colors.error else colors.onSurface)
          pending.text?.let { text ->
            Text(stringResource(R.string.hands_will_type), style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
            // Exactly what will be written, nothing reworded.
            Text(text, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodyMedium,
              modifier = Modifier.heightIn(max = 96.dp).testTag("hands_pending_text"))
          }
          pending.reason?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
        }
      }
      hands.message?.let {
        Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 3,
          overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("hands_message"))
      }
      Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilledIconButton(onClick = onMicrophone, enabled = !listening && mode != FloatingMode.SENDING,
          modifier = Modifier.size(48.dp).testTag("hands_mic")) {
          if (mode == FloatingMode.SENDING) CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
          else Icon(Icons.Filled.Mic, contentDescription = stringResource(R.string.hands_mic))
        }
        if (hands.pending != null) {
          Button(onClick = { onConfirm(true) }, modifier = Modifier.testTag("hands_confirm"),
            colors = if (hands.pending.high) ButtonDefaults.buttonColors(containerColor = colors.error, contentColor = colors.onError)
              else ButtonDefaults.buttonColors()) { Text(stringResource(R.string.hands_confirm)) }
          OutlinedButton(onClick = { onConfirm(false) }, modifier = Modifier.testTag("hands_cancel")) {
            Text(stringResource(R.string.overlay_cancel))
          }
        } else {
          Text(
            when {
              listening -> stringResource(R.string.hands_listening)
              hands.planStep > 0 -> stringResource(R.string.hands_plan_step, hands.planStep)
              hands.marks > 0 -> stringResource(R.string.hands_marks_count, hands.marks)
              else -> ""
            },
            style = MaterialTheme.typography.labelMedium, modifier = Modifier.weight(1f))
        }
        if (hands.working && hands.pending == null) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        OutlinedButton(onClick = onStop, modifier = Modifier.testTag("hands_stop")) { Text(stringResource(R.string.hands_stop)) }
      }
    }
  }
}
