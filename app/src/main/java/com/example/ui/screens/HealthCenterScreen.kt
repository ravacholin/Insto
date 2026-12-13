package com.example.ui.screens

import android.app.Activity
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.phone.CapabilityHealthRuntime
import com.example.phone.HealthArea
import com.example.phone.HealthCatalog
import com.example.phone.HealthCheck
import com.example.phone.HealthDiagnostic
import com.example.phone.HealthEffect
import com.example.phone.HealthIssue
import com.example.phone.HealthOverview
import com.example.phone.HealthState
import com.example.phone.healthSettings
import com.example.phone.sanitizedReport
import com.example.ui.HealthFix
import com.example.ui.HealthFixes
import com.example.ui.PanelFix
import com.example.ui.PhoneReadiness
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsTopBar
import com.example.ui.theme.Button
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import com.example.ui.theme.scrollFade
import com.example.ui.theme.scrolledUnderLine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Centro de salud (1.53.0): its own screen, reached from Ajustes, from the badge of Inicio and by voice. First what
 * needs attention, each notice with the button that fixes it; then «Arreglar lo que se pueda», which runs every safe
 * repair at once; what the person turned off and what works, folded; the metrics and registers at the end.
 */
@Composable
internal fun HealthCenterScreen(onBack: () -> Unit, onOpenSection: (String) -> Unit) {
  BackHandler(onBack = onBack)
  val context = LocalContext.current
  val runtime = remember(context) { CapabilityHealthRuntime.start(context) }
  val engine = runtime.engine
  val scope = rememberCoroutineScope()
  val snapshot by engine.snapshots.collectAsStateWithLifecycle()
  var job by remember { mutableStateOf<Job?>(null) }
  var note by remember { mutableStateOf<String?>(null) }
  var consent by remember { mutableStateOf<HealthCheck?>(null) }
  // The checks a fix left the screen for: read again when the person comes back.
  var returning by remember { mutableStateOf<Set<String>>(emptySet()) }
  val scroll = rememberScrollState()

  fun work(task: suspend () -> String) {
    if (job != null) return
    job = scope.launch {
      try { note = task() } finally { job = null }
    }
  }

  suspend fun refresh(ids: Collection<String>) {
    ids.forEach { engine.check(it, refresh = true) }
  }

  val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { result ->
    val ids = returning
    returning = emptySet()
    val denied = result.filterValues { !it }.keys
    // Denied for good: Android shows no dialog any more, so its page for Insto is where it is given.
    val activity = context as? Activity
    if (denied.isNotEmpty() && activity != null && denied.none { ActivityCompat.shouldShowRequestPermissionRationale(activity, it) }) {
      runCatching { PhoneReadiness.appDetails(context) }
      returning = ids
      note = "Android ya no muestra el pedido: dalo en Permisos y volvé."
    }
    scope.launch { refresh(ids) }
  }

  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
    val ids = returning
    if (ids.isNotEmpty()) {
      returning = emptySet()
      scope.launch { refresh(ids) }
    }
  }

  fun apply(fix: HealthFix, ids: List<String>) {
    when (fix) {
      is HealthFix.Permissions -> { returning = ids.toSet(); permissions.launch(fix.permissions.toTypedArray()) }
      is HealthFix.Section -> onOpenSection(fix.key)
      is HealthFix.Panel -> when (val panel = fix.fix) {
        is PanelFix.OpenSettings -> onOpenSection(panel.key)
        else -> {
          returning = ids.toSet()
          if (!PhoneReadiness.open(context, panel)) note = "Android no pudo abrir esa pantalla."
        }
      }
      is HealthFix.Android -> {
        returning = ids.toSet()
        runCatching { context.startActivity(healthSettings(context, fix.target)) }
          .onFailure { note = "Android no pudo abrir esa pantalla." }
      }
      HealthFix.Repair -> work {
        val results = ids.map { engine.recover(it) }
        refresh(ids)
        when {
          results.any { it == true } -> "Reparado y verificado."
          results.any { it == false } -> "Lo intenté, pero todavía no se pudo verificar."
          else -> "Ya lo intenté hace poco: esperá un minuto y volvé a probar."
        }
      }
    }
  }

  val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri: Uri? ->
    if (uri == null) return@rememberLauncherForActivityResult
    scope.launch {
      val saved = withContext(Dispatchers.IO) {
        runCatching {
          context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
            val spotify = com.example.phone.SpotifyDiagnostics(context).report()
            it.write(engine.snapshots.value.sanitizedReport(System.currentTimeMillis(), engine.checks.keys, runtime.performance(), spotify))
          } != null
        }.getOrDefault(false)
      }
      note = if (saved) "Informe técnico guardado." else "No se pudo guardar el informe."
    }
  }

  LaunchedEffect(engine) { engine.load() }
  val now = System.currentTimeMillis()
  val checks = engine.checks
  val rows = checks.values.filterNot { it.id in HealthOverview.hidden }
    .associateWith { snapshot.diagnostics[it.id]?.at(now) ?: engine.result(it.id) }
  val overview = HealthOverview(rows.values)
  val lastCheck = rows.values.maxOfOrNull { it.checkedAt }?.takeIf { it > 0 }
  val issueIds = overview.issues.flatMap { issue -> issue.capabilities.map { it.id } }.toSet()

  fun label(id: String) = checks[id]?.label ?: HealthCatalog.label(id) ?: "Dispositivo"

  Column(Modifier.fillMaxSize()) {
    SettingsTopBar("Centro de salud", onBack = onBack)
    Box(Modifier.fillMaxSize().scrolledUnderLine(scroll, MaterialTheme.colorScheme.outlineVariant), contentAlignment = Alignment.TopCenter) {
      Column(
        Modifier.widthIn(max = 620.dp).fillMaxWidth().navigationBarsPadding()
          .scrollFade(scroll).verticalScroll(scroll).padding(start = 16.dp, end = 16.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        // 1. Summary and the general actions.
        Card(Modifier.fillMaxWidth().testTag("health_summary"), colors = CardDefaults.cardColors(
          containerColor = if (overview.issues.isEmpty()) MaterialTheme.colorScheme.secondaryContainer
            else MaterialTheme.colorScheme.errorContainer)) {
          Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            val count = overview.issues.size
            Text(if (count == 0) "Todo en orden" else if (count == 1) "1 cosa para revisar" else "$count cosas para revisar",
              style = MaterialTheme.typography.titleLarge)
            Text("Verificadas ${overview.verified} · Disponibles ${overview.available} · Sin comprobar ${overview.pendingOrLimited}" +
              if (overview.off.isEmpty()) "" else " · Apagadas por vos ${overview.off.size}", style = MaterialTheme.typography.bodyMedium)
            lastCheck?.let { Text("Última comprobación ${formatHealthTime(it)}", style = MaterialTheme.typography.bodySmall) }
          }
        }
        Button(onClick = { work { runtime.repairAll().sentence } }, enabled = job == null,
          modifier = Modifier.fillMaxWidth().testTag("health_repair_all")) { Text("Arreglar lo que se pueda") }
        SettingsDescription("Repara lo que Insto puede arreglar solo (reprogramar temporizadores, reconectar servicios, " +
          "rearmar la sincronización) y vuelve a comprobar todo. Lo que necesita tu permiso queda abajo, con su botón.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { work {
            val after = HealthOverview(engine.checkAll(refresh = true).filterKeys { it !in HealthOverview.hidden }.values)
            if (after.issues.isEmpty()) "Diagnóstico terminado: todo en orden." else "Diagnóstico terminado: ${after.issues.size} para revisar."
          } }, enabled = job == null) { Text("Diagnóstico completo") }
          OutlinedButton(onClick = { work {
            com.example.phone.AiHealthProbe.run(
              com.example.phone.GeminiSettings(context)::readKey,
              com.example.speech.GroqKeyStore(context)::readValue,
            )
          } }, enabled = job == null) { Text("Probar IA") }
        }
        if (job != null) TextButton(onClick = { job?.cancel() }) { Text("Cancelar") }
        note?.let { Text(it, modifier = Modifier.testTag("health_note")) }
        DoorbellMutedCard()

        // 2. What needs attention, by area, each with its fix.
        if (overview.issues.isNotEmpty()) {
          SettingsGroupHeader("Para revisar")
          overview.issues.groupBy { HealthCatalog.area(it.capabilities.first().id) }.toSortedMap().forEach { (area, issues) ->
            Text(area.label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            issues.forEach { issue ->
              IssueCard(issue, ::label, job == null, checks, onFix = { fix -> apply(fix, issue.capabilities.map { it.id }) },
                onCheck = { spec ->
                  if (spec.effect != HealthEffect.READ_ONLY) consent = spec
                  else work { refresh(issue.capabilities.map { it.id }); engine.result(spec.id).observation.code.detail }
                })
            }
          }
        }

        // 3. Turned off by the person.
        if (overview.off.isNotEmpty()) Folded("Desactivadas por vos (${overview.off.size})", "health_off") {
          SettingsDescription("No son fallas: las apagaste en Ajustes. Activalas cuando las quieras usar.")
          overview.off.sortedBy { label(it.id) }.forEach { row ->
            Row(verticalAlignment = Alignment.CenterVertically) {
              Text(label(row.id), Modifier.weight(1f))
              HealthFixes.section(row.id)?.let { key -> TextButton(onClick = { onOpenSection(key) }) { Text("Ajustes") } }
            }
          }
        }

        // 4. What works (or is still to be checked), by area.
        val rest = rows.filter { (spec, row) -> spec.id !in issueIds && row.state != HealthState.UNSUPPORTED && row.state != HealthState.OFF }
        Folded("Funciones (${rest.size})", "health_rest") {
          rest.entries.groupBy { HealthCatalog.area(it.key.id) }.toSortedMap().forEach { (area, entries) ->
            AreaRows(area, entries.map { it.key to it.value }, job == null, onFix = { fix, id -> apply(fix, listOf(id)) }) { spec ->
              if (spec.effect != HealthEffect.READ_ONLY) consent = spec
              else work { engine.check(spec.id, refresh = true).observation.code.detail }
            }
          }
        }
        if (overview.limits.isNotEmpty()) Folded("Límites del teléfono (${overview.limits.size})", "health_limits") {
          overview.limits.forEach { Text(label(it.id), style = MaterialTheme.typography.bodyMedium) }
        }

        // 5. Insto Lab (1.59.0): errors as reproducible cases, replayed without effects (docs/LAB.md).
        Folded("Laboratorio", "health_lab") { LabSection { note = it } }

        // 6. Metrics and registers.
        Folded("Métricas y registros", "health_metrics") {
          StabilitySection()
          SavedDataSection()
          PunctualitySection()
          MusicResolutionsSection()
          HorizontalDivider()
          LiveUpdatesHealthRow()
          StopwatchNotificationHealthRow()
          MissedRequestsHealthRow()
          AiShareHealthRow()
          Text(com.example.phone.WhatsAppReplyHealth.summary(com.example.phone.WhatsAppReplySettings.enabledNow,
            com.example.phone.WhatsAppReplyStore.shared.status(), System.currentTimeMillis()),
            style = MaterialTheme.typography.bodySmall)
          HolidaysHealthRow()
          rows.entries.firstOrNull { it.key.id == "ai.router" }?.value?.let { row ->
            Text("Router local: ${row.resolvedInterpretations} interpretaciones resueltas · ${row.semanticRejections} " +
              "rechazos por contenido · ${row.technicalFailures} fallos técnicos", style = MaterialTheme.typography.bodySmall)
          }
          rows.entries.firstOrNull { it.key.id == "instinct.publication" }?.value?.let { row ->
            Text("Acuses de ${com.example.phone.AgentIdentity.current}: ${row.successes} lotes confirmados · ${row.failures} fallos", style = MaterialTheme.typography.bodySmall)
          }
          VoiceLatencySection()
          // 1.80.0: Live and the chain of recordings in dictation, measured on this phone; no text.
          com.example.speech.DictationMetrics.shared.lines().forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
          LocalCountersSection()
          WeatherSourcesSection()
          SpeculationSection()
          ShadowRulesHealthSection()
          HorizontalDivider()
          IncidentHistory(snapshot.incidentGroups(), ::label)
          TextButton(onClick = { export.launch("insto-salud.json") }) { Text("Exportar informe técnico") }
        }
      }
    }
  }

  consent?.let { spec ->
    val effect = when (spec.effect) {
      HealthEffect.RESOURCE -> "La prueba consume recursos locales o del proveedor."
      HealthEffect.TEMPORARY_STATE -> "La prueba ocupa brevemente el micrófono. El audio se descarta."
      HealthEffect.INTERACTION -> "La prueba requiere tu participación."
      HealthEffect.EXTERNAL -> "La prueba produce un efecto en un sistema externo."
      HealthEffect.READ_ONLY -> "La prueba lee el estado de la función."
    }
    AlertDialog(onDismissRequest = { consent = null }, title = { Text(spec.label) }, text = { Text(effect) },
      confirmButton = { TextButton(onClick = {
        consent = null
        work { engine.check(spec.id, refresh = true, authorized = true).observation.code.detail }
      }) { Text("Autorizar prueba") } },
      dismissButton = { TextButton(onClick = { consent = null }) { Text("Cancelar") } })
  }
}

@Composable
private fun IssueCard(
  issue: HealthIssue,
  label: (String) -> String,
  idle: Boolean,
  checks: Map<String, HealthCheck>,
  onFix: (HealthFix) -> Unit,
  onCheck: (HealthCheck) -> Unit,
) {
  val first = issue.capabilities.first()
  val code = first.observation.code
  val fix = HealthFixes.fixFor(first.id, code, repairable = checks[first.id]?.recovery != null,
    sdk = android.os.Build.VERSION.SDK_INT)
  Card(Modifier.fillMaxWidth().testTag("health_issue_${issue.id}")) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
      Text(issue.label ?: label(first.id), style = MaterialTheme.typography.titleSmall)
      if (issue.capabilities.size > 1) Text(issue.capabilities.joinToString(" · ") { label(it.id) },
        style = MaterialTheme.typography.bodySmall)
      Text("${first.state.label}. ${code.detail}", style = MaterialTheme.typography.bodyMedium)
      if (!code.confirmed) Text("Causa sin confirmar", style = MaterialTheme.typography.bodySmall)
      if (fix == null) code.action?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
      if (first.consecutiveFailures > 1) Text("Falló ${first.consecutiveFailures} veces seguidas.", style = MaterialTheme.typography.bodySmall)
      Row(verticalAlignment = Alignment.CenterVertically) {
        fix?.let { Button(onClick = { onFix(it) }, enabled = idle || it !is HealthFix.Repair) { Text(it.label) } }
        // The active test that verifies this function, when there is one: a key or permission check cannot disprove
        // a failure seen while using it, so «Comprobar» would keep showing the failure even with the function working.
        (checks.values.firstOrNull { it.verifies == first.id } ?: checks[first.id])?.let { spec ->
          TextButton(enabled = idle, onClick = { onCheck(spec) }) { Text("Comprobar") }
        }
      }
    }
  }
}

@Composable
private fun AreaRows(
  area: HealthArea,
  entries: List<Pair<HealthCheck, HealthDiagnostic>>,
  idle: Boolean,
  onFix: (HealthFix, String) -> Unit,
  onCheck: (HealthCheck) -> Unit,
) {
  var open by rememberSaveable(area) { mutableStateOf(false) }
  val verified = entries.count { it.second.state == HealthState.VERIFIED }
  TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth()) {
    Text("${area.label} · ${entries.size}" + if (verified > 0) " ($verified verificadas)" else "", Modifier.fillMaxWidth())
  }
  if (!open) return
  entries.sortedBy { it.first.label }.forEach { (spec, row) ->
    Column(Modifier.fillMaxWidth().padding(start = 12.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(spec.label, style = MaterialTheme.typography.titleSmall)
      Text(if (row.state == HealthState.UNKNOWN) "Sin comprobar todavía" else row.state.label, style = MaterialTheme.typography.bodySmall)
      if (row.state == HealthState.LIMITED) Text(row.observation.code.detail, style = MaterialTheme.typography.bodySmall)
      // Limited is not a notice, but when it has a fix (location all the time) the button is here.
      val fix = if (row.state == HealthState.LIMITED) HealthFixes.fixFor(spec.id, row.observation.code,
        spec.recovery != null, android.os.Build.VERSION.SDK_INT) else null
      fix?.let { OutlinedButton(onClick = { onFix(it, spec.id) }) { Text(it.label) } }
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (row.checkedAt > 0) Text("Comprobada ${formatHealthTime(row.checkedAt)}", Modifier.weight(1f),
          style = MaterialTheme.typography.bodySmall)
        TextButton(enabled = idle, onClick = { onCheck(spec) }) { Text("Comprobar") }
      }
    }
  }
}

@Composable
private fun Folded(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
  var open by rememberSaveable(tag) { mutableStateOf(false) }
  HorizontalDivider()
  TextButton(onClick = { open = !open }, modifier = Modifier.fillMaxWidth().testTag(tag)) {
    Text((if (open) "Ocultar · " else "") + title, Modifier.fillMaxWidth())
  }
  if (open) Column(verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
}

@Composable
private fun IncidentHistory(groups: List<List<com.example.phone.HealthIncident>>, label: (String) -> String) {
  var open by rememberSaveable { mutableStateOf(false) }
  TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar incidentes" else "Historial de incidentes") }
  if (!open) return
  if (groups.isEmpty()) Text("Todavía no hay incidentes registrados.")
  groups.takeLast(12).asReversed().forEach { entries ->
    val details = entries.joinToString("\n") { entry ->
      val result = when (entry.recovery) {
        true -> "Recuperación verificada."
        false -> "Recuperación sin verificar."
        null -> entry.code.detail
      }
      "${label(entry.id)} · $result"
    }
    Text("${formatHealthTime(entries.last().at)} · $details", style = MaterialTheme.typography.bodySmall)
  }
}

internal fun formatHealthTime(at: Long): String =
  java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at))
