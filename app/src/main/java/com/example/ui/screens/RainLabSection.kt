package com.example.ui.screens

import android.content.ClipData
import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.BuildConfig
import com.example.phone.nowcast.NowcastExport
import com.example.phone.nowcast.NowcastLabText
import com.example.phone.nowcast.NowcastProposal
import com.example.phone.nowcast.NowcastReplay
import com.example.phone.nowcast.NowcastRule
import com.example.phone.nowcast.NowcastRules
import com.example.phone.nowcast.NowcastTally
import com.example.phone.nowcast.RainNowcastScheduler
import com.example.phone.nowcast.RuleSet
import com.example.runCatchingCancellable
import com.example.ui.theme.CarbonDialog
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How much of the file is shown before sharing it. */
private const val PREVIEW = 2_000

/** What can be changed to replay: only for here, never for the notices. */
private data class RainTrial(val strong: Double = NowcastRules.STRONG_MM_H, val agree: Int = NowcastRules.AROUND_AGREE, val lead: Long = NowcastRules.LEAD_MAX, val every: Long? = null) {
  val rules get() = RuleSet(strong = strong, aroundAgree = agree, leadMax = lead)
}

/**
 * Centro de salud › Laboratorio › Lluvia (1.118.0, docs/WEATHER-SMN.md): the recorded episodes, decided again with each
 * rule. It asks nobody and changes no notice.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RainLabSection(onMessage: (String) -> Unit) {
  val context = LocalContext.current.applicationContext
  var revision by remember { mutableIntStateOf(0) }
  var clearing by remember { mutableIntStateOf(0) }
  var recorded by remember { mutableStateOf<RainNowcastScheduler.Recorded?>(null) }
  var exporting by remember { mutableIntStateOf(0) }
  var exported by remember { mutableStateOf<String?>(null) }
  var sharing by remember { mutableStateOf<String?>(null) }
  var trial by remember { mutableStateOf(RainTrial()) }
  var scores by remember { mutableStateOf<Map<NowcastRule, NowcastTally>?>(null) }
  LaunchedEffect(revision) { recorded = withContext(Dispatchers.IO) { runCatchingCancellable { RainNowcastScheduler.recorded(context) }.getOrNull() } }
  LaunchedEffect(recorded, trial) {
    scores = null
    val episodes = recorded?.episodes?.takeIf { it.isNotEmpty() } ?: return@LaunchedEffect
    scores = withContext(Dispatchers.Default) { NowcastRule.entries.associateWith { NowcastReplay.compare(episodes, it, trial.rules, trial.every) } }
  }
  LaunchedEffect(clearing) {
    if (clearing == 0) return@LaunchedEffect
    val done = withContext(Dispatchers.IO) { runCatchingCancellable { RainNowcastScheduler.clearRecorded(context) }.getOrDefault(false) }
    onMessage(if (done) "Grabaciones de lluvia borradas." else "No se pudieron borrar.")
    revision++
  }

  LaunchedEffect(exporting) {
    val source = recorded?.takeIf { exporting > 0 } ?: return@LaunchedEffect
    exported = withContext(Dispatchers.Default) { runCatchingCancellable {
      NowcastExport.json(source.recording, source.episodes, "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})",
        withContext(Dispatchers.IO) { RainNowcastScheduler.state(context) }, System.currentTimeMillis()).toString() }.getOrNull() }
    if (exported == null) onMessage("No se pudo armar el diagnóstico.")
  }
  LaunchedEffect(sharing) {
    val text = sharing ?: return@LaunchedEffect
    val uri = withContext(Dispatchers.IO) { runCatchingCancellable { RainNowcastScheduler.exportFile(context).let { file ->
      file.writeText(text)
      FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    } }.getOrNull() }
    sharing = null
    if (uri == null) onMessage("No se pudo guardar el diagnóstico para compartirlo.")
    else runCatching {
      context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json").putExtra(Intent.EXTRA_STREAM, uri)
        .putExtra(Intent.EXTRA_SUBJECT, "Insto: diagnóstico de lluvia").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        .also { it.clipData = ClipData.newRawUri(null, uri) }, "Compartir el diagnóstico").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }.onFailure { onMessage("No hay una app para compartir el archivo.") }
  }
  exported?.let { text ->
    CarbonDialog(onDismissRequest = { exported = null },
      title = { Text("Exportar diagnóstico") },
      text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingsDescription(NowcastLabText.export(recorded?.episodes.orEmpty().size, recorded?.episodes.orEmpty().sumOf { it.frames.size }, text.length))
        Text(text.take(PREVIEW), Modifier.heightIn(max = 160.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
      } },
      confirmButton = { TextButton(onClick = { sharing = text; exported = null }) { Text("Compartir") } },
      dismissButton = { TextButton(onClick = { exported = null }) { Text("Cancelar") } })
  }

  SettingsDescription("Lo que dijeron Rainbow, el radar y las demás fuentes alrededor de cada lluvia y cada aviso, para volver a decidir con otras reglas. " +
    "Se guarda en el teléfono y sin coordenadas, y no sale de ahí salvo que lo exportes. Probar acá no consulta nada ni cambia ningún aviso.")
  val shown = recorded ?: return
  SettingsDescription(NowcastLabText.stored(shown))

  SettingsGroupHeader("En sombra")
  SettingsDescription("Estas reglas calculan y registran, pero no avisan. Se comparan con la actual sobre los mismos episodios.")
  for (rule in NowcastRule.SHADOW) {
    val versus = shown.recording.versus[rule]
    Text("${rule.text}: ${rule.detail}.", style = MaterialTheme.typography.bodyMedium)
    SettingsDescription(NowcastLabText.verdict(NowcastProposal.of(versus)))
    if (versus != null && versus.current.by.values.any { it.rains > 0 }) SettingsDescription("${rule.text}\n${NowcastLabText.tally(versus.own)}\nRegla actual\n${NowcastLabText.tally(versus.current)}")
  }
  NowcastLabText.stations(shown.episodes)?.let { SettingsDescription(it) }
  NowcastLabText.idle(shown.episodes)?.let { SettingsDescription(it) }

  if (shown.episodes.isEmpty()) {
    if (shown.recording.frames.isNotEmpty()) TextButton(onClick = { clearing++ }) { Text("Borrar las grabaciones") }
    return
  }
  SettingsGroupHeader("Reproducir los episodios")
  @Composable fun <T> Choice(title: String, options: List<Pair<String, T>>, current: T, tag: String, pick: (T) -> Unit) {
    SettingsDescription(title)
    FlowRow(Modifier.fillMaxWidth().testTag(tag), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      for ((text, value) in options) if (value == current) OutlinedButton(onClick = {}) { Text("✓ $text") } else TextButton(onClick = { pick(value) }) { Text(text) }
    }
  }
  Choice("Sale sin confirmar desde", listOf("1,5 mm/h" to 1.5, "2,5 mm/h" to 2.5, "5 mm/h" to 5.0), trial.strong, "rain_lab_strong") { trial = trial.copy(strong = it) }
  Choice("Puntos que tienen que coincidir, de 5", listOf("2" to 2, "3" to 3, "4" to 4), trial.agree, "rain_lab_agree") { trial = trial.copy(agree = it) }
  Choice("Avisa hasta con", listOf("15 min" to 15, "25 min" to 25, "35 min" to 35).map { it.first to it.second * NowcastRules.MINUTE }, trial.lead, "rain_lab_lead") { trial = trial.copy(lead = it) }
  Choice("Consultas", listOf("Las grabadas" to null, "Cada 10 min" to NowcastRules.ATTENTIVE, "Cada 20 min" to NowcastRules.CALM), trial.every, "rain_lab_every") { trial = trial.copy(every = it) }
  SettingsDescription("Solo se pueden quitar consultas de lo grabado. Lo que habría dicho una consulta que no se hizo no se puede saber.")
  val measured = scores
  if (measured == null) SettingsDescription("Reproduciendo…")
  else for ((rule, score) in measured) SettingsDescription("${if (rule == NowcastRule.CURRENT) "Rainbow, con la regla actual" else rule.text}\n${NowcastLabText.tally(score)}")
  SettingsDescription("Si llovió lo decís vos; si no, la estación del SMN, y si no, Rainbow, que es solo una estimación y favorece a la regla actual. " +
    "La anticipación estimada se cuenta hasta la primera consulta en que Rainbow marca la lluvia. Para comparar dos reglas se usa otra cosa: cuánto antes avisó una que la otra de la misma lluvia confirmada.")
  OutlinedButton(modifier = Modifier.testTag("rain_lab_export"), enabled = exported == null, onClick = { exporting++ }) { Text("Exportar diagnóstico") }
  TextButton(onClick = { clearing++ }) { Text("Borrar las grabaciones") }
}
