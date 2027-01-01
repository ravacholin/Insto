package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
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
import com.example.phone.nowcast.NowcastLabText
import com.example.phone.nowcast.NowcastProposal
import com.example.phone.nowcast.NowcastReplay
import com.example.phone.nowcast.NowcastRule
import com.example.phone.nowcast.NowcastRules
import com.example.phone.nowcast.NowcastScore
import com.example.phone.nowcast.RainNowcastScheduler
import com.example.phone.nowcast.RuleSet
import com.example.runCatchingCancellable
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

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
  var trial by remember { mutableStateOf(RainTrial()) }
  var scores by remember { mutableStateOf<Map<NowcastRule, NowcastScore>?>(null) }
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

  SettingsDescription("Lo que dijeron Rainbow, el radar y las demás fuentes alrededor de cada lluvia y cada aviso, para volver a decidir con otras reglas. " +
    "Se guarda en el teléfono y sin coordenadas. Probar acá no consulta nada ni cambia ningún aviso.")
  val shown = recorded ?: return
  SettingsDescription(NowcastLabText.stored(shown))

  SettingsGroupHeader("En sombra")
  SettingsDescription("Estas reglas calculan y registran, pero no avisan. Se comparan con la actual sobre los mismos episodios.")
  for (rule in NowcastRule.SHADOW) {
    val versus = shown.recording.versus[rule]
    Text("${rule.text}: ${rule.detail}.", style = MaterialTheme.typography.bodyMedium)
    SettingsDescription(NowcastLabText.verdict(NowcastProposal.of(versus)))
    if (versus != null && versus.current.rains > 0) SettingsDescription("${rule.text}. ${NowcastLabText.score(versus.own)}\nActual. ${NowcastLabText.score(versus.current)}")
  }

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
  else for ((rule, score) in measured) SettingsDescription("${if (rule == NowcastRule.CURRENT) "Rainbow, con la regla actual" else rule.text}. ${NowcastLabText.score(score)}")
  SettingsDescription("La lluvia se mide por la primera consulta en que Rainbow la marca, salvo que hayas contestado vos: favorece un poco a Rainbow.")
  TextButton(onClick = { clearing++ }) { Text("Borrar las grabaciones") }
}
