package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import com.example.ui.components.CarbonTextField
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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.lab.LabCapture
import com.example.lab.LabCase
import com.example.lab.LabCodec
import com.example.lab.LabComparison
import com.example.lab.LabDecision
import com.example.lab.LabExport
import com.example.lab.LabKind
import com.example.lab.LabOutcome
import com.example.lab.LabRealProviders
import com.example.lab.LabReplay
import com.example.lab.LabSimulator
import com.example.lab.LabStore
import com.example.phone.PanelHistory
import com.example.phone.PhoneCommandCodec
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Centro de salud › Laboratorio (1.59.0, docs/LAB.md): try a phrase without effects, keep cases, replay them, see what
 * differs and export them for a fix. The replay stops before execution; real providers only after the person
 * authorized them by name, for this screen only. Technical detail stays folded.
 */
@Composable
internal fun LabSection(onMessage: (String) -> Unit) {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  val store = remember(context) { LabStore.of(context) }
  val stored by store.updates.collectAsStateWithLifecycle()
  val state = stored ?: com.example.lab.LabState()
  var phrase by remember { mutableStateOf("") }
  var tried by remember { mutableStateOf<Pair<String, LabSimulator.Simulation>?>(null) }
  var busy by remember { mutableStateOf(false) }
  // Real providers: off by default, on only after the dialog, and only while this screen lives.
  var realAuthorized by remember { mutableStateOf(false) }
  var askReal by remember { mutableStateOf(false) }
  var exporting by remember { mutableStateOf<List<LabCase>?>(null) }
  var confirmClear by remember { mutableStateOf(false) }
  var openCase by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(store) { withContext(Dispatchers.IO) { runCatching { store.read() } } }

  fun persist(message: String?, change: (com.example.lab.LabState) -> com.example.lab.LabState) {
    scope.launch {
      val ok = withContext(Dispatchers.IO) { runCatching { store.update(change = change) }.getOrDefault(false) }
      if (!ok) onMessage("No pude guardar el Laboratorio.") else message?.let(onMessage)
    }
  }

  fun save(case: LabCase, message: String) {
    scope.launch {
      val ok = withContext(Dispatchers.IO) { runCatching { store.save(case) }.getOrDefault(false) }
      onMessage(if (ok) message else "No pude guardar el caso.")
    }
  }

  fun providers(): LabSimulator.Providers? = if (realAuthorized) LabRealProviders.build(context) else null

  fun replay(cases: List<LabCase>) {
    if (busy || cases.isEmpty()) return
    busy = true
    scope.launch {
      try {
        val real = providers()
        val replayed = withContext(Dispatchers.Default) {
          cases.map { LabReplay.replay(it, real, LabStore.version(), System.currentTimeMillis()) }
        }
        persist("Reproducidos: ${replayed.size}. " + replayed.groupingBy { it.status.label }.eachCount()
          .entries.joinToString(" · ") { "${it.value} ${it.key}" }) { s ->
          s.copy(cases = s.cases.map { old -> replayed.firstOrNull { it.id == old.id } ?: old })
        }
      } finally { busy = false }
    }
  }

  SettingsDescription("Convertí errores reales en casos que se pueden reproducir. La simulación interpreta la frase " +
    "como el panel, pero se detiene antes de ejecutar: no toca el teléfono, ni ${com.example.phone.AgentIdentity.current}, ni lo que aprendiste.")

  // Try a phrase.
  CarbonTextField(phrase, { phrase = it }, Modifier.fillMaxWidth().testTag("lab_phrase"), singleLine = true,
    label = { Text("Probar una frase") })
  Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = {
      val text = phrase.trim()
      if (text.isEmpty() || busy) return@OutlinedButton
      busy = true
      scope.launch {
        try {
          val real = providers()
          val now = System.currentTimeMillis()
          val simulation = withContext(Dispatchers.Default) {
            LabSimulator(real ?: LabSimulator.Providers.OFFLINE, LabSimulator.fixedClock(now)).simulate(text)
          }
          com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.LAB_SIMULATED)
          tried = text to simulation
        } finally { busy = false }
      }
    }, enabled = !busy) { Text("Probar sin efectos") }
    if (LabRealProviders.available(context)) TextButton(onClick = { if (realAuthorized) realAuthorized = false else askReal = true }) {
      Text(if (realAuthorized) "Volver a determinista" else "Usar IA real")
    }
  }
  if (realAuthorized) SettingsDescription("Interpretación real con ${LabRealProviders.NAMES}. Cada prueba puede consumir cuota.")
  tried?.let { (text, simulation) ->
    Text("«$text» → ${describe(simulation.outcome)}", style = MaterialTheme.typography.bodyMedium)
    simulation.message?.let { SettingsDescription(it) }
    SettingsDescription("Solo interpretación: no prueba que el teléfono lo ejecute bien.")
    TechnicalDetail("Detalle técnico") {
      Text("Etapas: " + simulation.stages.joinToString(" › "), style = MaterialTheme.typography.bodySmall)
      Text("Latencia: ${simulation.latencyMillis} ms", style = MaterialTheme.typography.bodySmall)
      simulation.planSteps?.let { Text("Plan de $it pasos aceptado por el flujo.", style = MaterialTheme.typography.bodySmall) }
      simulation.policies.forEach { p ->
        Text("${p.capability}: evidencia ${p.evidence} · ${if (p.observable) "observable" else "no observable"} · " +
          "espera ${p.settleMillis} ms · reintento ${p.retry}", style = MaterialTheme.typography.bodySmall)
      }
      simulation.error?.let { Text("Error: $it", style = MaterialTheme.typography.bodySmall) }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
      TextButton(onClick = {
        val case = LabCapture.fromTry(text, simulation, LabKind.PROTECT, LabStore.version(), System.currentTimeMillis(), LabStore.newId())
        save(case, "Guardado para proteger este resultado.")
        tried = null
      }) { Text("Era correcto") }
      TextButton(onClick = {
        val case = LabCapture.fromTry(text, simulation, LabKind.WRONG_INTENT, LabStore.version(), System.currentTimeMillis(), LabStore.newId())
        save(case, "Guardado. Abrilo para definir lo esperado.")
        openCase = case.id
        tried = null
      }) { Text("Estaba mal") }
    }
  }

  LabCorpusSection(onMessage)

  // Recent history: a row as a case.
  TechnicalDetail("Guardar desde el historial") {
    var rows by remember { mutableStateOf<List<PanelHistory.Entry>>(emptyList()) }
    LaunchedEffect(Unit) { rows = withContext(Dispatchers.IO) { runCatching { PanelHistory.recent(context, 10) }.getOrDefault(emptyList()) } }
    if (rows.isEmpty()) SettingsDescription("No hay acciones recientes.")
    rows.forEach { entry ->
      Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(entry.summary, Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
        TextButton(onClick = {
          val case = LabCapture.fromHistory(entry, LabStore.version(), System.currentTimeMillis(), LabStore.newId(), phrase.trim().ifBlank { null })
          save(case.copy(correctedText = case.text), "Guardado como caso. El historial no guarda la frase: escribila arriba " +
            "antes de guardar para poder reproducirlo.")
        }) { Text("Caso") }
      }
    }
  }

  // Cases.
  HorizontalDivider()
  Text("Casos (${state.cases.size} de ${LabCodec.MAX_CASES})", style = MaterialTheme.typography.labelLarge)
  if (state.cases.isEmpty()) SettingsDescription("Todavía no guardaste casos. Usá «Caso» en «Aprendizaje», en el historial o arriba.")
  state.cases.forEach { case ->
    val open = openCase == case.id
    TextButton(onClick = { openCase = if (open) null else case.id }, modifier = Modifier.fillMaxWidth().testTag("lab_case")) {
      Text("${case.status.label} · ${case.kind.label} · ${case.replayText ?: "(sin frase)"}", Modifier.fillMaxWidth())
    }
    if (open) CaseDetail(case, busy,
      onReplay = { replay(listOf(case)) },
      onExpect = { expected -> persist("Lo esperado quedó guardado.") { s ->
        s.copy(cases = s.cases.map { if (it.id == case.id) it.copy(expected = expected, correctionVersion = it.correctionVersion + 1,
          status = com.example.lab.LabStatus.PENDING) else it })
      } },
      onCorrectText = { corrected -> persist("La frase corregida quedó guardada.") { s ->
        s.copy(cases = s.cases.map { if (it.id == case.id) it.copy(correctedText = corrected, kind = if (it.kind == LabKind.NOT_UNDERSTOOD)
          LabKind.WRONG_TRANSCRIPTION else it.kind) else it })
      } },
      onExport = { exporting = listOf(case) },
      onDelete = { persist("Caso borrado.") { s -> s.copy(cases = s.cases.filter { it.id != case.id }) } })
  }
  if (state.cases.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    OutlinedButton(onClick = { replay(state.cases) }, enabled = !busy) { Text(if (realAuthorized) "Correr todos" else "Correr determinista") }
    TextButton(onClick = { exporting = state.cases }) { Text("Exportar") }
    TextButton(onClick = { confirmClear = true }) { Text("Borrar todo", color = MaterialTheme.colorScheme.error) }
  }

  // Settings.
  TechnicalDetail("Privacidad y retención") {
    SettingsSwitch("Guardar la frase original", state.keepText, { on -> persist(null) { it.copy(keepText = on) } },
      "Apagado: el caso guarda solo la frase corregida que escribas.")
    SettingsSwitch("Captura automática", state.autoCapture, { on -> persist(null) { it.copy(autoCapture = on) } },
      "Guarda solo los pedidos que «Aprendizaje» admite. Apagada por defecto.")
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      LabCodec.RETENTION_CHOICES.forEach { days ->
        TextButton(onClick = { persist("Los casos duran $days días.") { it.copy(retentionDays = days) } }) {
          Text((if (state.retentionDays == days) "• " else "") + "$days días")
        }
      }
    }
  }

  if (askReal) CarbonDialog(onDismissRequest = { askReal = false },
    title = { Text("¿Usar IA real?") },
    text = { Text("Las pruebas van a usar ${LabRealProviders.NAMES}. Puede consumir cuota de tus claves. Solo se " +
      "interpreta: no se ejecuta nada. Vale mientras estés en esta pantalla.") },
    confirmButton = { TextButton(onClick = { realAuthorized = true; askReal = false }) { Text("Autorizar") } },
    dismissButton = { TextButton(onClick = { askReal = false }) { Text("Cancelar") } })

  exporting?.let { cases -> ExportDialog(cases, onDismiss = { exporting = null }) { text ->
    exporting = null
    runCatching {
      context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("application/json")
        .putExtra(Intent.EXTRA_TEXT, text).putExtra(Intent.EXTRA_SUBJECT, "Insto Lab"), "Compartir casos")
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.onFailure { onMessage("No hay una app para compartir el texto.") }
  } }

  if (confirmClear) CarbonDialog(onDismissRequest = { confirmClear = false },
    title = { Text("¿Borrar todos los casos?") },
    text = { Text("Se borran del teléfono. No afecta frases aprendidas ni el historial.") },
    confirmButton = { TextButton(onClick = {
      confirmClear = false
      scope.launch {
        val ok = withContext(Dispatchers.IO) { runCatching { store.clear() }.getOrDefault(false) }
        onMessage(if (ok) "Casos borrados." else "No pude borrar los casos.")
      }
    }) { Text("Borrar", color = MaterialTheme.colorScheme.error) } },
    dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancelar") } })
}

private fun describe(outcome: LabOutcome): String = outcome.decision.label +
  outcome.commands.takeIf { it.isNotEmpty() }?.joinToString(prefix = ": ", separator = " · ") {
    runCatching { PhoneCommandCodec.summary(it) }.getOrDefault("?")
  }.orEmpty()

@Composable
private fun CaseDetail(case: LabCase, busy: Boolean, onReplay: () -> Unit, onExpect: (LabOutcome) -> Unit,
  onCorrectText: (String) -> Unit, onExport: () -> Unit, onDelete: () -> Unit) {
  val scope = rememberCoroutineScope()
  var other by remember(case.id) { mutableStateOf("") }
  var corrected by remember(case.id) { mutableStateOf(case.correctedText.orEmpty()) }
  Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
    Text("Esperado: " + (case.expected?.let(::describe) ?: "sin definir"), style = MaterialTheme.typography.bodySmall)
    case.observed?.let { Text("Obtenido al guardar: " + describe(it), style = MaterialTheme.typography.bodySmall) }
    case.observedResult?.let { Text("Ejecución: $it", style = MaterialTheme.typography.bodySmall) }
    if (case.kind.stage == LabKind.Stage.EXECUTION) SettingsDescription("Es un caso de ejecución: reproducirlo compara la " +
      "interpretación, no lo que hizo el teléfono. Validalo en el teléfono.")
    val last = case.runs.lastOrNull()
    if (last != null && case.expected != null) {
      val diff = LabComparison.differences(case.expected!!, last.outcome)
      Text("Última reproducción (${last.version}, ${last.mode}): " + if (diff.isEmpty()) "coincide" else "difiere",
        style = MaterialTheme.typography.bodySmall)
      TechnicalDetail("Diferencias y etapas") {
        diff.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
        Text("Etapas: " + last.stages.joinToString(" › "), style = MaterialTheme.typography.bodySmall)
        last.error?.let { Text("Error: $it", style = MaterialTheme.typography.bodySmall) }
        Text("Corridas: " + case.runs.joinToString(" ") { if (it.matched == true) "✓" else if (it.matched == false) "✗" else "–" },
          style = MaterialTheme.typography.bodySmall)
      }
    }
    // Defining the expectation: by meaning, never by the card's text.
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      TextButton(onClick = { onExpect(LabOutcome(LabDecision.REJECTED)) }) { Text("Esperado: rechazo") }
      TextButton(onClick = { onExpect(LabOutcome(LabDecision.INSTINCT)) }) { Text("Esperado: ${com.example.phone.AgentIdentity.current}") }
      TextButton(onClick = { onExpect(LabOutcome(LabDecision.CHATGPT)) }) { Text("Esperado: ChatGPT") }
    }
    CarbonTextField(other, { other = it }, Modifier.fillMaxWidth(), singleLine = true,
      label = { Text("Esperado: lo que Insto entiende con…") })
    TextButton(onClick = {
      val text = other.trim()
      if (text.isEmpty()) return@TextButton
      scope.launch {
        val simulation = withContext(Dispatchers.Default) {
          LabSimulator(LabSimulator.Providers.OFFLINE, LabSimulator.fixedClock(case.simulatedNow)).simulate(text)
        }
        if (simulation.outcome.decision != LabDecision.FAILURE) onExpect(simulation.outcome)
      }
    }) { Text("Usar como esperado") }
    if (case.kind == LabKind.NOT_UNDERSTOOD || case.kind == LabKind.WRONG_TRANSCRIPTION) {
      CarbonTextField(corrected, { corrected = it }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Lo que dijiste en realidad (transcripción)") })
      TextButton(onClick = { corrected.trim().takeIf { it.isNotEmpty() }?.let(onCorrectText) }) { Text("Guardar transcripción") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      TextButton(onClick = onReplay, enabled = !busy && case.replayText != null) { Text("Reproducir") }
      TextButton(onClick = onExport) { Text("Exportar") }
      TextButton(onClick = onDelete) { Text("Borrar", color = MaterialTheme.colorScheme.error) }
    }
  }
}

@Composable
private fun ExportDialog(cases: List<LabCase>, onDismiss: () -> Unit, onShare: (String) -> Unit) {
  var anonymize by remember { mutableStateOf(true) }
  val text = remember(cases, anonymize) { LabExport.export(cases, anonymize) }
  CarbonDialog(onDismissRequest = onDismiss,
    title = { Text("Exportar ${cases.size} ${if (cases.size == 1) "caso" else "casos"}") },
    text = {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        SettingsSwitch("Anonimizar contactos, números y lugares", anonymize, { anonymize = it })
        SettingsDescription("Vista previa: es exactamente lo que se comparte.")
        Text(text, Modifier.heightIn(max = 240.dp).verticalScroll(rememberScrollState()), style = MaterialTheme.typography.bodySmall)
      }
    },
    confirmButton = { TextButton(onClick = { onShare(text) }) { Text("Compartir") } },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } })
}

@Composable
private fun TechnicalDetail(title: String, content: @Composable () -> Unit) {
  var open by remember { mutableStateOf(false) }
  TextButton(onClick = { open = !open }) { Text((if (open) "Ocultar · " else "") + title) }
  if (open) Column(verticalArrangement = Arrangement.spacedBy(2.dp)) { content() }
}
