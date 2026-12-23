package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.example.R
import com.example.banking.AccessibilityStatus
import com.example.banking.BankingAutoConfig
import com.example.banking.BankingModeAndroid
import com.example.banking.BankingModeManager
import com.example.banking.BankingPhase
import com.example.banking.BankingReactivation
import com.example.banking.BankingReactivationResult
import com.example.banking.BankingSnapshot
import com.example.banking.BankingTrigger
import com.example.ui.AccessibilitySetup
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.CarbonDialog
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
  val lastReactivation by manager.lastReactivation.collectAsStateWithLifecycle()
  var usageAccess by remember { mutableStateOf(true) }
  var permission by remember { mutableStateOf(BankingModeAndroid.canReactivate(context)) }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(manager, lifecycle) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      permission = BankingModeAndroid.canReactivate(context)
      usageAccess = withContext(Dispatchers.IO) { manager.refresh(); BankingModeAndroid.hasUsageAccess(context) }
    }
  }
  val apps = rememberInstalledApps()
  var picking by remember { mutableStateOf(false) }

  SettingsDescription(BankingModeSettingsText.accessibility(snapshot.status), Modifier.testTag("banking_accessibility_state"))
  SettingsDescription(BankingModeSettingsText.mode(snapshot), Modifier.testTag("banking_mode_state"))
  if (!snapshot.status.enabled) {
    // With the permission, and for a pause of Insto's own, right here; otherwise Android's page.
    OutlinedButton(onClick = {
      val result = manager.reactivate()
      if (result.openSettings) AccessibilitySetup.open(context)
      result.message?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
    }, modifier = Modifier.testTag("banking_reactivate")) { Text(com.example.banking.BankingModeText.REACTIVATE) }
  }
  HorizontalDivider()
  SettingsSwitch("Activar automáticamente", config.enabled, {
    settings.setEnabled(it)
    config = settings.config()
  }, "Cuando una app de la lista pasa a primer plano, Insto desactiva su accesibilidad al instante y la deja así mientras " +
    "la uses. También antes de abrirla si se lo pedís a Insto. El ícono de dinero manual sigue igual: 2 minutos.")
  SettingsGroupHeader("Apps bancarias")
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
  SettingsGroupHeader("Espera al salir")
  SettingsDescription("Tiempo en otra app antes de dar por terminada la sesión bancaria. Cubre un cambio rápido, las " +
    "apps recientes o una página de pago que se abre en el navegador.")
  SettingsChoices(BankingAutoConfig.GRACE_OPTIONS, config.graceMs, {
    settings.setGraceMs(it)
    config = settings.config()
  }, BankingModeSettingsText::grace)
  HorizontalDivider()
  BankingReactivationSettings(manager, snapshot, lastReactivation, permission, usageAccess, config.reactivate) {
    settings.setReactivate(it)
    config = settings.config()
    com.example.BackgroundScope.submit(com.example.WorkPriority.IMMEDIATE, "banking-switch") { manager.refresh() }
  }
  HorizontalDivider()
  SettingsDescription(
    if (usageAccess) "Acceso de uso: concedido. Insto ve qué app está en primer plano (solo su nombre) para notar que saliste."
    else "Acceso de uso: no concedido. Sin él Insto no nota cuándo salís de la app bancaria; la pausa sigue " +
      "hasta que toques «Reactivar accesibilidad».",
    Modifier.testTag("banking_usage_access"),
  )
  if (!usageAccess) OutlinedButton(onClick = { BankingModeAndroid.openUsageAccess(context) },
    modifier = Modifier.testTag("banking_usage_access_open")) { Text("Conceder acceso de uso") }
  SettingsDescription(BankingModeSettingsText.exit(permission, config.reactivate, usageAccess), Modifier.testTag("banking_exit"))

  if (picking) InstalledAppPickerDialog(apps, config.packages, onPick = { app ->
    settings.setPackages(config.packages + app.packageName)
    config = settings.config()
    picking = false
  }, onDismiss = { picking = false })
}

/**
 * «Reactivación automática»: what is granted, the switch, the last result, the steps to grant the permission from a
 * computer (nothing is installed, and Insto never runs any of it) and «Probar».
 */
@Composable
private fun BankingReactivationSettings(
  manager: BankingModeManager,
  snapshot: BankingSnapshot,
  last: BankingReactivation?,
  permission: Boolean,
  usageAccess: Boolean,
  reactivate: Boolean,
  onReactivate: (Boolean) -> Unit,
) {
  val context = LocalContext.current
  SettingsGroupHeader("Reactivación automática")
  SettingsDescription(BankingModeSettingsText.permission(permission), Modifier.testTag("banking_reactivation_permission"))
  SettingsDescription(BankingModeSettingsText.usage(usageAccess))
  SettingsDescription(BankingModeSettingsText.last(last, last?.let { date(it.at) }), Modifier.testTag("banking_reactivation_last"))
  SettingsSwitch("Reactivar al salir del banco", reactivate, onReactivate,
    BankingModeSettingsText.switch(permission, usageAccess), enabled = permission)

  if (!permission) {
    val command = BankingModeSettingsText.grant(context.packageName)
    var terminal by rememberSaveable { mutableStateOf(false) }
    SettingsDescription("El permiso se da una sola vez, desde una computadora y sin instalar nada:")
    BankingModeSettingsText.STEPS.forEachIndexed { i, step -> SettingsDescription("${i + 1}. $step") }
    SettingsDescription(command, Modifier.testTag("banking_grant_command"))
    OutlinedButton(onClick = { copy(context, command) }, modifier = Modifier.testTag("banking_grant_copy")) { Text("Copiar comando") }
    TextButton(onClick = { terminal = !terminal }, modifier = Modifier.testTag("banking_grant_terminal")
      .semantics { stateDescription = if (terminal) "Expandido" else "Contraído" }) { Text("Desde una terminal con adb") }
    if (terminal) {
      SettingsDescription("adb shell $command", Modifier.testTag("banking_grant_adb"))
      OutlinedButton(onClick = { copy(context, "adb shell $command") }, modifier = Modifier.testTag("banking_grant_adb_copy")) {
        Text("Copiar comando de adb")
      }
    }
  }
  SettingsDescription(BankingModeSettingsText.keeps(context.packageName, permission))

  if (permission) {
    var asking by remember { mutableStateOf(false) }
    var testedAt by rememberSaveable { mutableLongStateOf(0L) }
    val ready = snapshot.record == null && snapshot.status.enabled && snapshot.status.connected
    OutlinedButton(onClick = { asking = true }, enabled = ready, modifier = Modifier.testTag("banking_test")) { Text("Probar") }
    val result = if (testedAt == 0L) null else BankingModeSettingsText.test(testedAt, snapshot, last)
    SettingsDescription(result ?: if (ready) "Pausa la accesibilidad de Insto y la reactiva enseguida."
      else "Para probar, la accesibilidad de Insto tiene que estar activa y sin una pausa en curso.",
      Modifier.testTag("banking_test_result"))
    if (asking) CarbonDialog(
      onDismissRequest = { asking = false },
      title = { Text("¿Probar la reactivación?") },
      text = { Text("Insto va a desactivar su accesibilidad y a reactivarla enseguida. Si Android no la reconecta, la activás " +
        "vos con «Reactivar accesibilidad».") },
      confirmButton = {
        TextButton(onClick = {
          asking = false
          testedAt = System.currentTimeMillis()
          manager.test().message?.let { android.widget.Toast.makeText(context, it, android.widget.Toast.LENGTH_LONG).show() }
        }, modifier = Modifier.testTag("banking_test_confirm")) { Text("Probar") }
      },
      dismissButton = { TextButton(onClick = { asking = false }) { Text(stringResource(R.string.overlay_cancel)) } },
    )
  }
}

private fun copy(context: Context, command: String) {
  context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Permiso para Insto", command))
}

private fun date(at: Long): String =
  java.text.SimpleDateFormat("d/M/yyyy HH:mm", java.util.Locale.forLanguageTag("es-AR")).format(java.util.Date(at))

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
      BankingPhase.REACTIVATING -> if (record.reactivating) "Modo banco: Insto está reactivando la accesibilidad…"
        else "Modo banco: esperando que actives la accesibilidad en Android."
      BankingPhase.ERROR -> "Modo banco: Android no desactivó la accesibilidad; sigue activa."
    }
  }

  private const val PERMISSION = "android.permission.WRITE_SECURE_SETTINGS"

  /** For the Shell of the page in [STEPS]; `adb shell` goes before it in a terminal. [pkg]: the app installed here. */
  fun grant(pkg: String): String = "pm grant $pkg $PERMISSION"

  val STEPS = listOf(
    "En el teléfono, activá «Depuración por USB» en Opciones para desarrolladores.",
    "Conectá el teléfono por USB a una computadora.",
    "En la computadora, abrí app.tangoapp.dev en Chrome o Edge.",
    "Agregá el dispositivo USB y tocá «Permitir» en el teléfono.",
    "Abrí Shell, pegá el comando y apretá Enter.",
    "Al terminar, revocá las autorizaciones de depuración por USB y apagá la depuración.",
  )

  /** Once granted the command is no longer on screen, so the one that takes it away is written out. */
  fun keeps(pkg: String, granted: Boolean): String =
    "El permiso se concede una vez, sigue con las actualizaciones y se pierde al desinstalar Insto. Para quitarlo, usá el " +
      "mismo comando con revoke en lugar de grant" + if (granted) ": pm revoke $pkg $PERMISSION" else "."

  fun permission(granted: Boolean): String =
    if (granted) "Permiso para reactivar: concedido." else "Permiso para reactivar: no concedido."

  fun usage(granted: Boolean): String = if (granted) "Acceso de uso: concedido." else "Acceso de uso: no concedido."

  /** [date]: when it was, already written out. */
  fun last(value: BankingReactivation?, date: String?): String =
    if (value == null) "Última reactivación: todavía ninguna." else "Última reactivación: $date. ${result(value)}"

  fun result(value: BankingReactivation): String = when (value.result) {
    BankingReactivationResult.CONFIRMED -> value.tookMs?.let { "Android la reconectó en ${seconds(it)}." } ?: "Android la reconectó."
    BankingReactivationResult.REJECTED -> "Android rechazó el cambio."
    BankingReactivationResult.NOT_CONNECTED -> "Android no la reconectó."
    BankingReactivationResult.TURNED_OFF -> "Se apagó desde Android antes de reconectar."
    BankingReactivationResult.BANK_IN_FRONT -> "No se completó: había una app bancaria adelante."
  }

  private fun seconds(ms: Long): String {
    val tenths = (ms + 50) / 100
    return "${tenths / 10},${tenths % 10} segundos"
  }

  fun switch(permission: Boolean, usageAccess: Boolean): String = when {
    !permission -> "Falta el permiso: sin él, la accesibilidad la reactivás vos."
    !usageAccess -> "Falta el acceso de uso: Insto no sabe si el banco sigue abierto, así que la reactiva solo cuando se lo pedís."
    else -> "Cuando salís de la app bancaria y pasa la espera, o cuando terminan los 2 minutos de la pausa manual."
  }

  /** «Probar», started at [since]: what happened to that pause so far. */
  fun test(since: Long, snapshot: BankingSnapshot, last: BankingReactivation?): String {
    val record = snapshot.record
    return when {
      record?.phase == BankingPhase.DEACTIVATING || (record?.test == true && record.phase == BankingPhase.PAUSED) ->
        "Probando: pausando la accesibilidad…"
      record?.reactivating == true -> "Probando: esperando que Android reconecte la accesibilidad…"
      last != null && last.at >= since -> "Resultado de la prueba: ${result(last)}"
      record?.phase == BankingPhase.ERROR -> "Resultado de la prueba: Android no desactivó la accesibilidad."
      record != null -> "Resultado de la prueba: la accesibilidad quedó en pausa. Tocá «Reactivar accesibilidad»."
      else -> "Resultado de la prueba: la accesibilidad no se reactivó por esta prueba."
    }
  }

  /** The way back once the banking app is left, as it really is with what is granted now. */
  fun exit(permission: Boolean, reactivate: Boolean, usageAccess: Boolean): String {
    val way = when {
      !permission -> "Al salir de la app bancaria, la accesibilidad la reactivás vos desde la notificación, el ícono de " +
        "dinero o este mismo lugar: para que lo haga Insto falta el permiso de «Reactivación automática»."
      reactivate && usageAccess -> "Al salir de la app bancaria, Insto reactiva su accesibilidad. Para no esperar, abrí Insto o " +
        "tocá «Reactivar accesibilidad»."
      else -> "Al salir de la app bancaria, tocá «Reactivar accesibilidad» en la notificación, el ícono de dinero o este mismo " +
        "lugar: Insto la reactiva sin abrir los ajustes de Android."
    }
    return "$way Insto nunca lee lo que muestra la app bancaria ni usa IA para esto."
  }

  fun grace(ms: Long): String = if (ms < 60_000L) "${ms / 1_000} segundos" else "${ms / 60_000} minuto${if (ms >= 120_000L) "s" else ""}"
}
