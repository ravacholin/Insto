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
import androidx.compose.foundation.layout.Arrangement
import com.example.ui.CarbonActivity
import com.example.ui.components.CarbonStatus
import com.example.ui.theme.Button
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.carbonRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One followed request, as the card shows it: computed off the main thread. */
internal data class DotTrackingRow(val agent: String, val entry: DotTrackedRequest, val state: DotTrackState,
  val lines: List<String>, val actions: List<DotTracking.Action>, val time: String? = null)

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
  // 1.81.0 (Carbon 3.0): an editorial list cut by rules, not a chat: per request its state as Carbon Alive reads it
  // (sent, delivered, read and waiting, answered, doubtful, refused: each its own form), the time of the last thing
  // verified, the request, what is known of it, and its actions with one leading when one does.
  Column(modifier.fillMaxWidth().testTag("dot_tracking")) {
    rows.take(5).forEach { row ->
      Column(Modifier.fillMaxWidth().carbonRule(top = true).padding(vertical = InstoCarbon.Space.m).testTag("dot_tracking_card"),
        verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.xs)) {
        CarbonStatus(CarbonActivity.ofDot(row.state), "${row.agent} · ${row.state.label}", time = row.time)
        Text(row.entry.title, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        row.lines.forEach { line ->
          Text(line, style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.secondary)
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(InstoCarbon.Space.s)) {
          row.actions.forEach { action ->
            val run: () -> Unit = {
              scope.launch {
                note = withContext(Dispatchers.IO) { act(context, row, action) }
                refresh++
              }
            }
            when (rank(action)) {
              ActionRank.LEAD -> Button(onClick = run, modifier = Modifier.heightIn(min = 48.dp)) { Text(label(action)) }
              ActionRank.DESTRUCTIVE -> TextButton(onClick = run, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(label(action), color = InstoCarbon.Content.signal)
              }
              ActionRank.PLAIN -> TextButton(onClick = run, modifier = Modifier.heightIn(min = 48.dp)) { Text(label(action)) }
            }
          }
        }
      }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
  }
}

private enum class ActionRank { LEAD, PLAIN, DESTRUCTIVE }

/**
 * Which action leads (1.81.0): what the state asks of the person (retry a refused send, check a doubtful one in
 * Slack) is primary; discarding what never left is destructive; the rest are plain words.
 */
private fun rank(action: DotTracking.Action) = when (action) {
  DotTracking.Action.RETRY, DotTracking.Action.REVIEW -> ActionRank.LEAD
  DotTracking.Action.DISCARD -> ActionRank.DESTRUCTIVE
  else -> ActionRank.PLAIN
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
      DotTracking.actions(entry, state),
      // The time of the last verified fact: the answer, the delivery, or when it was saved.
      format.format(java.util.Date(entry.replyAt ?: entry.sentAt ?: entry.createdAt)))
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
      if (request != null && com.example.phone.DotOutbox.resend(context, request.id) != null) {
        runCatching { com.example.phone.PendingRequestNotice.settled(context) }
        "Vuelve a la cola, con el mismo id."
      } else "Este pedido ya no está guardado para reintentar."
    }
    DotTracking.Action.DISCARD ->
      if (com.example.phone.DotOutbox.cancel(context, entry.id)) "Pedido descartado: no se envió." else "Ya está en camino: no se puede descartar."
    // A record that cannot be read or written now says so instead of closing the app.
    DotTracking.Action.ARCHIVE -> if (runCatching { DotRequestTracker.of(context).archive(entry.id) }.isSuccess) null
      else "No pude archivarlo: probá de nuevo."
  }
}
