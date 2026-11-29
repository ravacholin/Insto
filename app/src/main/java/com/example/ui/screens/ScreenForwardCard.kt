package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.context.ForwardUi
import com.example.context.ScreenForwarder
import com.example.ui.theme.ScanLine

/**
 * «Mandar a Instinct» (Insto mira, fase 5): the preview (destination, the exact text, the thumbnail and «Incluir
 * imagen», with Enviar and Cancelar), the sending line, the result and the errors, with the request kept to retry.
 */
@Composable
internal fun ScreenForwardCard(
  ui: ForwardUi,
  onIncludeImage: (Boolean) -> Unit,
  onSend: () -> Unit,
  onCancel: () -> Unit,
  onRetry: () -> Unit,
  onOpenSettings: () -> Unit,
) {
  if (ui.phase == ForwardUi.Phase.IDLE) return
  val colors = MaterialTheme.colorScheme
  Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceVariant,
    modifier = Modifier.fillMaxWidth().testTag("overlay_screen_forward")) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(stringResource(R.string.screen_forward_preview_title), style = MaterialTheme.typography.labelMedium)
      val draft = ui.draft
      if (draft != null && ui.phase != ForwardUi.Phase.SENT) {
        Text(stringResource(R.string.screen_forward_preview_request, draft.instruction.text), style = MaterialTheme.typography.bodySmall)
        if (draft.zoned) Text(stringResource(R.string.screen_forward_preview_zone), color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall)
        // The exact text that will travel, already neutralized, in its own bounded scroll.
        if (draft.text.text.isNotBlank()) Text(draft.text.text, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.fillMaxWidth().heightIn(max = 180.dp).verticalScroll(rememberScrollState())
            .testTag("overlay_screen_forward_text"))
        else Text(stringResource(R.string.screen_forward_preview_no_text), color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.bodySmall)
        if (draft.neutralized) Text(stringResource(R.string.screen_forward_preview_neutralized), color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("overlay_screen_forward_neutralized"))
        if (draft.truncated) Text(stringResource(R.string.screen_forward_preview_truncated), color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall)
        draft.image?.let { image ->
          Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ScreenThumbnail(image, Modifier.testTag("overlay_screen_forward_thumbnail"))
            Row(verticalAlignment = Alignment.CenterVertically) {
              Checkbox(checked = draft.includeImage, onCheckedChange = onIncludeImage,
                enabled = ui.phase == ForwardUi.Phase.PREVIEW || ui.phase == ForwardUi.Phase.FAILED,
                modifier = Modifier.testTag("overlay_screen_forward_include_image"))
              Text(stringResource(R.string.screen_forward_include_image), style = MaterialTheme.typography.bodySmall)
            }
          }
        }
      }
      when (ui.phase) {
        ForwardUi.Phase.SENDING -> {
          Text(stringResource(R.string.screen_forward_sending), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
          ScanLine(active = true, base = colors.outlineVariant, modifier = Modifier.testTag("overlay_screen_forward_sending"))
        }
        ForwardUi.Phase.SENT -> {
          Text(stringResource(R.string.screen_forward_sent), style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.testTag("overlay_screen_forward_sent"))
          if (ui.imageDropped) Text(stringResource(R.string.screen_forward_image_dropped), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall)
        }
        ForwardUi.Phase.EMPTY -> Text(stringResource(R.string.screen_forward_empty), color = colors.error,
          style = MaterialTheme.typography.bodySmall)
        ForwardUi.Phase.FAILED -> {
          Text(stringResource(failureText(ui.failure)), color = colors.error, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("overlay_screen_forward_error"))
          if (ui.imageDropped) Text(stringResource(R.string.screen_forward_image_dropped), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall)
          Text(stringResource(R.string.screen_forward_kept), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
        }
        else -> Unit
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        when (ui.phase) {
          ForwardUi.Phase.PREVIEW -> {
            Button(onClick = onSend, modifier = Modifier.testTag("overlay_screen_forward_send")) { Text(stringResource(R.string.screen_forward_send)) }
            OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("overlay_screen_forward_cancel")) { Text(stringResource(R.string.screen_forward_cancel)) }
          }
          ForwardUi.Phase.FAILED -> {
            if (ui.failure == ScreenForwarder.Failure.NOT_CONFIGURED || ui.failure == ScreenForwarder.Failure.TOKEN ||
              ui.failure == ScreenForwarder.Failure.LOGIN)
              TextButton(onClick = onOpenSettings, modifier = Modifier.testTag("overlay_screen_forward_settings")) {
                Text(stringResource(R.string.screen_forward_open_settings))
              }
            Button(onClick = onRetry, modifier = Modifier.testTag("overlay_screen_forward_retry")) { Text(stringResource(R.string.screen_forward_retry)) }
            OutlinedButton(onClick = onCancel, modifier = Modifier.testTag("overlay_screen_forward_cancel")) { Text(stringResource(R.string.screen_forward_cancel)) }
          }
          ForwardUi.Phase.SENT, ForwardUi.Phase.EMPTY ->
            TextButton(onClick = onCancel, modifier = Modifier.testTag("overlay_screen_forward_close")) { Text(stringResource(R.string.screen_answer_close)) }
          else -> Unit
        }
      }
    }
  }
}

private fun failureText(failure: ScreenForwarder.Failure?): Int = when (failure) {
  ScreenForwarder.Failure.NOT_CONFIGURED -> R.string.screen_forward_error_not_configured
  ScreenForwarder.Failure.TOKEN -> R.string.screen_forward_error_token
  ScreenForwarder.Failure.TOO_LARGE -> R.string.screen_forward_error_too_large
  ScreenForwarder.Failure.TIMEOUT -> R.string.screen_forward_error_timeout
  ScreenForwarder.Failure.LOGIN -> R.string.screen_forward_error_login
  ScreenForwarder.Failure.INVALID -> R.string.screen_forward_error_invalid
  ScreenForwarder.Failure.NETWORK, null -> R.string.screen_forward_error_network
}
