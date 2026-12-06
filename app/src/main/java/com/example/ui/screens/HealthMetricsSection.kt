package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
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
