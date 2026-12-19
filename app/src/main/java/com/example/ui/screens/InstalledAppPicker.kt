package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.components.CarbonTextField
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.TextButton
import com.example.ui.theme.scrollFade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An app the launcher shows: its package and its label. */
internal data class InstalledApp(val packageName: String, val label: String)

/** The launcher's apps (Insto left out), by label; read once off the main thread, empty until then. */
@Composable
internal fun rememberInstalledApps(): List<InstalledApp> {
  val context = LocalContext.current
  var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
  LaunchedEffect(Unit) {
    apps = withContext(Dispatchers.IO) {
      runCatching {
        val pm = context.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
          .map { InstalledApp(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
          .filter { it.packageName != context.packageName }
          .distinctBy { it.packageName }.sortedBy { it.label.lowercase() }
      }.getOrDefault(emptyList())
    }
  }
  return apps
}

/** «Elegí una app», searchable: Captura's excluded apps and Modo banco's banking apps. [hidden] are left out. */
@Composable
internal fun InstalledAppPickerDialog(apps: List<InstalledApp>, hidden: Set<String>, onPick: (InstalledApp) -> Unit, onDismiss: () -> Unit) {
  var query by remember { mutableStateOf("") }
  CarbonDialog(
    onDismissRequest = onDismiss,
    title = { Text(stringResource(R.string.settings_screen_pick_title)) },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        CarbonTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
          label = { Text(stringResource(R.string.settings_screen_pick_search)) })
        val shown = apps.filter { it.packageName !in hidden && (query.isBlank() || it.label.contains(query, ignoreCase = true)) }
        val listState = rememberLazyListState()
        LazyColumn(Modifier.heightIn(max = 360.dp).scrollFade(listState), state = listState) {
          items(shown, key = { it.packageName }) { app ->
            TextButton(onClick = { onPick(app) }, modifier = Modifier.fillMaxWidth()) { Text(app.label, Modifier.fillMaxWidth()) }
          }
        }
      }
    },
    confirmButton = {},
    dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(R.string.overlay_cancel)) } },
  )
}
