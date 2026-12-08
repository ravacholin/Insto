package com.example.ui.screens

import android.content.Intent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.AccessibilityNew
import androidx.compose.material.icons.filled.Assistant
import androidx.compose.material.icons.filled.BluetoothConnected
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.PersonAdd
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.WarningAmber
import com.example.ui.theme.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import com.example.ui.theme.FilledIconButton
import androidx.compose.material3.Icon
import com.example.ui.theme.IconButton
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.example.ui.theme.TextButton
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.assist.AssistActivity
import com.example.data.PinnedContact
import com.example.ui.AccessibilitySetup
import com.example.ui.PingAssistUiState
import com.example.ui.RecordingUiState
import com.example.ui.components.PingOrb
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.outlineSheen
import com.example.ui.theme.pressSink
import com.example.ui.theme.InstoIndication
import androidx.compose.foundation.indication
import com.example.ui.theme.revealIn
import com.example.whatsapp.PhoneNumberUtils

/** One thing still to turn on, in the order the readiness card offers them. */
private data class ReadinessStep(
  val label: String,
  val done: Boolean,
  val icon: ImageVector,
  val tag: String,
  val onClick: () -> Unit,
)

@Composable
fun AssistantHomeScreen(
  uiState: PingAssistUiState,
  hasAudioPermission: Boolean,
  onEditContactClick: () -> Unit,
  onEditDrivingContactClick: () -> Unit,
  onClearDrivingContact: () -> Unit,
  onTapOpenChat: () -> Unit,
  onStartRecording: () -> Boolean,
  onStopAndSend: () -> Unit,
  onCancelRecording: () -> Unit,
  onRequestAudioPermission: () -> Unit,
  onOpenProviderSettings: () -> Unit,
  onOpenLearnedPhrases: () -> Unit = {},
  onConfigurationImported: () -> Unit = {},
  onToggleEyesFreeCues: (Boolean) -> Unit,
  onTestAudioCue: () -> Unit,
  onToggleBoomerangReturn: (Boolean) -> Unit,
  onToggleCarBtAutoVoice: (Boolean) -> Unit,
  onToggleNightWindow: (Boolean) -> Unit,
  onSetDefaultAssistantClick: () -> Unit,
  onClearLogs: () -> Unit,
  onDismissBanner: () -> Unit,
  /** The orb's live state ([com.example.ui.MainViewModel.recordingUi]); without it, [PingAssistUiState.recordingState]. */
  recording: State<RecordingUiState>? = null,
  /** True when something outside the app (the floating pill's gear) asked for the settings screen. */
  /** Ajustes to open: "" as they are, a row key, or «?búsqueda» (1.40.0); null for none. */
  openSettingsRequest: String? = null,
  onSettingsRequestHandled: () -> Unit = {},
  modifier: Modifier = Modifier,
) {
  val context = LocalContext.current
  val snackbarHostState = remember { SnackbarHostState() }
  // null: home. Otherwise the settings screen, opened on that row ("" opens it with nothing expanded).
  var settingsEntry by rememberSaveable { mutableStateOf<String?>(null) }
  // The home cascades in once per launch; coming back from Ajustes it is simply there.
  var introPlayed by rememberSaveable { mutableStateOf(false) }

  LaunchedEffect(uiState.statusBanner) {
    val msg = uiState.statusBanner
    if (msg != null) {
      snackbarHostState.showSnackbar(msg)
      onDismissBanner()
    }
  }

  val prefs = uiState.preferences
  val route = uiState.effectiveRoute
  val displayContact = route.contact ?: prefs.pinnedContact
  val system = uiState.systemState
  val healthIssues = rememberHealthIssueCount()
  val instinct = rememberInstinctSummary()
  val openSettings: (String?) -> Unit = { settingsEntry = it ?: "" }
  LaunchedEffect(openSettingsRequest) {
    if (openSettingsRequest != null) {
      settingsEntry = openSettingsRequest
      onSettingsRequestHandled()
    }
  }
  val talkToInsto = {
    runCatching {
      context.startActivity(Intent(context, AssistActivity::class.java).apply {
        action = Intent.ACTION_ASSIST
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
      })
    }
    Unit
  }

  val steps = listOf(
    ReadinessStep(stringResource(R.string.home_ready_contact), displayContact != null, Icons.Filled.PersonAdd,
      "readiness_contact", onEditContactClick),
    ReadinessStep(stringResource(R.string.home_ready_mic), hasAudioPermission, Icons.Filled.Mic,
      "mic_permission_pill", onRequestAudioPermission),
    ReadinessStep(stringResource(R.string.home_ready_assistant), system.isDefaultAssistant, Icons.Filled.Assistant,
      "assistant_role_badge", onSetDefaultAssistantClick),
    // The same Accessibility flow as Ajustes and the floating panel.
    ReadinessStep(stringResource(R.string.home_ready_accessibility), system.isAutoSendEnabled, Icons.Filled.AccessibilityNew,
      "accessibility_settings_button") { AccessibilitySetup.open(context) },
  ) + listOfNotNull(
    // Only while Android has not yet granted the capture: turning the service off and on gives it.
    ReadinessStep(stringResource(R.string.settings_accessibility_reactivate), false, Icons.Filled.AccessibilityNew,
      "accessibility_reactivate_button") { AccessibilitySetup.open(context) }
      .takeIf { system.isAutoSendEnabled && system.needsAccessibilityReactivation },
  )

  Scaffold(
    modifier = modifier.fillMaxSize(),
    contentWindowInsets = WindowInsets.safeDrawing,
    containerColor = MaterialTheme.colorScheme.background,
    snackbarHost = {
      SnackbarHost(hostState = snackbarHostState) { data ->
        Snackbar(
          snackbarData = data,
          containerColor =
            if (uiState.isBannerError) MaterialTheme.colorScheme.errorContainer
            else MaterialTheme.colorScheme.surfaceVariant,
          contentColor =
            if (uiState.isBannerError) MaterialTheme.colorScheme.onErrorContainer
            else MaterialTheme.colorScheme.onSurface,
        )
      }
    },
  ) { innerPadding ->
    AnimatedContent(
      targetState = settingsEntry,
      // Ajustes is one level deeper: it pushes in from the right and the home steps back a little.
      transitionSpec = {
        val forward = targetState != null
        val enter = tween<androidx.compose.ui.unit.IntOffset>(InstoMotion.Medium + 60, easing = InstoMotion.Emphasized)
        val exit = tween<androidx.compose.ui.unit.IntOffset>(InstoMotion.Medium, easing = InstoMotion.Exit)
        (slideInHorizontally(enter) { if (forward) it / 5 else -it / 10 } + fadeIn(tween(InstoMotion.Medium))) togetherWith
          (slideOutHorizontally(exit) { if (forward) -it / 10 else it / 5 } + fadeOut(tween(InstoMotion.Short)))
      },
      contentKey = { it != null },
      label = "home_settings",
      modifier = Modifier.fillMaxSize().padding(innerPadding),
    ) { entry ->
      if (entry != null) {
        AssistantSettingsScreen(
          uiState = uiState,
          initialEntry = entry.ifEmpty { null },
          onBack = { settingsEntry = null },
          onOpenProviderSettings = onOpenProviderSettings,
          onOpenLearnedPhrases = onOpenLearnedPhrases,
          onConfigurationImported = onConfigurationImported,
          onToggleEyesFreeCues = onToggleEyesFreeCues,
          onTestAudioCue = onTestAudioCue,
          onToggleBoomerangReturn = onToggleBoomerangReturn,
          onToggleCarBtAutoVoice = onToggleCarBtAutoVoice,
          onToggleNightWindow = onToggleNightWindow,
          onEditDrivingContactClick = onEditDrivingContactClick,
          onClearDrivingContact = onClearDrivingContact,
          onSetDefaultAssistantClick = onSetDefaultAssistantClick,
          onClearLogs = onClearLogs,
          healthIssues = healthIssues,
        )
      } else {
        val intro = remember { !introPlayed }
        LaunchedEffect(Unit) { introPlayed = true }
        HomeContent(
          intro = intro,
          uiState = uiState,
          hasAudioPermission = hasAudioPermission,
          displayContact = displayContact,
          steps = steps,
          healthIssues = healthIssues,
          instinct = instinct,
          onOpenSettings = openSettings,
          onTalkToInsto = talkToInsto,
          onEditContactClick = onEditContactClick,
          onTapOpenChat = onTapOpenChat,
          onStartRecording = onStartRecording,
          onStopAndSend = onStopAndSend,
          onCancelRecording = onCancelRecording,
          onRequestAudioPermission = onRequestAudioPermission,
          recording = recording,
          onOpenLearnedPhrases = onOpenLearnedPhrases,
        )
      }
    }
  }
}

@Composable
private fun HomeContent(
  intro: Boolean,
  uiState: PingAssistUiState,
  hasAudioPermission: Boolean,
  displayContact: PinnedContact?,
  steps: List<ReadinessStep>,
  healthIssues: Int,
  instinct: InstinctSummary?,
  onOpenSettings: (String?) -> Unit,
  onTalkToInsto: () -> Unit,
  onEditContactClick: () -> Unit,
  onTapOpenChat: () -> Unit,
  onStartRecording: () -> Boolean,
  onStopAndSend: () -> Unit,
  onCancelRecording: () -> Unit,
  onRequestAudioPermission: () -> Unit,
  recording: State<RecordingUiState>? = null,
  onOpenLearnedPhrases: () -> Unit = {},
) {
  val prefs = uiState.preferences
  val route = uiState.effectiveRoute
  val system = uiState.systemState
  // In the car or with Bluetooth audio: a big microphone, fewer controls.
  val simple = route.isCarOrBluetoothActive
  val pending = steps.filterNot { it.done }
  val reveal: (Int) -> Modifier = { index -> if (intro) Modifier.revealIn(index) else Modifier }

  Box(
    modifier =
      Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background),
    contentAlignment = Alignment.TopCenter,
  ) {
    Column(
      modifier =
        Modifier.widthIn(max = 580.dp)
          .fillMaxSize()
          .verticalScroll(rememberScrollState())
          .padding(horizontal = 20.dp, vertical = 16.dp)
          .animateContentSize(),
      verticalArrangement = Arrangement.spacedBy(16.dp),
      horizontalAlignment = Alignment.CenterHorizontally,
    ) {
      HomeHeader(
        contextLabel = route.activeContextLabel,
        simple = simple,
        healthIssues = healthIssues,
        onOpenSettings = onOpenSettings,
        intro = intro,
        modifier = reveal(0),
      )
      if (!simple) MissedRequestsNotice(onOpenLearnedPhrases)

      run {
        PinnedContactCard(
          modifier = reveal(1),
          contact = displayContact,
          hasWhatsApp = system.installedWhatsApp.hasAnyWhatsApp,
          isCarOrBluetoothActive = route.isCarOrBluetoothActive,
          onEditClick = onEditContactClick,
        )
      }

      run {
        ReadinessCard(steps, modifier = reveal(2))
      }
      // La franja «Ahora» (1.44.0): only when something is running; in the car, only its first thing.
      HomeNowStrip(single = simple, modifier = reveal(2))

      // «Latido del timbre»: only while the doorbell is mute.
      DoorbellMutedCard(modifier = reveal(2))

      if (simple) {
        BigTalkButton(onTalkToInsto, modifier = reveal(3))
      } else {
        val talkInteraction = remember { MutableInteractionSource() }
        Button(
          onClick = onTalkToInsto,
          shape = MaterialTheme.shapes.large,
          interactionSource = talkInteraction,
          modifier = reveal(3).pressSink(talkInteraction).fillMaxWidth().heightIn(min = 64.dp)
            .testTag("talk_to_insto_button"),
        ) {
          Icon(Icons.Filled.Mic, contentDescription = null, modifier = Modifier.size(24.dp))
          Spacer(Modifier.width(10.dp))
          Column(horizontalAlignment = Alignment.Start) {
            Text(stringResource(R.string.home_talk_to_insto), style = MaterialTheme.typography.titleMedium)
            Text(stringResource(R.string.home_talk_to_insto_hint), style = MaterialTheme.typography.bodySmall,
              maxLines = 1, overflow = TextOverflow.Ellipsis)
          }
        }
      }

      // The orb is now the WhatsApp shortcut, and says so.
      Column(reveal(4), horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
          text = stringResource(R.string.home_whatsapp_shortcut_title) +
            (displayContact?.displayName?.let { " · $it" } ?: ""),
          style = MaterialTheme.typography.titleMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          textAlign = TextAlign.Center,
        )
        LiveRecording(recording, uiState.recordingState) { recordingState ->
        PingOrb(
          contactName = displayContact?.displayName,
          recordingState = recordingState,
          hasAudioPermission = hasAudioPermission,
          holdBehavior = prefs.orbHoldBehavior,
          onTapOpenChat = {
            if (displayContact == null) onEditContactClick() else onTapOpenChat()
          },
          onStartRecording = onStartRecording,
          onStopAndSend = onStopAndSend,
          onCancelRecording = onCancelRecording,
          onRequestAudioPermission = onRequestAudioPermission,
          orbSize = if (simple) 150.dp else 168.dp,
          compactMode = simple,
        )
        }
      }

      run {
        InstinctSummaryCard(instinct, modifier = reveal(5)) { onOpenSettings(SettingsKeys.PROPOSALS) }
      }
      // The panel's history and quick actions open in the panel itself, where they run.
      val context = LocalContext.current
      TextButton(onClick = {
        runCatching {
          context.startActivity(Intent(context, AssistActivity::class.java).apply {
            action = Intent.ACTION_ASSIST
            putExtra(AssistActivity.EXTRA_RECENT_ACTIONS, true)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
          })
        }
      }, modifier = reveal(6).testTag("home_recent_actions")) { Text(stringResource(R.string.home_recent_actions)) }
      // «Qué puede hacer Insto» (1.44.0), as discreet as the history.
      TextButton(onClick = { runCatching { context.startActivity(com.example.ui.CapabilitiesActivity.intent(context)) } },
        modifier = reveal(6).testTag("home_catalog")) { Text("¿Qué podés hacer?") }
    }
  }
}

@Composable
private fun HomeHeader(
  contextLabel: String?,
  simple: Boolean,
  healthIssues: Int,
  onOpenSettings: (String?) -> Unit,
  intro: Boolean = false,
  modifier: Modifier = Modifier,
) {
  Row(
    modifier = modifier.fillMaxWidth(),
    horizontalArrangement = Arrangement.SpaceBetween,
    verticalAlignment = Alignment.CenterVertically,
  ) {
    Column(Modifier.weight(1f).padding(end = 8.dp)) {
      TrackingTitle(stringResource(R.string.app_name), animate = intro)
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (simple) {
          Icon(Icons.Filled.DirectionsCar, contentDescription = stringResource(R.string.home_car_mode_description),
            tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(16.dp))
          Spacer(Modifier.width(4.dp))
        }
        Text(
          text = contextLabel ?: if (simple) stringResource(R.string.home_car_mode) else stringResource(R.string.home_subtitle),
          style = MaterialTheme.typography.labelMedium,
          color =
            if (contextLabel != null || simple) MaterialTheme.colorScheme.primary
            else MaterialTheme.colorScheme.onSurfaceVariant,
        )
      }
    }

    if (healthIssues > 0) {
      val description = stringResource(R.string.home_health_badge_description, healthIssues)
      val badgeInteraction = remember { MutableInteractionSource() }
      Surface(
        onClick = { onOpenSettings(SettingsKeys.HEALTH) },
        interactionSource = badgeInteraction,
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.errorContainer,
        contentColor = MaterialTheme.colorScheme.onErrorContainer,
        modifier = Modifier.padding(end = 8.dp).heightIn(min = 48.dp).testTag("health_badge")
          .semantics { contentDescription = description }
          .indication(badgeInteraction, InstoIndication(MaterialTheme.shapes.small)),
      ) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
          Icon(Icons.Filled.WarningAmber, contentDescription = null, modifier = Modifier.size(18.dp))
          Spacer(Modifier.width(4.dp))
          Text(stringResource(R.string.home_health_badge, healthIssues), style = MaterialTheme.typography.labelLarge)
        }
      }
    }

    OutlinedButton(
      onClick = { onOpenSettings(null) },
      shape = MaterialTheme.shapes.large,
      modifier = Modifier.height(48.dp).testTag("open_setup_sheet_button"),
    ) {
      Icon(imageVector = Icons.Filled.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
      Spacer(modifier = Modifier.width(6.dp))
      Text(stringResource(R.string.home_settings))
    }
  }
}

/**
 * The wordmark arrives wide and loose and tightens into place, like type being set: the letter
 * spacing closes from airy to the headline's own negative tracking.
 */
@Composable
private fun TrackingTitle(text: String, animate: Boolean) {
  val style = MaterialTheme.typography.headlineLarge
  val progress = remember { Animatable(if (animate) 0f else 1f) }
  LaunchedEffect(Unit) {
    if (animate) progress.animateTo(1f, tween(900, easing = InstoMotion.Emphasized))
  }
  val p = progress.value
  Text(
    text = text,
    style = style.copy(letterSpacing = (style.letterSpacing.value + (1f - p) * 10f).sp),
    color = MaterialTheme.colorScheme.onBackground.copy(alpha = 0.25f + 0.75f * p),
    maxLines = 1,
  )
}

@Composable
private fun BigTalkButton(onClick: () -> Unit, modifier: Modifier = Modifier) {
  val interaction = remember { MutableInteractionSource() }
  Column(modifier, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(8.dp)) {
    FilledIconButton(
      onClick = onClick,
      shape = MaterialTheme.shapes.large,
      interactionSource = interaction,
      modifier = Modifier.pressSink(interaction, 0.95f).size(168.dp).testTag("talk_to_insto_button"),
    ) {
      Icon(Icons.Filled.Mic, contentDescription = stringResource(R.string.home_talk_to_insto), modifier = Modifier.size(72.dp))
    }
    Text(stringResource(R.string.home_talk_to_insto), style = MaterialTheme.typography.titleLarge)
  }
}

/**
 * The Inicio's strip «Ahora» (1.44.0): read when the Inicio comes back to the front and after each of its own actions,
 * never on a timer. «Cancelar» and «Terminar ahora» open the panel, which runs them as a spoken order; a pending request
 * runs there too, through 1.43.0's «Hacer ahora».
 */
@Composable
private fun HomeNowStrip(single: Boolean, modifier: Modifier = Modifier) {
  val context = LocalContext.current
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  var items by remember { mutableStateOf(emptyList<com.example.ui.NowStrip.Item>()) }
  var expanded by rememberSaveable { mutableStateOf(false) }
  var generation by remember { mutableStateOf(0) }
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) { generation++ }
  LaunchedEffect(generation) {
    items = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
      runCatching { com.example.ui.NowStripSources.read(context) }.getOrDefault(emptyList())
    }
    if (items.isEmpty()) expanded = false
  }
  if (items.isEmpty()) return
  fun panel(intent: Intent.() -> Unit) = runCatching {
    context.startActivity(Intent(context, AssistActivity::class.java).apply {
      intent()
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
    })
  }
  com.example.ui.components.NowStripView(items, expanded, com.example.ui.components.NowStripActions(
    onToggle = {
      if (!expanded) com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.NOW_STRIP_USED)
      expanded = !expanded
    },
    onAct = { item ->
      com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.NOW_STRIP_ACTION)
      when (item.kind) {
        com.example.ui.NowStrip.Kind.MODE ->
          panel { putExtra(AssistActivity.EXTRA_NOW_ACTION, item.kind.name) }
        // 1.51.0: the stopwatch says whether it runs, so the panel pauses or resumes it.
        com.example.ui.NowStrip.Kind.STOPWATCH -> panel {
          putExtra(AssistActivity.EXTRA_NOW_ACTION, item.kind.name)
          putExtra(AssistActivity.EXTRA_NOW_DETAIL, if (item.since != null) "running" else "paused")
        }
        com.example.ui.NowStrip.Kind.TIMER, com.example.ui.NowStrip.Kind.SCENE -> panel {
          putExtra(AssistActivity.EXTRA_NOW_ACTION, item.kind.name)
          putExtra(AssistActivity.EXTRA_NOW_DETAIL, item.detail)
        }
        com.example.ui.NowStrip.Kind.PENDING -> panel {
          action = com.example.phone.PendingRequestNotice.ACTION_RUN
          putExtra(com.example.phone.PendingRequestNotice.EXTRA_ID, item.detail)
        }
        else -> item.detail?.let { id ->
          scope.launch {
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.example.ui.NowStripSources.pauseReminder(context, id) }
            generation++
          }
        }
      }
    },
    onDiscard = { item ->
      com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.NOW_STRIP_ACTION)
      item.detail?.let { id ->
        scope.launch {
          kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching { com.example.phone.PendingRequestStore.of(context).remove(id) }
            com.example.phone.PendingRequestNotice.cancel(context)
            runCatching { com.example.phone.PendingRequestNotice.watch(context) }
          }
          generation++
        }
      }
    },
  ), modifier = modifier, single = single)
}

/** One card instead of three status pills: «Todo listo» or «N cosas por activar», leading to the next step. */
@Composable
private fun ReadinessCard(steps: List<ReadinessStep>, modifier: Modifier = Modifier) {
  val pending = steps.filterNot { it.done }
  val ready = pending.isEmpty()
  var showAll by rememberSaveable { mutableStateOf(false) }
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = MaterialTheme.shapes.large,
    // Listo: un bloque más, en silencio. Pendiente: contorno blanco, para que se vea primero.
    color = colors.surface,
    contentColor = colors.onSurface,
    border = BorderStroke(1.dp, if (ready) colors.outlineVariant else colors.primary.copy(alpha = 0.55f)),
    // Something pending: a light runs along the outline every few seconds, asking to be looked at.
    modifier = modifier.fillMaxWidth()
      .outlineSheen(enabled = !ready, cornerRadius = 2.dp, base = colors.primary)
      .testTag("readiness_card"),
  ) {
    Column(Modifier.animateContentSize()) {
      Row(
        Modifier.fillMaxWidth()
          .clickable { if (ready) showAll = !showAll else pending.first().onClick() }
          .heightIn(min = 56.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        Icon(if (ready) Icons.Filled.CheckCircle else Icons.Filled.WarningAmber, contentDescription = null)
        Column(Modifier.weight(1f)) {
          Text(
            if (ready) stringResource(R.string.home_ready_all)
            else pluralStringResource(R.plurals.home_ready_pending, pending.size, pending.size),
            style = MaterialTheme.typography.titleMedium,
          )
          Text(
            if (ready) stringResource(R.string.home_ready_all_detail)
            else stringResource(R.string.home_ready_next, pending.first().label),
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 2, overflow = TextOverflow.Ellipsis,
          )
        }
        if (!ready) Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, contentDescription = null)
      }
      AnimatedVisibility(!ready || showAll) {
        Column(Modifier.padding(start = 8.dp, end = 8.dp, bottom = 8.dp)) {
          (if (ready) steps else pending).forEach { step ->
            Row(
              Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                .clickable(onClick = step.onClick).heightIn(min = 48.dp)
                .padding(horizontal = 8.dp).testTag(step.tag),
              verticalAlignment = Alignment.CenterVertically,
              horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
              Icon(
                if (step.done) Icons.Filled.CheckCircle else Icons.Filled.RadioButtonUnchecked,
                contentDescription = null, modifier = Modifier.size(20.dp),
              )
              Icon(step.icon, contentDescription = null, modifier = Modifier.size(18.dp))
              Text(step.label, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
            }
          }
        }
      }
    }
  }
}

@Composable
private fun InstinctSummaryCard(summary: InstinctSummary?, modifier: Modifier = Modifier, onClick: () -> Unit) {
  val interaction = remember { MutableInteractionSource() }
  Card(
    onClick = onClick,
    interactionSource = interaction,
    shape = MaterialTheme.shapes.large,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    // Material's Card draws no touch of its own here (no ripple in the theme): the house one, over its shape (1.42.0).
    modifier = modifier.pressSink(interaction, 0.98f).fillMaxWidth().testTag("instinct_summary")
      .indication(interaction, InstoIndication(MaterialTheme.shapes.large)),
  ) {
    AnimatedContent(targetState = summary, label = "instinct_summary") { shown ->
      Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(stringResource(R.string.home_instinct_title), style = MaterialTheme.typography.titleMedium)
        when {
          shown == null -> Text("…", style = MaterialTheme.typography.bodyMedium)
          !shown.enabled -> Text(stringResource(R.string.home_instinct_off), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
          else -> {
            Text(
              if (shown.pending == 0) stringResource(R.string.home_instinct_no_pending)
              else pluralStringResource(R.plurals.home_instinct_pending, shown.pending, shown.pending),
              style = MaterialTheme.typography.bodyMedium,
              fontWeight = if (shown.pending > 0) FontWeight.SemiBold else FontWeight.Normal,
              color = if (shown.pending > 0) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
            )
            Text(
              shown.lastAction?.let { stringResource(R.string.home_instinct_last, it) }
                ?: stringResource(R.string.home_instinct_last_none),
              style = MaterialTheme.typography.bodySmall,
              color = MaterialTheme.colorScheme.onSurfaceVariant,
              maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
          }
        }
      }
    }
  }
}

@Composable
private fun PinnedContactCard(
  contact: PinnedContact?,
  hasWhatsApp: Boolean,
  isCarOrBluetoothActive: Boolean,
  onEditClick: () -> Unit,
  modifier: Modifier = Modifier,
) {
  val interaction = remember { MutableInteractionSource() }
  Card(
    shape = MaterialTheme.shapes.large,
    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
    border =
      BorderStroke(
        width = 1.dp,
        color =
          if (contact != null) MaterialTheme.colorScheme.outline
          else MaterialTheme.colorScheme.outlineVariant,
      ),
    modifier =
      modifier.pressSink(interaction, 0.98f).fillMaxWidth()
        .clip(MaterialTheme.shapes.large)
        .clickable(interactionSource = interaction, indication = InstoIndication(MaterialTheme.shapes.large)) { onEditClick() }
        .testTag("pinned_contact_card"),
  ) {
    Row(
      modifier = Modifier.fillMaxWidth().padding(16.dp),
      verticalAlignment = Alignment.CenterVertically,
      horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
      Surface(
        shape = MaterialTheme.shapes.small,
        color = if (contact != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.background,
        border = if (contact != null) null else BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
        modifier = Modifier.size(50.dp),
      ) {
        Box(contentAlignment = Alignment.Center) {
          if (contact != null) {
            Text(
              text = contact.initials,
              style = MaterialTheme.typography.titleLarge,
              fontWeight = FontWeight.Bold,
              color = MaterialTheme.colorScheme.onPrimary,
            )
          } else {
            Icon(
              imageVector = Icons.Filled.PersonAdd,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
        }
      }

      Column(modifier = Modifier.weight(1f)) {
        Row(
          verticalAlignment = Alignment.CenterVertically,
          horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
          Text(
            text = stringResource(if (contact != null) R.string.contact_label_target else R.string.contact_label_none),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
          )
          if (isCarOrBluetoothActive) {
            Icon(
              imageVector = Icons.Filled.DirectionsCar,
              contentDescription = stringResource(R.string.home_car_mode_description),
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(14.dp),
            )
            Icon(
              imageVector = Icons.Filled.BluetoothConnected,
              contentDescription = null,
              tint = MaterialTheme.colorScheme.primary,
              modifier = Modifier.size(14.dp),
            )
          }
        }
        Text(
          text = contact?.displayName ?: stringResource(R.string.contact_choose),
          style = MaterialTheme.typography.titleLarge,
          color = MaterialTheme.colorScheme.onSurface,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
        Text(
          text =
            if (contact != null) {
              PhoneNumberUtils.formatForDisplay(contact.phoneNumber) + " · " +
                stringResource(if (hasWhatsApp) R.string.contact_mode_direct else R.string.contact_mode_link)
            } else {
              stringResource(R.string.contact_tap_to_select)
            },
          style = MaterialTheme.typography.labelMedium,
          color = MaterialTheme.colorScheme.onSurfaceVariant,
          maxLines = 1,
          overflow = TextOverflow.Ellipsis,
        )
      }

      IconButton(
        onClick = onEditClick,
        modifier = Modifier.size(48.dp).testTag("edit_contact_button"),
      ) {
        Icon(
          imageVector = Icons.Filled.Edit,
          contentDescription = stringResource(R.string.contact_change),
          tint = MaterialTheme.colorScheme.primary,
        )
      }
    }
  }
}

/** Reads the recording state in its own scope, so its 65 ms ticks recompose only the orb, not the home screen. */
@Composable
private fun LiveRecording(recording: State<RecordingUiState>?, fallback: RecordingUiState, content: @Composable (RecordingUiState) -> Unit) {
  content(recording?.value ?: fallback)
}

/** «3 pedidos para revisar»: «Lo que no entendí» has new entries. Discreet, never a notification. */
@Composable
private fun MissedRequestsNotice(onOpen: () -> Unit) {
  val context = androidx.compose.ui.platform.LocalContext.current
  val store = remember(context) { com.example.phone.MissedRequestStore.of(context) }
  val state by store.updates.collectAsStateWithLifecycle()
  val scope = androidx.compose.runtime.rememberCoroutineScope()
  androidx.lifecycle.compose.LifecycleEventEffect(androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
    scope.launch(kotlinx.coroutines.Dispatchers.IO) { runCatching { store.read() } }
  }
  val fresh = state?.takeIf { it.enabled }?.fresh() ?: 0
  if (fresh < com.example.phone.MissedRequests.NOTICE_FROM) return
  TextButton(onClick = onOpen, modifier = Modifier.testTag("missed_requests_notice")) {
    Text("$fresh pedidos para revisar", style = MaterialTheme.typography.labelLarge)
  }
}
