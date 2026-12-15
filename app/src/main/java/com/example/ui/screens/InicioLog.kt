package com.example.ui.screens

import androidx.compose.ui.Alignment
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.clickable
import com.example.ui.theme.carbonPlate
import androidx.compose.ui.draw.clip
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.NonRestartableComposable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.phone.ActionTrace
import com.example.phone.ExecutionRecord
import com.example.phone.ExecutionTransport
import com.example.phone.InstinctExecutionJournal
import com.example.phone.InstinctExecutions
import com.example.phone.PanelHistory
import com.example.ui.FloatingAssistantState
import com.example.ui.MainViewModel
import com.example.ui.RecentActions
import com.example.ui.components.AnswerCard
import com.example.ui.components.RecentActionsClear
import com.example.ui.components.RecentActionsDay
import com.example.ui.components.RecentActionsEdit
import com.example.ui.components.RecentActionsQuickRows
import com.example.ui.components.RecentActionsRow
import com.example.ui.rememberRecentCallbacks
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.TextButton
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Four filters, short enough to fit in one line: everything, what failed, the favourites and the agent's orders. */
internal enum class LogFilter(val label: String) {
  ALL("Todo"), ERRORS("Errores"), PINNED("Favoritos"), INSTINCT("${com.example.phone.AgentIdentity.current}");

  fun includes(group: RecentActions.Group): Boolean = when (this) {
    ALL -> true
    ERRORS -> group.runs.any { it.status == RecentActions.Status.FAILED }
    PINNED -> group.pinnedRoutineId != null
    INSTINCT -> false
  }
}

@Composable
@NonRestartableComposable
internal fun LogSection(
  rows: InicioRows, viewModel: MainViewModel, assistant: State<FloatingAssistantState>, recent: RecentActions?,
  active: Boolean, destination: String?, clock: State<Long>,
) {
  val context = LocalContext.current.applicationContext
  var selected by rememberSaveable { mutableStateOf(LogFilter.ALL) }
  var editing by remember { mutableStateOf<RecentActions.Group?>(null) }
  var options by remember { mutableStateOf<Pair<String, List<com.example.ui.components.MenuOption>>?>(null) }
  var instinct by remember { mutableStateOf<List<ExecutionRecord>?>(null) }
  var instinctError by remember { mutableStateOf(false) }
  var refresh by remember { mutableIntStateOf(0) }
  val blocked by remember(viewModel, assistant) {
    derivedStateOf { viewModel.structuredReadiness(assistant.value).reason() }
  }
  val callbacks = rememberRecentCallbacks(viewModel)
  val filter = if (destination != null) LogFilter.ALL else selected
  LaunchedEffect(destination) { if (destination != null) selected = LogFilter.ALL }
  LaunchedEffect(active, refresh, filter) {
    if (!active || filter != LogFilter.INSTINCT) return@LaunchedEffect
    InstinctExecutionJournal.updates.collectLatest {
      val result = withContext(Dispatchers.IO) {
        runCatching {
          InstinctExecutions.journal(context).recent(60)
            .filter { it.transport !in setOf(ExecutionTransport.PANEL, ExecutionTransport.UNDO) }.take(20)
        }
      }
      result.onSuccess { instinct = it }
      instinctError = result.isFailure
    }
  }
  val shown = recent?.copy(blocked = blocked)
  val days = remember(recent?.days, filter) {
    recent?.days.orEmpty().mapNotNull { day ->
      val groups = day.groups.filter(filter::includes)
      day.copy(groups = groups).takeIf { groups.isNotEmpty() }
    }
  }
  if (shown != null && (shown.quick.isNotEmpty() || shown.suggestions.isNotEmpty())) rows.section("inicio_quick") { number ->
    Column(verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
      SectionLabel("ACCESOS RÁPIDOS", number = number)
      RecentActionsQuickRows(shown, callbacks, showTitle = false, showEmpty = false, inicio = true,
        onOptions = { title, list -> options = title to list })
    }
  }
  rows.onRefresh { refresh++; viewModel.refreshInicioHistory() }
  val today = remember(recent?.days) {
    recent?.days.orEmpty().firstOrNull { it.label == "Hoy" }?.groups.orEmpty().sumOf { it.runs.size }
  }
  rows.section("log_header", gap = false) { number ->
    Column(Modifier.fillMaxWidth().testTag("overlay_recent"), verticalArrangement = Arrangement.spacedBy(InicioSpacing.inline)) {
      SectionLabel("BITÁCORA", InicioText.count(today.takeIf { shown != null }, "HOY") { "$it hoy" }, number = number)
      // 1.64.0: the filters as words in one line, the same 1 dp line as the tabs under the selected one.
      val position by animatedWordPosition(filter.ordinal)
      InicioWords(
        labels = remember { LogFilter.entries.map { it.label } },
        selected = filter.ordinal,
        position = { position },
        tag = { "inicio_log_${LogFilter.entries[it].name.lowercase()}" },
        onSelect = { selected = LogFilter.entries[it] },
        spacing = 10.dp,
      )
      shown?.message?.let { InicioDescription(it) }
      blocked?.let { InicioDescription(it) }
      if (filter == LogFilter.INSTINCT) {
        if (instinctError) InicioDescription("No se pudieron actualizar las órdenes de ${com.example.phone.AgentIdentity.current}.")
        else if (instinct == null) InicioPlaceholder(4, listOf(0.85f, 0.4f, 0.7f, 0.4f), MaterialTheme.typography.bodyMedium)
        else if (instinct.orEmpty().isEmpty()) InicioEmpty("Todavía no hay órdenes de ${com.example.phone.AgentIdentity.current}.")
      } else if (shown == null) InicioPlaceholder(4, listOf(0.3f, 0.85f, 0.6f, 0.75f), MaterialTheme.typography.bodyLarge)
      else if (days.isEmpty() && !shown.readFailed) {
        if (filter == LogFilter.ALL) InicioEmpty("Todavía no hay acciones del panel.")
        else InicioDescription("No hay entradas con este filtro.")
      }
    }
  }
  if (filter == LogFilter.INSTINCT) {
    instinct.orEmpty().forEach { order ->
      rows.row("log:instinct:${order.executionId}", gap = false) { OrderRow(order, clock) }
    }
  }
  days.forEach { day ->
    rows.row("log:day:${day.label}", gap = false) { RecentActionsDay(day.label, inicio = true) }
    day.groups.forEach { group ->
      rows.row(group.id, gap = false, aliases = group.ids, type = "log-action") {
        var details by rememberSaveable(group.id) { mutableStateOf(false) }
        Column(Modifier.inicioHairline().padding(vertical = InicioSpacing.compact)) {
          RecentActionsRow(group, blocked == null, callbacks, leaving = false, compact = true,
            onDetail = { details = !details }, onOptions = { title, list -> options = title to list },
            inicio = true) { editing = group }
          if (filter == LogFilter.ERRORS && group.status != RecentActions.Status.FAILED) {
            InicioDescription("Incluye un intento fallido.", Modifier.padding(start = rememberHoursWidth()))
          }
          WhyDetail(group, details, onRetry = { callbacks.onRepeat(group.id) })
        }
      }
    }
  }
  if (shown != null && filter != LogFilter.INSTINCT && !shown.empty) rows.row("log_footer", gap = false) {
    Box(Modifier.inicioHairline().padding(vertical = InicioSpacing.compact)) { RecentActionsClear(shown, callbacks) }
  }
  RecentActionsEdit(editing, blocked == null, callbacks, onDismiss = { editing = null })
  options?.let { (title, list) -> InicioOptionsSheet(title, list) { options = null } }
}

@Composable
@NonRestartableComposable
internal fun LastAnswerRow(rows: InicioRows, viewModel: MainViewModel, assistant: State<FloatingAssistantState>) {
  val last by viewModel.lastInfoAnswer.collectAsStateWithLifecycle()
  val currentlyShown by remember(assistant) {
    derivedStateOf { assistant.value.let { state -> state.answer?.spoken?.let { it == state.status } == true } }
  }
  val item = last ?: return
  if (currentlyShown) return
  rows.row("last_answer") {
    var expanded by rememberSaveable(item.shownAt) { mutableStateOf(false) }
    Column {
      if (expanded) {
        val context = LocalContext.current
        val config = androidx.compose.ui.platform.LocalConfiguration.current
        val time = remember(item.shownAt, config) {
          val date = java.util.Date(item.shownAt)
          android.text.format.DateFormat.getDateFormat(context).format(date) + " " +
            android.text.format.DateFormat.getTimeFormat(context).format(date)
        }
        InicioDescription("Consultado $time")
        AnswerCard(item.answer, onClose = { expanded = false }, onAction = viewModel::runInfoAction)
      } else {
        // 1.82.0 (Carbon Main): a graphite plate that holds what was consulted (informational, it is opened, not run):
        // the kicker, the answer's subject and its datum, as the pill's answer card reads.
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp)
          .clip(com.example.ui.theme.InstoCarbon.card)
          .carbonPlate(com.example.ui.theme.InstoCarbon.card)
          .clickable(role = androidx.compose.ui.semantics.Role.Button, onClickLabel = "Ver la última respuesta") { expanded = true }
          .padding(horizontal = InicioSpacing.row + InicioSpacing.inline, vertical = InicioSpacing.row)
          .testTag("inicio_last_answer"), verticalAlignment = Alignment.CenterVertically) {
          Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text("ÚLTIMA RESPUESTA", style = com.example.ui.theme.InstoCarbon.kicker(), color = InicioInk.meta, maxLines = 1)
            Text(item.answer.label, style = MaterialTheme.typography.titleMedium, color = InicioInk.primary, maxLines = 1,
              overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
          }
          item.answer.headline?.let {
            Text(it, style = com.example.ui.theme.InstoCarbon.figure(20f), color = InicioInk.primary, maxLines = 1,
              modifier = Modifier.padding(start = InicioSpacing.row))
          }
        }
      }
    }
  }
}

/** What «¿Por qué?» shows of one row, read when opened. */
private data class Why(val heard: String?, val resolver: ActionTrace.Resolver?, val action: String, val params: List<String>,
  val check: String, val reason: String?)

/**
 * «¿Por qué?» (1.63.0), collapsed: what Insto understood, who resolved it (the phone, or Gemini/Groq), the action and
 * its parameters, how it checked the result and, when it failed, why and a one-touch retry. From the journal's row and
 * [ActionTrace]; no AI is asked.
 */
@Composable
private fun WhyDetail(group: RecentActions.Group, open: Boolean, onRetry: () -> Unit) {
  val context = LocalContext.current.applicationContext
  var why by remember(group.id) { mutableStateOf<Result<Why>?>(null) }
  LaunchedEffect(open, group.id) {
    if (!open || why != null) return@LaunchedEffect
    why = withContext(Dispatchers.IO) { runCatching { readWhy(context, group) } }
  }
  Column(Modifier.padding(start = rememberHoursWidth())) {
    val reduced = rememberReducedMotion()
    AnimatedVisibility(open, enter = if (reduced) EnterTransition.None else fadeIn(tween(InstoMotion.Short)) + expandVertically(tween(InstoMotion.Short)),
      exit = if (reduced) ExitTransition.None else fadeOut(tween(InstoMotion.Short)) + shrinkVertically(tween(InstoMotion.Short))) {
      val w = why?.getOrNull()
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (w == null) Text(if (why?.isFailure == true) "No se pudieron leer los detalles." else "Cargando detalles…", style = MaterialTheme.typography.bodySmall, color = InicioInk.secondary)
        else {
          @Composable fun line(label: String, value: String) =
            Text("$label: $value", style = MaterialTheme.typography.bodySmall, color = InicioInk.secondary)
          line("Entendí", w.heard?.let { "«$it»" } ?: "no quedó registrado")
          line("Lo resolví", w.resolver?.label ?: "no quedó registrado")
          line("Acción", w.action + if (w.params.isNotEmpty()) " (${w.params.joinToString(", ")})" else "")
          line("Comprobación", w.check)
          w.reason?.let { line("Motivo", it) }
          if (group.status == RecentActions.Status.FAILED)
            TextButton(onClick = onRetry, modifier = Modifier.heightIn(min = 48.dp)) { Text("Reintentar") }
        }
      }
    }
  }
}

private fun readWhy(context: android.content.Context, group: RecentActions.Group): Why {
  val trace = ActionTrace.read(context, group.id)
  val row = com.example.phone.InstinctExecutions.journal(context).get(group.id)
  val entry = PanelHistory.entry(context, group.id)
  val params = group.fields.map { "${it.label}: ${it.value}" }
  val check = when (group.status) {
    RecentActions.Status.DONE -> "leí el estado del teléfono después y coincidía"
    RecentActions.Status.HANDED_OFF -> "se lo pasé a la app; ese resultado no se puede leer desde acá"
    RecentActions.Status.FAILED -> "leí el estado del teléfono después y no cambió"
    RecentActions.Status.UNKNOWN -> "no pude leer el estado del teléfono"
    RecentActions.Status.RUNNING -> "todavía la estoy ejecutando o comprobando"
  }
  return Why(trace?.heard, trace?.resolver, entry?.summary ?: group.title, params, check,
    row?.reason?.takeIf { group.status != RecentActions.Status.DONE })
}
