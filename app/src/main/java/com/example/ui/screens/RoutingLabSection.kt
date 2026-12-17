package com.example.ui.screens

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Intent
import android.os.PersistableBundle
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.lab.LabDecision
import com.example.lab.LabExport
import com.example.lab.DecisionsModelComparison
import com.example.lab.LabRealProviders
import com.example.lab.LabStore
import com.example.lab.RoutingLab
import com.example.phone.ChosenDestination
import com.example.ui.RoutingLabAccess
import com.example.ui.components.CarbonTextField
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ajustes → Agente → Enrutamiento automático → Laboratorio de enrutamiento (1.85.0, docs/ENRUTAMIENTO-SEMANTICO.md): how
 * Insto would route a request, with the production pipeline in simulation ([RoutingLab]). Folded by default: nothing
 * of it is composed, read or built until the person opens it. It never analyzes while the person types.
 */
@Composable
internal fun RoutingLabSection(agent: String) {
  var open by remember { mutableStateOf(false) }
  TextButton(onClick = { open = !open }, modifier = Modifier.heightIn(min = 48.dp).testTag("routing_lab_toggle")) {
    Text((if (open) "Ocultar · " else "") + "Laboratorio de enrutamiento")
  }
  if (open) RoutingLabContent(agent)
}

@Composable
private fun RoutingLabContent(agent: String) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var text by remember { mutableStateOf("") }
  var chosen by remember { mutableStateOf(ChosenDestination.AUTO) }
  var full by remember { mutableStateOf(false) }
  var askFull by remember { mutableStateOf(false) }
  var examples by remember { mutableStateOf(false) }
  var busy by remember { mutableStateOf(false) }
  var report by remember { mutableStateOf<RoutingLab.Report?>(null) }
  var compared by remember { mutableStateOf<RoutingLab.Report?>(null) }
  var includeText by remember { mutableStateOf(false) }
  var saving by remember { mutableStateOf(false) }
  var notice by remember { mutableStateOf<String?>(null) }
  var askModels by remember { mutableStateOf(false) }
  var modelReport by remember { mutableStateOf<String?>(null) }

  fun analyze(request: String, destination: ChosenDestination, compare: Boolean = false) {
    if (request.isBlank() || busy) return
    busy = true
    notice = null
    scope.launch {
      try {
        val lab = withContext(Dispatchers.Default) { RoutingLabAccess.lab(context, full) }
        val first = withContext(Dispatchers.Default) { lab.analyze(request, destination) }
        report = first
        compared = if (compare) withContext(Dispatchers.Default) { lab.analyze(request, ChosenDestination.AUTO) } else null
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (error: Exception) {
        notice = "No se pudo analizar: ${error.message ?: error::class.simpleName}"
      } finally {
        busy = false
      }
    }
  }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SettingsDescription("Muestra cómo enrutaría Insto un pedido, con las mismas reglas que el panel, sin ejecutarlo ni " +
      "enviarlo: no abre ChatGPT, no escribe a $agent, no cambia lo aprendido ni el historial.")
    CarbonTextField(text, { text = it }, Modifier.fillMaxWidth().testTag("routing_lab_text"), label = { Text("Pedido a analizar") })
    TextButton(onClick = { examples = !examples }, modifier = Modifier.heightIn(min = 48.dp)) {
      Text(if (examples) "Ocultar ejemplos" else "Ejemplos")
    }
    if (examples) RoutingLab.EXAMPLES.forEach { example ->
      TextButton(onClick = { text = example; examples = false }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
        Text(example, Modifier.fillMaxWidth())
      }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      Text("Destino", Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
      DestinationSelector(chosen, agent, enabled = !busy, onChoose = { chosen = it })
    }
    SettingsSwitch("Análisis completo", full, { on -> if (on) askFull = true else full = false },
      if (full) "Usa ${LabRealProviders.NAMES}: envía el texto y consume cuota." else
        "Análisis local: reglas, gramática y lo aprendido, sin llamadas externas.",
      enabled = full || LabRealProviders.available(context))
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      OutlinedButton(onClick = { analyze(text.trim(), chosen) }, enabled = text.isNotBlank() && !busy,
        modifier = Modifier.testTag("routing_lab_analyze")) { Text(if (busy) "Analizando…" else "Analizar") }
      if (chosen != ChosenDestination.AUTO) TextButton(onClick = { analyze(text.trim(), chosen, compare = true) },
        enabled = text.isNotBlank() && !busy) { Text("Comparar con Auto") }
    }
    notice?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall) }

    report?.let { current ->
      Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }.testTag("routing_lab_report"),
        verticalArrangement = Arrangement.spacedBy(2.dp)) {
        RoutingLab.text(current, includeText = true).lines().drop(1).forEach {
          Text(it, style = MaterialTheme.typography.bodySmall)
        }
        current.notes.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
      }
      compared?.let { auto ->
        val same = auto.decision == current.decision && auto.destination == current.destination
        Text(if (same) "Auto decide lo mismo." else "Auto decide distinto:", style = MaterialTheme.typography.bodyMedium)
        if (!same) RoutingLab.text(auto, includeText = true).lines().drop(3).forEach {
          Text(it, style = MaterialTheme.typography.bodySmall)
        }
      }
      SettingsSwitch("Incluir el pedido al copiar", includeText, { includeText = it },
        "Apagado, el informe no lleva el texto del pedido ni sus parámetros.")
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = {
          val clip = ClipData.newPlainText("Laboratorio de enrutamiento", RoutingLab.text(current, includeText))
          if (includeText) clip.description.extras = PersistableBundle().apply {
            putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
          }
          context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
          notice = "Informe copiado."
        }) { Text("Copiar informe") }
        TextButton(onClick = { analyze(current.text, current.chosen) }, enabled = !busy) { Text("Repetir") }
        TextButton(onClick = { saving = !saving }) { Text("Guardar caso") }
      }
      if (saving) {
        SettingsDescription("Elegí qué esperabas. Guardar un caso no le enseña nada a Insto: queda en el Laboratorio " +
          "del Centro de salud para comparar.")
        listOf(LabDecision.CHATGPT to "ChatGPT", LabDecision.INSTINCT to agent, LabDecision.LOCAL to "El teléfono",
          LabDecision.DESTINATION to "Que me pregunte", LabDecision.REJECTED to "Nada (rechazo)").forEach { (decision, label) ->
          TextButton(onClick = {
            val case = RoutingLab.case(current, decision, LabStore.version(), System.currentTimeMillis(), LabStore.newId())
            saving = false
            scope.launch {
              val saved = withContext(Dispatchers.IO) { LabStore.of(context).save(case) }
              notice = if (saved) "Caso guardado." else "No se pudo guardar el caso."
            }
          }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("Esperado: $label", Modifier.fillMaxWidth()) }
        }
      }
    }
    if (LabRealProviders.available(context)) TextButton(onClick = { askModels = true }, enabled = !busy,
      modifier = Modifier.heightIn(min = 48.dp)) { Text("Comparar arquitecturas de Decisions") }
    modelReport?.let { report ->
      Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        report.lines().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
      }
    }
    TextButton(onClick = {
      scope.launch {
      val cases = withContext(Dispatchers.IO) { RoutingLab.cases(LabStore.of(context).read().cases) }
      if (cases.isEmpty()) { notice = "Todavía no guardaste casos de enrutamiento."; return@launch }
      runCatching {
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json")
          .putExtra(Intent.EXTRA_TEXT, LabExport.export(cases, anonymize = true))
          .putExtra(Intent.EXTRA_SUBJECT, "Insto: casos de enrutamiento"), "Exportar casos")
          .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
      }.onFailure { notice = "No hay una app para compartir el texto." }
      }
    }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Exportar casos anonimizados") }
  }

  if (askModels) CarbonDialog(onDismissRequest = { askModels = false },
    title = { Text("¿Comparar las arquitecturas de Decisions?") },
    text = { Text(LabRealProviders.comparisonDisclosure(DecisionsModelComparison.CORPUS.size)) },
    confirmButton = { TextButton(onClick = {
      askModels = false
      if (busy) return@TextButton
      busy = true
      notice = null
      scope.launch {
        try {
          val models = withContext(Dispatchers.Default) { LabRealProviders.decisionsModels(context) }
          val summaries = withContext(Dispatchers.IO) { DecisionsModelComparison(models).run(DecisionsModelComparison.CORPUS) }
          modelReport = DecisionsModelComparison.text(summaries)
        } catch (cancelled: CancellationException) {
          throw cancelled
        } catch (error: Exception) {
          notice = "No se pudo comparar: ${error.message ?: error::class.simpleName}"
        } finally {
          busy = false
        }
      }
    }) { Text("Autorizar y comparar") } },
    dismissButton = { TextButton(onClick = { askModels = false }) { Text("Cancelar") } })

  if (askFull) CarbonDialog(onDismissRequest = { askFull = false },
    title = { Text("¿Usar el análisis completo?") },
    text = { Text("El texto que analices se envía a ${LabRealProviders.NAMES} y cada análisis puede consumir cuota de " +
      "tus claves. Solo vale para esta pantalla.") },
    confirmButton = { TextButton(onClick = { full = true; askFull = false }) { Text("Autorizar") } },
    dismissButton = { TextButton(onClick = { askFull = false }) { Text("Cancelar") } })
}
