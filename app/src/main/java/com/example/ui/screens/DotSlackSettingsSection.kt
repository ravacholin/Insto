package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.phone.AgentIdentity
import com.example.phone.DotMigration
import com.example.phone.DotSlackSettings
import com.example.phone.DotSlackSetup
import com.example.phone.InstinctProposalCenter
import com.example.phone.SlackErrors
import com.example.phone.SlackError
import com.example.ui.components.SettingsDescription
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ajustes → Agente → «Slack y tu Dot» (1.67.0): the User OAuth Token (only ever shown masked), «Probar conexión» and
 * the choice of the Dot among the workspace's bots, «Mandar un mensaje de prueba» and «Mudar Insto a <nombre>».
 * Every network call runs off the main thread. See docs/DOT-SLACK.md.
 */
@Composable
internal fun DotSlackSettingsSection(onChanged: () -> Unit = {}) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val settings = remember { DotSlackSettings(context) }
  var revision by remember { mutableIntStateOf(0) }
  var token by remember { mutableStateOf("") }
  var busy by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }
  var ready by remember { mutableStateOf<DotSlackSetup.Probe.Ready?>(null) }
  var confirmMove by remember { mutableStateOf(false) }
  val masked = remember(revision) { settings.maskedToken() }
  val config = remember(revision) { settings.config() }
  val migration = remember(revision) { DotMigration.state(context) }
  val status = remember(revision) { settings.status() }
  fun changed() {
    revision++; AgentIdentity.refresh(context); onChanged()
    (context.applicationContext as? android.app.Application)?.let { app -> scope.launch { com.example.ui.syncAgentShortcuts(app) } }
  }

  Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("dot_slack_settings")) {
    SettingsDescription("Insto habla con tu agente por un mensaje directo de Slack, con tu propio usuario. Pegá el " +
      "User OAuth Token de la app de Insto en tu espacio de trabajo (empieza con xoxp-). Se guarda cifrado en este " +
      "teléfono y nunca se muestra entero.")
    SettingsDescription("Token: $masked")
    OutlinedTextField(value = token, onValueChange = { token = it.trim() }, singleLine = true,
      label = { Text("User OAuth Token") }, visualTransformation = PasswordVisualTransformation(),
      keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
      modifier = Modifier.fillMaxWidth().testTag("dot_slack_token"))
    if (token.isNotEmpty()) OutlinedButton(enabled = !busy, onClick = {
      notice = if (settings.saveToken(token)) { token = ""; changed(); "Token guardado. Ahora tocá «Probar conexión»." }
        else "Ese no parece un User OAuth Token de Slack (empieza con xoxp-)."
    }, modifier = Modifier.testTag("dot_slack_token_save")) { Text("Guardar token") }

    OutlinedButton(enabled = !busy && settings.hasToken(), onClick = {
      busy = true; notice = "Probando…"
      scope.launch {
        val probe = withContext(Dispatchers.IO) { runCatching { DotSlackSetup.probe(context) }.getOrNull() }
        busy = false
        when (probe) {
          is DotSlackSetup.Probe.Ready -> { ready = probe; notice = "Conexión correcta. Elegí tu Dot." }
          is DotSlackSetup.Probe.Failed -> notice = probe.why
          null -> notice = "No se pudo probar la conexión."
        }
        changed()
      }
    }, modifier = Modifier.testTag("dot_slack_probe")) { Text("Probar conexión") }

    ready?.let { probe ->
      Text("¿Cuál es tu Dot?", style = MaterialTheme.typography.bodyLarge)
      probe.bots.forEach { bot ->
        val chosen = bot.id == (config?.dotUserId ?: probe.current)
        TextButton(enabled = !busy, onClick = {
          busy = true
          scope.launch {
            val failed = withContext(Dispatchers.IO) {
              runCatching { DotSlackSetup.choose(context, probe, bot) }.getOrElse { DotSlackSetup.Probe.Failed("No se pudo guardar.") }
            }
            busy = false
            notice = failed?.why ?: "Listo: el chat directo con «${bot.name}» quedó guardado."
            if (failed == null) ready = null
            changed()
          }
        }, modifier = Modifier.testTag("dot_slack_bot_${bot.id}")) { Text(if (chosen) "${bot.name} · elegido" else bot.name) }
      }
    }

    if (config != null) {
      SettingsDescription("Agente: «${config.dotName}» · chat directo guardado.")
      OutlinedButton(enabled = !busy, onClick = {
        busy = true; notice = "Mandando…"
        scope.launch {
          val error = withContext(Dispatchers.IO) { runCatching { DotSlackSetup.testMessage(context) }.getOrElse { "No se pudo mandar." } }
          busy = false
          notice = error ?: "Mensaje de prueba enviado a ${config.dotName}. Si responde, Insto lo va a ver en el diagnóstico."
          changed()
        }
      }, modifier = Modifier.testTag("dot_slack_test_message")) { Text("Mandar un mensaje de prueba") }
      if (migration == null) {
        SettingsDescription("Mientras no mudes Insto, las órdenes programadas, los planes y las propuestas siguen atados " +
          "a ${AgentIdentity.LEGACY}. «Mudar» los firma de nuevo para ${config.dotName}; si algo falla, queda todo como estaba.")
        OutlinedButton(enabled = !busy, onClick = { confirmMove = true }, modifier = Modifier.testTag("dot_slack_migrate")) {
          Text("Mudar Insto a ${config.dotName}")
        }
      } else {
        val date = remember(migration.at) { SimpleDateFormat("d MMM yyyy, HH:mm", Locale.getDefault()).format(Date(migration.at)) }
        SettingsDescription("Insto se mudó a «${migration.name}» el $date.")
      }
    }
    if (status.authError != null || status.sendError != null || status.inboxError != null) {
      listOfNotNull(status.authError, status.sendError, status.inboxError).distinct().forEach {
        SettingsDescription("Último error de Slack: " + SlackErrors.describe(SlackError(it)))
      }
    }
    if (settings.hasToken()) TextButton(enabled = !busy, onClick = {
      settings.clearToken(); notice = "Token borrado."; changed()
    }, modifier = Modifier.testTag("dot_slack_token_clear")) { Text("Borrar token") }
    notice?.let { SettingsDescription(it, modifier = Modifier.testTag("dot_slack_notice")) }
  }

  if (confirmMove && config != null) AlertDialog(
    onDismissRequest = { confirmMove = false },
    title = { Text("¿Mudar Insto a ${config.dotName}?") },
    text = { Text("Las órdenes programadas y recurrentes, los planes activos y las propuestas pendientes pasan a " +
      "${config.dotName}. Desde ahora Insto le escribe por Slack y lee sus órdenes de ese chat. No se borra nada de " +
      "${AgentIdentity.LEGACY}.") },
    dismissButton = { TextButton(onClick = { confirmMove = false }) { Text("Cancelar") } },
    confirmButton = {
      TextButton(onClick = {
        confirmMove = false; busy = true
        scope.launch {
          val outcome = withContext(Dispatchers.IO) {
            runCatching { DotMigration.run(context, InstinctProposalCenter.legacyFingerprint(context)) }
              .getOrElse { DotMigration.Outcome.Failed("No se pudo mudar; quedó todo como estaba.") }
          }
          busy = false
          notice = when (outcome) {
            is DotMigration.Outcome.Moved -> "Listo: Insto ahora trabaja con ${config.dotName}. Se firmaron de nuevo " +
              "${outcome.scheduled} programadas, ${outcome.plans} planes y ${outcome.proposals} propuestas."
            DotMigration.Outcome.Already -> "Insto ya estaba mudado a ${config.dotName}."
            is DotMigration.Outcome.Failed -> outcome.why
          }
          changed()
        }
      }, modifier = Modifier.testTag("dot_slack_migrate_confirm")) { Text("Mudar") }
    },
  )
}

/** The row's status line, read without network. */
internal fun dotSlackStatus(context: android.content.Context): String {
  val settings = DotSlackSettings(context)
  val config = settings.config()
  return when {
    !settings.hasToken() -> "Sin configurar"
    config == null -> "Token guardado; falta probar"
    DotMigration.done(context) -> "${config.dotName} por Slack"
    else -> "${config.dotName}: falta mudar"
  }
}

