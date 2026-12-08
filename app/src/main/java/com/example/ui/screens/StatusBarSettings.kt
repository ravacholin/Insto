package com.example.ui.screens

import android.Manifest
import android.content.Intent
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.phone.LiveUpdateSettings
import com.example.phone.LiveUpdates
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Text

/**
 * Ajustes › Activación › En la barra de estado (1.52.0): the Live Updates of Android 16. One switch for all, one for the
 * stopwatch (a forgotten one could stay days in the bar), and what Android is missing to show them.
 */
@Composable
internal fun StatusBarSettingsSection() {
  val context = LocalContext.current
  val settings = remember { LiveUpdateSettings(context) }
  var revision by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) { revision++; onPauseOrDispose { } }
  val current = remember(revision) { settings.read() }
  val available = Build.VERSION.SDK_INT >= 36
  val canNotify = remember(revision) { LiveUpdates.canNotify(context) }
  val canPromote = remember(revision) { LiveUpdates.canPromote(context) }
  val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    revision++
    LiveUpdates.refresh(context)
  }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("status_bar_settings")) {
    SettingsDescription(
      if (available) "Lo temporal que dejás corriendo se ve sin abrir Insto: un chip en la barra de estado, en la pantalla " +
        "de bloqueo y en la pantalla siempre encendida. Temporizadores, cronómetro, modos y escenas con fin; nada más."
      else "Necesita Android 16. En esta versión, lo que dejás corriendo se ve en la franja «Ahora».")
    SettingsSwitch("Mostrar en la barra de estado", current.enabled, { on ->
      settings.setEnabled(on); revision++
    }, "Una sola notificación a la vez: lo que termina primero.", enabled = available)
    SettingsSwitch("Cronómetro", current.stopwatch, { on ->
      settings.setStopwatch(on); revision++
    }, "Un cronómetro olvidado puede quedar días en la barra.", enabled = available && current.enabled)
    if (available && !canNotify) {
      SettingsDescription("Permití las notificaciones de Insto para mostrar lo que está en curso.")
      OutlinedButton(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) { Text("Permitir notificaciones") }
    } else if (available && !canPromote) {
      SettingsDescription("Android tiene desactivadas las actualizaciones en vivo de Insto.")
      OutlinedButton(onClick = {
        if (Build.VERSION.SDK_INT >= 36) runCatching {
          context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
      }) { Text("Abrir ajustes de Android") }
    }
  }
}
