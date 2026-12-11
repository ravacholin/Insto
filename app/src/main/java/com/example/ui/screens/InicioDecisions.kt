package com.example.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import com.example.ui.theme.Button
import com.example.ui.theme.Graphite
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.rememberReducedMotion
import kotlin.math.roundToInt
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
  fun read(now: Long, dismissal: Pair<String, Long>? = null, restored: String? = null): Map<String, Long> =
    synchronized(com.example.phone.DurableFiles.lockFor(file)) {
      val saved = com.example.phone.DurableFiles.readOrSetAside(file, emptyMap<String, Long>()) { text ->
        val json = org.json.JSONObject(text)
        json.keys().asSequence().associateWith { json.getLong(it) }
      }
      // 1.64.0: «Deshacer» after a swipe takes the dismissal back out.
      val current = (if (dismissal == null) saved else saved + dismissal).filterKeys { it != restored }
        .filterValues { it > now }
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

/**
 * One thing waiting for the person in «Para decidir». [undo] is the inverse of its «Descartar», when one exists (the
 * local dismissals); only those rows can be swiped away (1.64.0).
 */
private data class Decision(
  val id: String, val title: String, val detail: String, val actions: List<Pair<String, suspend () -> Unit>>,
  val undo: (suspend () -> Unit)? = null,
)

private const val DISCARD = "Descartar"
private const val UNDO_MILLIS = 5_000L

@Composable
@NonRestartableComposable
internal fun DecisionRows(
  rows: InicioRows, viewModel: MainViewModel, pending: PendingRequestRow?, sources: DecideSources, changed: () -> Unit,
  badges: InicioBadges,
) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var undo by remember { mutableStateOf<(suspend () -> Unit)?>(null) }
  LaunchedEffect(undo) {
    if (undo != null) {
      delay(UNDO_MILLIS)
      undo = null
    }
  }
  suspend fun dismiss(key: String, at: Long) {
    withContext(Dispatchers.IO) { DecisionDismissals(context).read(System.currentTimeMillis(), key to at) }
  }
  suspend fun restore(key: String) {
    withContext(Dispatchers.IO) { DecisionDismissals(context).read(System.currentTimeMillis(), restored = key) }
  }
  val items = remember(sources, pending, context, viewModel) { buildList {
    pending?.let {
      add(Decision("pending:${it.id}", it.text, "Pedido local · quedó sin conexión",
        listOf("Hacer ahora" to { viewModel.runPendingRequest(it.id) {} }, DISCARD to { viewModel.discardPendingRequest(it.id) })))
    }
    sources.questions.forEach { open ->
      val actions: List<Pair<String, suspend () -> Unit>> =
        if (open.preview) listOf("Ver" to { withContext(Dispatchers.IO) { InstinctQuestionNotifications.approve(context, open.id) }; Unit })
        else open.question.options.mapIndexed { position, label ->
          label to suspend { withContext(Dispatchers.IO) { InstinctQuestionNotifications.answer(context, open.id, position) } }
        }
      add(Decision("question:${open.id}", open.question.text, "${com.example.phone.AgentIdentity.current} · pregunta pendiente",
        actions + (DISCARD to suspend { withContext(Dispatchers.IO) { InstinctQuestionNotifications.discard(context, open.id) } })))
    }
    sources.proposals.forEach { proposal ->
      val source = when (proposal.source) { ProposalSource.SLACK -> "Slack"; ProposalSource.WHATSAPP -> "WhatsApp"; ProposalSource.BUZON -> "Buzón" }
      add(Decision("proposal:${proposal.id}", proposal.summary, "${com.example.phone.AgentIdentity.current} · $source · ${proposal.order.take(80)}",
        listOf("Confirmar" to { viewModel.confirmInstinctProposalFromNotification(proposal.id, proposal.token) },
          DISCARD to { withContext(Dispatchers.IO) { InstinctProposalCenter.discard(context, proposal.id) }; Unit })))
    }
    sources.unverified.forEach { entry ->
      val key = "u:${entry.id}"
      add(Decision("unverified:${entry.id}", entry.title, "Bitácora · no se pudo comprobar",
        listOf("Revisar" to { viewModel.checkRecentAction(entry.id) },
          DISCARD to { dismiss(key, entry.at + UNVERIFIED_KEEP) }),
        undo = { restore(key) }))
    }
    sources.workdayWithoutAlarm?.let { date ->
      val key = "alarm:$date"
      add(Decision(key, "Mañana es laborable y no hay alarma", "Calendario y reloj del teléfono",
        listOf("Poner una" to { viewModel.prefillFloatingText("poné una alarma mañana a las ", requestFocus = true) },
          DISCARD to { dismiss(key, date.plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()) }),
        undo = { restore(key) }))
    }
  } }
  SideEffect {
    badges.decisions = items.size
    badges.questions = sources.questions.size
  }
  rows.onRefresh(changed)
  if (items.isEmpty() && !sources.unavailable && undo == null) return
  rows.section("decisions_header", gap = false) { number ->
    Column(Modifier.testTag("inicio_decide"), verticalArrangement = Arrangement.spacedBy(InicioSpacing.compact)) {
      SectionLabel("PARA DECIDIR", InicioText.count(items.size), number = number)
      if (sources.unavailable) Text("No se pudieron actualizar todos los pendientes.", color = MaterialTheme.colorScheme.error,
        style = MaterialTheme.typography.bodySmall)
    }
  }
  items.forEach { decision ->
    rows.row("decide:${decision.id}", gap = false) {
      DecisionRow(decision, changed, onSwiped = { undo = decision.undo })
    }
  }
  undo?.let { inverse ->
    rows.row("decide_undo") {
      Row(Modifier.fillMaxWidth().testTag("inicio_decide_undo"), verticalAlignment = Alignment.CenterVertically) {
        Text("Descartado", style = MaterialTheme.typography.bodySmall, color = InicioInk.secondary,
          modifier = Modifier.weight(1f))
        TextButton(onClick = {
          undo = null
          scope.launch {
            runCatching { inverse() }
            changed()
          }
        }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Deshacer") }
      }
    }
  }
}

/**
 * One decision (1.64.0): the first action that is not «Descartar» is the main one (a Paper button, Ink text); the rest
 * are plain text buttons. A row whose «Descartar» can be undone also goes away with a swipe to the left over a Graphite
 * band that reads «Descartar»; Instinct's questions and proposals and the pending request cannot be undone, so they are
 * not swiped (their button stays). With reduced motion the row follows the finger but nothing slides by itself.
 * TalkBack: a «Descartar» action on the row.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DecisionRow(decision: Decision, changed: () -> Unit, onSwiped: () -> Unit) {
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  val colors = MaterialTheme.colorScheme
  val reduced = rememberReducedMotion()
  var working by remember { mutableStateOf(false) }
  var failed by remember { mutableStateOf(false) }
  val offset = remember { Animatable(0f) }
  var width by remember { mutableIntStateOf(0) }
  val discard = decision.actions.firstOrNull { it.first == DISCARD }
  val swipe = discard != null && decision.undo != null
  fun perform(action: suspend () -> Unit, after: () -> Unit = {}) {
    if (working) return
    working = true
    scope.launch {
      try {
        action()
        failed = false
        after()
        changed()
      } catch (cancelled: CancellationException) {
        throw cancelled
      } catch (_: Exception) {
        failed = true
        if (reduced) offset.snapTo(0f) else offset.animateTo(0f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
      } finally { working = false }
    }
  }
  val main = decision.actions.indexOfFirst { it.first != DISCARD }
  Box(Modifier.fillMaxWidth().onSizeChanged { width = it.width }
    .semantics {
      if (discard != null) customActions = listOf(CustomAccessibilityAction(DISCARD) {
        perform(discard.second, after = { if (swipe) onSwiped() })
        true
      })
    }) {
    if (swipe) Box(Modifier.matchParentSize().background(Graphite).clearAndSetSemantics {},
      contentAlignment = Alignment.CenterEnd) {
      Text(DISCARD, style = MaterialTheme.typography.labelMedium, color = colors.onSurface,
        modifier = Modifier.padding(end = InicioSpacing.row + InicioSpacing.inline))
    }
    // 1.65.0: flat, over a hairline in Iron; the main action keeps its Paper fill, the rest is plain text.
    Column(Modifier.fillMaxWidth()
      .offset { IntOffset(offset.value.roundToInt(), 0) }
      .background(colors.background)
      .inicioHairline()
      .padding(vertical = InicioSpacing.row)
      .then(if (discard == null || !swipe) Modifier else Modifier.pointerInput(decision.id, reduced) {
        detectHorizontalDragGestures(
          onDragEnd = {
            if (-offset.value > width * 0.4f && !working) {
              scope.launch {
                if (reduced) offset.snapTo(-width.toFloat())
                else offset.animateTo(-width.toFloat(), tween(InstoMotion.Short, easing = InstoMotion.Exit))
              }
              perform(discard.second, after = onSwiped)
            } else scope.launch {
              if (reduced) offset.snapTo(0f) else offset.animateTo(0f, tween(InstoMotion.Short, easing = InstoMotion.Emphasized))
            }
          },
          onDragCancel = { scope.launch { offset.snapTo(0f) } },
        ) { change, amount ->
          change.consume()
          scope.launch { offset.snapTo((offset.value + amount).coerceIn(-width.toFloat(), 0f)) }
        }
      }),
      verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
      Text(decision.title, style = MaterialTheme.typography.titleSmall, color = InicioInk.primary)
      Text(decision.detail, style = MaterialTheme.typography.bodySmall, color = InicioInk.secondary)
      if (failed) Text("No se pudo guardar la decisión.", style = MaterialTheme.typography.bodySmall, color = colors.error)
      FlowRow(horizontalArrangement = Arrangement.spacedBy(InicioSpacing.inline), itemVerticalAlignment = Alignment.CenterVertically) {
        decision.actions.forEachIndexed { index, (label, action) ->
          if (index == main) Button(enabled = !working, onClick = { perform(action) }, shape = MaterialTheme.shapes.small,
            modifier = Modifier.heightIn(min = 48.dp).testTag("inicio_decide_main")) { Text(label) }
          else TextButton(enabled = !working, onClick = { perform(action) }, modifier = Modifier.heightIn(min = 48.dp),
            colors = ButtonDefaults.textButtonColors(contentColor = InicioInk.secondary)) { Text(label) }
        }
      }
    }
  }
}
