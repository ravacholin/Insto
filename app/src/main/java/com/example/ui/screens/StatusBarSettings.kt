package com.example.ui.screens

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Text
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
import com.example.phone.LiveUpdatePlan.Status
import com.example.phone.LiveUpdateSettings
import com.example.phone.LiveUpdates
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.OutlinedButton
@Composable
internal fun StatusBarSettingsSection() {
  val context = LocalContext.current
  val settings = remember { LiveUpdateSettings(context) }
  var revision by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) { revision++; onPauseOrDispose { } }
  val current = remember(revision) { settings.read() }
  val status = remember(revision) { LiveUpdates.status(context, current.enabled) }
  val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    revision++
    LiveUpdates.refresh(context)
  }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("status_bar_settings")) {
    SettingsSwitch("Mostrar notificaciones en curso", current.enabled, { on ->
      settings.setEnabled(on); revision++
    }, "El temporizador que vence primero aparece con su cuenta y sus controles.")
    SettingsSwitch("Cronómetro", current.stopwatch, { on ->
      settings.setStopwatch(on); revision++
    }, "Mostrar el cronómetro en su propia notificación, con «Pausar», «Seguir» y «Poner en cero».", enabled = current.enabled)
    when (status) {
      Status.APP_BLOCKED -> {
        SettingsDescription("Android bloqueó las notificaciones de Insto. Habilitalas para ver el temporizador fuera de la app.")
        if (LiveUpdates.needsNotificationPermission(context)) {
          OutlinedButton(onClick = { notifications.launch(Manifest.permission.POST_NOTIFICATIONS) }) {
            Text("Permitir notificaciones")
          }
        }
        OutlinedButton(onClick = { LiveUpdates.openNotificationSettings(context) }) { Text("Abrir ajustes de Android") }
      }
      Status.CHANNEL_BLOCKED -> {
        SettingsDescription("Habilitá la categoría «Insto · en curso» para volver a ver la cuenta y los botones.")
        OutlinedButton(onClick = { LiveUpdates.openNotificationSettings(context, channel = true) }) {
          Text("Abrir ajustes de la categoría")
        }
      }
      Status.STANDARD -> {
        SettingsDescription("La cuenta y los controles se muestran en el panel de notificaciones.")
        if (LiveUpdates.supportsPromotion()) {
          OutlinedButton(onClick = { LiveUpdates.openPromotionSettings(context) }) { Text("Ajustes del chip") }
        }
      }
      Status.PROMOTION_AVAILABLE -> SettingsDescription("Android también puede mostrar la cuenta en la barra de estado.")
      Status.OFF -> Unit
    }
  }
}
