package com.example.ui.screens

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.example.phone.CapabilityHealthRuntime
import com.example.phone.HealthOverview
import com.example.phone.InstinctProposalCenter
import com.example.phone.InstinctProposalProtocol
import com.example.phone.InstinctProposalSettings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The home's short view of Instinct: read only, nothing here changes a proposal or an execution. */
internal data class InstinctSummary(val enabled: Boolean, val pending: Int, val lastAction: String?)

internal fun loadInstinctSummary(context: Context): InstinctSummary {
  val enabled = runCatching { InstinctProposalSettings(context).isEnabled() }.getOrDefault(false)
  val pending = runCatching { InstinctProposalCenter.book.pending().size }.getOrDefault(0)
  val last = runCatching {
    // A panel «Deshacer» is in the journal too, but it is not something Instinct did (the panel's history is not listed).
    com.example.phone.InstinctExecutions.journal(context).recent(5)
      .firstOrNull { it.transport != com.example.phone.ExecutionTransport.UNDO }?.let { record ->
      val what = record.line.removePrefix(InstinctProposalProtocol.PREFIX).trim()
        .map { if (it.isISOControl()) ' ' else it }.joinToString("").take(60)
      val time = SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(record.updatedAt))
      "$what · $time"
    }
  }.getOrNull()
  return InstinctSummary(enabled, pending, last)
}

/** Refreshed each time the home comes back to the front. */
@Composable
internal fun rememberInstinctSummary(): InstinctSummary? {
  val context = LocalContext.current
  var revision by remember { mutableStateOf(0) }
  var summary by remember { mutableStateOf<InstinctSummary?>(null) }
  LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { revision++ }
  LaunchedEffect(revision) {
    summary = withContext(Dispatchers.IO) { runCatching { loadInstinctSummary(context) }.getOrNull() }
  }
  return summary
}

/** How many problems the health center has on record, without running any check. */
@Composable
internal fun rememberHealthIssueCount(): Int {
  val context = LocalContext.current
  val runtime = remember(context) { runCatching { CapabilityHealthRuntime.start(context) }.getOrNull() } ?: return 0
  val engine = runtime.engine
  val snapshot by engine.snapshots.collectAsStateWithLifecycle()
  LaunchedEffect(engine) { runCatching { engine.load() } }
  return remember(snapshot) {
    runCatching {
      val now = System.currentTimeMillis()
      val rows = engine.checks.values.map { snapshot.diagnostics[it.id]?.at(now) ?: engine.result(it.id) }
      HealthOverview(rows).issues.size
    }.getOrDefault(0)
  }
}

/**
 * 1.53.0: the sections of Ajustes ([com.example.ui.SettingsIndex] keys) where a notice of the Centro de salud is
 * fixed, without running any check. Their rows say «Requiere atención».
 */
@Composable
internal fun rememberHealthAttention(): Set<String> {
  val context = LocalContext.current
  val runtime = remember(context) { runCatching { CapabilityHealthRuntime.start(context) }.getOrNull() } ?: return emptySet()
  val engine = runtime.engine
  val snapshot by engine.snapshots.collectAsStateWithLifecycle()
  LaunchedEffect(engine) { runCatching { engine.load() } }
  return remember(snapshot) {
    runCatching {
      val now = System.currentTimeMillis()
      val rows = engine.checks.values.map { snapshot.diagnostics[it.id]?.at(now) ?: engine.result(it.id) }
      HealthOverview(rows).issues.mapNotNullTo(mutableSetOf()) { issue ->
        com.example.ui.HealthFixes.section(issue.capabilities.first().id)
      }
    }.getOrDefault(emptySet())
  }
}
