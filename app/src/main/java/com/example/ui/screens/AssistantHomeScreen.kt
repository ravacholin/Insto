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
  /** Inicio (1.63.0): the front page, the pill stretched; given the way to open Ajustes (null: as they are). */
  inicio: @Composable (openSettings: (String?) -> Unit) -> Unit = {},
) {
  val context = LocalContext.current
  val snackbarHostState = remember { SnackbarHostState() }
  // null: home. Otherwise the settings screen, opened on that row ("" opens it with nothing expanded).
  var settingsEntry by rememberSaveable { mutableStateOf<String?>(null) }

  LaunchedEffect(uiState.statusBanner) {
    val msg = uiState.statusBanner
    if (msg != null) {
      snackbarHostState.showSnackbar(msg)
      onDismissBanner()
    }
  }

  val prefs = uiState.preferences
  val route = uiState.effectiveRoute
  // 1.67.0: the orb, the widget and «Abrir el chat» are the agent's on Slack; the driving contact's WhatsApp while driving.
  // The Instinct contact is only shown until the move.
  val agentSetup = remember(settingsEntry) {
    Triple(com.example.phone.AgentIdentity.name(context), com.example.phone.DotSlackSettings(context).configured(),
      com.example.phone.DotMigration.done(context))
  }
  val (agentName, agentReady, migrated) = agentSetup
  val displayContact = route.contact ?: prefs.pinnedContact.takeUnless { migrated }
  val openAgentSettings = { settingsEntry = SettingsKeys.AGENT }
  val system = uiState.systemState
  val healthIssues = rememberHealthIssueCount()
  val openSettings: (String?) -> Unit = { settingsEntry = it ?: "" }
  LaunchedEffect(openSettingsRequest) {
    if (openSettingsRequest != null) {
      settingsEntry = openSettingsRequest
      onSettingsRequestHandled()
    }
  }
  val steps = listOf(
    ReadinessStep(stringResource(R.string.home_ready_agent), agentReady, Icons.Filled.PersonAdd,
      "readiness_contact", openAgentSettings),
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
      modifier = Modifier.fillMaxSize(),
    ) { entry ->
      // Inicio lays out its own insets (it is the pill stretched); Ajustes keeps the Scaffold's.
      if (entry != null) Box(Modifier.fillMaxSize().padding(innerPadding)) {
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
          whatsapp = {
            WhatsAppSettingsContent(
              uiState = uiState,
              agentName = agentName.takeIf { agentReady },
              migrated = migrated,
              onOpenAgentSettings = openAgentSettings,
              hasAudioPermission = hasAudioPermission,
              displayContact = displayContact,
              steps = steps,
              onEditContactClick = onEditContactClick,
              onTapOpenChat = onTapOpenChat,
              onStartRecording = onStartRecording,
              onStopAndSend = onStopAndSend,
              onCancelRecording = onCancelRecording,
              onRequestAudioPermission = onRequestAudioPermission,
              recording = recording,
            )
          },
        )
      } else {
        inicio(openSettings)
      }
    }
  }
}

/**
 * WhatsApp y puesta a punto (1.63.0): what the old home showed first (the contact, what is still to turn on, the
 * WhatsApp orb), now a row of Ajustes; Inicio is the pill stretched.
 */
@Composable
private fun WhatsAppSettingsContent(
  uiState: PingAssistUiState,
  /** The agent's name with Slack configured; null without it. */
  agentName: String?,
  migrated: Boolean,
  onOpenAgentSettings: () -> Unit,
  hasAudioPermission: Boolean,
  displayContact: PinnedContact?,
  steps: List<ReadinessStep>,
  onEditContactClick: () -> Unit,
  onTapOpenChat: () -> Unit,
  onStartRecording: () -> Boolean,
  onStopAndSend: () -> Unit,
  onCancelRecording: () -> Unit,
  onRequestAudioPermission: () -> Unit,
  recording: State<RecordingUiState>? = null,
) {
  val prefs = uiState.preferences
  val route = uiState.effectiveRoute
  val system = uiState.systemState
  val simple = route.isCarOrBluetoothActive
  Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(16.dp),
    horizontalAlignment = Alignment.CenterHorizontally) {
    if (!migrated) PinnedContactCard(
      contact = displayContact,
      hasWhatsApp = system.installedWhatsApp.hasAnyWhatsApp,
      isCarOrBluetoothActive = route.isCarOrBluetoothActive,
      onEditClick = onEditContactClick,
    )
    ReadinessCard(steps)
    // The orb is the WhatsApp shortcut, and says so.
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
      Text(
        text = route.contact?.let { stringResource(R.string.home_whatsapp_shortcut_title) + " · " + it.displayName }
          ?: stringResource(R.string.home_agent_shortcut_title, agentName ?: com.example.phone.AgentIdentity.current),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        textAlign = TextAlign.Center,
      )
      LiveRecording(recording, uiState.recordingState) { recordingState ->
        PingOrb(
          contactName = route.contact?.displayName ?: agentName,
          recordingState = recordingState,
          hasAudioPermission = hasAudioPermission,
          holdBehavior = prefs.orbHoldBehavior,
          onTapOpenChat = { if (route.contact == null && agentName == null) onOpenAgentSettings() else onTapOpenChat() },
          onStartRecording = onStartRecording,
          onStopAndSend = onStopAndSend,
          onCancelRecording = onCancelRecording,
          onRequestAudioPermission = onRequestAudioPermission,
          orbSize = if (simple) 150.dp else 168.dp,
          compactMode = simple,
        )
      }
    }
  }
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

