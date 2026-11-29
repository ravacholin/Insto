package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.phone.AppOption
import com.example.phone.ContactOption
import com.example.ui.AccessibilitySetup
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.ScanLine
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.theme.revealIn
import com.example.ui.theme.shakeOn

/** Built-in request examples; tapping one fills the text field. */
private val requestExamples = listOf(
  "Llevame a Plaza de Mayo",
  "Llevame a pie a Retiro",
  "Llevame a casa",
  "Buscá farmacias cerca",
  "Llamá a Ana",
  "Agendá reunión mañana a las 17:00 durante una hora",
  "Abrí la cámara para grabar",
  "Buscá jazz en YouTube",
  "Poné música de Soda Stereo",
  "Pausá la música",
  "Qué tengo mañana",
  "Mostrá mis rutinas",
  "Silenciá el teléfono durante una hora",
)

private data class SetupItem(val label: String, val tag: String?, val onClick: () -> Unit)

/** Assistant input lives here; WhatsApp is only brought forward at dispatch time. */
@Composable
fun AssistOverlayScreen(
  state: FloatingAssistantState,
  hasAudioPermission: Boolean,
  autoSendEnabled: Boolean,
  onTextFocus: () -> Unit,
  onTextChange: (String) -> Unit,
  onMicrophone: () -> Unit,
  onSend: () -> Unit,
  onDismissOverlay: () -> Unit,
  onAttach: () -> Unit = {},
  onRemoveAttachment: () -> Unit = {},
  onRemoveContext: () -> Unit = {},
  /** «Quitar» on the screen card. */
  onRemoveScreen: () -> Unit = {},
  onRemoveScreenImage: () -> Unit = {},
  onMarkScreenZone: () -> Unit = {},
  onDiscardScreenZone: () -> Unit = {},
  onConfigureGeminiForScreen: () -> Unit = {},
  /** A chip from the screen: call, schedule, open or copy, through the usual confirmations. */
  onScreenEntity: (com.example.context.ScreenEntity) -> Unit = {},
  /** «Usar texto de la pantalla» lives in the system's assistant settings. */
  onScreenSettings: () -> Unit = {},
  /** The answer card about the screen: copy, close, retry, stop reading. */
  onCopyScreenAnswer: () -> Unit = {},
  onCloseScreenAnswer: () -> Unit = {},
  onRetryScreenAnswer: () -> Unit = {},
  onStopScreenSpeech: () -> Unit = {},
  onConfigureGroq: () -> Unit = {},
  /** The header's gear: Insto's own settings screen, not only the voice and AI section. */
  onOpenSettings: () -> Unit = onConfigureGroq,
  onConfigureContact: () -> Unit = {},
  onConfigureClockAccessibility: () -> Unit = {},
  onConfirm: (Boolean) -> Unit = {},
  onChooseApp: (AppOption) -> Unit = {},
  onChooseContact: (ContactOption) -> Unit = {},
  onContinueWorkflow: () -> Unit = {},
  onRetryWorkflow: () -> Unit = {},
  onCancelWorkflow: () -> Unit = {},
  onInstinct: () -> Unit = {},
  onManualSend: () -> Unit = {},
  /** Car or Bluetooth audio: big microphone, fewer controls. */
  simpleMode: Boolean = false,
  /** A few of the person's learned phrases, offered next to the built-in examples. */
  learnedPhrases: List<String> = emptyList(),
  /** «Manos» (Insto mira, fase 4): «Señalar» shows when the switch is on; [handsUi] carries its last message and log. */
  handsEnabled: Boolean = false,
  handsUi: com.example.ui.HandsUi? = null,
  onPoint: () -> Unit = {},
  /** «Mandar a Instinct» (Insto mira, fase 5): the button on both cards, the preview and its result. */
  forwardUi: com.example.context.ForwardUi? = null,
  onForwardScreen: () -> Unit = {},
  onForwardIncludeImage: (Boolean) -> Unit = {},
  onForwardSend: () -> Unit = {},
  onForwardCancel: () -> Unit = {},
  onForwardRetry: () -> Unit = {},
) {
  var showExamples by rememberSaveable { mutableStateOf(false) }
  var setupExpanded by rememberSaveable { mutableStateOf(false) }
  var confirmDiscard by remember { mutableStateOf(false) }
  val context = LocalContext.current
  val haptic = LocalHapticFeedback.current
  val colors = MaterialTheme.colorScheme
  val busy = state.mode == FloatingMode.SENDING
  val recording = state.mode == FloatingMode.RECORDING
  val listening = state.mode == FloatingMode.LISTENING
  val idleControls = !busy && !recording && !listening
  val canSend = state.attachment != null || recording || state.mode == FloatingMode.AUDIO_READY ||
    (state.mode == FloatingMode.TYPING && state.text.isNotBlank())
  val focus = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  // What a tap outside would throw away: written text, a recording in progress, a saved audio or an attachment.
  val hasDraft = state.text.isNotBlank() || recording || state.mode == FloatingMode.AUDIO_READY ||
    state.attachment != null
  val dismissFromOutside = { if (hasDraft) confirmDiscard = true else onDismissOverlay() }

  // Same touch feedback as the home orb: start of a recording, a send, an error.
  LaunchedEffect(state.mode) {
    when (state.mode) {
      FloatingMode.RECORDING -> haptic.performHapticFeedback(HapticFeedbackType.LongPress)
      FloatingMode.SENDING -> haptic.performHapticFeedback(HapticFeedbackType.Confirm)
      else -> Unit
    }
  }
  LaunchedEffect(state.error) {
    if (state.error != null) haptic.performHapticFeedback(HapticFeedbackType.Reject)
  }

  val setupItems = buildList {
    if (!state.geminiConfigured) add(SetupItem(stringResource(R.string.overlay_setup_gemini), null, onConfigureGroq))
    if (state.needsClockAccessibility) {
      add(SetupItem(stringResource(R.string.overlay_setup_clock), null, onConfigureClockAccessibility))
    }
    if (state.needsWhatsAppAccessibility) {
      add(SetupItem(stringResource(R.string.overlay_setup_whatsapp), "overlay_enable_auto_send") {
        AccessibilitySetup.open(context)
      })
    }
    if (state.needsGroqKey) add(SetupItem(stringResource(R.string.overlay_setup_groq), null, onConfigureGroq))
  }

  // The panel rises from the bottom edge and settles: one curve, no bounce.
  val entrance = remember { Animatable(0f) }
  LaunchedEffect(Unit) { entrance.animateTo(1f, tween(InstoMotion.Long, easing = InstoMotion.Emphasized)) }
  val riseDistance = with(LocalDensity.current) { 40.dp.toPx() }

  Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
    Box(Modifier.matchParentSize().clickable(
      interactionSource = remember { MutableInteractionSource() }, indication = null,
      onClick = dismissFromOutside))
    Surface(
      modifier = Modifier.imePadding().navigationBarsPadding().padding(12.dp)
        .widthIn(max = 560.dp).fillMaxWidth()
        .graphicsLayer {
          val p = entrance.value
          alpha = (p * 1.6f).coerceAtMost(1f)
          translationY = (1f - p) * riseDistance
          val scale = 0.97f + 0.03f * p
          scaleX = scale
          scaleY = scale
          transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
        },
      shape = MaterialTheme.shapes.extraLarge,
      color = colors.surface,
      contentColor = colors.onSurface,
      border = BorderStroke(1.dp, colors.outline),
      tonalElevation = 0.dp,
      shadowElevation = 0.dp,
      onClick = {},
    ) {
      Column(
        Modifier.heightIn(max = 640.dp).animateContentSize(tween(220)).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        OverlayHeader(state, busy, keyboardHide = { keyboard?.hide() }, onInstinct, onOpenSettings, onDismissOverlay)
        // The divider doubles as the activity line: while Insto works, a white segment sweeps across it.
        ScanLine(active = busy, base = colors.outlineVariant, modifier = Modifier.testTag("overlay_scan_line"))

        // Everything transient sits here, above the fixed input row.
        Column(
          Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
          verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
          state.sourceContext?.let { reference ->
            Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceVariant,
              modifier = Modifier.fillMaxWidth().testTag("overlay_context")) {
              Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                  Text(
                    stringResource(
                      if (reference.source == com.example.context.SharedTextContext.Source.SELECTED) R.string.overlay_selected_text
                      else R.string.overlay_shared_text
                    ),
                    modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
                  )
                  TextButton(onClick = onRemoveContext, enabled = !busy || state.deciding,
                    modifier = Modifier.testTag("overlay_remove_context")) { Text(stringResource(R.string.overlay_remove)) }
                }
                Text(reference.text, maxLines = 4, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant,
                  style = MaterialTheme.typography.bodySmall)
                Text(stringResource(R.string.overlay_context_hint), color = colors.onSurfaceVariant,
                  style = MaterialTheme.typography.labelSmall)
              }
            }
          }

          val forwarding = forwardUi?.phase?.let { it != com.example.context.ForwardUi.Phase.IDLE } == true
          state.screenContext?.let { screen ->
            ScreenContextCard(screen, enabled = !busy && !state.screenZoneBusy, onRemove = onRemoveScreen, onEntity = onScreenEntity,
              onRemoveImage = onRemoveScreenImage, onMarkZone = onMarkScreenZone, onDiscardZone = onDiscardScreenZone,
              onForward = onForwardScreen.takeIf { !forwarding && !simpleMode })
          }
          state.screenAnswer?.let { answer ->
            ScreenAnswerCard(answer, busy = busy, onCopy = onCopyScreenAnswer, onClose = onCloseScreenAnswer,
              onRetry = onRetryScreenAnswer, onConfigureKey = if (answer.withImage) onConfigureGeminiForScreen else onConfigureGroq,
              onStop = onStopScreenSpeech,
              onForward = onForwardScreen.takeIf { !forwarding && state.screenContext != null && !answer.loading })
          }
          forwardUi?.let { forward ->
            ScreenForwardCard(forward, onIncludeImage = onForwardIncludeImage, onSend = onForwardSend, onCancel = onForwardCancel,
              onRetry = onForwardRetry, onOpenSettings = onOpenSettings)
          }
          if (state.screenHint && state.screenContext == null) {
            Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceVariant,
              modifier = Modifier.fillMaxWidth().testTag("overlay_screen_hint")) {
              Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.overlay_screen_unavailable), color = colors.onSurfaceVariant,
                  style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onScreenSettings, modifier = Modifier.testTag("overlay_screen_settings")) {
                  Text(stringResource(R.string.overlay_screen_open_settings))
                }
              }
            }
          }

          if (handsEnabled && idleControls && !simpleMode) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
              OutlinedButton(onClick = onPoint, modifier = Modifier.testTag("overlay_hands_point")) {
                Text(stringResource(R.string.overlay_hands_point))
              }
              Spacer(Modifier.width(8.dp))
              Text(handsUi?.message ?: stringResource(R.string.overlay_hands_point_hint), color = colors.onSurfaceVariant,
                style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
          }
          handsUi?.log?.lastOrNull()?.let { done ->
            Text(done, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
              modifier = Modifier.testTag("overlay_hands_log"))
          }

          if (setupItems.isNotEmpty()) {
            SetupChip(setupItems, setupExpanded, enabled = !busy) { setupExpanded = !setupExpanded }
          }

          if (state.proposalsWaiting > 0) Text(
            if (state.proposalsWaiting == 1) stringResource(R.string.overlay_proposal_waiting_one)
            else stringResource(R.string.overlay_proposal_waiting_many, state.proposalsWaiting),
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.testTag("overlay_proposals_waiting"))

          if (state.workflowLines.isNotEmpty()) {
            Text(state.workflowLines.joinToString("\n"), style = MaterialTheme.typography.bodySmall)
          }
          if (state.workflowActive && idleControls) {
            Column {
              if (state.workflowCanContinue) TextButton(onClick = onContinueWorkflow) { Text(stringResource(R.string.overlay_workflow_continue)) }
              if (state.workflowCanRetry) TextButton(onClick = onRetryWorkflow) { Text(stringResource(R.string.overlay_workflow_retry)) }
              TextButton(onClick = onCancelWorkflow) { Text(stringResource(R.string.overlay_workflow_cancel)) }
            }
          }
          state.accessSettingsAction?.let { action ->
            OutlinedButton(onClick = {
              if (action == android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS) AccessibilitySetup.open(context)
              else runCatching {
                context.startActivity(android.content.Intent(action).apply {
                  if (action == android.provider.Settings.ACTION_MANAGE_WRITE_SETTINGS) {
                    data = android.net.Uri.fromParts("package", context.packageName, null)
                  }
                })
              }
            }, enabled = !busy) { Text(stringResource(R.string.overlay_access_settings)) }
          }

          state.transcript?.let {
            Text(stringResource(R.string.overlay_heard, it), color = colors.onSurfaceVariant,
              style = MaterialTheme.typography.bodySmall, maxLines = 3)
          }
          if (com.example.BuildConfig.DEBUG) state.voiceLatency?.takeIf { it.finalizationMs != null }?.let {
            Text(it.summary(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
              modifier = Modifier.testTag("overlay_voice_latency"))
          }

          if (state.queryPreview && state.needsConfirmation) state.queryOutgoing?.let { outgoing ->
            Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceVariant,
              modifier = Modifier.fillMaxWidth().testTag("overlay_query_outgoing")) {
              Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.overlay_screen_outgoing), style = MaterialTheme.typography.labelMedium)
                Text(outgoing, maxLines = 8, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant,
                  style = MaterialTheme.typography.bodySmall)
              }
            }
          }
          if (state.needsConfirmation && idleControls) {
            Row(Modifier.revealIn(0), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Button(onClick = { onConfirm(true) }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
                Text(stringResource(if (state.queryPreview) R.string.overlay_send_query else R.string.overlay_confirm))
              }
              OutlinedButton(onClick = { onConfirm(false) }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.overlay_cancel)) }
            }
          }
          state.appOptions.forEachIndexed { index, app ->
            OptionRow("${index + 1}. ${app.label}", enabled = idleControls, index = index) { onChooseApp(app) }
          }
          state.contactOptions.forEachIndexed { index, contact ->
            OptionRow("${index + 1}. ${contact.name} · ${contact.number}", enabled = idleControls, index = index) {
              onChooseContact(contact)
            }
          }

          state.autoSendHealth?.takeIf { it.state != com.example.assist.AutoSendHealth.State.READY }?.let { health ->
            Text("${health.state.title}. ${health.reason}", color = colors.onSurfaceVariant,
              style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("overlay_autosend_health"))
            OutlinedButton(onClick = onManualSend, enabled = idleControls,
              modifier = Modifier.testTag("overlay_manual_send")) {
              Text(stringResource(if (health.lastUncertain) R.string.overlay_manual_review else R.string.overlay_manual_send))
            }
          }

          if (idleControls) {
            ExamplesSection(
              expanded = showExamples,
              onToggle = { showExamples = !showExamples },
              learnedPhrases = learnedPhrases,
              onPick = { example ->
                onTextFocus()
                onTextChange(example)
              },
            )
          }
        }

        StatusSpace(
          state = state,
          hasAudioPermission = hasAudioPermission,
          simpleMode = simpleMode,
          onRetry = when {
            state.mode == FloatingMode.AUDIO_READY && !busy -> onSend
            state.workflowCanRetry && idleControls -> onRetryWorkflow
            else -> null
          },
          onConfigureContact = onConfigureContact.takeIf { state.error?.contains("contacto") == true },
        )

        // Always there: the car mode only makes the microphone bigger, it never takes the keyboard away.
        run {
          OutlinedTextField(
            value = state.text, onValueChange = onTextChange,
            modifier = Modifier.fillMaxWidth().testTag("overlay_text_input")
              .onFocusChanged { if (it.isFocused) onTextFocus() },
            placeholder = { Text(stringResource(R.string.overlay_placeholder, state.contactName)) },
            enabled = !busy || state.deciding, maxLines = 4, shape = MaterialTheme.shapes.medium,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
            keyboardActions = KeyboardActions(onSend = { if (canSend && !busy) onSend() }),
          )
        }
        state.attachment?.let { attachment ->
          Row(verticalAlignment = Alignment.CenterVertically) {
            Text(attachment.name, modifier = Modifier.weight(1f).testTag("overlay_attachment"),
              maxLines = 2, overflow = TextOverflow.Ellipsis)
            IconButton(onClick = onRemoveAttachment, enabled = !busy) {
              Icon(Icons.Filled.Close, stringResource(R.string.overlay_remove_attachment))
            }
          }
        }

        InputRow(
          state = state,
          busy = busy,
          recording = recording,
          listening = listening,
          canSend = canSend,
          simpleMode = simpleMode,
          onAttach = { focus.clearFocus(); keyboard?.hide(); onAttach() },
          onMicrophone = { focus.clearFocus(); keyboard?.hide(); onMicrophone() },
          onSend = onSend,
        )
      }
    }
  }

  if (confirmDiscard) {
    AlertDialog(
      onDismissRequest = { confirmDiscard = false },
      title = { Text(stringResource(R.string.overlay_discard_title)) },
      text = { Text(stringResource(R.string.overlay_discard_text)) },
      dismissButton = {
        TextButton(onClick = { confirmDiscard = false }, modifier = Modifier.testTag("overlay_discard_keep")) {
          Text(stringResource(R.string.overlay_discard_keep))
        }
      },
      confirmButton = {
        TextButton(onClick = { confirmDiscard = false; onDismissOverlay() }, modifier = Modifier.testTag("overlay_discard_confirm")) {
          Text(stringResource(R.string.overlay_discard_confirm), color = MaterialTheme.colorScheme.error)
        }
      },
    )
  }
}

@Composable
private fun OverlayHeader(
  state: FloatingAssistantState,
  busy: Boolean,
  keyboardHide: () -> Unit,
  onInstinct: () -> Unit,
  onSettings: () -> Unit,
  onClose: () -> Unit,
) {
  Row(verticalAlignment = Alignment.CenterVertically) {
    // Labelled so it reads as «open Instinct's chat», not as a generic chat icon.
    FilledTonalButton(
      onClick = { keyboardHide(); onInstinct() },
      enabled = !busy,
      shape = MaterialTheme.shapes.small,
      contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
      modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_instinct_button"),
    ) {
      Icon(
        painterResource(R.drawable.ic_chat_bubble),
        stringResource(if (state.text.isBlank()) R.string.overlay_open_instinct else R.string.overlay_send_to_instinct),
        modifier = Modifier.size(18.dp),
      )
      Spacer(Modifier.width(6.dp))
      Text(state.contactName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.labelLarge)
    }
    Spacer(Modifier.width(10.dp))
    Column(Modifier.weight(1f)) {
      Text(stringResource(R.string.overlay_title, state.contactName), fontWeight = FontWeight.Bold,
        style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
      Text(stringResource(R.string.overlay_subtitle), color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall, maxLines = 1)
    }
    IconButton(onClick = onSettings, enabled = !busy) {
      Icon(Icons.Filled.Settings, stringResource(R.string.overlay_settings),
        tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    IconButton(onClick = onClose, modifier = Modifier.testTag("overlay_close_button")) {
      Icon(Icons.Filled.Close, stringResource(R.string.overlay_close), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
  }
}

@Composable
private fun SetupChip(items: List<SetupItem>, expanded: Boolean, enabled: Boolean, onToggle: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  Surface(shape = MaterialTheme.shapes.medium, color = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer,
    modifier = Modifier.fillMaxWidth()) {
    Column {
      Row(
        Modifier.fillMaxWidth().clickable(onClick = onToggle).heightIn(min = 48.dp)
          .padding(horizontal = 12.dp).testTag("overlay_setup_chip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        Icon(Icons.Filled.WarningAmber, null, modifier = Modifier.size(18.dp))
        Text(pluralStringResource(R.plurals.overlay_setup_chip, items.size, items.size),
          modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge)
        Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
      }
      AnimatedVisibility(expanded) {
        Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)) {
          items.forEach { item ->
            TextButton(
              onClick = item.onClick, enabled = enabled,
              modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .then(item.tag?.let { Modifier.testTag(it) } ?: Modifier),
            ) { Text(item.label, modifier = Modifier.fillMaxWidth(), color = colors.onTertiaryContainer) }
          }
        }
      }
    }
  }
}

/** «Mirando: <app> · <título o dominio>», three lines of what was read, «Quitar» and the chips. */
/** «Preguntarle a la pantalla»: the answer stays in the panel, scrollable, with Copiar and Cerrar. */
@Composable
private fun ScreenAnswerCard(
  answer: com.example.ui.ScreenAnswerUi,
  busy: Boolean,
  onCopy: () -> Unit,
  onClose: () -> Unit,
  onRetry: () -> Unit,
  onConfigureKey: () -> Unit,
  onStop: () -> Unit,
  onForward: (() -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceVariant,
    modifier = Modifier.fillMaxWidth().testTag("overlay_screen_answer")) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
      Text(stringResource(R.string.screen_answer_title, answer.appLabel), style = MaterialTheme.typography.labelMedium)
      if (answer.loading) {
        ScanLine(active = true, base = colors.outlineVariant, modifier = Modifier.testTag("overlay_screen_answer_loading"))
      }
      answer.text?.let { text ->
        // Its own scroll, bounded, inside the panel's: a long answer never pushes the input row away.
        Text(text, style = MaterialTheme.typography.bodyMedium,
          modifier = Modifier.fillMaxWidth().heightIn(max = 260.dp).verticalScroll(rememberScrollState())
            .testTag("overlay_screen_answer_text"))
        if (answer.cut) Text(stringResource(R.string.screen_answer_cut), color = colors.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall)
      }
      FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (answer.speaking) OutlinedButton(onClick = onStop, modifier = Modifier.testTag("overlay_screen_answer_stop")) {
          Text(stringResource(R.string.screen_answer_stop))
        }
        if (answer.text != null) TextButton(onClick = onCopy, modifier = Modifier.testTag("overlay_screen_answer_copy")) {
          Text(stringResource(R.string.screen_answer_copy))
        }
        if (answer.needsKey) TextButton(onClick = onConfigureKey, enabled = !busy,
          modifier = Modifier.testTag("overlay_screen_answer_key")) {
          Text(stringResource(if (answer.withImage) R.string.screen_answer_configure_gemini else R.string.screen_answer_configure_key))
        }
        else if (answer.canRetry) TextButton(onClick = onRetry, enabled = !busy,
          modifier = Modifier.testTag("overlay_screen_answer_retry")) { Text(stringResource(R.string.screen_answer_retry)) }
        if (onForward != null) TextButton(onClick = onForward, enabled = !busy,
          modifier = Modifier.testTag("overlay_screen_answer_forward")) { Text(stringResource(R.string.screen_forward_button)) }
        if (!answer.loading) TextButton(onClick = onClose, modifier = Modifier.testTag("overlay_screen_answer_close")) {
          Text(stringResource(R.string.screen_answer_close))
        }
      }
    }
  }
}

@Composable
private fun ScreenContextCard(
  screen: com.example.context.ScreenContext,
  enabled: Boolean,
  onRemove: () -> Unit,
  onEntity: (com.example.context.ScreenEntity) -> Unit,
  onRemoveImage: () -> Unit = {},
  onMarkZone: () -> Unit = {},
  onDiscardZone: () -> Unit = {},
  onForward: (() -> Unit)? = null,
) {
  val colors = MaterialTheme.colorScheme
  Surface(shape = MaterialTheme.shapes.medium, color = colors.surfaceVariant,
    modifier = Modifier.fillMaxWidth().testTag("overlay_screen_context")) {
    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
      Row(verticalAlignment = Alignment.CenterVertically) {
        val detail = screen.subtitle
        Text(
          if (detail == null) stringResource(R.string.overlay_screen_looking, screen.appLabel)
          else stringResource(R.string.overlay_screen_looking_detail, screen.appLabel, detail),
          modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium,
          maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
        TextButton(onClick = onRemove, modifier = Modifier.testTag("overlay_remove_screen")) {
          Text(stringResource(R.string.overlay_remove))
        }
      }
      screen.image?.let { image ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          ScreenThumbnail(image, Modifier.testTag("overlay_screen_thumbnail"))
          FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            if (screen.zoned) TextButton(onClick = onDiscardZone, enabled = enabled,
              modifier = Modifier.testTag("overlay_screen_zone_discard")) { Text(stringResource(R.string.overlay_screen_zone_discard)) }
            else TextButton(onClick = onMarkZone, enabled = enabled,
              modifier = Modifier.testTag("overlay_screen_mark_zone")) { Text(stringResource(R.string.overlay_screen_mark_zone)) }
            TextButton(onClick = onRemoveImage, enabled = enabled,
              modifier = Modifier.testTag("overlay_remove_screen_image")) { Text(stringResource(R.string.overlay_screen_remove_image)) }
          }
        }
        if (screen.zoned) Text(stringResource(if (screen.text.isBlank()) R.string.overlay_screen_zone_image_only
          else R.string.overlay_screen_zone_active), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
      }
      if (screen.text.isNotBlank()) Text(screen.text, maxLines = 3, overflow = TextOverflow.Ellipsis, color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall)
      else if (!screen.zoned) Text(stringResource(R.string.overlay_screen_image_only), color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall)
      if (screen.truncated) Text(stringResource(R.string.overlay_screen_truncated), color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall)
      if (screen.entities.isNotEmpty()) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
          screen.entities.forEachIndexed { index, entity ->
            AssistChip(
              onClick = { onEntity(entity) }, enabled = enabled, shape = MaterialTheme.shapes.small,
              label = { Text(screenChipLabel(entity), maxLines = 1, overflow = TextOverflow.Ellipsis) },
              modifier = Modifier.revealIn(index.coerceAtMost(8), distance = 8.dp).testTag("overlay_screen_chip"),
            )
          }
        }
      }
      Text(stringResource(R.string.overlay_screen_hint), color = colors.onSurfaceVariant,
        style = MaterialTheme.typography.labelSmall)
      if (onForward != null) OutlinedButton(onClick = onForward, enabled = enabled,
        modifier = Modifier.testTag("overlay_screen_forward_button")) { Text(stringResource(R.string.screen_forward_button)) }
    }
  }
}

@Composable
private fun screenChipLabel(entity: com.example.context.ScreenEntity): String = when (entity.kind) {
  com.example.context.ScreenEntity.Kind.PHONE -> stringResource(R.string.overlay_chip_phone, entity.display)
  com.example.context.ScreenEntity.Kind.DATE -> stringResource(R.string.overlay_chip_date, entity.display)
  com.example.context.ScreenEntity.Kind.URL -> stringResource(R.string.overlay_chip_url,
    com.example.context.ScreenContext.domain(entity.value) ?: entity.display)
  com.example.context.ScreenEntity.Kind.EMAIL -> stringResource(R.string.overlay_chip_email, entity.display)
  com.example.context.ScreenEntity.Kind.CBU -> stringResource(R.string.overlay_chip_cbu)
  com.example.context.ScreenEntity.Kind.ALIAS -> stringResource(R.string.overlay_chip_alias, entity.display)
}

@Composable
private fun ExamplesSection(expanded: Boolean, onToggle: () -> Unit, learnedPhrases: List<String>, onPick: (String) -> Unit) {
  Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
    TextButton(onClick = onToggle) {
      Text(stringResource(if (expanded) R.string.overlay_examples_hide else R.string.overlay_examples),
        color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    AnimatedVisibility(expanded) {
      Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.testTag("overlay_examples")) {
          (learnedPhrases + requestExamples).distinct().forEachIndexed { index, example ->
            SuggestionChip(onClick = { onPick(example) }, label = { Text(example) }, shape = MaterialTheme.shapes.small,
              modifier = Modifier.revealIn(index.coerceAtMost(12), distance = 8.dp))
          }
        }
        Text(stringResource(R.string.overlay_examples_note), color = MaterialTheme.colorScheme.onSurfaceVariant,
          style = MaterialTheme.typography.labelSmall)
      }
    }
  }
}

@Composable
private fun OptionRow(label: String, enabled: Boolean, index: Int = 0, onClick: () -> Unit) {
  Surface(
    onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.small,
    color = MaterialTheme.colorScheme.surfaceVariant,
    modifier = Modifier.revealIn(index.coerceAtMost(8)).fillMaxWidth().heightIn(min = 48.dp),
  ) {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
      Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}

private sealed interface StatusContent {
  data class Error(val message: String) : StatusContent
  data class Info(val line: String, val detail: String?, val wave: Boolean) : StatusContent
}

/** The single status area above the field. Errors look different from states and are announced assertively. */
@Composable
private fun StatusSpace(
  state: FloatingAssistantState,
  hasAudioPermission: Boolean,
  simpleMode: Boolean,
  onRetry: (() -> Unit)?,
  onConfigureContact: (() -> Unit)?,
) {
  val colors = MaterialTheme.colorScheme
  val busy = state.mode == FloatingMode.SENDING
  val modeLine = when (state.mode) {
    FloatingMode.LISTENING -> stringResource(R.string.overlay_mode_listening)
    FloatingMode.RECORDING -> stringResource(R.string.overlay_mode_recording)
    FloatingMode.TYPING -> stringResource(R.string.overlay_mode_typing)
    FloatingMode.SENDING -> state.status ?: stringResource(R.string.overlay_mode_sending)
    FloatingMode.AUDIO_READY -> stringResource(R.string.overlay_mode_audio_ready)
    FloatingMode.IDLE -> when {
      simpleMode -> stringResource(R.string.overlay_car_mode)
      hasAudioPermission -> stringResource(R.string.overlay_mode_idle)
      else -> stringResource(R.string.overlay_mode_idle_no_mic)
    }
  }
  val content: StatusContent = state.error?.let { StatusContent.Error(it) }
    ?: StatusContent.Info(modeLine, state.status.takeIf { !busy }, state.mode == FloatingMode.RECORDING || state.mode == FloatingMode.LISTENING)

  AnimatedContent(
    targetState = content,
    // Like a departures board: the new line comes up from below, the old one leaves upwards.
    transitionSpec = {
      (slideInVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) { it / 2 } +
        fadeIn(tween(InstoMotion.Medium))) togetherWith
        (slideOutVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit)) { -it / 3 } +
          fadeOut(tween(InstoMotion.Short))) using SizeTransform(clip = false)
    },
    contentKey = { if (it is StatusContent.Error) "error:${it.message}" else "info:${(it as StatusContent.Info).line}" },
    label = "overlay_status",
  ) { shown ->
    when (shown) {
      is StatusContent.Error -> Surface(
        shape = MaterialTheme.shapes.medium, color = colors.errorContainer, contentColor = colors.onErrorContainer,
        modifier = Modifier.fillMaxWidth().shakeOn(shown.message).testTag("overlay_error"),
      ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Icon(Icons.Filled.ErrorOutline, null, modifier = Modifier.size(20.dp))
            Text(shown.message, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
              modifier = Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Assertive })
          }
          if (onRetry != null || onConfigureContact != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              onRetry?.let {
                AssistChip(onClick = it, label = { Text(stringResource(R.string.overlay_retry)) },
                  leadingIcon = { Icon(Icons.Filled.Replay, null, Modifier.size(AssistChipDefaults.IconSize)) },
                  modifier = Modifier.testTag("overlay_error_retry"))
              }
              onConfigureContact?.let {
                AssistChip(onClick = it, label = { Text(stringResource(R.string.overlay_configure_contact)) })
              }
            }
          }
        }
      }
      is StatusContent.Info -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(shown.line, color = colors.onSurface, style = MaterialTheme.typography.bodySmall,
          modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        shown.detail?.let {
          Text(it, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
        if (shown.wave) Waveform(state)
      }
    }
  }
}

/** The live microphone level ([com.example.ui.MainViewModel.floatingAmplitude]); null falls back to the state's. */
val LocalFloatingLevel = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Float>?> { null }

@Composable
private fun Waveform(state: FloatingAssistantState) {
  val level = LocalFloatingLevel.current
  val accent = if (state.mode == FloatingMode.RECORDING) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    if (state.mode == FloatingMode.RECORDING) RecordingMark(accent)
    Canvas(Modifier.weight(1f).height(26.dp)) {
      repeat(32) { i ->
        val shape = 0.25f + 0.75f * kotlin.math.abs(kotlin.math.sin(i * 1.7f))
        // Read while drawing: a new level redraws the bars without recomposing the panel.
        val half = 2f + size.height * 0.45f * (level?.value ?: state.amplitude) * shape
        val x = size.width * (i + 0.5f) / 32f
        drawLine(accent, Offset(x, size.height / 2 - half),
          Offset(x, size.height / 2 + half), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Butt)
      }
    }
    Text(if (state.mode == FloatingMode.RECORDING) "%d:%02d".format(state.elapsedMs / 60000, state.elapsedMs / 1000 % 60)
      else "${(4 - state.elapsedMs / 1000).coerceAtLeast(0)} s",
      style = MaterialTheme.typography.labelSmall, color = accent)
  }
}

/** A square that blinks like a tape deck's REC light: hard on, hard off, no fade. */
@Composable
private fun RecordingMark(color: androidx.compose.ui.graphics.Color) {
  val reduced = rememberReducedMotion()
  val blink by rememberInfiniteTransition(label = "rec_mark").animateFloat(
    initialValue = 1f,
    targetValue = 1f,
    animationSpec = infiniteRepeatable(
      keyframes {
        durationMillis = 1000
        1f at 0
        1f at 599
        0.15f at 600
        0.15f at 999
      },
      RepeatMode.Restart,
    ),
    label = "rec_mark_blink",
  )
  Box(Modifier.size(8.dp).drawBehind { drawRect(color.copy(alpha = if (reduced) 1f else blink)) })
}

@Composable
private fun InputRow(
  state: FloatingAssistantState,
  busy: Boolean,
  recording: Boolean,
  listening: Boolean,
  canSend: Boolean,
  simpleMode: Boolean,
  onAttach: () -> Unit,
  onMicrophone: () -> Unit,
  onSend: () -> Unit,
) {
  val micEnabled = !busy && !recording && !listening && state.attachment == null
  // The microphone becomes «Enviar» once there is written text.
  val showMic = state.text.isBlank()
  val (label, icon) = primaryButton(state.mode, recording || listening)
  // Car mode: the same controls, with a big microphone on top.
  val bigMic = simpleMode && showMic
  if (bigMic) {
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
      FilledIconButton(
        onClick = onMicrophone, enabled = micEnabled, shape = MaterialTheme.shapes.large,
        modifier = Modifier.size(112.dp).testTag("overlay_microphone"),
      ) { Icon(Icons.Filled.Mic, stringResource(R.string.overlay_microphone), modifier = Modifier.size(52.dp)) }
    }
  }
  Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
    horizontalArrangement = Arrangement.spacedBy(8.dp)) {
    IconButton(onClick = onAttach, enabled = !busy, modifier = Modifier.size(48.dp).testTag("overlay_attach_button")) {
      Icon(Icons.Filled.Add, stringResource(R.string.overlay_attach))
    }
    Spacer(Modifier.weight(1f))
    if (showMic && !bigMic) {
      FilledTonalIconButton(
        onClick = onMicrophone, enabled = micEnabled,
        modifier = Modifier.size(48.dp).testTag("overlay_microphone"),
      ) { Icon(Icons.Filled.Mic, stringResource(R.string.overlay_microphone)) }
    }
    PrimaryButton(label, icon, canSend, busy, onSend)
  }
}

@Composable
private fun primaryButton(mode: FloatingMode, capturing: Boolean): Pair<String, ImageVector> = when {
  capturing -> stringResource(R.string.overlay_button_done) to Icons.Filled.Check
  mode == FloatingMode.AUDIO_READY -> stringResource(R.string.overlay_button_retry) to Icons.Filled.Replay
  else -> stringResource(R.string.overlay_button_send) to Icons.AutoMirrored.Filled.Send
}

@Composable
private fun PrimaryButton(
  label: String,
  icon: ImageVector,
  canSend: Boolean,
  busy: Boolean,
  onSend: () -> Unit,
  modifier: Modifier = Modifier,
) {
  Button(onClick = onSend, enabled = canSend && !busy, shape = MaterialTheme.shapes.small,
    modifier = modifier.height(48.dp).testTag("overlay_send_button")) {
    // Label and icon roll over vertically when the button changes job (send, done, retry).
    AnimatedContent(
      targetState = Triple(label, icon, busy),
      transitionSpec = {
        (slideInVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) { it } + fadeIn()) togetherWith
          (slideOutVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit)) { -it } + fadeOut()) using
          SizeTransform(clip = true)
      },
      contentKey = { (shownLabel, _, shownBusy) -> shownLabel to shownBusy },
      label = "overlay_primary_button",
    ) { (shownLabel, shownIcon, shownBusy) ->
      Row(verticalAlignment = Alignment.CenterVertically) {
        if (shownBusy) CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
        else Icon(shownIcon, null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(shownLabel, style = MaterialTheme.typography.labelLarge)
      }
    }
  }
}
