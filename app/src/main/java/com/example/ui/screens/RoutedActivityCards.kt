package com.example.ui.screens

import android.content.Intent
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import com.example.phone.DotSlackLinks
import com.example.phone.RouteActivity
import com.example.phone.RoutedRequests
import com.example.ui.CarbonActivity
import com.example.ui.components.CarbonStatus
import com.example.ui.theme.InstoCarbon
import com.example.ui.theme.TextButton
import com.example.ui.theme.carbonRule
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One routed request as the list shows it, computed off the main thread. */
internal data class RoutedActivityRow(val id: String, val status: String, val activity: CarbonActivity, val text: String,
  val lines: List<String>, val time: String, val slack: String?, val target: com.example.phone.LearningTarget? = null,
  /** The words the learning editor opens with: the whole request while it is kept, otherwise its marked preview. */
  val teach: String = text)

/**
 * «Actividad reciente» in Insto Main (1.84.0): the last requests that left for ChatGPT or the agent, each with its
 * destination, the state that evidence supports ([RouteActivity]), why it went there and, for the agent, its thread in
 * Slack. Not a dashboard and not a queue: nothing here sends again. «Borrar actividad» clears the record and the brief
 * context of continuations; the agent's own follow-up stays in its tab. A long press on a row (or TalkBack's action)
 * offers «Corregir interpretación» (1.85.0, docs/APRENDIZAJE.md): the learning editor with that request; nothing is sent.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun RoutedActivityCards(active: Boolean, revision: Int, modifier: Modifier = Modifier, onEmpty: (Boolean) -> Unit = {}) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var rows by remember { mutableStateOf<List<RoutedActivityRow>>(emptyList()) }
  var refresh by remember { mutableIntStateOf(0) }
  var note by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(active, revision, refresh) {
    if (!active) return@LaunchedEffect
    rows = withContext(Dispatchers.IO) { runCatching { loadRouted(context) }.getOrDefault(emptyList()) }
    onEmpty(rows.isEmpty())
  }
  if (rows.isEmpty()) {
    note?.let { InicioDescription(it, modifier) }
    return
  }
  Column(modifier.fillMaxWidth().testTag("routed_activity")) {
    rows.forEach { row ->
      var menu by remember(row.id) { mutableStateOf(false) }
      val correct = {
        menu = false
        val agent = com.example.phone.AgentIdentity.name(context)
        note = runCatching {
          context.startActivity(com.example.ui.RoutingLearningAccess.intent(context, row.teach,
            row.target?.let { com.example.phone.InterpretedRequest(row.teach, it, null, 0).interpretation(agent) }, row.target,
            review = true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null
        }.getOrElse { "No se pudo abrir el editor." }
      }
      Box {
      Column(Modifier.fillMaxWidth().carbonRule(top = true)
        .combinedClickable(onClick = {}, onLongClick = { menu = true }, onLongClickLabel = "Opciones del pedido")
        .semantics {
          customActions = listOf(androidx.compose.ui.semantics.CustomAccessibilityAction("Corregir interpretación") { correct(); true })
        }
        .padding(vertical = InstoCarbon.Space.m).testTag("routed_activity_row"),
        verticalArrangement = Arrangement.spacedBy(InstoCarbon.Space.xs)) {
        CarbonStatus(row.activity, row.status, time = row.time)
        Text(row.text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        row.lines.forEach { line ->
          Text(line, style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.secondary)
        }
        row.slack?.let { link ->
          TextButton(onClick = {
            note = runCatching {
              context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); null
            }.getOrElse { "No se pudo abrir Slack." }
          }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Abrir en Slack") }
        }
      }
      com.example.ui.theme.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
        com.example.ui.theme.DropdownMenuItem(text = { Text("Corregir interpretación") }, onClick = correct,
          modifier = Modifier.testTag("routed_activity_correct"))
      }
      }
    }
    FlowRow(Modifier.carbonRule(top = true).padding(top = InstoCarbon.Space.s)) {
      TextButton(onClick = {
        scope.launch {
          withContext(Dispatchers.IO) { runCatching { RoutedRequests.of(context).clear() } }
          note = "Actividad borrada. Lo enviado sigue en su destino."
          refresh++
        }
      }, modifier = Modifier.heightIn(min = 48.dp).testTag("routed_activity_clear")) {
        Text("Borrar actividad", color = InstoCarbon.Content.signal)
      }
    }
    note?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = InstoCarbon.Content.secondary) }
  }
}

private const val SHOWN = 6

private fun loadRouted(context: android.content.Context): List<RoutedActivityRow> {
  val now = System.currentTimeMillis()
  val agent = com.example.phone.AgentIdentity.name(context)
  val format = java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT)
  return RoutedRequests.of(context).list().filter(RouteActivity::showInRecent).sortedByDescending { it.createdAt }.take(SHOWN).map { entry ->
    val effective = RouteActivity.effective(context, entry, now)
    val state = effective.entry.state
    val tracked = effective.tracked
    val slack = tracked?.let { DotSlackLinks.message(it.teamId, it.channelId, it.replyTs ?: it.ts, it.thread) }
      ?.takeIf { effective.thread != null }
    val chatGpt = entry.destination == com.example.phone.Destination.CHATGPT
    val time = if (chatGpt) entry.createdAt else effective.entry.updatedAt
    val query = if (chatGpt) entry.original ?: entry.shown else entry.shown
    RoutedActivityRow(entry.id, "${RouteActivity.destinationLabel(entry.destination, agent)} · ${effective.entry.stateLabel}",
      CarbonActivity.ofRoute(state), query, RouteActivity.lines(effective),
      format.format(java.util.Date(time)), slack, entry.destination?.let(com.example.phone.LearningTarget::of),
      entry.original ?: entry.shown)
  }
}
