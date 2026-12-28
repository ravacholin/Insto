package com.example.ui.screens

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.lab.LabCorpusEvaluation
import com.example.lab.LabRealProviders
import com.example.phone.PhoneCommandCodec
import com.example.ui.components.SettingsDescription
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «Evaluar el corpus con IA real» (docs/LAB.md): the versioned corpus through both paths, one phrase at a time. It says
 * how many calls it will make and asks first; it executes nothing and can be cancelled at any moment. The evaluation
 * belongs to [LabCorpusEvaluation]: this only shows it, so leaving the screen does not stop it.
 */
@Composable
internal fun LabCorpusSection(onMessage: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val evaluation = remember(context) { LabCorpusEvaluation.of(context) }
  val state by evaluation.state.collectAsStateWithLifecycle()
  var counting by remember { mutableStateOf(false) }
  var asking by remember { mutableStateOf<LabCorpusEvaluation.Estimate?>(null) }

  fun background(failure: String, body: suspend () -> Unit) {
    scope.launch {
      try { withContext(Dispatchers.IO) { body() } } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) { onMessage(failure) }
    }
  }
  fun count(resume: Boolean) {
    if (counting) return
    counting = true
    background("No pude leer el corpus.") { try { asking = evaluation.estimate(resume) } finally { counting = false } }
  }
  LaunchedEffect(evaluation) { background("No pude leer la evaluación guardada.") { evaluation.load() } }

  if (state.running) {
    Text(state.progress.orEmpty(), style = MaterialTheme.typography.bodyMedium)
    SettingsDescription("Podés salir de esta pantalla. $INTERRUPTIBLE")
    TextButton(onClick = evaluation::cancel, modifier = Modifier.testTag("lab_corpus_cancel")) { Text("Cancelar la evaluación") }
  } else {
    state.notice?.let { SettingsDescription(it) }
    if (LabRealProviders.available(context)) {
      if (counting) Text("Contando las llamadas…", style = MaterialTheme.typography.bodyMedium)
      if (state.remaining > 0) OutlinedButton(onClick = { count(resume = true) }, enabled = !counting, modifier = Modifier.testTag("lab_corpus_continue")) {
        Text("Continuar la evaluación (faltan ${state.remaining})")
      }
      OutlinedButton(onClick = { count(resume = false) }, enabled = !counting, modifier = Modifier.testTag("lab_corpus")) { Text("Evaluar el corpus con IA real") }
    }
    if (state.reports.isNotEmpty()) TextButton(onClick = { background("No pude borrar la evaluación.") { evaluation.discard() } }) { Text("Borrar esta evaluación") }
  }

  state.reports.forEach { report ->
    Text(report.summary(), style = MaterialTheme.typography.bodyMedium)
    report.steps().forEach { SettingsDescription(it) }
    SettingsDescription(report.times())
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
      title = { Text(if (estimate.resume) "¿Continuar la evaluación con IA real?" else "¿Evaluar ${estimate.phrases / 2} frases con IA real?") },
      text = { Text((if (estimate.resume) "Faltan ${estimate.phrases} lecturas entre los dos caminos; las terminadas no se repiten. " else "") +
        "Va a hacer al menos ${estimate.modelFirst + estimate.classic} llamadas a ${LabRealProviders.NAMES}: ${estimate.modelFirst} por «IA primero» " +
        "(hasta ${estimate.modelFirst * 2} si hay fallas) y ${estimate.classic} o más por «Clásica», que puede encadenar varias por frase. Consume cuota de tus claves. " +
        "Va despacio para respetar los límites gratuitos: puede tardar varios minutos. No se ejecuta nada y podés cancelar cuando quieras. $INTERRUPTIBLE" +
        if (!estimate.resume && state.reports.isNotEmpty()) " Reemplaza la evaluación guardada." else "") },
      confirmButton = { TextButton(onClick = {
        asking = null
        if (!evaluation.start(estimate.resume)) onMessage("Ya hay una evaluación en curso.")
      }) { Text(if (estimate.resume) "Continuar" else "Evaluar") } },
      dismissButton = { TextButton(onClick = { asking = null }) { Text("Cancelar") } })
  }
}

private const val INTERRUPTIBLE = "Android puede interrumpirla si cierra Insto: lo terminado queda guardado y vas a poder continuar."
private const val MAX_SHOWN = 40
