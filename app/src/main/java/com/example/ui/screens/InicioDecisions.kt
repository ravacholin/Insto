package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.phone.InstinctExecutionJournal
import com.example.phone.InstinctProposalCenter
import com.example.phone.InstinctQuestionNotifications
import com.example.phone.ProposalBook
import com.example.phone.ProposalSource
import com.example.ui.MainViewModel
import com.example.ui.PendingRequestRow
import com.example.ui.theme.TextButton
import java.time.LocalDate
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val UNVERIFIED_KEEP = 24 * 3_600_000L

private class DecisionDismissals(context: android.content.Context) {
  private val file = java.io.File(context.noBackupFilesDir, "inicio-dismissals.json")

  /** 1.63.0: discard only the local decisions that have no owner of their own. */
  fun read(now: Long, dismissal: Pair<String, Long>? = null): Map<String, Long> =
    synchronized(com.example.phone.DurableFiles.lockFor(file)) {
      val saved = com.example.phone.DurableFiles.readOrSetAside(file, emptyMap<String, Long>()) { text ->
        val json = org.json.JSONObject(text)
        json.keys().asSequence().associateWith { json.getLong(it) }
      }
      val current = (if (dismissal == null) saved else saved + dismissal).filterValues { it > now }
      if (current != saved) com.example.phone.DurableFiles.writeSetting(file,
        current.takeIf { it.isNotEmpty() }?.let { org.json.JSONObject(it).toString() })
      current
    }
}

internal data class UnverifiedAction(val id: String, val title: String, val at: Long)

internal data class DecideSources(
  val questions: List<InstinctQuestionNotifications.Open> = emptyList(),
  val proposals: List<ProposalBook.Proposal> = emptyList(),
  val unverified: List<UnverifiedAction> = emptyList(),
  val workdayWithoutAlarm: LocalDate? = null,
  val dismissed: Map<String, Long> = emptyMap(),
  val unavailable: Boolean = false,
)

@Composable
internal fun rememberDecisions(
  active: Boolean, resumed: Int, date: LocalDate, changed: Int, alarmChanged: Int,
  offered: Int, history: List<UnverifiedAction>,
): DecideSources {
  val context = LocalContext.current.applicationContext
  var local by remember { mutableStateOf(DecideSources()) }
  var questionsFailed by remember { mutableStateOf(false) }
  LaunchedEffect(active, resumed, changed) {
    if (!active) return@LaunchedEffect
    InstinctExecutionJournal.updates.collectLatest {
      val result = withContext(Dispatchers.IO) { runCatching { InstinctQuestionNotifications.openStrict(context) } }
      result.onSuccess { local = local.copy(questions = it) }
      questionsFailed = result.isFailure
    }
  }
  LaunchedEffect(active, resumed, changed, offered) {
    if (!active) return@LaunchedEffect
    val proposals = withContext(Dispatchers.Default) { InstinctProposalCenter.book.pending() }
    local = local.copy(proposals = proposals)
  }
  LaunchedEffect(active, resumed, date, changed, alarmChanged) {
    if (!active) return@LaunchedEffect
    val result = withContext(Dispatchers.IO) {
      runCatching {
        val alarm = date.takeIf { workdayWithoutAlarm(context, it.plusDays(1)) }
        val dismissed = DecisionDismissals(context).read(System.currentTimeMillis())
        alarm to dismissed
      }
    }
    local = result.fold(
      { local.copy(workdayWithoutAlarm = it.first, dismissed = it.second, unavailable = false) },
      { local.copy(unavailable = true) },
    )
  }
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(active, resumed, history, local.proposals, local.questions) {
    if (!active) return@LaunchedEffect
    while (true) {
      now = System.currentTimeMillis()
      val next = (history.asSequence().map { it.at + UNVERIFIED_KEEP } +
        local.proposals.asSequence().map { it.createdAt + ProposalBook.TTL_MILLIS + 1 } +
        local.questions.asSequence().map { it.question.expiresAt })
        .filter { it > now }.minOrNull() ?: break
      delay(next - now)
    }
  }
  return remember(local, history, date, now, questionsFailed) {
    local.copy(
      questions = local.questions.filter { it.question.expiresAt > now },
      proposals = local.proposals.filter { now - it.createdAt in 0..ProposalBook.TTL_MILLIS },
      unverified = history.filter { now - it.at in 0 until UNVERIFIED_KEEP && "u:${it.id}" !in local.dismissed }.take(3),
      workdayWithoutAlarm = local.workdayWithoutAlarm?.takeIf { it == date && "alarm:$it" !in local.dismissed },
      unavailable = local.unavailable || questionsFailed,
    )
  }
}

/** Tomorrow is a working day (Monday to Friday and no holiday in the cached list) and no alarm rings tomorrow. */
private fun workdayWithoutAlarm(context: android.content.Context, tomorrow: LocalDate): Boolean = runCatching {
  if (tomorrow.dayOfWeek == java.time.DayOfWeek.SATURDAY || tomorrow.dayOfWeek == java.time.DayOfWeek.SUNDAY) return false
  val list = com.example.phone.HolidayStore.read(context, tomorrow.year).list
  if (com.example.phone.Holidays.on(list, tomorrow).any { it.kind.holiday }) return false
  val next = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.triggerTime
  val zone = java.time.ZoneId.systemDefault()
  next == null || java.time.Instant.ofEpochMilli(next).atZone(zone).toLocalDate() != tomorrow
}.getOrDefault(false)

private data class Decision(
  val id: String, val title: String, val detail: String, val actions: List<Pair<String, suspend () -> Unit>>,
)

@Composable
@NonRestartableComposable
internal fun DecisionRows(
  rows: InicioRows, viewModel: MainViewModel, pending: PendingRequestRow?, sources: DecideSources, changed: () -> Unit,
) {
  val context = LocalContext.current.applicationContext
  suspend fun dismiss(key: String, at: Long) {
    withContext(Dispatchers.IO) { DecisionDismissals(context).read(System.currentTimeMillis(), key to at) }
  }
  val items = remember(sources, pending, context, viewModel) { buildList {
    pending?.let {
      add(Decision("pending:${it.id}", it.text, "Pedido local · quedó sin conexión",
        listOf("Hacer ahora" to { viewModel.runPendingRequest(it.id) {} }, "Descartar" to { viewModel.discardPendingRequest(it.id) })))
    }
    sources.questions.forEach { open ->
      val actions: List<Pair<String, suspend () -> Unit>> =
        if (open.preview) listOf("Ver" to { withContext(Dispatchers.IO) { InstinctQuestionNotifications.approve(context, open.id) }; Unit })
        else open.question.options.mapIndexed { position, label ->
          label to suspend { withContext(Dispatchers.IO) { InstinctQuestionNotifications.answer(context, open.id, position) } }
        }
      add(Decision("question:${open.id}", open.question.text, "Instinct · pregunta pendiente",
        actions + ("Descartar" to suspend { withContext(Dispatchers.IO) { InstinctQuestionNotifications.discard(context, open.id) } })))
    }
    sources.proposals.forEach { proposal ->
      val source = if (proposal.source == ProposalSource.WHATSAPP) "WhatsApp" else "Buzón"
      add(Decision("proposal:${proposal.id}", proposal.summary, "Instinct · $source · ${proposal.order.take(80)}",
        listOf("Confirmar" to { viewModel.confirmInstinctProposalFromNotification(proposal.id, proposal.token) },
          "Descartar" to { withContext(Dispatchers.IO) { InstinctProposalCenter.discard(context, proposal.id) }; Unit })))
    }
    sources.unverified.forEach { entry ->
      add(Decision("unverified:${entry.id}", entry.title, "Bitácora · no se pudo comprobar",
        listOf("Revisar" to { viewModel.checkRecentAction(entry.id) },
          "Descartar" to { dismiss("u:${entry.id}", entry.at + UNVERIFIED_KEEP) })))
    }
    sources.workdayWithoutAlarm?.let { date ->
      add(Decision("alarm:$date", "Mañana es laborable y no hay alarma", "Calendario y reloj del teléfono",
        listOf("Poner una" to { viewModel.prefillFloatingText("poné una alarma mañana a las ", requestFocus = true) },
          "Descartar" to { dismiss("alarm:$date", date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()) })))
    }
  } }
  if (items.isEmpty() && !sources.unavailable) return
  rows.row("decisions_header", gap = false) {
    Column(Modifier.testTag("inicio_decide")) {
      SectionHeading("PARA DECIDIR", onRefresh = changed)
      if (sources.unavailable) Text("No se pudieron actualizar todos los pendientes.", color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall)
    }
  }
  items.forEach { decision ->
    rows.row("decide:${decision.id}", gap = decision == items.last()) { DecisionRow(decision, changed) }
  }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecisionRow(decision: Decision, changed: () -> Unit) {
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  var working by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
    Text(decision.title, style = MaterialTheme.typography.titleSmall)
    Text(decision.detail, style = MaterialTheme.typography.bodySmall, color = Color(0xFFCBB388))
    if (failed) Text("No se pudo guardar la decisión.", style = MaterialTheme.typography.bodySmall,
      color = MaterialTheme.colorScheme.error)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
      decision.actions.forEach { (label, action) ->
        TextButton(enabled = !working, modifier = Modifier.heightIn(min = 48.dp), onClick = {
          if (!working) {
            working = true
            scope.launch {
              try {
                action()
                failed = false
                changed()
              } catch (cancelled: CancellationException) {
                throw cancelled
              } catch (_: Exception) {
                failed = true
              } finally { working = false }
            }
          }
        }) { Text(label) }
      }
    }
  }
}
