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
    Text("Todavía no hay pedidos de voz medidos.")
    return
  }
  Text("Del fin del habla al resultado. p50: la mitad de los pedidos tardó menos; p95: casi todos.",
    style = MaterialTheme.typography.bodySmall)
  loaded.take(3).forEach { day ->
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Text(day.day, style = MaterialTheme.typography.titleSmall)
      VoiceLatencyDays.summary(day).forEach { row ->
        Text("${row.stage.label}: p50 ${row.p50} ms · p95 ${row.p95} ms (${row.count})")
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
