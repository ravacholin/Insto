package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.audio.VoiceLatencyDays
import com.example.audio.VoiceLatencyStore
import com.example.phone.LocalCounterDays
import com.example.phone.LocalCounters
import com.example.phone.LocalCountersStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Centro de salud: p50 and p95 of the voice latency, per day and stage. Read off the main thread. */
@Composable
internal fun VoiceLatencySection() {
  val context = LocalContext.current
  var open by remember { mutableStateOf(false) }
  var days by remember { mutableStateOf<List<VoiceLatencyDays.Day>?>(null) }
  TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar latencia de voz" else "Latencia de voz") }
  if (!open) return
  LaunchedEffect(Unit) { days = withContext(Dispatchers.IO) { VoiceLatencyStore(context).read() } }
  val loaded = days ?: return
  if (loaded.isEmpty()) {
    Text("Todavía no hay mediciones del asistente.")
    return
  }
  Text("Mediana (p50) por etapa. El p95 aparece a partir de 20 muestras.",
    style = MaterialTheme.typography.bodySmall)
  loaded.take(3).forEach { day ->
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(day.day, style = MaterialTheme.typography.titleSmall)
      VoiceLatencyDays.summary(day).forEach { row ->
        val unit = if (row.stage == com.example.audio.VoiceLatencyStage.EXTERNAL_CALLS) "" else " ms"
        val p95 = if (row.count >= 20) " · p95 ${row.p95}$unit" else ""
        Text("${row.stage.label}: p50 ${row.p50}$unit$p95 (${row.count})")
      }
    }
  }
}

/**
 * Centro de salud: what the adaptive policy does with each operation started ahead of need (early transcription,
 * interpretation and extractions), and the evidence behind it. Read only.
 */
@Composable
internal fun SpeculationSection() {
  val context = LocalContext.current
  var open by remember { mutableStateOf(false) }
  var lines by remember { mutableStateOf<List<String>?>(null) }
  TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar operaciones anticipadas" else "Operaciones anticipadas") }
  if (!open) return
  LaunchedEffect(Unit) {
    lines = withContext(Dispatchers.IO) {
      com.example.phone.AdaptiveSpeculation.of(context).snapshot().map { (op, state) -> com.example.phone.SpeculationPolicy.describe(op, state) }
    }
  }
  Text("Insto adelanta algunas operaciones para responder antes. Con evidencia de que se aprovechan poco, o de " +
    "cuota agotada, las reduce solo; sigue probando de vez en cuando y las retoma cuando vuelven a servir. " +
    "Últimas ${com.example.phone.SpeculationPolicy.WINDOW} de cada una.", style = MaterialTheme.typography.bodySmall)
  lines?.forEach { Text(it, style = MaterialTheme.typography.bodyMedium) }
}

/** Centro de salud: local counters per day (accessibility events, mailbox polls by origin, HTTP exchanges). */
@Composable
internal fun LocalCountersSection() {
  val context = LocalContext.current
  var open by remember { mutableStateOf(false) }
  var days by remember { mutableStateOf<List<LocalCounterDays.Day>?>(null) }
  TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar contadores locales" else "Contadores locales") }
  if (!open) return
  LaunchedEffect(Unit) { days = withContext(Dispatchers.IO) { LocalCountersStore(context).read() } }
  val loaded = days ?: return
  if (loaded.isEmpty()) {
    Text("Todavía no hay actividad contada.")
    return
  }
  loaded.take(3).forEach { day ->
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(day.day, style = MaterialTheme.typography.titleSmall)
      LocalCounters.Key.entries.forEach { key -> day.counts[key]?.let { Text("${key.label}: $it") } }
      // Insto Ambient y Context (1.47.0): effectiveness as aggregate ratios, never keys, names or contents.
      LocalCounterDays.effectiveness(day).forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
      LocalCounterDays.exchangesPerPoll(day)?.let {
        Text("Intercambios HTTP por sondeo: ${"%.1f".format(java.util.Locale("es", "AR"), it)}",
          style = MaterialTheme.typography.bodySmall)
      }
    }
  }
}

/** Centro de salud: «Lo que no entendí» in the last 7 days, totals by why they ended. Numbers only, never the texts. */
@Composable
internal fun MissedRequestsHealthRow() {
  val context = LocalContext.current
  var totals by remember { mutableStateOf<Map<String, Int>?>(null) }
  LaunchedEffect(Unit) {
    totals = withContext(Dispatchers.IO) {
      runCatching {
        val state = com.example.phone.MissedRequestStore.of(context).read()
        if (state.enabled) com.example.phone.MissedRequests.weekly(state, System.currentTimeMillis()) else null
      }.getOrNull()
    }
  }
  val loaded = totals ?: return
  Text(
    if (loaded.isEmpty()) "Lo que no entendí (7 días): nada."
    else "Lo que no entendí (7 días): " + loaded.entries.sortedByDescending { it.value }.joinToString(" · ") { "${it.key} ${it.value}" },
    style = MaterialTheme.typography.bodyMedium,
  )
}

/** Whether the ongoing notifications can show and, when Android blocks them, the fix in one line. */
@Composable
internal fun LiveUpdatesHealthRow() {
  val context = LocalContext.current
  var status by remember { mutableStateOf<com.example.phone.LiveUpdatePlan.Status?>(null) }
  LaunchedEffect(Unit) {
    status = withContext(Dispatchers.IO) { runCatching { com.example.phone.LiveUpdates.status(context) }.getOrNull() }
  }
  val current = status ?: return
  Text(current.text, style = MaterialTheme.typography.bodyMedium)
  com.example.phone.LiveUpdatePlan.fix(current)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
}

/**
 * 1.60.1, «Notificación del cronómetro»: the last publication of the stopwatch's notification (ID 53), notify()'s outcome
 * and whether Android had it active 2.5 s later; «Probar variantes» posts test copies, one difference at a time.
 */
@Composable
internal fun StopwatchNotificationHealthRow() {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  var lines by remember { mutableStateOf<List<String>?>(null) }
  var progress by remember { mutableStateOf<String?>(null) }
  var results by remember { mutableStateOf<List<String>?>(null) }
  suspend fun load() {
    lines = withContext(Dispatchers.IO) { runCatching { com.example.phone.StopwatchNotificationProbe.healthLines(context) }.getOrNull() }
  }
  LaunchedEffect(Unit) { load() }
  Text("Notificación del cronómetro", style = MaterialTheme.typography.bodyMedium)
  lines?.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
  OutlinedButton(enabled = progress == null, onClick = {
    progress = "Preparando…"
    results = null
    scope.launch {
      val outcomes = withContext(Dispatchers.IO) {
        runCatching {
          com.example.phone.StopwatchNotificationProbe.runVariants(context) { step -> scope.launch { progress = step } }
        }.getOrElse { listOf() }
      }
      results = if (outcomes.isEmpty()) listOf("No se pudo probar ninguna variante.")
      else outcomes.map(com.example.phone.StopwatchNotificationDiagnostics::outcomeLine) +
        com.example.phone.StopwatchNotificationDiagnostics.conclusion(outcomes)
      progress = null
      load()
    }
  }) { Text("Probar variantes") }
  progress?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
  results?.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
}

/** Centro de salud: how many requests of the last 7 days needed the model, and their share. Numbers only. */
@Composable
internal fun AiShareHealthRow() {
  val context = LocalContext.current
  var totals by remember { mutableStateOf<Pair<Long, Long>?>(null) }
  LaunchedEffect(Unit) {
    totals = withContext(Dispatchers.IO) {
      runCatching { com.example.phone.AiResolved.weekly(LocalCountersStore(context).read()) }.getOrNull()
    }
  }
  val (needed, total) = totals ?: return
  Text(
    if (total == 0L) "Pedidos que necesitaron IA (7 días): todavía no hay pedidos."
    else "Pedidos que necesitaron IA (7 días): $needed de $total (" +
      "%.1f".format(java.util.Locale("es", "AR"), 100.0 * needed / total) + " %).",
    style = MaterialTheme.typography.bodyMedium,
  )
}

/**
 * Centro de salud → «Reglas en prueba»: each rule on trial with its matches and differences against the model. No
 * button activates a rule: that happens in a later change, with the criterion of docs/LOCAL-INTENTS.md.
 */
@Composable
internal fun ShadowRulesHealthSection() {
  val context = LocalContext.current
  var open by remember { mutableStateOf(false) }
  var stats by remember { mutableStateOf<Map<String, com.example.phone.AiResolved.RuleStats>?>(null) }
  TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar reglas en prueba" else "Reglas en prueba") }
  if (!open) return
  LaunchedEffect(Unit) {
    stats = withContext(Dispatchers.IO) { runCatching { com.example.phone.MissedRequestStore.of(context).read().shadow }.getOrNull() }
  }
  val loaded = stats ?: return
  val rulesStore = remember { com.example.phone.ActivatedRules.store(context) }
  var activated by remember { mutableStateOf(com.example.phone.ActivatedRules.current) }
  val scope = rememberCoroutineScope()
  fun change(id: String, on: Boolean) = scope.launch {
    activated = withContext(Dispatchers.IO) {
      runCatching { if (on) rulesStore.activate(id) else rulesStore.deactivate(id); rulesStore.read() }.getOrDefault(activated)
    }
  }
  val trial = com.example.phone.LocalRules.registry.filter { it.state == com.example.phone.LocalRules.State.SHADOW }
  if (trial.isEmpty()) {
    Text("No hay reglas en prueba.")
    return
  }
  Text("Se comparan con lo que hizo la IA; no ejecutan nada hasta que las activás. «Activar» aparece con 5 coincidencias " +
    "de 3 días distintos y ninguna diferencia.", style = MaterialTheme.typography.bodySmall)
  trial.forEach { rule ->
    val s = loaded[rule.id] ?: com.example.phone.AiResolved.RuleStats()
    val on = rule.id in activated
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(rule.id, style = MaterialTheme.typography.titleSmall)
      Text("Coincide ${s.matches} · difiere ${s.differences} · sin veredicto ${s.noVerdict}" +
        when { on -> " · activada"; s.ready() -> " · lista para activar"; else -> "" })
      if (on) TextButton(onClick = { change(rule.id, false) }) { Text("Desactivar") }
      else if (com.example.phone.ActivatedRules.canActivate(rule, s, activated)) TextButton(onClick = { change(rule.id, true) }) { Text("Activar") }
      s.recentDifferences.forEach { Text("Difirió: «$it»", style = MaterialTheme.typography.bodySmall) }
    }
  }
}

/** Centro de salud (1.58.0): the holiday list's last update, its source and the last failure. */
@Composable
internal fun HolidaysHealthRow() {
  val context = LocalContext.current
  var line by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) {
    line = withContext(Dispatchers.IO) { runCatching { com.example.phone.HolidayStore.healthLine(context) }.getOrNull() }
  }
  Text(line ?: return, style = MaterialTheme.typography.bodyMedium)
}
