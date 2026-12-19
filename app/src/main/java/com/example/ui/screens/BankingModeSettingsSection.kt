package com.example.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.R
import com.example.banking.AccessibilityStatus
import com.example.banking.BankingAutoConfig
import com.example.banking.BankingModeAndroid
import com.example.banking.BankingPhase
import com.example.banking.BankingSnapshot
import com.example.banking.BankingTrigger
import com.example.ui.AccessibilitySetup
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.HorizontalDivider
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Ajustes › Modo banco: what Android really says about Insto's accessibility, the automatic mode (which banking apps,
 * how long to wait after leaving one) and the usage access it needs to notice the exit. Everything acts on the one
 * [com.example.banking.BankingModeManager] of the process.
 */
@Composable
internal fun BankingModeSettingsSection() {
  val context = LocalContext.current
  val manager = remember { BankingModeAndroid.manager(context) }
  val settings = remember { BankingModeAndroid.BankingAutoSettings(context) }
  var config by remember { mutableStateOf(settings.config()) }
  val snapshot by manager.state.collectAsStateWithLifecycle()
  var usageAccess by remember { mutableStateOf(true) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(manager, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      usageAccess = withContext(Dispatchers.IO) { manager.refresh(); BankingModeAndroid.hasUsageAccess(context) }
    }
  }
  val apps = rememberInstalledApps()
  var picking by remember { mutableStateOf(false) }

  SettingsDescription(BankingModeSettingsText.accessibility(snapshot.status), Modifier.testTag("banking_accessibility_state"))
  SettingsDescription(BankingModeSettingsText.mode(snapshot), Modifier.testTag("banking_mode_state"))
  if (!snapshot.status.enabled) {
    // Android lets only the person turn an accessibility service back on: the direct way to its page.
    OutlinedButton(onClick = {
      com.example.BackgroundScope.submit(com.example.WorkPriority.IMMEDIATE, "banking-reactivate") { manager.requestReactivation() }
      AccessibilitySetup.open(context)
    }, modifier = Modifier.testTag("banking_reactivate")) { Text(com.example.banking.BankingModeText.REACTIVATE) }
  }
  HorizontalDivider()
  SettingsSwitch("Activar automáticamente", config.enabled, {
    settings.setEnabled(it)
    config = settings.config()
  }, "Cuando una app de la lista pasa a primer plano, Insto desactiva su accesibilidad al instante y la deja así mientras " +
    "la uses. También antes de abrirla si se lo pedís a Insto. El ícono de dinero manual sigue igual: 2 minutos.")
  Text("Apps bancarias", style = MaterialTheme.typography.titleMedium)
  val shown = config.packages.mapNotNull { pkg -> apps.firstOrNull { it.packageName == pkg } }.sortedBy { it.label.lowercase() }
  if (shown.isEmpty()) SettingsDescription("Ninguna app instalada en la lista.")
  shown.forEach { app ->
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
      Text(app.label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      TextButton(onClick = {
        settings.setPackages(config.packages - app.packageName)
        config = settings.config()
      }) { Text(stringResource(R.string.overlay_remove)) }
    }
  }
  OutlinedButton(onClick = { picking = true }, modifier = Modifier.testTag("banking_apps_add")) {
    Text(stringResource(R.string.settings_screen_excluded_add))
  }
  Text("Espera al salir", style = MaterialTheme.typography.titleMedium)
  SettingsDescription("Tiempo en otra app antes de dar por terminada la sesión bancaria. Cubre un cambio rápido, las " +
    "apps recientes o una página de pago que se abre en el navegador.")
  SettingsChoices(BankingAutoConfig.GRACE_OPTIONS, config.graceMs, {
    settings.setGraceMs(it)
    config = settings.config()
  }, BankingModeSettingsText::grace)
  HorizontalDivider()
  SettingsDescription(
    if (usageAccess) "Acceso de uso: concedido. Insto ve qué app está en primer plano (solo su nombre) para notar que saliste."
    else "Acceso de uso: no concedido. Sin él Insto no nota cuándo salís de la app bancaria; la pausa sigue igual y la " +
      "terminás vos con «Reactivar accesibilidad».",
    Modifier.testTag("banking_usage_access"),
  )
  if (!usageAccess) OutlinedButton(onClick = { BankingModeAndroid.openUsageAccess(context) },
    modifier = Modifier.testTag("banking_usage_access_open")) { Text("Conceder acceso de uso") }
  SettingsDescription("Android no deja que una app vuelva a activar su propia accesibilidad: al salir de la app bancaria " +
    "la reactivás vos, desde la notificación, el ícono de dinero o este botón. Insto nunca lee lo que muestra la app " +
    "bancaria ni usa IA para esto.")

  if (picking) InstalledAppPickerDialog(apps, config.packages, onPick = { app ->
    settings.setPackages(config.packages + app.packageName)
    config = settings.config()
    picking = false
  }, onDismiss = { picking = false })
}

/** The texts of Ajustes › Modo banco: pure, tested on the JVM. */
internal object BankingModeSettingsText {
  /** What Android says, never what Insto would like: enabled in its list and connected are two different facts. */
  fun accessibility(status: AccessibilityStatus): String = when {
    status.enabled && status.connected -> "Accesibilidad de Insto: activa en Android y conectada."
    status.enabled -> "Accesibilidad de Insto: habilitada en Android, todavía sin conectar."
    else -> "Accesibilidad de Insto: desactivada en Android."
  }

  fun mode(snapshot: BankingSnapshot): String {
    val record = snapshot.record ?: return "Modo banco: inactivo."
    val auto = record.trigger == BankingTrigger.AUTO
    return when (record.phase) {
      BankingPhase.IDLE -> "Modo banco: inactivo."
      BankingPhase.DEACTIVATING -> "Modo banco: desactivando la accesibilidad…"
      BankingPhase.PAUSED -> if (auto) "Modo banco automático: activo mientras la app bancaria esté en primer plano."
        else "Modo banco manual: activo (2 minutos)."
      BankingPhase.AWAITING_REACTIVATION -> if (auto) "Modo banco automático: saliste de la app bancaria. Falta reactivar la accesibilidad."
        else "Modo banco manual: la pausa terminó. Falta reactivar la accesibilidad."
      BankingPhase.REACTIVATING -> "Modo banco: esperando que actives la accesibilidad en Android."
      BankingPhase.ERROR -> "Modo banco: Android no desactivó la accesibilidad; sigue activa."
    }
  }

  fun grace(ms: Long): String = if (ms < 60_000L) "${ms / 1_000} segundos" else "${ms / 60_000} minuto${if (ms >= 120_000L) "s" else ""}"
}
