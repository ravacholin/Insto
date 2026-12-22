package com.example.ui.screens

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.phone.CrashLog
import com.example.phone.DataIntegrity
import com.example.phone.Punctuality
import com.example.phone.SwallowedFailures
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Centro de salud, «Estabilidad» (1.43.0): unexpected exits of the last 7 days and, with a touch, the list and
 * «Copiar informe» (plain text for an issue). Below, the errors the critical paths swallowed in the last 24 hours.
 * Codes, times and counters only.
 */
@Composable
internal fun StabilitySection() {
  val context = LocalContext.current
  var state by remember { mutableStateOf<CrashLog.State?>(null) }
  var swallowed by remember { mutableStateOf<List<SwallowedFailures.Row>>(emptyList()) }
  var open by remember { mutableStateOf(false) }
  var note by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(Unit) {
    withContext(Dispatchers.IO) {
      state = runCatching { CrashLog.read(context) }.getOrDefault(CrashLog.State())
      swallowed = runCatching { SwallowedFailures.rows() }.getOrDefault(emptyList())
    }
  }
  val loaded = state ?: return
  val now = System.currentTimeMillis()
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
    Text("Estabilidad", style = MaterialTheme.typography.titleSmall)
    Text("Insto ${com.example.phone.AppVersion.line}", style = MaterialTheme.typography.bodySmall)
    Text("Procesador: ${com.example.phone.AppVersion.processors}", style = MaterialTheme.typography.bodySmall)
    Text(CrashLog.summary(loaded, now, ::formatClock))
    Row {
      TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar cierres" else "Ver cierres") }
      TextButton(onClick = {
        val report = CrashLog.report(loaded, CrashLog.header(), ::formatHealthTime) + "\n\n" + SwallowedFailures.report(swallowed, ::formatHealthTime)
        val copied = runCatching {
          context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Informe de Insto", report))
        }.isSuccess
        note = if (copied) "Informe copiado." else "No se pudo copiar el informe."
      }) { Text("Copiar informe") }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    if (open) {
      if (loaded.entries.isEmpty()) Text("Todavía no hay cierres registrados.", style = MaterialTheme.typography.bodySmall)
      loaded.entries.sortedByDescending { it.at }.forEach { entry ->
        Text("${formatHealthTime(entry.at)} · ${entry.label} ${entry.place}" + entry.version?.let { " · $it" }.orEmpty() +
          CrashLog.detail(entry)?.let { "\n$it" }.orEmpty(), style = MaterialTheme.typography.bodySmall)
      }
    }
    val failing = swallowed.filter { it.count > 0 }
    Text(
      if (failing.isEmpty()) "Errores silenciosos (24 h): ninguno."
      else "Errores silenciosos (24 h): " + failing.joinToString(" · ") { "${it.area.label} ${it.count}" },
      style = MaterialTheme.typography.bodySmall,
    )
    // Every area with a last error, also one older than the count above: the date says how old.
    swallowed.forEach { row ->
      SwallowedFailures.last(row, ::formatHealthTime)?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
  }
}

/** Centro de salud, «Datos guardados» (1.43.0): files set aside or recovered from their previous copy. */
@Composable
internal fun SavedDataSection() {
  var events by remember { mutableStateOf<List<DataIntegrity.Event>?>(null) }
  LaunchedEffect(Unit) { events = withContext(Dispatchers.IO) { runCatching { DataIntegrity.events() }.getOrDefault(emptyList()) } }
  val loaded = events ?: return
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
    Text("Datos guardados", style = MaterialTheme.typography.titleSmall)
    if (loaded.isEmpty()) Text("Sin archivos dañados.")
    loaded.take(3).forEach { Text("${DataIntegrity.sentence(it)} (${formatHealthTime(it.at)})") }
  }
}

/**
 * Centro de salud, «Puntualidad» (1.43.0): how late the scheduled firings arrive (p95), with the fix Android allows
 * when they are late. The details per kind with a touch.
 */
@Composable
internal fun PunctualitySection() {
  val context = LocalContext.current
  var samples by remember { mutableStateOf<Map<Punctuality.Kind, List<Punctuality.Sample>>?>(null) }
  var restrictions by remember { mutableStateOf(Punctuality.Restrictions()) }
  var open by remember { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    withContext(Dispatchers.IO) {
      restrictions = runCatching { Punctuality.restrictions(context) }.getOrDefault(Punctuality.Restrictions())
      samples = runCatching { Punctuality.read(context) }.getOrDefault(emptyMap())
    }
  }
  val loaded = samples ?: return
  val verdict = Punctuality.verdict(loaded, restrictions)
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(3.dp)) {
    Text("Puntualidad", style = MaterialTheme.typography.titleSmall)
    Text(verdict.text)
    Row {
      verdict.action?.let { action ->
        TextButton(onClick = { runCatching { context.startActivity(Punctuality.settingsIntent(context, action)) } }) { Text(action.label) }
      }
      if (loaded.isNotEmpty()) TextButton(onClick = { open = !open }) { Text(if (open) "Ocultar detalle" else "Ver detalle") }
    }
    if (open) Punctuality.Kind.entries.forEach { kind ->
      val stats = Punctuality.stats(loaded[kind].orEmpty().map { it.delayMillis }) ?: return@forEach
      Text("${kind.label}: p50 ${Punctuality.duration(stats.p50)} · p95 ${Punctuality.duration(stats.p95)} · " +
        "máximo ${Punctuality.duration(stats.max)} (${stats.count})", style = MaterialTheme.typography.bodySmall)
    }
  }
}

private fun formatClock(at: Long): String = java.text.SimpleDateFormat("H:mm", java.util.Locale.ROOT).format(java.util.Date(at))
