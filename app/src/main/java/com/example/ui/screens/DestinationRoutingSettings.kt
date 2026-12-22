package com.example.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.unit.dp
import com.example.data.AssistantRoutingSettings
import com.example.phone.Destination
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch

/**
 * Ajustes → Agente y ChatGPT → Enrutamiento automático (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): whether requests that are not a
 * phone action go by themselves to ChatGPT or the agent, and the destinations the person taught.
 * Taught patterns («las explicaciones de …») show with «…».
 */
@Composable
internal fun DestinationRoutingSettingsSection(agent: String) {
  val context = LocalContext.current
  val settings = remember(context) { AssistantRoutingSettings(context) }
  var auto by remember { mutableStateOf(settings.autoRouting()) }
  var chatGpt by remember { mutableStateOf(settings.autoChatGpt()) }
  var dot by remember { mutableStateOf(settings.autoDot()) }
  var learned by remember { mutableStateOf(settings.destinationPreferences.entries()) }

  SettingsDescription("Insto resuelve primero en el teléfono. Lo que no es una orden del teléfono lo clasifica Gemini " +
    "Decisions en la misma consulta: una pregunta va a ChatGPT y una tarea a $agent. Si no está seguro, te pregunta.")
  SettingsSwitch("Enrutamiento automático", auto, {
    auto = it
    settings.setAutoRouting(it)
  }, "Desactivado, siempre te pregunta a dónde va un pedido que no es del teléfono.")
  SettingsSwitch("Consultas directas a ChatGPT", chatGpt && auto, {
    chatGpt = it
    settings.setAutoChatGpt(it)
  }, "Abre ChatGPT con la consulta sin preguntar cuando la clasificación es clara. No usa la API ni el portapapeles.",
    enabled = auto)
  SettingsSwitch("Tareas directas a $agent", dot && auto, {
    dot = it
    settings.setAutoDot(it)
  }, "Envía la tarea por Slack sin preguntar cuando la clasificación es clara. Enviada no quiere decir terminada.",
    enabled = auto)
  SettingsGroupHeader("Palabras de envío directo a $agent")
  RoutingAliasesSection(weather = false)
  SettingsGroupHeader("Destinos aprendidos")
  if (learned.isEmpty()) SettingsDescription("Todavía no hay. Si corregís varias veces el destino de un mismo pedido, " +
    "Insto te ofrece recordarlo. Nunca reemplaza una orden explícita ni una del teléfono.")
  learned.forEach { entry ->
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("routing_learned_row"), verticalAlignment = Alignment.CenterVertically) {
      Text("«${entry.label}» → ${if (entry.destination == Destination.CHATGPT) "ChatGPT" else agent}",
        Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      TextButton(onClick = {
        settings.destinationPreferences.forget(entry.phrase, entry.pattern)
        learned = settings.destinationPreferences.entries()
      }) { Text("Olvidar") }
    }
  }
  if (learned.isNotEmpty()) TextButton(onClick = {
    settings.destinationPreferences.clear()
    learned = emptyList()
  }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Olvidar todos") }
  RoutingLabSection(agent)
}

/**
 * Agente y ChatGPT → «Envío en ChatGPT»: whether Insto taps Send there, for queries and for screenshots (two switches,
 * [com.example.assist.ChatGptSettings] and [com.example.assist.ScreenshotSettings]), and how the last attempt went.
 */
@Composable
internal fun ChatGptSettingsSection() {
  val context = LocalContext.current
  val queries = remember(context) { com.example.assist.ChatGptSettings(context) }
  val screenshots = remember(context) { com.example.assist.ScreenshotSettings(context) }
  var sendText by remember { mutableStateOf(queries.autoSendText()) }
  var sendScreenshots by remember { mutableStateOf(screenshots.chatGptAutoSend()) }
  SettingsDescription("Con la Accesibilidad de Insto no hace falta tocar Enviar. Si Insto no reconoce la pantalla de " +
    "ChatGPT, deja todo listo para que lo envíes vos.")
  SettingsSwitch("Enviar consultas en ChatGPT automáticamente", sendText, {
    sendText = it
    queries.setAutoSendText(it)
  })
  SettingsSwitch("Enviar capturas en ChatGPT automáticamente", sendScreenshots, {
    sendScreenshots = it
    screenshots.setChatGptAutoSend(it)
  }, "La captura y tu consulta, apenas la imagen queda adjunta.")
  // Always shown: before any attempt it says why there is none (the accessibility service, most often).
  val traces = remember(context) { com.example.assist.ChatGptTraceStore(context) }
  val lastAttempt = remember(traces) { traces.outcome() }
  val serviceConnected = com.example.assist.PingAutoSendAccessibilityService.isConnected()
  SettingsGroupHeader("Diagnóstico")
  SettingsDescription((if (lastAttempt != null) "Último intento en ChatGPT: $lastAttempt. " else
    "Todavía no hay intentos de envío en ChatGPT registrados. ") +
    "Accesibilidad de Insto: ${if (serviceConnected) "conectada" else "desconectada (sin ella no se envía solo)"}. " +
    "El diagnóstico no incluye tus textos.")
  TextButton(onClick = {
    val share = android.content.Intent(android.content.Intent.ACTION_SEND).setType("text/plain")
      .putExtra(android.content.Intent.EXTRA_TEXT, traces.report(serviceConnected))
    runCatching {
      context.startActivity(android.content.Intent.createChooser(share, "Compartir diagnóstico")
        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    }
  }, modifier = Modifier.heightIn(min = 48.dp).testTag("chatgpt_trace_share")) { Text("Compartir diagnóstico") }
}
