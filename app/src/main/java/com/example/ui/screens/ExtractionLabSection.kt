package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.example.ai.AiModelCatalog
import com.example.ai.AiReasoning
import com.example.lab.ExtractionModelComparison
import com.example.lab.LabRealProviders
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Centro de salud › Comparación de extracción (docs/MODELOS-IA.md): Gemini Helium against 3.5 Flash-Lite on the same
 * phrases and context. Nothing is sent before a dialog says what, to whom and how much; nothing is executed.
 */
@Composable
internal fun ExtractionLabSection() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var level by remember { mutableStateOf(AiModelCatalog.HELIUM.defaultReasoning ?: AiReasoning.MINIMAL) }
  var asking by remember { mutableStateOf(false) }
  var running by remember { mutableStateOf<Job?>(null) }
  var done by remember { mutableStateOf<Pair<Int, Int>?>(null) }
  var report by remember { mutableStateOf<String?>(null) }
  var notice by remember { mutableStateOf<String?>(null) }
  // The comparison needs the network: the screen stays on while it runs.
  val view = LocalView.current
  DisposableEffect(running) {
    view.keepScreenOn = running != null
    onDispose { view.keepScreenOn = false }
  }

  fun run() {
    if (running != null) return
    notice = null
    report = null
    running = scope.launch {
      try {
        val models = withContext(Dispatchers.Default) { LabRealProviders.extractionModels(context, level) }
        val summaries = withContext(Dispatchers.IO) {
          ExtractionModelComparison(models).run { answered, total -> done = answered to total }
        }
        report = ExtractionModelComparison.report(summaries)
      } catch (cancelled: CancellationException) {
        notice = "Comparación cancelada."
        throw cancelled
      } catch (error: Exception) {
        notice = "No se pudo comparar: ${error.message ?: error::class.simpleName}"
      } finally {
        running = null
      }
    }
  }

  Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SettingsDescription("Compara ${AiModelCatalog.HELIUM.label} con ${AiModelCatalog.FLASH_LITE_35.label} en la " +
      "extracción de órdenes: las mismas ${ExtractionModelComparison.CORPUS.size} frases de prueba, el mismo contexto " +
      "y resultados esperados fijos. Mide latencia (total, P50 y P95), precisión, respuestas válidas, errores y tokens.")
    SettingsDescription("Razonamiento de ${AiModelCatalog.HELIUM.label}")
    SettingsChoices(AiModelCatalog.HELIUM.reasoning, level, { if (running == null) level = it }, { it.label })
    val available = LabRealProviders.available(context)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      if (running != null) TextButton(onClick = { running?.cancel() }) { Text("Cancelar") }
      else TextButton(onClick = { asking = true }, enabled = available,
        modifier = Modifier.heightIn(min = 48.dp).testTag("extraction_compare")) { Text("Comparar") }
    }
    if (!available) SettingsDescription("Necesita una clave de Gemini.")
    done?.takeIf { running != null }?.let { (answered, total) ->
      Text("Respondidos: $answered/$total", style = MaterialTheme.typography.bodySmall,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    report?.let { text ->
      Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        text.lines().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
      }
      TextButton(onClick = {
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Comparación de extracción", text))
        notice = "Informe copiado."
      }) { Text("Copiar informe") }
    }
    notice?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall) }
  }

  if (asking) CarbonDialog(onDismissRequest = { asking = false },
    title = { Text("¿Comparar la extracción?") },
    text = { Text(LabRealProviders.extractionDisclosure(level)) },
    confirmButton = { TextButton(onClick = { asking = false; run() }) { Text("Autorizar y comparar") } },
    dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancelar") } })
}
