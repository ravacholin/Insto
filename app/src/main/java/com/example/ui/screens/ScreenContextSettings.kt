package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.example.context.ScreenContextSettings
import com.example.context.HandsMode
import com.example.context.ScreenImageMode
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSwitch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class InstalledApp(val packageName: String, val label: String)

/**
 * «Insto mira»: the switch, the apps Insto never reads and, for answers about the screen, the Groq consent (revocable),
 * «Preguntar antes de enviar la pantalla», «Leer respuestas en voz alta» and, for images, «Mandar imagen» and its own
 * revocable consent. The screen itself is never stored.
 */
@Composable
internal fun ScreenContextSettingsSection() {
  val context = LocalContext.current
  val settings = remember { ScreenContextSettings(context) }
  var enabled by remember { mutableStateOf(settings.enabled()) }
  var excluded by remember { mutableStateOf(settings.excludedPackages()) }
  var consent by remember { mutableStateOf(settings.groqConsent()) }
  var askBefore by remember { mutableStateOf(settings.askBeforeSending()) }
  var readAloud by remember { mutableStateOf(settings.readAloud()) }
  var imageConsent by remember { mutableStateOf(settings.imageConsent()) }
  var imageMode by remember { mutableStateOf(settings.imageMode()) }
  var handsEnabled by remember { mutableStateOf(settings.handsEnabled()) }
  var handsMode by remember { mutableStateOf(settings.handsMode()) }
  var explainHands by remember { mutableStateOf(false) }
  var forwardSkipPreview by remember { mutableStateOf(settings.forwardSkipPreview()) }
  var forwardWake by remember { mutableStateOf(settings.forwardWake()) }
  var apps by remember { mutableStateOf<List<InstalledApp>>(emptyList()) }
  var picking by remember { mutableStateOf(false) }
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
  fun label(pkg: String) = apps.firstOrNull { it.packageName == pkg }?.label ?: pkg

  SettingsSwitch(stringResource(R.string.settings_screen_switch), enabled, {
    enabled = it
    settings.setEnabled(it)
  }, stringResource(R.string.settings_screen_switch_description))
  SettingsDescription(stringResource(R.string.settings_screen_system_hint))
  OutlinedButton(onClick = { runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_VOICE_INPUT_SETTINGS)) } },
    modifier = Modifier.testTag("screen_open_assistant_settings")) {
    Text(stringResource(R.string.settings_screen_open_assistant))
  }
  HorizontalDivider()
  Text(stringResource(R.string.settings_screen_answers), style = MaterialTheme.typography.titleMedium)
  SettingsDescription(stringResource(if (consent) R.string.settings_screen_consent_on else R.string.settings_screen_consent_off))
  if (consent) OutlinedButton(onClick = {
    consent = false
    settings.setGroqConsent(false)
  }, modifier = Modifier.testTag("screen_revoke_consent")) { Text(stringResource(R.string.settings_screen_consent_revoke)) }
  SettingsSwitch(stringResource(R.string.settings_screen_ask_before), askBefore, {
    askBefore = it
    settings.setAskBeforeSending(it)
  }, stringResource(R.string.settings_screen_ask_before_description))
  SettingsSwitch(stringResource(R.string.settings_screen_read_aloud), readAloud, {
    readAloud = it
    settings.setReadAloud(it)
  }, stringResource(R.string.settings_screen_read_aloud_description))
  HorizontalDivider()
  Text(stringResource(R.string.settings_screen_images), style = MaterialTheme.typography.titleMedium)
  Text(stringResource(R.string.settings_screen_image_mode), style = MaterialTheme.typography.bodyLarge)
  val modeLabels = mapOf(
    ScreenImageMode.NEVER to stringResource(R.string.settings_screen_image_never),
    ScreenImageMode.WHEN_NEEDED to stringResource(R.string.settings_screen_image_when_needed),
    ScreenImageMode.ALWAYS to stringResource(R.string.settings_screen_image_always),
  )
  SettingsChoices(ScreenImageMode.entries, imageMode, {
    imageMode = it
    settings.setImageMode(it)
  }, label = { modeLabels.getValue(it) }, itemModifier = { Modifier.testTag("screen_image_mode_${it.name.lowercase()}") })
  SettingsDescription(stringResource(R.string.settings_screen_image_mode_description))
  SettingsDescription(stringResource(if (imageConsent) R.string.settings_screen_image_consent_on else R.string.settings_screen_image_consent_off))
  if (imageConsent) OutlinedButton(onClick = {
    imageConsent = false
    settings.setImageConsent(false)
  }, modifier = Modifier.testTag("screen_revoke_image_consent")) { Text(stringResource(R.string.settings_screen_image_consent_revoke)) }
  HorizontalDivider()
  Text(stringResource(R.string.settings_screen_hands), style = MaterialTheme.typography.titleMedium)
  SettingsSwitch(stringResource(R.string.settings_screen_hands_switch), handsEnabled, { on ->
    if (on && !settings.handsExplained()) explainHands = true
    else { handsEnabled = on; settings.setHandsEnabled(on) }
  }, stringResource(R.string.settings_screen_hands_switch_description))
  if (handsEnabled) {
    Text(stringResource(R.string.settings_screen_hands_mode), style = MaterialTheme.typography.bodyLarge)
    val handsLabels = mapOf(
      HandsMode.CONFIRM_EACH to stringResource(R.string.settings_screen_hands_confirm_each),
      HandsMode.CONTINUE_LOW_RISK to stringResource(R.string.settings_screen_hands_continue),
    )
    SettingsChoices(HandsMode.entries, handsMode, {
      handsMode = it
      settings.setHandsMode(it)
    }, label = { handsLabels.getValue(it) }, itemModifier = { Modifier.testTag("screen_hands_mode_${it.name.lowercase()}") })
    SettingsDescription(stringResource(R.string.settings_screen_hands_mode_description))
  }
  if (explainHands) AlertDialog(
    onDismissRequest = { explainHands = false },
    title = { Text(stringResource(R.string.settings_screen_hands_dialog_title)) },
    text = { Text(stringResource(R.string.settings_screen_hands_dialog_text)) },
    confirmButton = {
      TextButton(onClick = {
        explainHands = false
        settings.setHandsExplained(true)
        settings.setHandsEnabled(true)
        handsEnabled = true
      }, modifier = Modifier.testTag("screen_hands_accept")) { Text(stringResource(R.string.settings_screen_hands_dialog_accept)) }
    },
    dismissButton = { TextButton(onClick = { explainHands = false }) { Text(stringResource(R.string.overlay_cancel)) } },
  )
  HorizontalDivider()
  Text(stringResource(R.string.settings_screen_forward), style = MaterialTheme.typography.titleMedium)
  SettingsDescription(stringResource(R.string.settings_screen_forward_description))
  SettingsSwitch(stringResource(R.string.settings_screen_forward_skip_preview), forwardSkipPreview, {
    forwardSkipPreview = it
    settings.setForwardSkipPreview(it)
  }, stringResource(R.string.settings_screen_forward_skip_preview_description))
  SettingsSwitch(stringResource(R.string.settings_screen_forward_wake), forwardWake, {
    forwardWake = it
    settings.setForwardWake(it)
  }, stringResource(R.string.settings_screen_forward_wake_description))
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

  if (picking) {
    var query by remember { mutableStateOf("") }
    AlertDialog(
      onDismissRequest = { picking = false },
      title = { Text(stringResource(R.string.settings_screen_pick_title)) },
      text = {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedTextField(query, { query = it }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            label = { Text(stringResource(R.string.settings_screen_pick_search)) })
          val shown = apps.filter { it.packageName !in excluded && (query.isBlank() || it.label.contains(query, ignoreCase = true)) }
          LazyColumn(Modifier.heightIn(max = 360.dp)) {
            items(shown, key = { it.packageName }) { app ->
              TextButton(onClick = {
                excluded = excluded + app.packageName
                settings.setExcludedPackages(excluded)
                picking = false
              }, modifier = Modifier.fillMaxWidth()) { Text(app.label, Modifier.fillMaxWidth()) }
            }
          }
        }
      },
      confirmButton = {},
      dismissButton = { TextButton(onClick = { picking = false }) { Text(stringResource(R.string.overlay_cancel)) } },
    )
  }
}
