package com.example.ui.screens

import androidx.compose.ui.draw.clip
import com.example.ui.theme.carbonPlate
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.phone.DoorbellMutedNotice
import com.example.phone.InstinctDoorbell
import com.example.phone.InstinctDoorbellText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Latido del timbre»: shown only while the doorbell is «mudo», on the home and as a row of the health center. Two
 * one-tap fixes: the battery page of the distributor and registering again. It goes away by itself when a ring
 * arrives (re-read each time the screen comes back). Monochrome: a warning, not an error, so no Signal red.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DoorbellMutedCard(modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var revision by remember { mutableIntStateOf(0) }
  var muted by remember { mutableStateOf(false) }
  var note by remember { mutableStateOf<String?>(null) }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { revision++ }
  LaunchedEffect(revision) {
    muted = withContext(Dispatchers.IO) { runCatching { InstinctDoorbell.muted(context) }.getOrDefault(false) }
  }
  if (!muted) return
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = com.example.ui.theme.InstoCarbon.card,
    color = androidx.compose.ui.graphics.Color.Transparent,
    contentColor = colors.onSurface,
    border = null,
    modifier = modifier.fillMaxWidth().clip(com.example.ui.theme.InstoCarbon.card).carbonPlate(com.example.ui.theme.InstoCarbon.card, interactive = true).testTag("doorbell_muted"),
  ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(InstinctDoorbellText.MUTED_TITLE, style = MaterialTheme.typography.titleMedium)
      Text(InstinctDoorbellText.MUTED_BODY, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
          runCatching { context.startActivity(DoorbellMutedNotice.batteryIntent(context)) }
            .onFailure { note = "Android no pudo abrir los ajustes." }
        }) { Text(InstinctDoorbellText.MUTED_BATTERY) }
        TextButton(onClick = {
          scope.launch {
            withContext(Dispatchers.IO) { runCatching { InstinctDoorbell.reconnect(context) } }
            note = InstinctDoorbellText.MUTED_RECONNECTING
          }
        }) { Text(InstinctDoorbellText.MUTED_RECONNECT) }
      }
      note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
    }
  }
}
