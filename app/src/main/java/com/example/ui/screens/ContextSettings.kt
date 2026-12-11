package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.context.ContextEntity
import com.example.context.ContextMemoryPolicy
import com.example.context.ContextMemoryStore
import com.example.context.ContextSession
import com.example.context.ContextSettings
import com.example.context.Tier
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.OutlinedButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Voz e IA › Context (1.47.0): its switch, «Leer con Gemini», «Recordar por 7 días» and the memory, to look at,
 * correct or delete. Turning a switch off stops it at once and never deletes what the person kept on purpose.
 */
@Composable
internal fun ContextSettingsSection() {
  val context = LocalContext.current
  val settings = remember { ContextSettings(context.applicationContext) }
  val scope = rememberCoroutineScope()
  var enabled by remember { mutableStateOf(settings.enabled()) }
  var ai by remember { mutableStateOf(settings.ai()) }
  var keep by remember { mutableStateOf(settings.remember()) }
  var memory by remember { mutableStateOf<List<ContextEntity>>(emptyList()) }
  var editing by remember { mutableStateOf<ContextEntity?>(null) }
  fun reload() = scope.launch { memory = withContext(Dispatchers.IO) { runCatching { ContextMemoryStore.all(context) }.getOrDefault(emptyList()) } }
  LaunchedEffect(Unit) { reload() }

  HorizontalDivider()
  SettingsGroupHeader("Insto Context")
  SettingsSwitch("Entender lo que compartís", enabled, onCheckedChange = {
    enabled = it; settings.setEnabled(it)
    if (!it) ContextSession.shared.clear()
  }, description = "Con «Entender con Insto» en el menú Compartir, o al seleccionar texto, reconoce direcciones, teléfonos, " +
    "enlaces y eventos para que digas «llevame ahí» o «agendá lo que dice acá». Lo que compartís es material de referencia, " +
    "nunca una orden. «Insto» sigue mandándolo a ${com.example.phone.AgentIdentity.current} como siempre.")
  if (enabled) {
    SettingsSwitch("Leer con Gemini lo que el teléfono no entiende", ai, onCheckedChange = { ai = it; settings.setAi(it) },
      description = "Imágenes y textos sin datos reconocibles. Sin esto, cada vez se ofrece «Leer con Gemini». Nunca manda " +
        "contenido con datos sensibles (tarjetas, cuentas, documentos, códigos), ni lo mismo dos veces.")
    SettingsSwitch("Recordar por ${ContextMemoryPolicy.EPISODIC_DAYS} días lo que compartís", keep, onCheckedChange = { keep = it; settings.setRemember(it) },
      description = "Solo direcciones, eventos, fechas y enlaces, nunca el texto ni la imagen. Los teléfonos, solo si tocás «Conservar». " +
        "Queda en el teléfono: no va en las copias ni en los registros.")
  }
  if (memory.isNotEmpty()) {
    SettingsDescription("Memoria (${memory.size}). Tocá uno para corregirlo.")
    Column(verticalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.testTag("settings_context_memory")) {
      memory.forEach { entity ->
        Row(Modifier.fillMaxWidth().clickable { editing = entity }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f)) {
            Text(entity.label(), style = MaterialTheme.typography.bodyMedium)
            Text("${entity.type.noun} · ${entity.origin.label} · " +
              if (entity.tier == Tier.DELIBERATE) "conservado" else "vence ${com.example.context.ContextDates.describe(entity.expiresAt ?: 0L, java.util.TimeZone.getDefault(), false)}",
              style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
          TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) { ContextMemoryStore.forget(context, entity.id) }; reload() } }) { Text("Borrar") }
        }
      }
    }
    OutlinedButton(onClick = { scope.launch { withContext(Dispatchers.IO) { ContextMemoryStore.clear(context) }; reload() } }) { Text("Borrar todo") }
  }
  editing?.let { entity ->
    var value by remember(entity.id) { mutableStateOf(if (entity.type == com.example.context.EntityType.EVENT) entity.name.orEmpty() else entity.value) }
    var invalid by remember(entity.id) { mutableStateOf(false) }
    AlertDialog(
      onDismissRequest = { editing = null },
      title = { Text("Corregir ${entity.type.noun}") },
      text = {
        Column {
          com.example.ui.components.TracedTextField(value = value, onValueChange = { value = it; invalid = false }, maxLines = 2, modifier = Modifier.fillMaxWidth())
          if (invalid) Text("Eso no parece ${entity.type.noun}.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.labelSmall)
        }
      },
      dismissButton = { TextButton(onClick = { editing = null }) { Text("Cancelar") } },
      confirmButton = {
        TextButton(onClick = {
          val corrected = ContextMemoryPolicy.correct(entity, value, System.currentTimeMillis())
          if (corrected == null) invalid = true else {
            editing = null
            scope.launch { withContext(Dispatchers.IO) { ContextMemoryStore.replace(context, corrected) }; reload() }
          }
        }) { Text("Guardar") }
      },
    )
  }
}
