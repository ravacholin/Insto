package com.example.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import com.example.ui.theme.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.assist.ScreenshotSettings
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSwitch

@Composable
internal fun ScreenshotSettingsSection() {
  val context = LocalContext.current
  val settings = remember { ScreenshotSettings(context) }
  var enabled by remember { mutableStateOf(settings.enabled()) }
  var chatGptAutoSend by remember { mutableStateOf(settings.chatGptAutoSend()) }
  var excluded by remember { mutableStateOf(settings.excludedPackages()) }
  val apps = rememberInstalledApps()
  var picking by remember { mutableStateOf(false) }
  fun label(pkg: String) = apps.firstOrNull { it.packageName == pkg }?.label ?: pkg

  SettingsSwitch(stringResource(R.string.settings_screen_switch), enabled, {
    enabled = it
    settings.setEnabled(it)
  }, stringResource(R.string.settings_screen_switch_description))
  SettingsSwitch(stringResource(R.string.settings_screen_chatgpt_auto), chatGptAutoSend, {
    chatGptAutoSend = it
    settings.setChatGptAutoSend(it)
  }, stringResource(R.string.settings_screen_chatgpt_auto_description))
  HorizontalDivider()
  Text(stringResource(R.string.settings_screen_excluded), style = MaterialTheme.typography.titleMedium)
  if (excluded.isEmpty()) SettingsDescription(stringResource(R.string.settings_screen_excluded_empty))
  excluded.sortedBy { label(it).lowercase() }.forEach { pkg ->
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(label(pkg), Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      TextButton(onClick = {
        excluded = excluded - pkg
        settings.setExcludedPackages(excluded)
      }) { Text(stringResource(R.string.overlay_remove)) }
    }
  }
  OutlinedButton(onClick = { picking = true }, modifier = Modifier.testTag("screen_excluded_add")) {
    Text(stringResource(R.string.settings_screen_excluded_add))
  }

  if (picking) InstalledAppPickerDialog(apps, excluded, onPick = { app ->
    excluded = excluded + app.packageName
    settings.setExcludedPackages(excluded)
    picking = false
  }, onDismiss = { picking = false })
}
