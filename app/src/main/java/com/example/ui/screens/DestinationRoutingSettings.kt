package com.example.ui.screens

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import com.example.ui.components.SettingsSwitch

/**
 * Ajustes → Agente → Enrutamiento automático (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): whether requests that are not a
 * phone action go by themselves to ChatGPT or the agent, and the destinations the person taught. The automatic send
 * inside ChatGPT stays where it was (Captura de pantalla → «Enviar automáticamente en ChatGPT»).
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
  Text("Destinos aprendidos", style = MaterialTheme.typography.titleMedium)
  if (learned.isEmpty()) SettingsDescription("Todavía no hay. Si corregís varias veces el destino de un mismo pedido, " +
    "Insto te ofrece recordarlo. Nunca reemplaza una orden explícita ni una del teléfono.")
  learned.forEach { entry ->
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("routing_learned_row"), verticalAlignment = Alignment.CenterVertically) {
      Text("«${entry.phrase}» → ${if (entry.destination == Destination.CHATGPT) "ChatGPT" else agent}",
        Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      TextButton(onClick = {
        settings.destinationPreferences.forget(entry.phrase)
        learned = settings.destinationPreferences.entries()
      }) { Text("Olvidar") }
    }
  }
  if (learned.isNotEmpty()) TextButton(onClick = {
    settings.destinationPreferences.clear()
    learned = emptyList()
  }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Olvidar todos") }
}
