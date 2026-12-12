package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.speech.DictationController
import com.example.ui.theme.carbonPlate

/**
 * Dictado on the panel (the pill and Insto Main): what has been transcribed so far while the person speaks, and once
 * the pencil is touched again the whole text, selectable and with «Copiar».
 */
@Composable
internal fun DictationCard(
  state: DictationController.State,
  onFinish: () -> Unit,
  onClose: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  val context = LocalContext.current
  val done = state.phase == DictationController.Phase.DONE
  val scroll = rememberScrollState()
  // The newest words stay in sight while the text grows.
  LaunchedEffect(state.text) { if (!done) scroll.animateScrollTo(scroll.maxValue) }
  Column(
    modifier.fillMaxWidth().carbonPlate(RoundedCornerShape(16.dp)).padding(16.dp).testTag("overlay_dictation_card"),
    verticalArrangement = Arrangement.spacedBy(8.dp),
  ) {
    Row(verticalAlignment = Alignment.CenterVertically) {
      Icon(Icons.Filled.Edit, null, tint = if (state.active) colors.primary else colors.onSurfaceVariant,
        modifier = Modifier.size(16.dp))
      Spacer(Modifier.size(8.dp))
      Text(stringResource(R.string.dictation_title), style = MaterialTheme.typography.labelLarge, color = colors.onSurface)
      Spacer(Modifier.size(8.dp))
      Text(
        stringResource(when (state.phase) {
          DictationController.Phase.LISTENING ->
            if (state.hearing) R.string.dictation_hearing else R.string.dictation_listening
          DictationController.Phase.FINISHING -> R.string.dictation_finishing
          else -> R.string.dictation_done
        }),
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }.testTag("overlay_dictation_status"),
      )
    }
    SelectionContainer {
      Text(
        state.text.ifBlank {
          stringResource(if (done) R.string.dictation_empty_done else R.string.dictation_empty_listening)
        },
        style = MaterialTheme.typography.bodyLarge,
        color = if (state.text.isBlank()) colors.onSurfaceVariant else colors.onSurface,
        modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(scroll).testTag("overlay_dictation_text"),
      )
    }
    if (state.pending > 0 && !done) {
      Text(pluralStringResource(R.plurals.dictation_pending, state.pending, state.pending),
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
    }
    if (state.failed > 0) {
      Text(pluralStringResource(R.plurals.dictation_failed, state.failed, state.failed) +
        (state.error?.let { " $it" } ?: ""), style = MaterialTheme.typography.bodySmall, color = colors.error)
    } else state.error?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.error) }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End, verticalAlignment = Alignment.CenterVertically) {
      when (state.phase) {
        DictationController.Phase.LISTENING -> {
          TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_discard")) {
            Text(stringResource(R.string.dictation_discard), color = colors.onSurfaceVariant)
          }
          TextButton(onClick = onFinish, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_finish")) {
            Text(stringResource(R.string.dictation_finish))
          }
        }
        DictationController.Phase.FINISHING -> Unit
        else -> {
          TextButton(onClick = onClose, modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_close")) {
            Text(stringResource(R.string.dictation_close), color = colors.onSurfaceVariant)
          }
          val clipLabel = stringResource(R.string.dictation_title)
          val copied = stringResource(R.string.dictation_copied)
          TextButton(
            onClick = {
              context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText(clipLabel, state.text))
              Toast.makeText(context, copied, Toast.LENGTH_SHORT).show()
            },
            enabled = state.text.isNotBlank(),
            modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_dictation_copy"),
          ) {
            Icon(Icons.Filled.ContentCopy, null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.size(8.dp))
            Text(stringResource(R.string.dictation_copy))
          }
        }
      }
    }
  }
}
