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
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.HorizontalDivider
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
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import com.example.ui.components.CarbonStatus
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.carbonPlate
import com.example.ui.theme.carbonRule
import com.example.ui.theme.carbonWell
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
    // A rain notice that was blocked may go out now (1.118.0).
    if ("rainbow.key" in ids) withContext(Dispatchers.IO) { runCatching { com.example.phone.nowcast.RainNowcastScheduler.rearm(context.applicationContext) } }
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
            it.write(runtime.technicalReport())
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
  val overview = runtime.overview(checks.keys, snapshot, now)
  val changes = remember(snapshot) {
    com.example.phone.HealthReport.changes(snapshot, engine.release, checks.keys).filter { it.worse && it.id in checks }
  }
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
        FirstTryHealthRow()
        // 1. Summary and the general actions. 1.81.0 (Carbon 3.0): an instrument, not a coloured card: the count of
        // what needs a look as the page's figure, the state as Carbon Alive draws it, and four readouts below.
        HealthSummary(overview, lastCheck, working = job != null)
        Button(onClick = { work { runtime.repairAll().sentence } }, enabled = job == null,
          modifier = Modifier.fillMaxWidth().testTag("health_repair_all")) { Text("Arreglar lo que se pueda") }
        SettingsDescription("Repara lo que Insto puede arreglar solo (reprogramar temporizadores, reconectar servicios, " +
          "rearmar la sincronización) y vuelve a comprobar todo. Lo que necesita tu permiso queda abajo, con su botón.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          OutlinedButton(onClick = { work {
            engine.checkAll(refresh = true)
            val after = runtime.overview()
            if (after.issues.isEmpty()) "Diagnóstico terminado: sin problemas activos." else "Diagnóstico terminado: ${after.issues.size} para revisar."
          } }, enabled = job == null) { Text("Diagnóstico completo") }
          OutlinedButton(onClick = { work {
            val gemini = com.example.phone.GeminiSettings(context)
            com.example.phone.AiHealthProbe.run(
              gemini::readKey,
              com.example.speech.GroqKeyStore(context)::readValue,
              decisionsMode = gemini::decisionsMode,
            )
          } }, enabled = job == null) { Text("Probar IA") }
        }
        if (job != null) TextButton(onClick = { job?.cancel() }) { Text("Cancelar") }
        note?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = InstoCarbon.Content.secondary,
          modifier = Modifier.testTag("health_note")) }
        DoorbellMutedCard()
        FullBackupDueRow { onOpenSection("backup") }

        // 2. What needs attention, by area, each with its fix.
        if (overview.issues.isNotEmpty()) {
          SettingsGroupHeader("Para revisar")
          overview.issues.groupBy { HealthCatalog.area(it.capabilities.first().id) }.toSortedMap().forEach { (area, issues) ->
            Text(area.label, style = MaterialTheme.typography.labelLarge, color = InstoCarbon.Content.secondary,
              modifier = Modifier.padding(top = InstoCarbon.Space.s))
            issues.forEach { issue ->
              IssueCard(issue, ::label, job == null, checks, onFix = { fix -> apply(fix, issue.capabilities.map { it.id }) },
                onCheck = { spec ->
                  if (spec.effect != HealthEffect.READ_ONLY) consent = spec
                  else work { refresh(issue.capabilities.map { it.id }); runtime.overview().assessments.getValue(spec.id).reason }
                })
            }
          }
        }
        // 1.103.0: what is worth knowing and is not a notice.
        if (changes.isNotEmpty()) Folded("Empeoró con la versión (${changes.size})", "health_regressions") {
          changes.forEach { Text(com.example.phone.HealthReport.describe(it).replaceBefore(':', label(it.id)),
            style = MaterialTheme.typography.bodyMedium) }
        }
        if (overview.isolated.isNotEmpty()) Folded("Fallas aisladas (${overview.isolated.size})", "health_isolated") {
          SettingsDescription("Pasaron una vez o duran un momento. Si se repiten, suben a «Para revisar».")
          overview.isolated.forEach { row ->
            Text(label(row.id), style = MaterialTheme.typography.titleSmall)
            Text(overview.assessments.getValue(row.id).reason, style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.secondary)
          }
        }
        if (overview.recovered.isNotEmpty()) Folded("Se recuperaron (${overview.recovered.size})", "health_recovered") {
          overview.recovered.forEach { row ->
            Text("${label(row.id)} · volvió a funcionar ${row.recoveredAt?.let(::formatHealthTime).orEmpty()}, después de " +
              "${row.recoveredStreak} fallos seguidos", style = MaterialTheme.typography.bodySmall)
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
            AreaRows(area, entries.map { it.key to it.value }, overview.assessments, job == null, onFix = { fix, id -> apply(fix, listOf(id)) }) { spec ->
              if (spec.effect != HealthEffect.READ_ONLY) consent = spec
              else work { engine.check(spec.id, refresh = true); runtime.overview().assessments.getValue(spec.id).reason }
            }
          }
        }
        if (overview.limits.isNotEmpty()) Folded("Límites del teléfono (${overview.limits.size})", "health_limits") {
          overview.limits.forEach { Text(label(it.id), style = MaterialTheme.typography.bodyMedium) }
        }

        // 1.118.0: «Lluvia inminente», as it is now. Opening it reads what is saved and asks nothing.
        Folded("Lluvia inminente", "health_rain") { RainStatusSection(snapshot) { fix -> apply(fix, listOf("rainbow.key")) } }

        // 5. Insto Lab (1.59.0): errors as reproducible cases, replayed without effects (docs/LAB.md).
        Folded("Laboratorio", "health_lab") {
          LabSection { note = it }
          Folded("Lluvia", "health_rain_lab") { RainLabSection { note = it } }
        }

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
          DictationsHealthRow()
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
          AiCallsSection()
          HorizontalDivider()
          IncidentHistory(snapshot.episodes, now, ::label)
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
    CarbonDialog(onDismissRequest = { consent = null }, title = { Text(spec.label) }, text = { Text(effect) },
      confirmButton = { TextButton(onClick = {
        consent = null
        work { engine.check(spec.id, refresh = true, authorized = true).observation.code.detail }
      }) { Text("Autorizar prueba") } },
      dismissButton = { TextButton(onClick = { consent = null }) { Text("Cancelar") } })
  }
}

/**
 * The summary as an instrument (1.81.0): a status line (checking while a task runs, an error while something needs a
 * look, nothing when all is in order: «en orden» is not «verificado»), the editorial sentence, and the four counts as
 * mono readouts on a well. The same words as before, for TalkBack and for whoever looks for them.
 */
@Composable
private fun HealthSummary(overview: HealthOverview, lastCheck: Long?, working: Boolean) {
  val count = overview.issues.size
  val activity = when {
    working -> com.example.ui.CarbonActivity.VERIFYING
    count > 0 -> com.example.ui.CarbonActivity.ERROR
    else -> com.example.ui.CarbonActivity.AVAILABLE
  }
  Column(Modifier.fillMaxWidth().padding(top = InstoCarbon.Space.s, bottom = InstoCarbon.Space.m).testTag("health_summary"),
    verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.m)) {
    CarbonStatus(activity, if (working) "Comprobando" else "Estado", time = lastCheck?.let { "Última comprobación ${formatHealthTime(it)}" })
    Text(if (count == 0) (if (overview.verified > 0) "Sin problemas activos" else "Falta verificar con el uso") else if (count == 1) "1 cosa para revisar" else "$count cosas para revisar",
      style = InstoCarbon.editorial(30f), color = if (count == 0) InstoCarbon.Content.primary else InstoCarbon.Content.signal)
    val readouts = buildList {
      add("Verificadas" to overview.verified)
      add("Disponibles" to overview.available)
      add("Sin comprobar" to overview.pendingOrLimited)
      if (overview.off.isNotEmpty()) add("Apagadas por vos" to overview.off.size)
    }
    Row(Modifier.fillMaxWidth().carbonWell(InstoCarbon.field).padding(InstoCarbon.Space.m)
      .semantics(mergeDescendants = true) {},
      horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s)) {
      readouts.forEach { (label, value) ->
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.hair)) {
          Text(value.toString(), style = InstoCarbon.figure(26f), color = InstoCarbon.Content.primary, maxLines = 1)
          Text(label, style = MaterialTheme.typography.labelSmall, color = InstoCarbon.Content.tertiary, maxLines = 2)
        }
      }
    }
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
  val code = issue.code
  val fix = HealthFixes.fixFor(first.id, code, repairable = checks[first.id]?.recovery != null,
    sdk = android.os.Build.VERSION.SDK_INT)
  // 1.81.0: an interactive plate (it holds the fix), its state as Carbon Alive reads it, the detail in Fog.
  Column(Modifier.fillMaxWidth().clip(InstoCarbon.card).carbonPlate(InstoCarbon.card, interactive = true)
    .padding(InstoCarbon.Space.l).testTag("health_issue_${issue.id}"),
    verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.xs)) {
      CarbonStatus(com.example.ui.CarbonActivity.ofVerdict(issue.main.verdict), issue.main.verdict.label,
        time = issue.main.at?.let(::formatHealthTime))
      Text(issue.label ?: label(first.id), style = MaterialTheme.typography.titleMedium)
      if (issue.capabilities.size > 1) Text(issue.capabilities.joinToString(" · ") { label(it.id) },
        style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.tertiary)
      Text(issue.main.reason, style = MaterialTheme.typography.bodyMedium, color = InstoCarbon.Content.secondary)
      if (!code.confirmed) Text("Causa sin confirmar", style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.tertiary)
      if (fix == null) code.action?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.secondary) }
      issue.main.since?.let { Text("Desde ${formatHealthTime(it)}.", style = InstoCarbon.datum(), color = InstoCarbon.Content.tertiary) }
      Row(Modifier.padding(top = InstoCarbon.Space.xs), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s)) {
        fix?.let { Button(onClick = { onFix(it) }, enabled = idle || it !is HealthFix.Repair) { Text(it.label) } }
        // The active test that verifies this function, when there is one: a key or permission check cannot disprove
        // a failure seen while using it, so «Comprobar» would keep showing the failure even with the function working.
        (checks.values.firstOrNull { it.verifies == first.id } ?: checks[first.id])?.let { spec ->
          TextButton(enabled = idle, onClick = { onCheck(spec) }) { Text("Comprobar") }
        }
      }
  }
}

@Composable
private fun AreaRows(
  area: HealthArea,
  entries: List<Pair<HealthCheck, HealthDiagnostic>>,
  assessments: Map<String, com.example.phone.HealthAssessment>,
  idle: Boolean,
  onFix: (HealthFix, String) -> Unit,
  onCheck: (HealthCheck) -> Unit,
) {
  var open by rememberSaveable(area) { mutableStateOf(false) }
  val verified = entries.count { assessments[it.first.id]?.verdict == com.example.phone.HealthVerdict.VERIFIED }
  FoldHeader("${area.label} · ${entries.size}" + if (verified > 0) " ($verified verificadas)" else "", open, kicker = false) {
    open = !open
  }
  if (!open) return
  entries.sortedBy { it.first.label }.forEach { (spec, row) ->
    Column(Modifier.fillMaxWidth().padding(start = InstoCarbon.Space.m, bottom = InstoCarbon.Space.s),
      verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.hair)) {
      Text(spec.label, style = MaterialTheme.typography.titleSmall)
      val assessed = assessments[spec.id] ?: com.example.phone.HealthAssessment.of(row)
      CarbonStatus(com.example.ui.CarbonActivity.ofVerdict(assessed.verdict), assessed.verdict.label, glyph = 12.dp)
      // 1.103.1: the same words as the voice answer and the report.
      val shown = row.state == HealthState.LIMITED || assessed.verdict == com.example.phone.HealthVerdict.STALE
      if (shown) Text(assessed.reason, style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.secondary)
      com.example.phone.HealthSafety.pending(row, assessed).filterNot { shown && it == assessed.reason }.takeIf { it.isNotEmpty() }
        ?.let { Text(it.joinToString(" "), style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.tertiary) }
      // Limited is not a notice, but when it has a fix (location all the time) the button is here.
      val fix = if (row.state == HealthState.LIMITED) HealthFixes.fixFor(spec.id, row.observation.code,
        spec.recovery != null, android.os.Build.VERSION.SDK_INT) else null
      fix?.let { OutlinedButton(onClick = { onFix(it, spec.id) }) { Text(it.label) } }
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (row.checkedAt > 0) Text("Comprobada ${formatHealthTime(row.checkedAt)}", Modifier.weight(1f),
          style = InstoCarbon.datum(), color = InstoCarbon.Content.tertiary)
        TextButton(enabled = idle, onClick = { onCheck(spec) }) { Text("Comprobar") }
      }
    }
  }
}

@Composable
private fun RainStatusSection(revision: Any, onFix: (HealthFix) -> Unit) {
  val context = LocalContext.current.applicationContext
  var status by remember { mutableStateOf<com.example.phone.nowcast.NowcastStatus?>(null) }
  LaunchedEffect(revision) { status = withContext(Dispatchers.IO) { com.example.phone.nowcast.RainNowcastScheduler.status(context) } }
  val shown = status ?: return
  Text(shown.headline, style = MaterialTheme.typography.titleSmall)
  shown.problems.forEach { problem ->
    val fix = HealthFixes.nowcast(problem)
    Text(problem.text, style = MaterialTheme.typography.bodyMedium)
    OutlinedButton(onClick = { onFix(fix) }) { Text(fix.label) }
  }
  shown.lines.forEach { (line, text) -> Text("${line.label}: $text", style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.secondary) }
}

@Composable
private fun Folded(title: String, tag: String, content: @Composable ColumnScope.() -> Unit) {
  var open by rememberSaveable(tag) { mutableStateOf(false) }
  FoldHeader(title, open, Modifier.padding(top = InstoCarbon.Space.s).testTag(tag)) { open = !open }
  androidx.compose.animation.AnimatedVisibility(open, enter = foldEnter(), exit = foldExit()) {
    Column(Modifier.padding(bottom = InstoCarbon.Space.m), verticalArrangement = Arrangement.spacedBy(6.dp), content = content)
  }
}

/**
 * A fold's header (1.81.0): a rule cut across the column, the title (a mono kicker for a section, plain for an area)
 * and a chevron that turns; a button for TalkBack with its state. Replaces a divider and a text button.
 */
@Composable
private fun FoldHeader(title: String, open: Boolean, modifier: Modifier = Modifier, kicker: Boolean = true, onClick: () -> Unit) {
  val turn by androidx.compose.animation.core.animateFloatAsState(if (open) 180f else 0f,
    androidx.compose.animation.core.tween(com.example.ui.theme.InstoMotion.Short, easing = com.example.ui.theme.InstoMotion.Emphasized),
    label = "health_fold")
  Row(
    modifier.fillMaxWidth().then(if (kicker) Modifier.carbonRule(top = true) else Modifier)
      .clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = onClick)
      .semantics { stateDescription = if (open) "Expandido" else "Contraído" }
      .heightIn(min = 48.dp).padding(horizontal = InstoCarbon.Space.xs),
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Text(if (kicker) title.uppercase() else title, Modifier.weight(1f).semantics { contentDescription = title },
      style = if (kicker) InstoCarbon.kicker() else MaterialTheme.typography.bodyLarge,
      color = if (kicker) InstoCarbon.Content.secondary else InstoCarbon.Content.primary)
    androidx.compose.material3.Icon(androidx.compose.material.icons.Icons.Filled.ExpandMore, null,
      tint = InstoCarbon.Content.tertiary, modifier = Modifier.graphicsLayer { rotationZ = turn })
  }
}

@Composable
private fun foldEnter(): androidx.compose.animation.EnterTransition =
  if (com.example.ui.theme.rememberReducedMotion()) androidx.compose.animation.EnterTransition.None
  else androidx.compose.animation.expandVertically(androidx.compose.animation.core.tween(com.example.ui.theme.InstoMotion.Medium,
    easing = com.example.ui.theme.InstoMotion.Emphasized), expandFrom = Alignment.Top) +
    androidx.compose.animation.fadeIn(androidx.compose.animation.core.tween(com.example.ui.theme.InstoMotion.Medium))

@Composable
private fun foldExit(): androidx.compose.animation.ExitTransition =
  if (com.example.ui.theme.rememberReducedMotion()) androidx.compose.animation.ExitTransition.None
  else androidx.compose.animation.shrinkVertically(androidx.compose.animation.core.tween(com.example.ui.theme.InstoMotion.Short,
    easing = com.example.ui.theme.InstoMotion.Exit), shrinkTowards = Alignment.Top) +
    androidx.compose.animation.fadeOut(androidx.compose.animation.core.tween(com.example.ui.theme.InstoMotion.Short))

@Composable
private fun IncidentHistory(episodes: List<com.example.phone.HealthEpisode>, now: Long, label: (String) -> String) {
  var open by rememberSaveable { mutableStateOf(false) }
  TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar incidentes" else "Historial de incidentes") }
  if (!open) return
  if (episodes.isEmpty()) com.example.ui.components.CarbonEmptyState("Todavía no hay incidentes registrados.")
  episodes.takeLast(12).asReversed().forEach { episode ->
    val status = when {
      episode.resolvedAt != null -> "Resuelto ${formatHealthTime(episode.resolvedAt)}"
      episode.status(now) == "activo" -> "Activo"
      else -> "Sin confirmar si se resolvió"
    }
    val parts = episode.components.entries.joinToString("\n") { (id, part) -> "${label(id)} · ${part.code.detail}" }
    val times = if (episode.occurrences == 1L) "1 vez" else "${episode.occurrences} veces"
    Text("${formatHealthTime(episode.startedAt)} · $status · $times · origen: ${episode.origin.label}\n$parts",
      style = InstoCarbon.datum(), color = InstoCarbon.Content.secondary)
  }
}

internal fun formatHealthTime(at: Long): String =
  java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(at))
