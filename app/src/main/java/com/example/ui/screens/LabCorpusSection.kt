package com.example.ui.screens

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
import androidx.compose.ui.platform.testTag
import com.example.lab.LabCorpus
import com.example.lab.LabRealProviders
import com.example.phone.PhoneCommandCodec
import com.example.phone.Simulation
import com.example.ui.components.SettingsDescription
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Evaluar el corpus con IA real» (docs/LAB.md): the versioned corpus through both paths, one phrase at a time. It says
 * how many calls it will make and asks first; it executes nothing, keeps nothing and can be cancelled at any moment.
 */
@Composable
internal fun LabCorpusSection(onMessage: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var job by remember { mutableStateOf<Job?>(null) }
  var progress by remember { mutableStateOf<String?>(null) }
  var asking by remember { mutableStateOf<Estimate?>(null) }
  var reports by remember { mutableStateOf<List<LabCorpus.Report>>(emptyList()) }
  DisposableEffect(Unit) { onDispose { job?.cancel() } }

  fun launched(failure: String, body: suspend () -> Unit) {
    if (job?.isActive == true) return
    job = scope.launch {
      try { body() } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { onMessage(failure) } finally { progress = null }
    }
  }

  if (!LabRealProviders.available(context)) return
  if (job?.isActive == true && progress != null) {
    Text(progress.orEmpty(), style = MaterialTheme.typography.bodyMedium)
    TextButton(onClick = { job?.cancel(); job = null; progress = null; onMessage("Evaluación cancelada.") },
      modifier = Modifier.testTag("lab_corpus_cancel")) { Text("Cancelar la evaluación") }
  } else OutlinedButton(onClick = {
    progress = "Contando las llamadas…"
    launched("No pude leer el corpus.") {
      val estimate = withContext(Dispatchers.Default) {
        val cases = LabCorpus.decode(context.assets.open(LabCorpus.ASSET).bufferedReader().use { it.readText() })
        Estimate(cases, LabCorpus.needingModel(cases) { LabCorpus.probe(true, it) }, LabCorpus.needingModel(cases) { LabCorpus.probe(false, it) })
      }
      asking = estimate
    }
  }, modifier = Modifier.testTag("lab_corpus")) { Text("Evaluar el corpus con IA real") }

  reports.forEach { report ->
    Text(report.summary(), style = MaterialTheme.typography.bodyMedium)
    report.failures()?.let { SettingsDescription("Llamadas sin respuesta: $it") }
    report.unread.takeIf { it.isNotEmpty() }?.let { SettingsDescription("Las leyó el teléfono porque ningún modelo dio una lectura válida: " + it.joinToString { said -> "«$said»" }) }
    report.wrong.take(MAX_SHOWN).forEach { run ->
      SettingsDescription("✗ «${run.case.turns.last()}» → ${run.got.decision.label}" +
        run.got.commands.takeIf { it.isNotEmpty() }?.joinToString(prefix = ": ", separator = " · ") { PhoneCommandCodec.summary(it) }.orEmpty() +
        (if (run.askedTooMuch) " · preguntó de más" else "") + (if (run.leftLocked) " · salió con el teléfono bloqueado" else "") +
        run.message?.let { " («$it»)" }.orEmpty())
    }
    if (report.wrong.size > MAX_SHOWN) SettingsDescription("Y ${report.wrong.size - MAX_SHOWN} más.")
  }

  asking?.let { estimate ->
    CarbonDialog(onDismissRequest = { asking = null },
      title = { Text("¿Evaluar ${estimate.cases.size} frases con IA real?") },
      text = { Text("Va a hacer al menos ${estimate.modelFirst + estimate.classic} llamadas a ${LabRealProviders.NAMES}: ${estimate.modelFirst} por «IA primero» " +
        "(hasta ${estimate.modelFirst * 2} si hay fallas) y ${estimate.classic} o más por «Clásica», que puede encadenar varias por frase. Consume cuota de tus claves. " +
        "Va despacio para respetar los límites gratuitos: puede tardar varios minutos. No se ejecuta nada y podés cancelar cuando quieras.") },
      confirmButton = { TextButton(onClick = {
        asking = null
        reports = emptyList()
        progress = "Empezando…"
        launched("La evaluación no pudo terminar.") {
          for (modelFirst in listOf(true, false)) {
            val label = if (modelFirst) "IA primero" else "Clásica"
            val providers = LabRealProviders.build(context, modelFirst)
            val runs = ArrayList<LabCorpus.Run>()
            for ((index, case) in estimate.cases.withIndex()) {
              currentCoroutineContext().ensureActive()
              progress = "$label: ${index + 1} de ${estimate.cases.size}"
              val said = progress
              // As a simulation: its failures and quotas are never the panel's.
              runs += withContext(Dispatchers.Default) { Simulation.run { LabCorpus.paced(case, providers) { millis ->
                if (millis > 10_000) progress = "$said · esperando el límite del proveedor"
                delay(millis)
              } } }
            }
            reports = reports + LabCorpus.Report(label, runs)
          }
        }
      }) { Text("Evaluar") } },
      dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancelar") } })
  }
}

private class Estimate(val cases: List<LabCorpus.Case>, val modelFirst: Int, val classic: Int)
private const val MAX_SHOWN = 40
