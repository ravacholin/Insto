package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.example.phone.DotRequestTracker
import com.example.phone.DotSlackLinks
import com.example.phone.DotTrackState
import com.example.phone.DotTrackedRequest
import com.example.phone.DotTracking
import com.example.ui.theme.TextButton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One followed request, as the card shows it: computed off the main thread. */
internal data class DotTrackingRow(val agent: String, val entry: DotTrackedRequest, val state: DotTrackState,
  val lines: List<String>, val actions: List<DotTracking.Action>)

/**
 * «Seguimiento de pedidos» in the agent's tab (1.80.0): one compact, monochrome card per request followed in the last
 * days, with only what was verified ([DotTracking]). Insto is not a chat: an answer opens Slack, its text is not shown.
 */
@Composable
internal fun DotTrackingCards(active: Boolean, revision: Int, modifier: Modifier = Modifier) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var rows by remember { mutableStateOf<List<DotTrackingRow>>(emptyList()) }
  var refresh by remember { mutableIntStateOf(0) }
  var note by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(active, revision, refresh) {
    if (!active) return@LaunchedEffect
    rows = withContext(Dispatchers.IO) { runCatching { load(context) }.getOrDefault(emptyList()) }
  }
  if (rows.isEmpty()) return
  val colors = MaterialTheme.colorScheme
  Column(modifier.fillMaxWidth().testTag("dot_tracking")) {
    rows.take(5).forEach { row ->
      Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).testTag("dot_tracking_card")) {
        Text("${row.agent.uppercase()} · PEDIDO", style = MaterialTheme.typography.labelSmall,
          color = colors.onSurfaceVariant)
        Text(row.entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        row.lines.forEach { line ->
          Text("· $line", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        }
        FlowRow {
          row.actions.forEach { action ->
            TextButton(onClick = {
              scope.launch {
                note = withContext(Dispatchers.IO) { act(context, row, action) }
                refresh++
              }
            }, modifier = Modifier.heightIn(min = 48.dp)) { Text(label(action)) }
          }
        }
      }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
  }
}

private fun label(action: DotTracking.Action) = when (action) {
  DotTracking.Action.OPEN_SLACK -> "Abrir en Slack"
  DotTracking.Action.REFRESH -> "Actualizar"
  DotTracking.Action.RETRY -> "Reintentar"
  DotTracking.Action.REVIEW -> "Revisar en Slack"
  DotTracking.Action.DISCARD -> "Descartar"
  DotTracking.Action.ARCHIVE -> "Ocultar"
}

private fun load(context: android.content.Context): List<DotTrackingRow> {
  val now = System.currentTimeMillis()
  val delay = DotRequestTracker.delayMinutes(context) * 60_000L
  val reading = com.example.phone.InstinctProposalSettings(context).isEnabled()
  val format = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
  val agent = com.example.phone.AgentIdentity.name(context)
  return DotRequestTracker.of(context).visible().map { entry ->
    val state = DotTracking.state(entry, now, entry.id in DotRequestTracker.inFlight, reading)
    DotTrackingRow(agent, entry, state, DotTracking.lines(entry, state, now, delay) { format.format(java.util.Date(it)) },
      DotTracking.actions(entry, state))
  }
}

/** One action, off the main thread. Returns a line for the card, or null. Never sends a request twice by itself. */
private fun act(context: android.content.Context, row: DotTrackingRow, action: DotTracking.Action): String? {
  val entry = row.entry
  fun open(link: String?): String? {
    link ?: return "No hay un enlace de Slack para este pedido."
    return runCatching {
      context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null
    }.getOrElse { "No se pudo abrir Slack." }
  }
  return when (action) {
    DotTracking.Action.OPEN_SLACK -> open(DotSlackLinks.message(entry.teamId, entry.channelId, entry.replyTs ?: entry.ts,
      entry.thread))
    // Its conversation: whether the doubtful send is there is checked by the person, not guessed.
    DotTracking.Action.REVIEW -> open(DotSlackLinks.message(entry.teamId, entry.channelId, entry.ts, entry.threadTs)
      ?: entry.teamId?.let { team -> entry.channelId?.let { "https://app.slack.com/client/$team/$it" } })
    DotTracking.Action.REFRESH -> { com.example.phone.DotSlackInbox.readSoon(context); "Se pidió una lectura de Slack." }
    DotTracking.Action.RETRY -> {
      // The same send, by its id, from «Pedidos en espera»: the outbox searches Slack first if it may be there.
      val request = com.example.phone.PendingRequestStore.of(context).list().firstOrNull { it.send?.id == entry.id }
      if (request != null && com.example.phone.DotOutbox.resend(context, request.id) != null) "Vuelve a la cola, con el mismo id."
      else "Este pedido ya no está guardado para reintentar."
    }
    DotTracking.Action.DISCARD ->
      if (com.example.phone.DotOutbox.cancel(context, entry.id)) "Pedido descartado: no se envió." else "Ya está en camino: no se puede descartar."
    DotTracking.Action.ARCHIVE -> { DotRequestTracker.of(context).archive(entry.id); null }
  }
}
