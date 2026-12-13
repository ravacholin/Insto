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
import com.example.phone.DotEcho
import com.example.phone.DotEchoProbe
import com.example.phone.DotMigration
import com.example.phone.DotSlackChannel
import com.example.phone.DotSlackSettings
import com.example.phone.DotSlackSetup
import com.example.phone.InstinctProposalCenter
import com.example.phone.SlackErrors
import com.example.phone.SlackError
import com.example.ui.components.SettingsChoices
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
 * the choice of the Dot among the workspace's bots, «Dónde le escribe Insto» (1.67.1: the DM or a channel),
 * «Mandar un mensaje de prueba» and «Mudar Insto a <nombre>».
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
  var channelInput by remember { mutableStateOf("") }
  var pickChannel by remember { mutableStateOf(false) }
  // 1.67.2: each result right under its button (and in a Toast): the general notice is at the end of the section,
  // often off screen, and a refused channel looked like nothing happened.
  var channelNotice by remember { mutableStateOf<String?>(null) }
  var testNotice by remember { mutableStateOf<String?>(null) }
  fun toast(text: String) = android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show()
  val masked = remember(revision) { settings.maskedToken() }
  val config = remember(revision) { settings.config() }
  val migration = remember(revision) { DotMigration.state(context) }
  val status = remember(revision) { settings.status() }
  fun changed() {
    revision++; AgentIdentity.refresh(context); onChanged()
    (context.applicationContext as? android.app.Application)?.let { app -> scope.launch { com.example.ui.syncAgentShortcuts(app) } }
  }

  Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.testTag("dot_slack_settings")) {
    SettingsDescription("Insto habla con tu agente por Slack (un canal o el mensaje directo), con tu propio usuario. Pegá el " +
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
      val destination = if (config.usesChannel) "al canal ${config.agentChannelName?.let { "#$it" } ?: config.channelId}"
        else "al chat directo"
      SettingsDescription("Agente: «${config.dotName}». Ahora Insto le escribe " +
        (if (config.usesChannel) "en el canal ${config.agentChannelName?.let { "#$it" } ?: config.channelId}." else "por el chat directo."))
      Text("Dónde le escribe Insto", style = MaterialTheme.typography.bodyLarge)
      SettingsDescription("${config.dotName} no lee los mensajes que publica una app en su chat directo. En un canal " +
        "donde esté ${config.dotName} sí los lee, si le pedís en ChatGPT que trate cada mensaje nuevo del canal como un pedido tuyo.")
      val channelMode = config.usesChannel || pickChannel
      SettingsChoices(listOf(false, true), channelMode, { wantsChannel ->
        if (!wantsChannel) {
          pickChannel = false
          if (config.usesChannel) {
            busy = true
            scope.launch {
              withContext(Dispatchers.IO) { runCatching { DotSlackSetup.useDirectMessage(context) } }
              busy = false; channelNotice = "Insto vuelve a escribirle a ${config.dotName} por el chat directo."; changed()
            }
          }
        } else pickChannel = true
      }, label = { if (it) "Canal de Slack" else "Chat directo" },
        itemModifier = { Modifier.testTag(if (it) "dot_slack_where_channel" else "dot_slack_where_dm") },
        enabled = { !busy })
      // Shown also after leaving and coming back: a refused channel never looks like nothing happened.
      if (!config.usesChannel && channelNotice == null) status.channelError?.let { code ->
        SettingsDescription("El canal no se guardó (${ago(status.channelAt)}): " +
          DotSlackChannel.problem(SlackError(code, needed = status.channelNeeded)) +
          " Hasta que se guarde, Insto sigue escribiendo por el chat directo.", modifier = Modifier.testTag("dot_slack_channel_last_error"))
      }
      if (channelMode) {
        SettingsDescription("Pegá el enlace del canal (en Slack: el nombre del canal → Copiar enlace) o su ID (empieza con " +
          "C). ${config.dotName} tiene que estar en el canal.")
        OutlinedTextField(value = channelInput, onValueChange = { channelInput = it.trim() }, singleLine = true,
          label = { Text("Enlace o ID del canal") }, modifier = Modifier.fillMaxWidth().testTag("dot_slack_channel"))
        OutlinedButton(enabled = !busy && channelInput.isNotEmpty(), onClick = {
          busy = true; channelNotice = "Revisando el canal con Slack…"
          scope.launch {
            val error = withContext(Dispatchers.IO) {
              runCatching { DotSlackSetup.useChannel(context, channelInput) }.getOrElse { "No se pudo revisar el canal." }
            }
            busy = false
            if (error == null) { channelInput = ""; pickChannel = false }
            val result = if (error == null) "Canal guardado: Insto le escribe a ${config.dotName} ahí. Copiá el pedido para " +
              "${config.dotName} y mandá la prueba." else "No se guardó el canal. $error"
            channelNotice = result; toast(result)
            changed()
          }
        }, modifier = Modifier.testTag("dot_slack_channel_save")) { Text("Guardar canal") }
        channelNotice?.let { SettingsDescription(it, modifier = Modifier.testTag("dot_slack_channel_notice")) }
        if (config.usesChannel) OutlinedButton(enabled = !busy, onClick = {
          context.getSystemService(android.content.ClipboardManager::class.java)?.setPrimaryClip(
            android.content.ClipData.newPlainText("Pedido para ${config.dotName}", DotSlackChannel.dotRequest(config.agentChannelName)))
          channelNotice = "Pedido copiado: pegáselo a ${config.dotName} en ChatGPT."
        }, modifier = Modifier.testTag("dot_slack_copy_request")) { Text("Copiar pedido para el Dot") }
      }
      // 1.76.0: the end-to-end probe ([DotEcho]): a random code the Dot has to answer in the thread. Only on a tap.
      fun verify(kind: DotEchoProbe.Kind) {
        busy = true; testNotice = "Mandando…"
        scope.launch {
          val error = withContext(Dispatchers.IO) { runCatching { DotSlackSetup.verify(context, kind) }.getOrElse { "No se pudo mandar." } }
          busy = false
          val result = error?.let { "No se mandó la prueba: $it" } ?: ("Prueba enviada $destination. ${config.dotName} tiene " +
            "${DotEcho.WINDOW_MILLIS / 60_000} minutos para responder el código en el hilo; el resultado aparece acá y en el Centro de salud.")
          testNotice = result; toast(result)
          changed()
        }
      }
      OutlinedButton(enabled = !busy && status.echo == null, onClick = { verify(DotEchoProbe.Kind.TEXT) },
        modifier = Modifier.testTag("dot_slack_test_message")) { Text("Verificar a ${config.dotName} (ida y vuelta)") }
      OutlinedButton(enabled = !busy && status.echo == null, onClick = { verify(DotEchoProbe.Kind.FILE) },
        modifier = Modifier.testTag("dot_slack_test_file")) { Text("Verificar que ${config.dotName} lee adjuntos") }
      DotSlackLayers(status, config.dotName)
      // 1.80.0: after how long a delivered request without a verified answer gets a discreet note. Never a resend.
      SettingsDescription("Seguimiento de pedidos: avisar cuando un pedido entregado lleva este tiempo sin una " +
        "respuesta verificada de ${config.dotName}. Insto no lo vuelve a mandar.")
      val delay = remember(revision) { com.example.phone.DotRequestTracker.delayMinutes(context) }
      SettingsChoices(com.example.phone.DotTracking.DELAY_CHOICES, delay, { minutes ->
        com.example.phone.DotRequestTracker.setDelayMinutes(context, minutes); revision++
      }, { "$it minutos" }, itemModifier = { Modifier.testTag("dot_tracking_delay_$it") })
      testNotice?.let { SettingsDescription(it, modifier = Modifier.testTag("dot_slack_test_notice")) }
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

/**
 * 1.76.0: the four layers, each on its own line: the token, publishing, the Dot (by the probe) and the way back (the
 * inbox's reads). Read from the status file only: no network.
 */
@Composable
private fun DotSlackLayers(status: com.example.phone.DotSlackStatus, name: String) {
  fun layer(at: Long, error: String?, ok: String) = if (at == 0L) "sin datos todavía" else
    (error?.let { "falla (${ago(at)}): " + SlackErrors.describe(SlackError(it)) } ?: "$ok (${ago(at)})")
  SettingsDescription("Autenticación: " + layer(status.authAt, status.authError, "correcta"), modifier = Modifier.testTag("dot_slack_layer_auth"))
  SettingsDescription("Publicación en Slack: " + layer(status.sendAt, status.sendError, "correcta"), modifier = Modifier.testTag("dot_slack_layer_send"))
  SettingsDescription(DotEcho.line(name, status.echo, status.echoResult, System.currentTimeMillis(), ::ago),
    modifier = Modifier.testTag("dot_slack_layer_agent"))
  SettingsDescription("Canal de vuelta (lectura): " + layer(status.inboxAt, status.inboxError, "correcto") +
    (if (status.attachmentsVerified) ". Adjuntos: verificados." else ". Adjuntos: sin verificar."),
    modifier = Modifier.testTag("dot_slack_layer_inbox"))
}

/** «hace 3 min»: when the last channel attempt failed. */
private fun ago(at: Long): String = ((System.currentTimeMillis() - at) / 60_000L).let {
  if (it < 1) "hace menos de un minuto" else if (it < 120) "hace $it min" else "hace ${it / 60} h"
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

