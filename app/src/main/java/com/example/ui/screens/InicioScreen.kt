package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.phone.ActionTrace
import com.example.phone.BriefingDay
import com.example.phone.InfoAnswer
import com.example.phone.PanelHistory
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.ui.AssistSurface
import com.example.ui.AssistSurfaceHost
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import com.example.ui.MainViewModel
import com.example.ui.NowStrip
import com.example.ui.RecentActions
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.StrikeText
import com.example.ui.components.TracedTextField
import com.example.ui.theme.HoldToConfirmButton
import com.example.ui.theme.IconButton
import com.example.ui.theme.TextButton
import com.example.ui.theme.scrollFade
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Inicio's sections (1.63.0): plain words in a row, like the rest of Insto; the active one is kept across rotation. */
enum class InicioTab(val label: String) {
  INICIO("Inicio"), NOTAS("Notas"), RUTINAS("Rutinas"), INSTINCT("Instinct"), APRENDER("Aprender")
}

/**
 * Inicio (1.63.0): the pill stretched to the whole screen. The request's own part (field, microphone, chips, the
 * result card, confirmations, the follow-up) is [AssistSurface] itself, on the same session as the pill; above it,
 * Inicio's sections. Nothing here interprets or runs a request: every action goes to the same [MainViewModel].
 *
 * Painted from local data first (Ahora, Para decidir, Bitácora); the SMN and Instinct come after, off the main thread,
 * into places already laid out, so nothing moves.
 */
@Composable
fun InicioScreen(
  viewModel: MainViewModel,
  state: FloatingAssistantState,
  host: AssistSurfaceHost,
  hasMic: MutableState<Boolean>,
  autoSendEnabled: Boolean,
  motion: PanelMotion,
  simpleMode: Boolean,
  /** Inicio was reached from the pill: a swipe down from the top (or back) returns there. */
  canCollapse: Boolean,
  onCollapse: () -> Unit,
  onOpenSettings: (String?) -> Unit,
  /** A revision that changes when Inicio comes back to the front: its local sections read again. */
  resumed: Int,
  /** A section to open, from a search result or a request («abrí mis notas»). */
  tabRequest: MutableState<InicioTab?>,
) {
  var tab by rememberSaveable { mutableStateOf(InicioTab.INICIO) }
  LaunchedEffect(tabRequest.value) { tabRequest.value?.let { tab = it; tabRequest.value = null } }
  var query by rememberSaveable { mutableStateOf("") }
  var searching by rememberSaveable { mutableStateOf(false) }
  // One scroll position per section, kept while switching and across rotation (saveable).
  val scrolls = InicioTab.entries.map { rememberScrollState() }
  val searchScroll = rememberScrollState()
  // The local sections read again after a result, a return to the front, or one of their own changes.
  var local by remember { mutableIntStateOf(0) }
  val revision = Triple(resumed, state.resultCard?.id, local)
  AssistSurface(
    viewModel = viewModel,
    state = state,
    host = host,
    hasMic = hasMic,
    autoSendEnabled = autoSendEnabled,
    autoFocusText = false,
    simpleMode = simpleMode,
    motion = motion,
    layout = PanelLayout.FULL,
    fullHeader = {
      InicioTopBar(
        searching = searching,
        query = query,
        onQuery = { query = it },
        onSearch = { searching = true },
        onCloseSearch = { searching = false; query = "" },
        onSettings = { onOpenSettings(null) },
        canCollapse = canCollapse,
        onCollapse = onCollapse,
      )
    },
    fullContent = {
      if (searching && query.isNotBlank()) {
        Column(Modifier.fillMaxSize().scrollFade(searchScroll).verticalScroll(searchScroll)) {
          GlobalSearchResults(query, onOpen = { hit ->
            searching = false; query = ""
            when (hit) {
              is SearchHit.Section -> tab = hit.tab
              is SearchHit.Setting -> onOpenSettings(hit.key)
              is SearchHit.Example -> { viewModel.prefillFloatingText(hit.text) }
            }
          })
        }
      } else {
        InicioTabs(tab) { tab = it }
        val scroll = scrolls[tab.ordinal]
        Column(
          Modifier.fillMaxSize().scrollFade(scroll).verticalScroll(scroll).padding(top = 8.dp),
          verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
          when (tab) {
            InicioTab.INICIO -> MainSection(viewModel, state, revision) { local++ }
            InicioTab.NOTAS -> NotesSection(revision)
            InicioTab.RUTINAS -> RoutinesSection(viewModel, state, revision)
            InicioTab.INSTINCT -> InstinctSection(revision, onOpenSettings) { local++ }
            InicioTab.APRENDER -> LearnSection(viewModel, state)
          }
        }
      }
    },
  )
}

@Composable
private fun InicioTopBar(
  searching: Boolean,
  query: String,
  onQuery: (String) -> Unit,
  onSearch: () -> Unit,
  onCloseSearch: () -> Unit,
  onSettings: () -> Unit,
  canCollapse: Boolean,
  onCollapse: () -> Unit,
) {
  // From the pill: a swipe down on the top bar takes Inicio back to it, past 64 dp.
  val collapse = if (!canCollapse) Modifier else Modifier.pointerInput(Unit) {
    var dragged = 0f
    detectVerticalDragGestures(onDragStart = { dragged = 0f }, onDragEnd = { if (dragged > 64.dp.toPx()) onCollapse() }) { change, amount ->
      dragged += amount
      change.consume()
    }
  }
  Column(collapse.fillMaxWidth().testTag("inicio_top_bar")) {
    if (canCollapse) Box(Modifier.fillMaxWidth().padding(bottom = 6.dp), contentAlignment = Alignment.Center) {
      // The handle: the pill's top edge, now at the top of the screen.
      Box(Modifier.size(width = 32.dp, height = 3.dp)
        .then(Modifier.padding(0.dp))
        .clickable(onClickLabel = "Volver al panel", onClick = onCollapse)
        .testTag("inicio_collapse_handle")) {
        HorizontalDivider(thickness = 3.dp, color = MaterialTheme.colorScheme.outline)
      }
    }
    Row(verticalAlignment = Alignment.CenterVertically) {
      if (searching) {
        TracedTextField(value = query, onValueChange = onQuery, maxLines = 1,
          placeholder = { Text("Buscar en notas, bitácora, rutinas, ajustes…") },
          modifier = Modifier.weight(1f).testTag("inicio_search_field"))
        IconButton(onClick = onCloseSearch) { Icon(Icons.Filled.Close, "Cerrar la búsqueda") }
      } else {
        Text("Insto", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
        IconButton(onClick = onSearch, modifier = Modifier.testTag("inicio_search")) {
          Icon(Icons.Filled.Search, "Buscar", tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      IconButton(onClick = onSettings, modifier = Modifier.testTag("inicio_settings")) {
        Icon(Icons.Filled.Settings, "Ajustes", tint = MaterialTheme.colorScheme.onSurfaceVariant)
      }
    }
  }
}

@Composable
private fun InicioTabs(selected: InicioTab, onSelect: (InicioTab) -> Unit) {
  val colors = MaterialTheme.colorScheme
  Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
    InicioTab.entries.forEach { t ->
      val active = t == selected
      Text(
        t.label,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
        color = if (active) colors.onSurface else colors.onSurfaceVariant,
        modifier = Modifier.heightIn(min = 40.dp).clickable(
          interactionSource = remember { MutableInteractionSource() },
          indication = remember { com.example.ui.theme.InstoIndication() },
        ) { onSelect(t) }.padding(vertical = 10.dp).testTag("inicio_tab_${t.name.lowercase()}"),
      )
    }
  }
}

// ---- Inicio ----

@Composable
private fun MainSection(viewModel: MainViewModel, state: FloatingAssistantState, revision: Any, changed: () -> Unit) {
  DayHeader(viewModel)
  DecideStrip(viewModel, state, revision, changed)
  // «Ahora», open: the session's own strip (the same items and controls as the pill's line), without the pending
  // requests, which «Para decidir» offers.
  val now = state.now.filter { it.kind != NowStrip.Kind.PENDING }
  if (now.isNotEmpty()) Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    SectionLabel("AHORA")
    com.example.ui.components.NowStripView(now, expanded = true, actions = com.example.ui.components.NowStripActions(
      onToggle = {}, onAct = { item -> viewModel.runNowItem(item) {} }, onDiscard = viewModel::discardNowItem),
      enabled = state.mode == FloatingMode.IDLE || state.mode == FloatingMode.TYPING)
  }
  // A follow-up conversation in course: a thread above the log.
  if (state.followUp) Text("Seguimos con lo anterior: «${state.transcript ?: state.status.orEmpty()}»",
    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    modifier = Modifier.testTag("inicio_follow_up"))
  LogSection(viewModel, state, revision, changed)
}

@Composable
private fun SectionLabel(text: String) {
  Text(text, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

/** What [DayHeader] shows: the local summary first, the SMN when it answers. */
private data class DayView(val today: InfoAnswer, val tomorrow: String?, val holiday: String?, val weatherLoaded: Boolean)

/**
 * «¿Cómo viene el día?», compact (1.63.0): the same summary as the pill's ([com.example.ui.DayBriefingPanel.build]),
 * its first lines only; a touch opens it whole. Before any data a fixed-height line keeps the place.
 */
@Composable
private fun DayHeader(viewModel: MainViewModel) {
  val context = LocalContext.current.applicationContext as android.app.Application
  var view by remember { mutableStateOf<DayView?>(null) }
  var open by rememberSaveable { mutableStateOf(false) }
  LaunchedEffect(Unit) {
    val sources = withContext(Dispatchers.IO) { runCatching { com.example.phone.DayBriefingSources.read(context) }.getOrNull() }
      ?: com.example.phone.DayBriefing.Sources()
    val holiday = withContext(Dispatchers.IO) { runCatching { holidayLine(context) }.getOrNull() }
    view = DayView(com.example.ui.DayBriefingPanel.build(BriefingDay.TODAY, sources, null), null, holiday, false)
    // The SMN after the layout, in the background: the place for its lines is already there.
    val weather = com.example.phone.weather.DeviceWeatherQueries.of(context)
    val today = runCatching {
      weather.answer(com.example.phone.WeatherIntentParser.forecastCommand(com.example.phone.WeatherIntentParser.TODAY))
    }.getOrNull()
    val tomorrow = runCatching {
      weather.answer(com.example.phone.WeatherIntentParser.forecastCommand(com.example.phone.WeatherIntentParser.TOMORROW))
    }.getOrNull()
    view = DayView(com.example.ui.DayBriefingPanel.build(BriefingDay.TODAY, sources, today),
      com.example.ui.DayBriefingPanel.line(tomorrow), holiday, true)
  }
  val colors = MaterialTheme.colorScheme
  Column(
    Modifier.fillMaxWidth().animateContentSize().clickable(
      interactionSource = remember { MutableInteractionSource() },
      indication = remember { com.example.ui.theme.InstoIndication() },
      onClickLabel = if (open) "Achicar" else "Ver el día completo",
    ) { open = !open }.testTag("inicio_day"),
    verticalArrangement = Arrangement.spacedBy(2.dp),
  ) {
    val shown = view
    SectionLabel("HOY")
    // Three lines are always reserved, so the SMN's arrival never moves what is below.
    Column(Modifier.heightIn(min = 64.dp)) {
      if (shown == null) Text("…", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
      else {
        Text(shown.today.headline ?: shown.today.label, style = MaterialTheme.typography.titleMedium, maxLines = 1,
          overflow = TextOverflow.Ellipsis)
        val first = shown.today.rows.firstOrNull()
        Text(listOfNotNull(shown.today.caption, first?.let { listOfNotNull(it.lead, it.text).joinToString(" ").trim() }).joinToString(" · ").ifBlank {
          if (shown.weatherLoaded) "Sin pronóstico del SMN por ahora." else "Esperando al SMN…" },
          style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(shown.holiday, shown.tomorrow?.let { "Mañana: $it" }).joinToString(" · ").ifBlank { " " },
          style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
      }
    }
    AnimatedVisibility(open && shown != null) {
      shown?.let { com.example.ui.components.AnswerCard(it.today, onClose = { open = false }, onAction = viewModel::runInfoAction) }
    }
  }
}

/** Today or tomorrow as a holiday or a non-working day, from the cached list only (no network here). */
private fun holidayLine(context: android.content.Context): String? {
  val today = com.example.phone.HolidayStore.today()
  val list = com.example.phone.HolidayStore.read(context, today.year).list
  com.example.phone.Holidays.on(list, today).firstOrNull()?.let { return "Hoy: ${it.name} (${it.kind.label.lowercase()})" }
  com.example.phone.Holidays.on(list, today.plusDays(1)).firstOrNull()?.let { return "Mañana: ${it.name} (${it.kind.label.lowercase()})" }
  return null
}

/** One thing waiting for the person in «Para decidir». */
private data class Decision(val key: String, val title: String, val detail: String?, val actions: List<Pair<String, () -> Unit>>)

/** The local facts «Para decidir» is built from, read off the main thread. */
private data class DecideSources(
  val questions: List<com.example.phone.InstinctQuestionNotifications.Open> = emptyList(),
  val proposals: List<com.example.phone.ProposalBook.Proposal> = emptyList(),
  val unverified: List<PanelHistory.Entry> = emptyList(),
  val workdayWithoutAlarm: Boolean = false,
)

private fun readDecideSources(context: android.content.Context, now: Long): DecideSources {
  val questions = runCatching { com.example.phone.InstinctQuestionNotifications.open(context) }.getOrDefault(emptyList())
  val proposals = runCatching { com.example.phone.InstinctProposalCenter.book.pending() }.getOrDefault(emptyList())
  val unverified = runCatching {
    PanelHistory.recent(context, 20).filter {
      it.verdict == com.example.phone.OutcomeVerdict.INDETERMINATE && now - it.at < 24 * 3_600_000L
    }.take(3)
  }.getOrDefault(emptyList())
  return DecideSources(questions, proposals, unverified, workdayWithoutAlarm(context))
}

/** Tomorrow is a working day (Monday to Friday and no holiday in the cached list) and no alarm rings tomorrow. */
private fun workdayWithoutAlarm(context: android.content.Context): Boolean = runCatching {
  val tomorrow = com.example.phone.HolidayStore.today().plusDays(1)
  if (tomorrow.dayOfWeek == java.time.DayOfWeek.SATURDAY || tomorrow.dayOfWeek == java.time.DayOfWeek.SUNDAY) return false
  val list = com.example.phone.HolidayStore.read(context, tomorrow.year).list
  if (com.example.phone.Holidays.on(list, tomorrow).any { it.kind.holiday }) return false
  val next = context.getSystemService(android.app.AlarmManager::class.java)?.nextAlarmClock?.triggerTime
  val zone = java.time.ZoneId.systemDefault()
  next == null || java.time.Instant.ofEpochMilli(next).atZone(zone).toLocalDate() != tomorrow
}.getOrDefault(false)

/**
 * «Para decidir» (1.63.0): only when something needs the person; each item is solved or dismissed right here. Nothing
 * is notified and nothing is sent by WhatsApp from here.
 */
@Composable
private fun DecideStrip(viewModel: MainViewModel, state: FloatingAssistantState, revision: Any, changed: () -> Unit) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var sources by remember { mutableStateOf(DecideSources()) }
  var dismissed by rememberSaveable { mutableStateOf(listOf<String>()) }
  LaunchedEffect(revision) {
    sources = withContext(Dispatchers.IO) { readDecideSources(context, System.currentTimeMillis()) }
  }
  fun background(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { runCatching(block) }; changed() }
  val items = buildList {
    sources.questions.forEach { open ->
      val q = open.question
      val choices: List<Pair<String, () -> Unit>> =
        if (open.preview) listOf("Ver" to { background { com.example.phone.InstinctQuestionNotifications.approve(context, open.id) } })
        else q.options.mapIndexed { i, label -> label to { background { com.example.phone.InstinctQuestionNotifications.answer(context, open.id, i) } } }
      add(Decision("q:${open.id}", "Instinct pregunta: ${q.text}", null,
        choices + ("Descartar" to { background { com.example.phone.InstinctQuestionNotifications.discard(context, open.id) } })))
    }
    sources.proposals.forEach { p ->
      add(Decision("p:${p.id}", "Propuesta de Instinct: ${p.summary}", p.order.take(80),
        listOf("Confirmar" to { viewModel.confirmInstinctProposalFromNotification(p.id, p.token); changed() },
          "Descartar" to { background { com.example.phone.InstinctProposalCenter.discard(context, p.id) } })))
    }
    state.pendingRequest?.let { pending ->
      add(Decision("r:${pending.id}", pending.text, "Quedó sin hacer, sin conexión.",
        listOf("Hacer ahora" to { viewModel.runPendingRequest(pending.id) {} }, "Descartar" to { viewModel.discardPendingRequest(pending.id) })))
    }
    sources.unverified.forEach { entry ->
      add(Decision("u:${entry.id}", entry.summary, "No pude confirmar si se hizo.",
        listOf("Revisar" to { viewModel.checkRecentAction(entry.id) })))
    }
    if (sources.workdayWithoutAlarm) add(Decision("alarm:${com.example.phone.HolidayStore.today()}",
      "Mañana es laborable y no hay alarma", null,
      listOf("Poner una" to { viewModel.prefillFloatingText("poné una alarma mañana a las ") })))
  }.filter { it.key !in dismissed }
  if (items.isEmpty()) return
  Column(Modifier.fillMaxWidth().testTag("inicio_decide"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
    SectionLabel("PARA DECIDIR")
    items.forEach { d ->
      Column(Modifier.fillMaxWidth()) {
        Text(d.title, style = MaterialTheme.typography.bodyLarge, maxLines = 3, overflow = TextOverflow.Ellipsis)
        d.detail?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
          d.actions.forEach { (label, act) -> TextButton(onClick = act, modifier = Modifier.heightIn(min = 48.dp)) { Text(label) } }
          if (d.actions.none { it.first == "Descartar" }) TextButton(onClick = { dismissed = dismissed + d.key },
            modifier = Modifier.heightIn(min = 48.dp)) { Text("Descartar") }
        }
      }
    }
  }
}

/**
 * The Bitácora (1.63.0): the panel's history by day ([com.example.ui.RecentActionsModel], the same rows and the same
 * buttons as the pill's «Acciones recientes»), each with its collapsed «¿Por qué?».
 */
@Composable
private fun LogSection(viewModel: MainViewModel, state: FloatingAssistantState, revision: Any, changed: () -> Unit) {
  val context = LocalContext.current.applicationContext
  var recent by remember { mutableStateOf<RecentActions?>(null) }
  LaunchedEffect(revision, PanelHistory.revision) {
    recent = withContext(Dispatchers.IO) {
      runCatching {
        com.example.ui.RecentActionsModel.build(PanelHistory.recent(context), PanelHistory.quickActions(context), System.currentTimeMillis())
      }.getOrNull()
    }
  }
  val blocked = remember(state) { viewModel.structuredBlock() }
  val base = com.example.ui.rememberRecentCallbacks(viewModel)
  // Each change reads the log again; «Cerrar» has nothing to close here.
  val callbacks = remember(base) {
    com.example.ui.components.RecentActionsCallbacks(onClose = {},
      onRepeat = base.onRepeat, onCheck = base.onCheck, onEdit = base.onEdit,
      onPin = { base.onPin(it); changed() }, onRunQuick = base.onRunQuick, onUnpinQuick = { base.onUnpinQuick(it); changed() },
      onDelete = { base.onDelete(it); changed() }, onClear = { base.onClear(); changed() })
  }
  val shown = recent ?: return
  com.example.ui.components.RecentActionsList(shown.copy(blocked = blocked), callbacks, log = true,
    detail = { group -> WhyDetail(group, onRetry = { base.onRepeat(group.id) }) })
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
internal fun WhyDetail(group: RecentActions.Group, onRetry: () -> Unit) {
  val context = LocalContext.current.applicationContext
  var open by rememberSaveable(group.id) { mutableStateOf(false) }
  var why by remember(group.id) { mutableStateOf<Why?>(null) }
  LaunchedEffect(open, group.id) {
    if (!open || why != null) return@LaunchedEffect
    why = withContext(Dispatchers.IO) { runCatching { readWhy(context, group) }.getOrNull() }
  }
  val colors = MaterialTheme.colorScheme
  Column(Modifier.padding(start = 30.dp)) {
    Text(if (open) "Ocultar ¿por qué?" else "¿Por qué?", style = MaterialTheme.typography.labelSmall,
      color = colors.onSurfaceVariant,
      modifier = Modifier.heightIn(min = 32.dp).clickable(onClickLabel = "¿Por qué?") { open = !open }.padding(vertical = 8.dp)
        .testTag("inicio_why"))
    AnimatedVisibility(open) {
      val w = why
      Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        if (w == null) Text("…", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
        else {
          @Composable fun line(label: String, value: String) =
            Text("$label: $value", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
          line("Entendí", w.heard?.let { "«$it»" } ?: "no quedó registrado")
          line("Lo resolví", w.resolver?.label ?: "no quedó registrado")
          line("Acción", w.action + if (w.params.isNotEmpty()) " (${w.params.joinToString(", ")})" else "")
          line("Comprobación", w.check)
          w.reason?.let { line("Motivo", it) }
          if (group.status == RecentActions.Status.FAILED || group.status == RecentActions.Status.UNKNOWN)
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
  }
  return Why(trace?.heard, trace?.resolver, entry?.summary ?: group.title, params, check,
    row?.reason?.takeIf { group.status != RecentActions.Status.DONE })
}

// ---- Notas ----

/**
 * Notes and lists (1.63.0), whole: create, edit in place, cross out with the panel's own stroke, delete with
 * «Deshacer». The same store as the voice orders ([com.example.phone.NotesStore]).
 */
@Composable
private fun NotesSection(revision: Any) {
  val context = LocalContext.current.applicationContext
  val store = remember(context) { com.example.phone.NotesStore.of(context) }
  val scope = rememberCoroutineScope()
  var book by remember { mutableStateOf<com.example.phone.NotesBook?>(null) }
  var undo by remember { mutableStateOf<Pair<String, com.example.phone.NotesBook>?>(null) }
  var editing by remember { mutableStateOf<Pair<String?, Long>?>(null) }
  var draft by rememberSaveable { mutableStateOf("") }
  var newItem by rememberSaveable { mutableStateOf("") }
  LaunchedEffect(revision) { book = withContext(Dispatchers.IO) { runCatching { store.read() }.getOrNull() } }
  fun change(undoLabel: String? = null, transform: (com.example.phone.NotesBook) -> com.example.phone.NotesBook) = scope.launch {
    val before = book
    book = withContext(Dispatchers.IO) {
      runCatching { store.update { current -> transform(current) to Unit }.first }.getOrNull()
    } ?: book
    if (undoLabel != null && before != null) undo = undoLabel to before
  }
  val current = book ?: return
  val now = System.currentTimeMillis()
  undo?.let { (label, before) ->
    Row(verticalAlignment = Alignment.CenterVertically) {
      Text(label, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
      TextButton(onClick = {
        undo = null
        scope.launch { withContext(Dispatchers.IO) { runCatching { store.replace(before) } }; book = before }
      }, modifier = Modifier.testTag("inicio_notes_undo")) { Text("Deshacer") }
    }
  }
  val listKey = current.currentListKey()
  current.lists.forEach { list ->
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        SettingsGroupHeader("Lista ${list.name}", Modifier.weight(1f))
        TextButton(onClick = { change("Borré la lista ${list.name}.") { it.deleteList(list.key) } }) { Text("Borrar") }
      }
      if (list.items.isEmpty()) SettingsDescription("Vacía.")
      list.items.forEach { item ->
        NoteLine(item.text, struck = item.checkedAt != null, editing = editing == (list.key to item.id),
          onToggle = { change { it.toggle(list.key, item.id, System.currentTimeMillis()) } },
          onEdit = { editing = list.key to item.id },
          onSave = { text -> editing = null; if (text.isNotBlank()) change { it.editItem(list.key, item.id, text) } },
          onDelete = { change("Borré «${item.text}».") { b -> b.copy(lists = b.lists.map { l ->
            if (l.key == list.key) l.copy(items = l.items.filterNot { it.id == item.id }) else l }) } })
      }
      if (list.key == listKey) Row(verticalAlignment = Alignment.CenterVertically) {
        TracedTextField(newItem, { newItem = it }, Modifier.weight(1f).testTag("inicio_notes_add_item"), maxLines = 1,
          placeholder = { Text("Agregar a ${list.name}") })
        TextButton(onClick = {
          val text = newItem.trim(); newItem = ""
          if (text.isNotEmpty()) change { it.add(list.key, list.name, listOf(text), System.currentTimeMillis()).book }
        }) { Text("Agregar") }
      }
    }
  }
  SettingsGroupHeader("Notas sueltas")
  current.notes.forEach { note ->
    NoteLine(note.text, struck = false, editing = editing == (null to note.id),
      onToggle = null, onEdit = { editing = null to note.id },
      onSave = { text -> editing = null; if (text.isNotBlank()) change { it.editNote(note.id, text) } },
      onDelete = { change("Borré la nota.") { it.deleteNote(note.id) } })
  }
  Row(verticalAlignment = Alignment.CenterVertically) {
    TracedTextField(draft, { draft = it }, Modifier.weight(1f).testTag("inicio_notes_new"), maxLines = 3,
      placeholder = { Text("Nota nueva") })
    TextButton(onClick = {
      val text = draft.trim(); draft = ""
      if (text.isNotEmpty()) change { it.addNote(text, now).book }
    }) { Text("Guardar") }
  }
}

@Composable
private fun NoteLine(
  text: String, struck: Boolean, editing: Boolean, onToggle: (() -> Unit)?, onEdit: () -> Unit,
  onSave: (String) -> Unit, onDelete: () -> Unit,
) {
  if (editing) {
    var value by remember(text) { mutableStateOf(text) }
    Row(verticalAlignment = Alignment.CenterVertically) {
      TracedTextField(value, { value = it }, Modifier.weight(1f), maxLines = 3)
      TextButton(onClick = { onSave(value) }) { Text("Listo") }
    }
    return
  }
  Row(Modifier.fillMaxWidth().heightIn(min = 44.dp), verticalAlignment = Alignment.CenterVertically) {
    StrikeText(text, struck = struck, style = MaterialTheme.typography.bodyLarge,
      modifier = Modifier.weight(1f).then(if (onToggle != null) Modifier.clickable(onClickLabel = if (struck) "Destachar" else "Tachar",
        onClick = onToggle) else Modifier))
    TextButton(onClick = onEdit) { Text("Editar") }
    TextButton(onClick = onDelete) { Text("Borrar") }
  }
}

// ---- Rutinas y escenas ----

/**
 * What «Guardá eso como…» saved and the named scenes (1.63.0): run with one touch (held when a step is sensitive, as
 * the panel's confirmations), rename, delete. Running goes through the session, like saying its name.
 */
@Composable
private fun RoutinesSection(viewModel: MainViewModel, state: FloatingAssistantState, revision: Any) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var routines by remember { mutableStateOf<List<com.example.phone.ConfiguredRoutine>>(emptyList()) }
  var scenes by remember { mutableStateOf<List<com.example.phone.SceneDefinition>>(emptyList()) }
  var local by remember { mutableIntStateOf(0) }
  var renaming by remember { mutableStateOf<String?>(null) }
  var message by remember { mutableStateOf<String?>(null) }
  LaunchedEffect(revision, local) {
    withContext(Dispatchers.IO) {
      routines = runCatching { com.example.phone.RoutineDemonstration.demonstrated(PanelHistory.routines(context)) }.getOrDefault(emptyList())
      scenes = runCatching { com.example.phone.SceneStore(context).read() }.getOrDefault(emptyList())
    }
  }
  val idle = state.mode == FloatingMode.IDLE || state.mode == FloatingMode.TYPING
  fun io(done: String, block: () -> Boolean) = scope.launch {
    val ok = withContext(Dispatchers.IO) { runCatching(block).getOrDefault(false) }
    if (ok) runCatching { com.example.phone.InstinctCatalogPublisher.changed(context) }
    message = if (ok) done else "No se pudo guardar el cambio."
    local++
  }
  SectionLabel("RUTINAS")
  if (routines.isEmpty()) SettingsDescription("Hacé algunas cosas con Insto y decí «guardá eso como modo cine».")
  routines.forEach { routine ->
    val sensitive = routine.commands.any { com.example.phone.ConfirmHoldPolicy.requiresHold(it) }
    NamedRun(
      name = routine.name,
      detail = routine.commands.joinToString(" · ") { com.example.phone.CompoundChainPolicy.label(it) },
      sensitive = sensitive, enabled = idle, renaming = renaming == routine.id,
      onRun = { viewModel.runStructured(PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, argument = routine.name)) },
      onRename = { renaming = routine.id },
      onRenamed = { name ->
        renaming = null
        val wanted = com.example.phone.RoutineDemonstration.clean(name)
        if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
          com.example.phone.RoutineDemonstration.update(PanelHistory.routines(context), routine.id) { it.copy(name = wanted) }
        }
      },
      onDelete = { io("Borré «${routine.name}».") { com.example.phone.RoutineDemonstration.update(PanelHistory.routines(context), routine.id) { null } } },
    )
  }
  SectionLabel("ESCENAS")
  if (scenes.isEmpty()) SettingsDescription("Todavía no hay escenas. Se arman en Ajustes › Escenas.")
  scenes.forEach { scene ->
    NamedRun(
      name = scene.name, detail = "${scene.steps.size} pasos", sensitive = false, enabled = idle,
      renaming = renaming == scene.id,
      onRun = { viewModel.runStructured(PhoneCommand.Scene(scene.name)) },
      onRename = { renaming = scene.id },
      onRenamed = { name ->
        renaming = null
        val wanted = name.trim()
        if (wanted.isNotBlank()) io("Ahora se llama «$wanted».") {
          val store = com.example.phone.SceneStore(context)
          store.save(store.read().map { if (it.id == scene.id) it.copy(name = wanted) else it }); true
        }
      },
      onDelete = { io("Borré «${scene.name}».") {
        val store = com.example.phone.SceneStore(context)
        store.save(store.read().filterNot { it.id == scene.id }); true
      } },
    )
  }
  message?.let { SettingsDescription(it) }
}

@Composable
private fun NamedRun(
  name: String, detail: String, sensitive: Boolean, enabled: Boolean, renaming: Boolean,
  onRun: () -> Unit, onRename: () -> Unit, onRenamed: (String) -> Unit, onDelete: () -> Unit,
) {
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
    if (renaming) {
      var value by remember(name) { mutableStateOf(name) }
      Row(verticalAlignment = Alignment.CenterVertically) {
        TracedTextField(value, { value = it }, Modifier.weight(1f), maxLines = 1)
        TextButton(onClick = { onRenamed(value) }) { Text("Guardar") }
      }
    } else {
      Text(name, style = MaterialTheme.typography.titleMedium)
      Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
      if (sensitive) HoldToConfirmButton("Ejecutar", onConfirm = { if (enabled) onRun() }, shape = MaterialTheme.shapes.small)
      else com.example.ui.theme.OutlinedButton(onClick = onRun, enabled = enabled, shape = MaterialTheme.shapes.small,
        modifier = Modifier.heightIn(min = 48.dp)) { Text("Ejecutar") }
      TextButton(onClick = onRename) { Text("Renombrar") }
      TextButton(onClick = onDelete) { Text("Borrar") }
    }
  }
}

// ---- Instinct ----

/** What Instinct's section shows, read off the main thread. */
private data class InstinctView(
  val summary: InstinctSummary?,
  val questions: List<com.example.phone.InstinctQuestionNotifications.Open>,
  val orders: List<com.example.phone.ExecutionRecord>,
  val doorbell: String,
)

/**
 * Instinct (1.63.0): the doorbell's state, the questions waiting (answered here), the last orders of the mailbox with
 * their result, and the autonomy levels (a link to their setting). Nothing is sent by WhatsApp from here.
 */
@Composable
private fun InstinctSection(revision: Any, onOpenSettings: (String?) -> Unit, changed: () -> Unit) {
  val context = LocalContext.current.applicationContext
  val scope = rememberCoroutineScope()
  var view by remember { mutableStateOf<InstinctView?>(null) }
  LaunchedEffect(revision) {
    view = withContext(Dispatchers.IO) {
      runCatching {
        InstinctView(
          runCatching { loadInstinctSummary(context) }.getOrNull(),
          com.example.phone.InstinctQuestionNotifications.open(context),
          com.example.phone.InstinctExecutions.journal(context).recent(10)
            .filter { it.transport != com.example.phone.ExecutionTransport.PANEL && it.transport != com.example.phone.ExecutionTransport.UNDO },
          runCatching { com.example.phone.InstinctDoorbell.status(context) }.getOrDefault("Sin datos del timbre."),
        )
      }.getOrNull()
    }
  }
  val shown = view
  if (shown == null) { Text("…", color = MaterialTheme.colorScheme.onSurfaceVariant); return }
  SectionLabel("TIMBRE")
  Text(shown.doorbell, style = MaterialTheme.typography.bodyMedium)
  DoorbellMutedCard()
  SectionLabel("PREGUNTAS")
  if (shown.questions.isEmpty()) SettingsDescription("No hay preguntas sin responder.")
  shown.questions.forEach { open ->
    Column {
      Text(open.question.text, style = MaterialTheme.typography.bodyLarge)
      Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        fun act(block: () -> Unit) = scope.launch { withContext(Dispatchers.IO) { runCatching(block) }; changed() }
        if (open.preview) TextButton(onClick = { act { com.example.phone.InstinctQuestionNotifications.approve(context, open.id) } }) { Text("Ver") }
        else open.question.options.forEachIndexed { i, label ->
          TextButton(onClick = { act { com.example.phone.InstinctQuestionNotifications.answer(context, open.id, i) } }) { Text(label) }
        }
        TextButton(onClick = { act { com.example.phone.InstinctQuestionNotifications.discard(context, open.id) } }) { Text("Descartar") }
      }
    }
  }
  SectionLabel("ÚLTIMAS ÓRDENES")
  if (shown.orders.isEmpty()) SettingsDescription("Todavía no hay órdenes de Instinct.")
  shown.orders.forEach { row ->
    val time = orderTime(row.updatedAt)
    Column {
      Text(row.line.take(80), style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
      Text("$time · ${row.result ?: row.state.name.lowercase()}" + (row.reason?.let { " · $it" } ?: ""),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2,
        overflow = TextOverflow.Ellipsis)
    }
  }
  SectionLabel("AUTONOMÍA")
  Text(if (shown.summary?.enabled == true) "Órdenes de Instinct: activadas" else "Órdenes de Instinct: desactivadas",
    style = MaterialTheme.typography.bodyMedium)
  TextButton(onClick = { onOpenSettings(SettingsKeys.PROPOSALS) }, modifier = Modifier.testTag("inicio_autonomy")) {
    Text("Niveles de autonomía")
  }
}

/** «10/12 18:30»: when a mailbox order last changed. */
private fun orderTime(millis: Long): String =
  java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale.getDefault()).format(java.util.Date(millis))

// ---- Aprender ----

/**
 * Aprender (1.63.0): «Lo que no entendí» (teach with one touch) and the catalog of «¿Qué podés hacer?», headed by the
 * examples built from this phone's data ([FloatingAssistantState.examples], the same as the pill's chips). An example
 * goes to the field, as typed; nothing runs by itself.
 */
@Composable
private fun LearnSection(viewModel: MainViewModel, state: FloatingAssistantState) {
  val context = LocalContext.current
  var message by remember { mutableStateOf<String?>(null) }
  var missing by remember { mutableStateOf(emptySet<com.example.ui.UserCapabilityCatalog.Requirement>()) }
  LaunchedEffect(Unit) { missing = withContext(Dispatchers.IO) { com.example.ui.PhoneReadiness.missing(context) } }
  SectionLabel("LO QUE NO ENTENDÍ")
  MissedRequestsSection(onTeach = { entry ->
    context.startActivity(android.content.Intent(context, com.example.speech.GroqSettingsActivity::class.java)
      .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_PROVIDER, com.example.speech.GroqSettingsActivity.SECTION_PHRASES)
      .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_TEACH, entry.text)
      .putExtra(com.example.speech.GroqSettingsActivity.EXTRA_TEACH_CANONICAL, entry.canonical))
  }, onMessage = { message = it })
  message?.let { SettingsDescription(it) }
  if (state.examples.isNotEmpty()) {
    SectionLabel("PROBÁ CON TUS DATOS")
    state.examples.forEach { example ->
      Text("«$example»", style = MaterialTheme.typography.bodyMedium,
        modifier = Modifier.heightIn(min = 40.dp).clickable(onClickLabel = "Probar") { viewModel.prefillFloatingText(example) }
          .padding(vertical = 8.dp))
    }
  }
  SectionLabel("¿QUÉ PODÉS HACER?")
  com.example.ui.CapabilitiesCatalog(opened = null, missing = missing, onExample = { viewModel.prefillFloatingText(it) },
    onFix = { requirement -> com.example.ui.PhoneReadiness.fixFor(requirement)?.let { com.example.ui.PhoneReadiness.open(context, it) } })
}

// ---- Búsqueda global ----

/** One result of Inicio's search, by kind. */
private sealed interface SearchHit {
  data class Section(val tab: InicioTab) : SearchHit
  data class Setting(val key: String) : SearchHit
  data class Example(val text: String) : SearchHit
}

/** What the search looks into, read once per query off the main thread. Local only: no network, no AI. */
private data class SearchCorpus(
  val notes: List<String>, val log: List<String>, val routines: List<String>,
)

/**
 * The global search (1.63.0): notes, lists, the log, routines and scenes, capabilities ([com.example.ui.UserCapabilityCatalog])
 * and Ajustes ([com.example.ui.SettingsIndex], the same search as Ajustes). Grouped by kind; a touch opens its section.
 */
@Composable
private fun GlobalSearchResults(query: String, onOpen: (SearchHit) -> Unit) {
  val context = LocalContext.current.applicationContext
  var corpus by remember { mutableStateOf<SearchCorpus?>(null) }
  LaunchedEffect(Unit) {
    corpus = withContext(Dispatchers.IO) {
      val book = runCatching { com.example.phone.NotesStore.of(context).read() }.getOrNull()
      SearchCorpus(
        notes = book?.let { b -> b.lists.flatMap { l -> listOf("Lista ${l.name}") + l.items.map { it.text } } + b.notes.map { it.text } }.orEmpty(),
        log = runCatching { PanelHistory.recent(context).map { it.summary } }.getOrDefault(emptyList()).distinct(),
        routines = runCatching { PanelHistory.routines(context).read().map { it.name } }.getOrDefault(emptyList()) +
          runCatching { com.example.phone.SceneStore(context).read().map { it.name } }.getOrDefault(emptyList()),
      )
    }
  }
  val words = com.example.ui.SettingsIndex.normalized(query).split(' ').filter { it.isNotBlank() }
  fun matches(text: String) = com.example.ui.SettingsIndex.normalized(text).let { hay -> words.all { hay.contains(it) } }
  val c = corpus
  val groups = buildList {
    if (c != null) {
      add(Triple("Notas y listas", c.notes.filter(::matches), SearchHit.Section(InicioTab.NOTAS)))
      add(Triple("Bitácora", c.log.filter(::matches), SearchHit.Section(InicioTab.INICIO)))
      add(Triple("Rutinas y escenas", c.routines.filter(::matches), SearchHit.Section(InicioTab.RUTINAS)))
    }
  }
  Column(verticalArrangement = Arrangement.spacedBy(10.dp), modifier = Modifier.testTag("inicio_search_results")) {
    groups.filter { it.second.isNotEmpty() }.forEach { (title, hits, target) ->
      SectionLabel(title.uppercase())
      hits.take(8).forEach { hit -> ResultLine(hit) { onOpen(target) } }
    }
    val capabilities = com.example.ui.UserCapabilityCatalog.search(query)
    if (capabilities.isNotEmpty()) {
      SectionLabel("CAPACIDADES")
      capabilities.take(6).forEach { hit ->
        ResultLine("${hit.capability.title} · ${hit.capability.examples.firstOrNull().orEmpty()}") {
          onOpen(hit.capability.examples.firstOrNull()?.let { SearchHit.Example(it) } ?: SearchHit.Section(InicioTab.APRENDER))
        }
      }
    }
    val settings = com.example.ui.SettingsIndex.search(query)
    if (settings.isNotEmpty()) {
      SectionLabel("AJUSTES")
      settings.take(8).forEach { hit ->
        ResultLine(hit.setting?.title?.let { "${hit.section.title} › $it" } ?: hit.section.title) {
          onOpen(SearchHit.Setting(hit.section.key))
        }
      }
    }
    if (c != null && groups.all { it.second.isEmpty() } && capabilities.isEmpty() && settings.isEmpty())
      Text("No encontré nada con «${query.trim()}».", style = MaterialTheme.typography.bodyMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant)
  }
}

@Composable
private fun ResultLine(text: String, onClick: () -> Unit) {
  Text(text, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis,
    modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp).clickable(onClick = onClick).padding(vertical = 10.dp))
}
