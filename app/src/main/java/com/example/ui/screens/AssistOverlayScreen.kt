package com.example.ui.screens

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.graphics.Color
import androidx.compose.material.icons.filled.CropSquare
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.animation.core.animateFloatAsState
import com.example.ui.theme.scrollFade
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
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
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.WarningAmber
import com.example.ui.theme.CarbonDialog
import com.example.ui.theme.AssistChip
import androidx.compose.material3.AssistChipDefaults
import com.example.ui.theme.Button
import com.example.ui.theme.FilledTonalButton
import com.example.ui.theme.IconToggleButton
import androidx.compose.material3.Icon
import com.example.ui.theme.IconButton
import androidx.compose.material3.MaterialTheme
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.SuggestionChip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import com.example.ui.theme.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.phone.AppOption
import com.example.phone.ContactOption
import com.example.ui.AccessibilitySetup
import com.example.ui.FloatingAssistantState
import com.example.ui.FloatingMode
import com.example.ui.AssistPhase
import com.example.ui.AssistPhases
import com.example.ui.playHaptic
import com.example.ui.LevelHistory
import androidx.compose.ui.draw.clipToBounds
import com.example.ui.PhaseSignals
import com.example.ui.components.PhaseGlyph
import com.example.ui.theme.RollingDigits
import com.example.ui.components.ResultCard
import com.example.ui.components.AnswerCard
import com.example.ui.components.wordFlightLayer
import com.example.ui.theme.voiceLight
import com.example.ui.theme.dither
import com.example.ui.theme.voiceLightOrigin
import com.example.ui.components.wordFlightViewport
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.semantics.customActions
import com.example.ui.theme.overlayTypography
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.WithInstoTouch
import com.example.ui.theme.ScanLine
import com.example.ui.theme.rememberReducedMotion
import com.example.ui.theme.revealIn
import com.example.ui.theme.cascadeIn
import com.example.ui.theme.shakeOn
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first

/** 1.63.0: the floating pill, or Inicio (the same panel on the whole screen). */
enum class PanelLayout { PILL, FULL }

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
  onScreenshot: () -> Unit = {},
  onConfigureGroq: () -> Unit = {},
  /** The header's gear: Insto's own settings screen, not only the voice and AI section. */
  onOpenSettings: () -> Unit = onConfigureGroq,
  onConfigureContact: () -> Unit = {},
  onConfirm: (Boolean) -> Unit = {},
  onChooseApp: (AppOption) -> Unit = {},
  /** «Lo de ayer» with several candidates: the one to repeat (still confirmed after). */
  onChooseRepeat: (com.example.ui.RepeatOption) -> Unit = {},
  /** «Cancelar» while the panel waits for the phone to be unlocked to go on with the request. */
  onCancelUnlock: () -> Unit = {},
  onChooseContact: (ContactOption) -> Unit = {},
  onContinueWorkflow: () -> Unit = {},
  onRetryWorkflow: () -> Unit = {},
  onCancelWorkflow: () -> Unit = {},
  /** «Cancelar» while the panel works (transcribing, interpreting, waiting for an order): it stops waiting. */
  onCancelBusy: () -> Unit = {},
  /** «Descartar audio»: the recorded audio waiting to be sent goes, and the panel is free again. */
  onDiscardAudio: () -> Unit = {},
  onInstinct: () -> Unit = {},
  onManualSend: () -> Unit = {},
  /** The answer when a voice request was not a phone action: send its text, its audio, or edit the text. */
  onInstinctChoice: (com.example.ui.MainViewModel.InstinctChoice) -> Unit = {},
  onOpenRecent: () -> Unit = {},
  recentCallbacks: com.example.ui.components.RecentActionsCallbacks = com.example.ui.components.RecentActionsCallbacks(),
  /** A few of the person's learned phrases, offered next to the built-in examples. */
  learnedPhrases: List<String> = emptyList(),
  /** «Deshacer» on the result card. */
  onUndo: () -> Unit = {},
  onInfoAction: (com.example.phone.InfoAction) -> Unit = {},
  /** A touch on the answer or result card: it stops the reading aloud (1.39.0). */
  onTouchCard: () -> Unit = {},
  /** A habit chip (1.39.0): shown to confirm, never run by itself. */
  onHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit = {},
  /** «No sugerir esto» on a habit chip. */
  onMuteHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit = {},
  onSnoozeHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit = {},
  /** Pedidos en espera (1.43.0): «Hacer ahora» and «Descartar» on the row, with the request's id. */
  onRunPending: (String) -> Unit = {},
  onDiscardPending: (String) -> Unit = {},
  autoFocusText: Boolean = false,
  consumeTextFocusRequest: (Long) -> Boolean = { false },
  /** 1.40.0: notes, the AI chip, «Otro …» and the follow-up listening. */
  extras: com.example.ui.PanelExtrasCallbacks = com.example.ui.PanelExtrasCallbacks(),
  /** 1.42.0: the back gesture's preview and the panel's own exit, driven by the activity. Null: neither. */
  motion: PanelMotion? = null,
  /**
   * 1.63.0: [PanelLayout.FULL] is Inicio: the same panel stretched to the whole screen, with [fullHeader] instead of the
   * pill's header and [fullContent] (Inicio's sections) above the request's own content. Nothing else changes.
   */
  layout: PanelLayout = PanelLayout.PILL,
  /** The pill's «Ampliar» (the button and a swipe up on its header): hands the session to Inicio. Null: not offered. */
  onExpand: (() -> Unit)? = null,
  fullHeader: (@Composable () -> Unit)? = null,
  fullContent: (@Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit)? = null,
  /**
   * 1.82.0 (Carbon Main): what Insto Main docks at the top of its composer's slab (the sections' track), so the
   * navigation and the request are one piece, like the pill. Null: nothing.
   */
  fullDock: (@Composable () -> Unit)? = null,
  /** Dictado: the pencil's continuous transcription, its text and its state ([com.example.speech.DictationController]). */
  dictation: com.example.speech.DictationController.State = com.example.speech.DictationController.State(),
  /** The pencil: starts a dictation, or ends the one in progress. */
  onDictation: () -> Unit = {},
  /** «Descartar» or «Cerrar» on the dictation. */
  onCloseDictation: () -> Unit = {},
  /** «Editar», saved; «IA» with the person's instruction; «Deshacer». */
  onEditDictation: (String) -> Unit = {},
  onRewriteDictation: (String) -> Unit = {},
  onUndoDictation: () -> Unit = {},
  onRetryDictation: () -> Unit = {},
  /** 1.113.0: the dictation goes for good, text and recordings; [onCloseDictation] only leaves it, kept. */
  onDiscardDictation: () -> Unit = {},
  /** 1.79.0: a destination chip of the finished dictation. */
  onDictationDestination: (com.example.speech.DictationController.Destination) -> Unit = {},
) = MaterialTheme(typography = overlayTypography(MaterialTheme.typography)) { WithInstoTouch {
  var confirmDiscard by remember { mutableStateOf(false) }
  val context = LocalContext.current
  val colors = MaterialTheme.colorScheme
  val busy = state.mode == FloatingMode.SENDING
  val recording = state.mode == FloatingMode.RECORDING
  val listening = state.mode == FloatingMode.LISTENING
  val idleControls = !busy && !recording && !listening
  val canSend = state.attachment != null || recording || state.mode == FloatingMode.AUDIO_READY ||
    (state.mode == FloatingMode.TYPING && state.text.isNotBlank())
  val focus = LocalFocusManager.current
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(idleControls, state.needsConfirmation, state.instinctChoice) {
    if (idleControls && (state.needsConfirmation || state.instinctChoice != null)) keyboard?.hide()
  }
  val windowInfo = LocalWindowInfo.current
  val textFocusRequester = remember { FocusRequester() }
  val textInteractions = remember { MutableInteractionSource() }
  val notifyTextFocus by rememberUpdatedState(onTextFocus)
  var textFocused by remember { mutableStateOf(false) }
  var requestingAutoFocus by remember { mutableStateOf(false) }
  var autoFocusConsumed by rememberSaveable { mutableStateOf(false) }
  val textEnabled = !busy || state.deciding
  LaunchedEffect(autoFocusText, textEnabled, windowInfo) {
    if (!autoFocusText || autoFocusConsumed || !textEnabled) return@LaunchedEffect
    snapshotFlow { windowInfo.isWindowFocused }.first { it }
    if (autoFocusConsumed) return@LaunchedEffect
    autoFocusConsumed = true
    requestingAutoFocus = true
    try {
      if (textFocusRequester.requestFocus(FocusDirection.Enter)) keyboard?.show()
    } finally {
      requestingAutoFocus = false
    }
  }
  // 1.63.0: the prefilled field claims focus once, on the surface that has the window.
  val consumeFocus by rememberUpdatedState(consumeTextFocusRequest)
  LaunchedEffect(state.focusRequest, textEnabled, windowInfo) {
    val request = state.focusRequest ?: return@LaunchedEffect
    if (!textEnabled) return@LaunchedEffect
    snapshotFlow { windowInfo.isWindowFocused }.first { it }
    requestingAutoFocus = true
    try {
      if ((textFocused || textFocusRequester.requestFocus(FocusDirection.Enter)) && consumeFocus(request)) keyboard?.show()
    } finally {
      requestingAutoFocus = false
    }
  }
  // 1.44.0: the phrase heard came back to the field to be corrected: the field takes the focus, cursor at the end.
  val correcting = state.mode == FloatingMode.TYPING && state.status == com.example.ui.HEARD_EDIT_STATUS
  LaunchedEffect(correcting) {
    if (!correcting) return@LaunchedEffect
    requestingAutoFocus = true
    try {
      if (textFocusRequester.requestFocus(FocusDirection.Enter)) keyboard?.show()
    } finally {
      requestingAutoFocus = false
    }
  }
  LaunchedEffect(textInteractions) {
    textInteractions.interactions.collect {
      if (it is PressInteraction.Release) notifyTextFocus()
    }
  }
  // What a tap outside would throw away: written text, a recording in progress, a saved audio or an attachment.
  val hasDraft = state.text.isNotBlank() || recording || state.mode == FloatingMode.AUDIO_READY ||
    state.attachment != null
  val dismissFromOutside = { if (hasDraft) confirmDiscard = true else onDismissOverlay() }

  // One readable phase for the whole panel (display only), and one touch per phase change: a tick when listening
  // starts, a double one when it ends well, a long one on an error. The view's haptics honour the system setting.
  val phase = assistPhase(state)
  // 1.82.0 (Carbon Dictation): a dictation on screen. In Insto Main it takes the page above the composer.
  val dictationShown = dictation.phase != com.example.speech.DictationController.Phase.OFF || dictation.error != null
  // 1.86.0: editing the dictation or writing an «IA» instruction in Insto Main, the composer steps aside: the keyboard
  // then sits under the card, whose head keeps «Guardar» or «Aplicar» in sight (no fixed heights, only the IME inset).
  var dictationWriting by remember { mutableStateOf(false) }
  // 1.110.0: «Cancelar» and back leave the dictation, whatever it is doing; words already said are never lost in one touch.
  // 1.113.0: a finished one is kept, so leaving it asks nothing, unless it could not be written.
  var confirmDictationDiscard by remember { mutableStateOf(false) }
  val leaveDictation = {
    val said = dictation.text.isNotBlank() || dictation.interim.isNotBlank() || dictation.failed > 0
    when {
      !dictation.active && !dictation.unsaved -> onCloseDictation()
      said || dictation.active && (dictation.hearing || dictation.pending > 0) -> confirmDictationDiscard = true
      else -> onDiscardDictation()
    }
  }
  LaunchedEffect(dictationShown) { if (!dictationShown) confirmDictationDiscard = false }
  androidx.activity.compose.BackHandler(enabled = layout == PanelLayout.FULL && dictationShown) { leaveDictation() }
  // 1.78.0, Carbon Alive: the same phase, told apart where it matters: sending to the agent is not executing, and a
  // result is confirmed, unconfirmed or failed by its card's verdict. Read from what the state already says.
  val activity = carbonActivity(state, phase)
  val view = LocalView.current
  var hapticActivity by remember { mutableStateOf<com.example.ui.CarbonActivity?>(null) }
  LaunchedEffect(activity) {
    // 1.42.0: success is CONFIRM (with the «Hecho» flash) and an error REJECT (as the shake starts) from Android 11.
    // 1.78.0: the success touch only once Android confirmed; handed over or unconfirmed ends with a plain tick.
    val haptic = com.example.ui.CarbonActivity.haptic(hapticActivity, activity)
    hapticActivity = activity
    haptic?.let { view.playHaptic(it) }
  }

  val setupItems = buildList {
    if (!state.screenshotSelected && !state.geminiConfigured) add(SetupItem(stringResource(R.string.overlay_setup_gemini), null, onConfigureGroq))
    if (state.needsWhatsAppAccessibility) {
      add(SetupItem(stringResource(R.string.overlay_setup_whatsapp), "overlay_enable_auto_send") {
        AccessibilitySetup.open(context)
      })
    }
    if (state.needsGroqKey) add(SetupItem(stringResource(R.string.overlay_setup_groq), null, onConfigureGroq))
  }

  // A failing auto-send blocks sending, so the notices strip opens by itself while it lasts; otherwise it starts closed.
  val autoSendNotice = state.autoSendHealth
    ?.takeIf { !state.screenshotSelected && !it.state.usable }
    ?.let { AutoSendNotice("${it.state.title}. ${it.reason}", it.lastUncertain) }
  var noticesExpanded by rememberSaveable(autoSendNotice != null) { mutableStateOf(autoSendNotice != null) }
  val reducedMotion = rememberReducedMotion()

  // The panel rises from the bottom edge and settles: one curve, no bounce.
  val full = layout == PanelLayout.FULL
  val composerAside = full && dictationShown && dictationWriting
  // 1.110.0: while the dictation runs in Insto Main, the composer is only its two circles: no field, no tools.
  val dictationDock = full && dictation.active
  LaunchedEffect(dictationDock) { if (dictationDock) textFocused = false }
  // 1.63.0: a handoff continues the stretch in the next window.
  val handoffEntrance = remember { motion?.arrivingFromHandoff == true }
  val arrival = motion?.arrivalTarget
  LaunchedEffect(motion, arrival, reducedMotion) {
    if (motion == null || arrival == null) return@LaunchedEffect
    if (reducedMotion) motion.expand.snapTo(arrival)
    else {
      withFrameNanos { }
      motion.expand.animateTo(arrival, tween(InstoMotion.Medium, easing = InstoMotion.Emphasized))
    }
    motion.arrivalTarget = null
  }
  val entrance = remember { Animatable(if (full || handoffEntrance || reducedMotion) 1f else 0f) }
  LaunchedEffect(reducedMotion) {
    if (reducedMotion) entrance.snapTo(1f)
    // 1.74.0: the pill opens in one precise movement (280 ms), up and out from 0.96, decelerating to rest.
    else entrance.animateTo(1f, tween(if (full) InstoMotion.Long else PillMotion.OPEN, easing = InstoMotion.Emphasized))
  }
  val riseDistance = with(LocalDensity.current) { (if (full) 40f else PillMotion.OPEN_RISE).dp.toPx() }
  // The panel builds itself once per opening (1.42.0): the scan line draws in from the centre and header, content and
  // input row come up one after another. Not again on a phase change, a recomposition or a rotation; never with
  // reduced motion. Only drawing: focus, keyboard and microphone start as before.
  var assembled by rememberSaveable { mutableStateOf(false) }
  val assemble = remember { !assembled && !reducedMotion && !handoffEntrance }
  LaunchedEffect(Unit) { assembled = true }
  fun Modifier.block(index: Int): Modifier = if (assemble) revealIn(index) else this
  // Suggestions at one touch (learned phrases, the history, examples), only with nothing else going on.
  val suggesting = idleControls && !(full && dictationShown) && (full || state.recent == null) && !state.screenshotSelected && state.instinctChoice == null &&
    !state.needsConfirmation && !state.workflowActive && state.text.isBlank()
  val hasNotices = setupItems.isNotEmpty() || state.proposalsWaiting > 0 || autoSendNotice != null
  // 1.74.0: notices, an error, an audio to retry or a request kept for later are something on it: the question steps aside.
  val pillAsking = suggesting && !hasNotices &&
    state.pendingRequest == null && state.error == null && state.mode != FloatingMode.AUDIO_READY && state.transcript == null && state.liveTranscript == null && shownAnswer(state) == null &&
    !showsResult(state) && state.sourceContext == null && state.appOptions.isEmpty() && state.contactOptions.isEmpty() &&
    state.repeatOptions.isEmpty() && state.routineDraft == null && state.attachment == null
  // Insto Carbon (1.74.0): who leads the pill, and what its microphone shows, from the states that already exist.
  val pillFocus = PillFocus.of(
    capturing = listening || recording || dictation.active,
    showingResult = showsResult(state) || shownAnswer(state) != null || shownNotes(state) != null,
    writing = textFocused || state.text.isNotBlank() || state.screenshotSelected,
  )
  val micMotion = MicMotion.of(phase, dictation.phase)
  val successKey = state.resultCard?.takeIf { showsResult(state) }?.let {
    confirmedSuccessKey(it.id, it.verdict == com.example.phone.OutcomeVerdict.VERIFIED, it.verifying)
  }
  val errorKey = state.error?.takeIf { phase == AssistPhase.ERROR }

  // 1.63.0: the height of the pill and the visible part of Inicio follow the same stretch.
  androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
    val screenHeight = constraints.maxHeight
    val availableHeight = with(LocalDensity.current) { (screenHeight - WindowInsets.ime.getBottom(this)).toDp() }
    // Leave room to scroll the notices above the fixed composer in a short pill or above the keyboard.
    val compactNotices = !full && hasNotices && availableHeight <= 400.dp
    val stretch = if (reducedMotion) 0f else motion?.progress ?: 0f
    var restHeight by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val pillHeight = if (restHeight > 0) restHeight.toFloat() else screenHeight * (motion?.pillHeightFraction ?: 0.35f)
    val pillShape = RoundedCornerShape((PillMetrics.CORNER * (1f - stretch)).dp)
    // Kept while the stretch holds: typing recomposes the panel, and the slab's cache stays as it was.
    val slab = remember(stretch) { Modifier.graphiteSlab(pillShape, stretch) }
    // The veil behind the panel (1.41.0): plain Ink up to 0.45, on the panel's own curve and clock instead of the
    // system's dim, which came in at another pace. It is part of the window, so it leaves with it. Read while drawing.
    // 1.42.0: the back gesture and the exit fade it in the same proportion as they move the panel.
    Box(Modifier.matchParentSize()
      .drawBehind {
        val leaving = motion?.let { (1f - it.back.value) * (1f - it.exit.value) } ?: 1f
        if (full) return@drawBehind
        val veil = VEIL_ALPHA * leaving * if (reducedMotion) 1f else entrance.value
        // Stretching, the veil closes over what is behind, as Inicio's own background.
        drawRect(com.example.ui.theme.Ink, alpha = veil + (1f - veil) * stretch)
      }
      .then(if (full) Modifier else Modifier.clickable(interactionSource = remember { MutableInteractionSource() },
        indication = null, onClick = dismissFromOutside)))
    Surface(
      modifier = (if (full) Modifier.fillMaxSize().drawWithContent {
        val progress = if (reducedMotion) 1f else motion?.progress ?: 1f
        val inset = maxOf(12.dp.toPx() * (1f - progress), (size.width - (560f + 2000f * progress).dp.toPx()) / 2f)
        val top = (1f - progress) * (1f - (motion?.pillHeightFraction ?: 0.35f)) * size.height
        clipRect(left = inset, top = top, right = size.width - inset) { this@drawWithContent.drawContent() }
      } else Modifier.imePadding().navigationBarsPadding()
        .padding((12f * (1f - stretch)).dp)
        .widthIn(max = (560f + 2000f * stretch).dp).fillMaxWidth()
        .then(if (stretch > 0f)
          Modifier.height(with(LocalDensity.current) { (pillHeight + (screenHeight - pillHeight) * stretch).toDp() })
        else Modifier.onSizeChanged {
          restHeight = it.height
          if (screenHeight > 0) motion?.pillHeightFraction = (it.height.toFloat() / screenHeight).coerceIn(0f, 1f)
        }))
        .graphicsLayer {
          val p = entrance.value
          // 1.42.0: the back gesture's preview ([back]) and the own exit ([exit]) add on top of the entrance, so the
          // exit goes on from wherever the gesture left the panel.
          val back = motion?.back?.value ?: 0f
          val exit = motion?.exit?.value ?: 0f
          alpha = (p * 1.6f).coerceAtMost(1f) * (1f - exit)
          translationY = (1f - p) * riseDistance +
            (back * PanelMotion.BACK_DROP_DP + exit * PanelMotion.EXIT_DROP_DP) * density
          val scale = ((if (full) 0.97f else 0.96f) + (if (full) 0.03f else 0.04f) * p) *
            (1f - (1f - PanelMotion.BACK_SCALE) * back) * (1f - (1f - PanelMotion.EXIT_SCALE) * exit)
          scaleX = scale
          scaleY = scale
          transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
          // 1.74.0: a soft ambient shadow parts the slab from what is behind (a hardware shadow, no blur); it goes
          // as the pill stretches into Inicio.
          if (!full) {
            shape = pillShape
            clip = false
            shadowElevation = PillMetrics.SHADOW.dp.toPx() * (1f - stretch)
            ambientShadowColor = com.example.ui.theme.Ink
            spotShadowColor = com.example.ui.theme.Ink
          }
        }
        // 1.74.0: matte graphite, drawn under the content (the Surface itself is transparent in the pill).
        .then(if (full) Modifier else slab),
      // 1.74.0: the pill is a slab with discreetly rounded corners and no border; it squares off as it stretches.
      shape = if (full) androidx.compose.ui.graphics.RectangleShape else pillShape,
      color = if (full) colors.background else Color.Transparent,
      contentColor = colors.onSurface,
      border = null,
      tonalElevation = 0.dp,
      shadowElevation = 0.dp,
      onClick = {},
    ) {
      // 1.49.0: the words of the phrase that fly to the result card, drawn over the whole panel. Not with reduced motion.
      val wordFlight = remember(reducedMotion) { if (reducedMotion) null else com.example.ui.components.WordFlight() }
      val flightMeasurer = androidx.compose.ui.text.rememberTextMeasurer()
      // «Luz de voz» (1.49.0): a faint light under the microphone follows the voice; a still grain over the panel.
      val lightAnchor = remember(reducedMotion) { if (reducedMotion) null else com.example.ui.theme.VoiceLightAnchor() }
      val floatingLevel = LocalFloatingLevel.current
      val voiceLight = com.example.ui.theme.rememberVoiceLight(capturing = listening || recording ||
        dictation.phase == com.example.speech.DictationController.Phase.LISTENING, reduced = reducedMotion,
        level = { floatingLevel?.value ?: state.amplitude })
      androidx.compose.runtime.CompositionLocalProvider(com.example.ui.components.LocalWordFlight provides wordFlight,
        com.example.ui.components.LocalBareCards provides !full) {
      Column(
        // The panel changes size on the house curve (1.42.0), like everything that comes in.
        // 1.74.0: in the pill the slab draws its own grain, so the light passes none.
        Modifier.voiceLight(voiceLight, lightAnchor, grain = if (full) 1f else 0f).wordFlightLayer(wordFlight, flightMeasurer)
          .then(if (full) Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().imePadding()
          else if (stretch > 0f) Modifier.fillMaxSize()
          // 1.74.0: the size follows from the bottom, so the input row and the microphone stay where they are while
          // the top edge moves; and on the panel's exit the content leaves before the slab, which carries it out.
          // 1.123.1: an answer may take more of a tall screen, so less of it is left to scroll.
          else Modifier.heightIn(max = if (shownAnswer(state) == null) 640.dp
            else with(LocalDensity.current) { (screenHeight * 0.72f).toDp() }.coerceAtLeast(640.dp)).then(if (reducedMotion) Modifier
          else Modifier.animateContentSize(tween(PillMotion.RESIZE, easing = InstoMotion.Emphasized),
            alignment = Alignment.BottomCenter))
            .graphicsLayer {
              val exit = motion?.exit?.value ?: 0f
              alpha = (1f - exit / PillMotion.CONTENT_EXIT).coerceIn(0f, 1f)
            })
          .padding(start = 16.dp, top = if (full || onExpand == null) 16.dp else 0.dp,
            end = 16.dp, bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
      ) {
        if (full && fullHeader != null) Box { fullHeader() }
        else OverlayHeader(state, busy, keyboardHide = { keyboard?.hide() }, onInstinct, onOpenSettings, onDismissOverlay,
          onExpand = onExpand, modifier = Modifier.block(0).graphicsLayer {
            val progress = if (reducedMotion) 0f else motion?.progress ?: 0f
            alpha = if (motion?.arrivalTarget == 0f) (1f - progress / PanelMotion.TO_PILL).coerceIn(0f, 1f)
              else ((PanelMotion.TO_HOME - progress) / 0.25f).coerceIn(0f, 1f)
          })
        // The divider doubles as the activity line: while Insto works, a white segment sweeps across it.
        // 1.74.0: in the pill the line has no base, only the sweep while Insto works: no divider at rest.
        ScanLine(active = busy, base = if (full) colors.outlineVariant else Color.Transparent,
          modifier = Modifier.testTag("overlay_scan_line"), drawIn = assemble && full)

        // 1.74.0: the pill's question, large, only while it waits for a request with nothing else on it.
        // Carbon: it leaves as the transcript comes in, in the same 240 ms: it fades in the first half (Exit) while its
        // room closes on the house curve, so the words take its place without a jump.
        if (!full) AnimatedVisibility(
          pillAsking,
          enter = if (reducedMotion) EnterTransition.None else
            expandVertically(tween(PillMotion.RESIZE, easing = InstoMotion.Emphasized), expandFrom = Alignment.Top) +
              fadeIn(tween(PillMotion.RESIZE, delayMillis = InstoMotion.Short / 2)),
          exit = if (reducedMotion) ExitTransition.None else
            shrinkVertically(tween(PillMotion.RESIZE, easing = InstoMotion.Emphasized), shrinkTowards = Alignment.Top) +
              fadeOut(tween(InstoMotion.Short / 2 + 50, easing = InstoMotion.Exit)),
        ) {
          Text(stringResource(R.string.overlay_pill_title), style = PillType.question(), color = colors.onSurface,
            modifier = Modifier.block(1).padding(top = 4.dp).semantics { heading() }.testTag("overlay_pill_title"))
        }

        if (busy || (showsResult(state) && state.resultCard?.verifying == true)) {
          MusicChoiceRow()
        }

        // Everything transient sits here, above the fixed input row. Its edges fade while there is more (1.42.0).
        // Inicio (1.63.0): its sections take the room the screen gives, above the request's own content.
        // 1.82.0 (Carbon Dictation): while a dictation is on screen, Insto Main's page is the transcriber; the sections
        // come back when it closes. The two cross on the house curve (in place with reduced motion).
        if (full && fullContent != null) androidx.compose.animation.AnimatedContent(
          targetState = dictationShown,
          modifier = Modifier.weight(1f).fillMaxWidth(),
          transitionSpec = {
            if (reducedMotion) EnterTransition.None togetherWith ExitTransition.None
            else (fadeIn(tween(InstoMotion.Medium, delayMillis = InstoMotion.Short / 2)) +
              slideInVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) { it / 12 }) togetherWith
              (fadeOut(tween(InstoMotion.Short, easing = InstoMotion.Exit)) +
                slideOutVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit)) { -it / 24 })
          },
          label = "inicio_dictation_page",
        ) { dictating ->
          if (dictating) Column(Modifier.fillMaxSize().padding(top = 4.dp)) {
            DictationCard(dictation, onClose = leaveDictation, onEdit = onEditDictation,
              onRewrite = onRewriteDictation, onUndo = onUndoDictation, onDestination = onDictationDestination,
              onRetry = onRetryDictation,
              onWriting = { dictationWriting = it }, modifier = Modifier.weight(1f))
          } else Column(Modifier.fillMaxSize()) { fullContent() }
        }
        val contentScroll = rememberScrollState()
        // 1.66.0, Insto Main's consultation: a long answer or result may take up to 70 % of the screen instead of
        // 360 dp. Decided by what is shown, never by typing, so the field does not jump while the person writes.
        val consulting = full && (shownAnswer(state) != null || showsResult(state) && state.resultCard != null)
        val fullMax = if (consulting) with(LocalDensity.current) { (screenHeight * 0.7f).toDp() }.coerceAtLeast(360.dp)
          else 360.dp
        val statusSpace: @Composable () -> Unit = {
          StatusSpace(
            modifier = Modifier.block(1),
            state = state,
            phase = phase,
            activity = activity,
            hasAudioPermission = hasAudioPermission,
            onRetry = when {
              state.mode == FloatingMode.AUDIO_READY && !busy -> onSend
              state.workflowCanRetry && idleControls -> onRetryWorkflow
              else -> null
            },
            onConfigureContact = onConfigureContact.takeIf { state.error == com.example.phone.AgentDelivery.NOT_CONFIGURED },
            onUndo = onUndo,
            onInfoAction = onInfoAction,
            onClose = onDismissOverlay,
            onTouchCard = onTouchCard,
            extras = extras,
            closing = { motion?.closing == true },
            pill = !full,
          )
        }
        val pillSuggestions: (@Composable () -> Unit)? = if (!full && suggesting) ({
          SuggestionsRow(
            examples = state.examples.ifEmpty { com.example.ui.LiveExamples.fallback },
            onOpenCatalog = extras.onOpenCatalog,
            learnedPhrases = learnedPhrases,
            habits = state.habits,
            onHabit = onHabit,
            onMuteHabit = onMuteHabit,
            onSnoozeHabit = onSnoozeHabit,
            reducedMotion = reducedMotion,
            onOpenRecent = onOpenRecent,
            quiet = true,
            onPick = { phrase ->
              onTextFocus()
              onTextChange(phrase)
            },
          )
        }) else null
        // 1.123.1: in the pill everything between the header and the composer shares the room those two leave, so a tall
        // card scrolls in its own place ([StatusSpace]) instead of pushing the field and the microphone out.
        val middle: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        Column(
          Modifier.then(if (full) Modifier.heightIn(max = fullMax) else Modifier.weight(1f, fill = stretch > 0f)).block(1)
            .scrollFade(contentScroll).wordFlightViewport(wordFlight)
            .verticalScroll(contentScroll),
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

          ContextUnderstanding(state, extras, enabled = !busy)

          // 1.82.0: while a dictation has Main's page, the notices wait (they come back when it closes).
          if (hasNotices && !(full && dictationShown)) {
            NoticesStrip(
              setupItems = setupItems,
              proposalsWaiting = state.proposalsWaiting,
              autoSend = autoSendNotice,
              expanded = noticesExpanded,
              enabled = !busy,
              manualSendEnabled = idleControls,
              reducedMotion = reducedMotion,
              onManualSend = onManualSend,
            ) { noticesExpanded = !noticesExpanded }
          }

          // La franja «Ahora» (1.44.0) shows the pending requests among the rest: the 1.43.0 line only without it.
          state.pendingRequest?.takeIf { idleControls && state.now.none { it.kind == com.example.ui.NowStrip.Kind.PENDING } }?.let { pending ->
            PendingRequestLine(pending.text, onRun = { onRunPending(pending.id) }, onDiscard = { onDiscardPending(pending.id) })
            if (pending.sendAll) TextButton(onClick = extras.now.onSendAll, modifier = Modifier.heightIn(min = 48.dp)) {
              Text(stringResource(R.string.overlay_pending_send_all))
            }
          }

          if (state.workflowLines.isNotEmpty()) {
            Text(state.workflowLines.joinToString("\n"), style = MaterialTheme.typography.bodyMedium)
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

          // Gemini Transcribe Live 1 while the person speaks: the final segments, then the provisional rest in grey.
          // Display only; the single final transcription replaces it below as the phrase heard.
          state.liveTranscript?.takeIf { state.transcript == null && (recording || listening || busy) && it.text.isNotBlank() }?.let {
            LiveTranscriptLine(it, pill = !full, reducedMotion = reducedMotion)
          }
          state.transcript?.let {
            // The phrase itself, quoted; TalkBack still hears «Escuché: …» for context.
            // The quotes first, then word by word, all while drawing (1.41.0).
            val heard = stringResource(R.string.overlay_heard, it)
            // 1.44.0: a touch puts it back in the field to correct it; a long press on a word, that word only.
            val editable = !recording && !listening && (!busy || state.deciding)
            HeardPhraseEditor(it, editable, reducedMotion, extras,
              modifier = Modifier.semantics { contentDescription = heard }.testTag("overlay_transcript"))
          }
          if (com.example.BuildConfig.DEBUG) state.voiceLatency?.takeIf { it.finalizationMs != null }?.let {
            Text(it.summary(), color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelSmall,
              modifier = Modifier.testTag("overlay_voice_latency"))
          }

          state.appOptions.forEachIndexed { index, app ->
            OptionRow("${index + 1}. ${app.label}", enabled = idleControls, index = index) { onChooseApp(app) }
          }
          if (state.unlockRequest != null) {
            OutlinedButton(onClick = onCancelUnlock, shape = MaterialTheme.shapes.small,
              modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_cancel_unlock")) { Text(stringResource(R.string.overlay_cancel)) }
          }
          // «Guardá eso como…» (1.48.0): the routine to confirm, step by step.
          state.routineDraft?.let { draft ->
            com.example.ui.components.RoutineDraftCard(draft, extras.routine, enabled = idleControls)
          }
          state.repeatOptions.forEachIndexed { index, option ->
            OptionRow("${index + 1}. ${option.label}", enabled = idleControls, index = index) { onChooseRepeat(option) }
          }
          state.contactOptions.forEachIndexed { index, contact ->
            OptionRow("${index + 1}. ${contact.name} · ${contact.number}", enabled = idleControls, index = index) {
              onChooseContact(contact)
            }
          }

          if (!full) state.recent?.let { recent ->
            // Enabled by the view model's own rule ([RecentActions.blocked]), the one its execution checks.
            com.example.ui.components.RecentActionsList(recent, recentCallbacks)
          }
          // La franja «Ahora» (1.44.0): one line above the chips, at rest; in the car only its first thing.
          // In Inicio «Ahora» has its own section, open.
          if (!full && idleControls && state.recent == null && state.instinctChoice == null && !state.needsConfirmation && state.now.isNotEmpty()) {
            com.example.ui.components.NowStripView(state.now, state.nowExpanded, extras.now, notice = state.nowNotice)
          }
          // 1.74.0: in the pill they sit at the bottom, beside the microphone ([InputRow]).
          if (suggesting && full) {
            // 1.82.0 (Carbon Main): the pill's editorial suggestions (a kicker over the phrase), not chips.
            SuggestionsRow(
              quiet = true,
              examples = state.examples.ifEmpty { com.example.ui.LiveExamples.fallback },
              onOpenCatalog = extras.onOpenCatalog,
              learnedPhrases = learnedPhrases,
              habits = state.habits,
              onHabit = onHabit,
              onMuteHabit = onMuteHabit,
              onSnoozeHabit = onSnoozeHabit,
              reducedMotion = reducedMotion,
              onOpenRecent = onOpenRecent,
              onPick = { phrase ->
                onTextFocus()
                onTextChange(phrase)
              },
            )
          }
        }

        if (state.instinctChoice != null && idleControls) state.instinctReason?.let { reason ->
          // Why it is not a phone action: information, not an error.
          Text(stringResource(R.string.overlay_instinct_reason, reason), color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall, modifier = Modifier.testTag("overlay_instinct_reason"))
        }
        if (state.instinctChoice != null && idleControls) {
          // 1.83.0: the destination card. The suggested destination comes first; undetermined, ChatGPT and the agent
          // weigh the same. Nothing leaves the phone until a button (or a spoken «mandáselo al Dot») chooses it.
          val chatGpt = com.example.ui.MainViewModel.InstinctChoice.CHATGPT
          val agent = com.example.ui.MainViewModel.InstinctChoice.TEXT
          val first = if (state.destinationSuggestion == com.example.phone.Destination.DOT) agent else chatGpt
          val second = if (first == chatGpt) agent else chatGpt
          @Composable fun label(choice: com.example.ui.MainViewModel.InstinctChoice) =
            if (choice == chatGpt) stringResource(R.string.overlay_destination_chatgpt)
            else stringResource(R.string.overlay_instinct_send, state.contactName)
          Column(Modifier.revealIn(0).testTag("overlay_instinct_choice"), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              Button(onClick = { onInstinctChoice(first) }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(
                  if (first == chatGpt) "overlay_destination_chatgpt" else "overlay_instinct_send_text")) {
                Text(label(first), maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
              OutlinedButton(onClick = { onInstinctChoice(second) }, shape = MaterialTheme.shapes.small,
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag(
                  if (second == chatGpt) "overlay_destination_chatgpt" else "overlay_instinct_send_text")) {
                Text(label(second), maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
              TextButton(onClick = { onInstinctChoice(com.example.ui.MainViewModel.InstinctChoice.EDIT) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_destination_edit")) {
                Text(stringResource(R.string.overlay_instinct_edit))
              }
              // 1.69.0: the original audio is a discreet last choice, «Mandar el audio», for the agent only.
              if (state.instinctHasAudio) TextButton(onClick = { onInstinctChoice(com.example.ui.MainViewModel.InstinctChoice.AUDIO) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_instinct_send_audio")) {
                Text(stringResource(R.string.overlay_instinct_send_audio))
              }
              TextButton(onClick = { onInstinctChoice(com.example.ui.MainViewModel.InstinctChoice.CANCEL) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_destination_cancel")) {
                Text(stringResource(R.string.overlay_cancel))
              }
            }
            // 1.84.0: an undetermined destination may be a phone order said another way. It authorizes nothing: the
            // text goes back to the field to be said as an order and interpreted again.
            if (state.destinationSuggestion == null) TextButton(
              onClick = { onInstinctChoice(com.example.ui.MainViewModel.InstinctChoice.PHONE) },
              modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_destination_phone")) {
              Text(stringResource(R.string.overlay_destination_phone), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            state.destinationRemember?.let { remembered ->
              TextButton(onClick = { onInstinctChoice(com.example.ui.MainViewModel.InstinctChoice.REMEMBER) },
                modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_destination_remember")) {
                Text(stringResource(R.string.overlay_destination_remember,
                  if (remembered == com.example.phone.Destination.CHATGPT) "ChatGPT" else state.contactName),
                  maxLines = 1, overflow = TextOverflow.Ellipsis)
              }
            }
          }
        }
        if (state.needsConfirmation && idleControls) {
          Row(Modifier.revealIn(0), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // A reminder that cannot work yet (1.38.0) offers only «Cancelar»; the reason and its fix are above.
            // 1.49.0: a risky confirmation (a call, a message, a deletion…) asks to hold instead of a tap.
            if (!state.reminderBlocked && state.confirmHold && !state.reminderPreview) {
              com.example.ui.theme.HoldToConfirmButton(stringResource(R.string.overlay_confirm), onConfirm = { onConfirm(true) },
                shape = MaterialTheme.shapes.small, modifier = Modifier.weight(1f).testTag("overlay_confirm_hold"))
            } else if (!state.reminderBlocked) Button(onClick = { onConfirm(true) }, shape = MaterialTheme.shapes.small,
              modifier = Modifier.weight(1f).heightIn(min = 48.dp)) {
              Text(when {
                state.reminderPreview -> stringResource(R.string.overlay_save_reminder)
                else -> stringResource(R.string.overlay_confirm)
              })
            }
            OutlinedButton(onClick = { onConfirm(false) }, shape = MaterialTheme.shapes.small,
              modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.overlay_cancel)) }
          }
          // A remembered contact (1.40.0): the full name and number are in the question; «Otro Juan» chooses again.
          state.contactRechoose?.let { label ->
            TextButton(onClick = extras.onRechooseContact, modifier = Modifier.heightIn(min = 48.dp)
              .testTag("overlay_contact_rechoose")) { Text(label) }
          }
          if (compactNotices) {
            statusSpace()
            pillSuggestions?.invoke()
          }
        }

        // 1.82.0 (Carbon Main): at rest or typing, Insto Main's composer already says its state over the field; the
        // same sentence above it was said twice. Anything else (a phase, a status, a card, an error) still shows.
        val quietStatus = full && hasAudioPermission && phase == null && state.status == null && state.error == null &&
          !showsResult(state) && shownAnswer(state) == null && shownNotes(state) == null && !state.followUp &&
          (state.mode == FloatingMode.IDLE || state.mode == FloatingMode.TYPING)
        if (!compactNotices && !quietStatus) statusSpace()
        }
        if (full) middle()
        else Column(Modifier.weight(1f, fill = stretch > 0f), verticalArrangement = Arrangement.spacedBy(12.dp)) { middle() }

        // 1.77.0, Insto Carbon in Inicio: the composer is the pill docked to the bottom edge: a graphite plate with the
        // pill's upper corners, the field cut into it and the kinetic microphone. In the pill this column changes
        // nothing (the same 12 dp as the panel's own).
        // 1.78.0, Carbon Alive in Inicio: the dock's upper edge is where the composer says it is working. While Insto
        // transcribes, interprets, runs, sends or verifies, a stretch of light runs along it from left to right (one
        // clock, only while it lasts; still and whole with calm motion); waiting for you, or with the field focused, the
        // edge is simply brighter.
        val dockSweep = rememberDockSweep(full && activity.loops && activity != com.example.ui.CarbonActivity.AWAITING,
          calm = reducedMotion || !com.example.ui.theme.rememberMotionProfile().loops)
        val dockLit = full && (textFocused || activity == com.example.ui.CarbonActivity.AWAITING)
        if (!composerAside) Column(
          if (full) Modifier.drawBehind {
            // Out to the screen's edges and down under the navigation bar; the panel's own clip trims it.
            val side = 16.dp.toPx()
            // Up to the end of what is above it (the column's 12 dp gap), never over it.
            val top = -12.dp.toPx()
            val shape = com.example.ui.theme.InstoCarbon.dock.createOutline(
              androidx.compose.ui.geometry.Size(size.width + side * 2, size.height - top + 400.dp.toPx()), layoutDirection, this)
            translate(-side, top) {
              drawOutline(shape, androidx.compose.ui.graphics.Brush.verticalGradient(
                0f to com.example.ui.theme.InstoCarbon.plateTop, 0.5f to com.example.ui.theme.InstoCarbon.plateBottom))
              val sweep = dockSweep?.value
              val light = when {
                sweep != null && sweep < 0f -> 0.24f
                dockLit -> 0.2f
                else -> 0.11f
              }
              val left = 14.dp.toPx()
              val right = size.width + side * 2 - 14.dp.toPx()
              drawLine(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to Color.Transparent,
                0.5f to com.example.ui.theme.Paper.copy(alpha = light), 1f to Color.Transparent,
                startX = left, endX = right),
                androidx.compose.ui.geometry.Offset(left, 0.5f), androidx.compose.ui.geometry.Offset(right, 0.5f), strokeWidth = 1f)
              if (sweep != null && sweep >= 0f) {
                val span = (right - left) * 0.28f
                val head = left - span + (right - left + span) * InstoMotion.Emphasized.transform(sweep)
                drawLine(androidx.compose.ui.graphics.Brush.horizontalGradient(0f to Color.Transparent,
                  1f to com.example.ui.theme.Paper.copy(alpha = 0.7f), startX = head, endX = head + span),
                  androidx.compose.ui.geometry.Offset(head.coerceAtLeast(left), 0.5f),
                  androidx.compose.ui.geometry.Offset((head + span).coerceAtMost(right), 0.5f), strokeWidth = 1.5f)
              }
            }
          }.padding(top = 8.dp) else Modifier,
          verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
          // 1.82.0 (Carbon Main): the sections' track rides on the slab, above the request.
          if (full && fullDock != null && !dictationShown) Box(Modifier.block(2)) { fullDock() }
          if (textFocused && (listening || recording)) {
            Text(stringResource(R.string.overlay_type_or_speak), color = colors.onSurfaceVariant,
              style = MaterialTheme.typography.labelSmall)
          }
          // 1.66.0: Insto Main's composer says its state in one mono word over the field, with the voice's waveform.
          // 1.82.0 (Carbon Main): the composer says its state in the tool row, between the tools and the microphone
          // (see [InputRow]'s status); while the dictation has the page, its head says it and the row is quiet.
          val composerLine: (@Composable () -> Unit)? = if (full && !dictationShown) ({
            InicioComposerLine(
              ComposerState.of(phase, typed = state.text.isNotBlank(), focused = textFocused),
              level = { floatingLevel?.value ?: state.amplitude }, reduced = reducedMotion, activity = activity)
          }) else null
          // Always there: the keyboard is never taken away.
          // 1.42.0: Insto's own field (Material's outlined field, built the same way) whose outline traces itself on focus.
          if (!dictationDock) {
            com.example.ui.components.TracedTextField(
              value = state.text, onValueChange = onTextChange,
              modifier = Modifier.fillMaxWidth().block(2).testTag("overlay_text_input")
                .focusRequester(textFocusRequester)
                .onFocusChanged {
                  val gainedFocus = it.isFocused && !textFocused
                  textFocused = it.isFocused
                  if (gainedFocus) {
                    autoFocusConsumed = true
                    if (!requestingAutoFocus) onTextFocus()
                  }
                },
              interactionSource = textInteractions,
              moveCursorToEnd = state.focusRequest,
              label = if (state.screenshotSelected) ({ Text(stringResource(R.string.screenshot_instruction)) }) else null,
              supportingText = if (state.screenshotSelected) ({
                Text(stringResource(R.string.screenshot_attached), style = MaterialTheme.typography.labelSmall,
                  modifier = Modifier.testTag("overlay_screenshot_attached"))
              }) else null,
              placeholder = if (state.screenshotSelected) null else ({
                Text(if (full) stringResource(R.string.overlay_placeholder, state.contactName)
                  else stringResource(R.string.overlay_pill_placeholder))
              }),
              enabled = textEnabled, maxLines = 4, shape = RoundedCornerShape(PillMetrics.FIELD_CORNER.dp),
              // 1.74.0, Carbon: the field is cut into the slab (darker than it, shaded under its upper edge, a lip of
              // light below). Its send arrow is gone: the circle beside it is the one send button.
              // 1.77.0: Inicio's field is the same well, in the composer's plate.
              container = PILL_WELL,
              restOutline = Color.Transparent,
              trace = com.example.ui.theme.Slate,
              sunken = true,
              keyboardOptions = KeyboardOptions(imeAction = if (state.screenshotSelected) ImeAction.Default else ImeAction.Send),
              keyboardActions = KeyboardActions(onSend = { if (!state.screenshotSelected && canSend && !busy) onSend() }),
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

          // 1.86.0: the pill draws no dictation: its pencil opens Insto Main's transcriber ([AssistSurfaceHost.openDictation]).
          if (dictationDock) DictationControls(
            canFinish = dictation.phase == com.example.speech.DictationController.Phase.LISTENING,
            motion = micMotion, activity = com.example.ui.CarbonActivity.ofDictation(dictation), level = voiceLight,
            reducedMotion = reducedMotion, micAnchor = lightAnchor,
            onFinish = onDictation, onCancel = leaveDictation,
          ) else InputRow(
            modifier = Modifier.block(2),
            state = state,
            busy = busy,
            recording = recording,
            listening = listening,
            canSend = canSend,
            reducedMotion = reducedMotion,
            onAttach = { focus.clearFocus(); keyboard?.hide(); onAttach() },
            onScreenshot = onScreenshot,
            onMicrophone = { focus.clearFocus(); keyboard?.hide(); onMicrophone() },
            onSend = onSend,
            onCancelBusy = onCancelBusy,
            onDiscardAudio = onDiscardAudio,
            dictating = dictation.active,
            canFinishDictation = dictation.phase == com.example.speech.DictationController.Phase.LISTENING,
            onDictation = { focus.clearFocus(); keyboard?.hide(); onDictation() },
            micAnchor = lightAnchor,
            // 1.77.0: Inicio takes the pill's input row and kinetic microphone, a size smaller.
            compactCircle = full,
            pillFocus = pillFocus,
            micMotion = micMotion,
            // 1.108.0: while dictating, the circle's edge is the dictation's own (the voice, then transcribing).
            micActivity = if (dictation.active) com.example.ui.CarbonActivity.ofDictation(dictation) else activity,
            micLevel = voiceLight,
            successKey = successKey,
            errorKey = errorKey,
            suggestions = pillSuggestions.takeUnless { compactNotices },
            status = composerLine,
            onChooseDestination = extras.onChooseDestination,
          )
        }
      }
      }
    }
    // Closing (1.42.0): the panel takes no more touches while it leaves.
    if (motion?.closing == true) {
      Box(Modifier.matchParentSize().testTag("overlay_closing").pointerInput(Unit) {
        awaitPointerEventScope {
          while (true) awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
        }
      })
    }
  }

  if (confirmDictationDiscard && dictationShown) {
    CarbonDialog(
      onDismissRequest = { confirmDictationDiscard = false },
      title = { Text(stringResource(R.string.dictation_discard_title)) },
      text = { Text(stringResource(R.string.dictation_discard_text)) },
      dismissButton = {
        TextButton(onClick = { confirmDictationDiscard = false }, modifier = Modifier.testTag("overlay_dictation_discard_keep")) {
          Text(stringResource(R.string.overlay_discard_keep))
        }
      },
      confirmButton = {
        TextButton(onClick = { confirmDictationDiscard = false; onDiscardDictation() },
          modifier = Modifier.testTag("overlay_dictation_discard_confirm")) {
          Text(stringResource(R.string.dictation_discard), color = MaterialTheme.colorScheme.error)
        }
      },
    )
  }

  if (confirmDiscard) {
    CarbonDialog(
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
} }

@Composable
private fun OverlayHeader(
  state: FloatingAssistantState,
  busy: Boolean,
  keyboardHide: () -> Unit,
  onInstinct: () -> Unit,
  onSettings: () -> Unit,
  onClose: () -> Unit,
  onExpand: (() -> Unit)? = null,
  modifier: Modifier = Modifier,
) {
  val currentExpand by rememberUpdatedState(onExpand)
  // Include the top padding in the swipe target, from the pill's upper edge.
  val expandModifier = if (onExpand == null) Modifier else Modifier.pointerInput(Unit) {
    var dragged = 0f
    detectVerticalDragGestures(onDragStart = { dragged = 0f }, onDragEnd = {
      if (dragged < -48.dp.toPx()) currentExpand?.invoke()
    }) { change, amount ->
      dragged += amount
      change.consume()
    }
  }
  val quiet = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.55f)
  // 1.74.0: a secondary header, almost invisible: the handle, the agent's mark and name, and three faint icons.
  Column(modifier.fillMaxWidth().then(expandModifier).testTag("overlay_header"),
    horizontalAlignment = Alignment.CenterHorizontally) {
    if (onExpand != null) Box(Modifier.padding(top = 10.dp, bottom = 2.dp).size(width = 36.dp, height = 4.dp)
      .background(com.example.ui.theme.Slate, CircleShape))
    else Spacer(Modifier.height(8.dp))
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
      // Labelled so it reads as «open Instinct's chat», not as a generic chat icon.
      Box(Modifier.weight(1f)) {
        Row(
          Modifier.heightIn(min = 48.dp).clip(CircleShape)
            .clickable(enabled = !busy && !state.screenshotSelected, onClick = { keyboardHide(); onInstinct() })
            .padding(end = 8.dp).testTag("overlay_instinct_button"),
          verticalAlignment = Alignment.CenterVertically,
        ) {
          Box(Modifier.size(32.dp).border(1.dp, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f), CircleShape),
            contentAlignment = Alignment.Center) {
            Icon(
              painterResource(R.drawable.ic_insto_glyph),
              stringResource(if (state.text.isBlank()) R.string.overlay_open_instinct else R.string.overlay_send_to_instinct, state.contactName),
              modifier = Modifier.size(width = 18.dp, height = 9.dp),
              tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
          }
          Spacer(Modifier.width(10.dp))
          Text(state.contactName, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
      }
      // Modo bancario: pauses Insto's accessibility service; the same key and state as Insto Main's.
      com.example.ui.BankingModeButton(quiet = quiet, testTag = "overlay_banking_button")
      if (onExpand != null) IconButton(onClick = onExpand, modifier = Modifier.testTag("overlay_expand_button")) {
        Icon(Icons.Filled.OpenInFull, stringResource(R.string.overlay_open_home), tint = quiet, modifier = Modifier.size(18.dp))
      }
      IconButton(onClick = onSettings, enabled = !busy) {
        Icon(Icons.Filled.Settings, stringResource(R.string.overlay_settings), tint = quiet, modifier = Modifier.size(20.dp))
      }
      IconButton(onClick = onClose, modifier = Modifier.testTag("overlay_close_button")) {
        Icon(Icons.Filled.Close, stringResource(R.string.overlay_close), tint = quiet, modifier = Modifier.size(20.dp))
      }
    }
  }
}

/** The auto-send health line and its manual way out, shown inside the notices strip. */
private data class AutoSendNotice(val line: String, val review: Boolean)

/** One quiet line for a request kept without Internet (1.43.0): its time and two text actions, nothing more. */
@Composable
private fun PendingRequestLine(text: String, onRun: () -> Unit, onDiscard: () -> Unit) {
  Row(Modifier.fillMaxWidth().testTag("overlay_pending_request"), verticalAlignment = Alignment.CenterVertically) {
    Text(text, modifier = Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant,
      style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
    TextButton(onClick = onRun, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.overlay_pending_run)) }
    TextButton(onClick = onDiscard, modifier = Modifier.heightIn(min = 48.dp)) { Text(stringResource(R.string.overlay_pending_discard)) }
  }
}

/**
 * One collapsible strip for everything that asks for attention without being the request itself: pending setup,
 * proposals waiting for Instinct and the auto-send health. Same look as the former setup chip.
 */
@Composable
private fun NoticesStrip(
  setupItems: List<SetupItem>,
  proposalsWaiting: Int,
  autoSend: AutoSendNotice?,
  expanded: Boolean,
  enabled: Boolean,
  manualSendEnabled: Boolean,
  reducedMotion: Boolean,
  onManualSend: () -> Unit,
  onToggle: () -> Unit,
) {
  val colors = MaterialTheme.colorScheme
  val total = setupItems.size + (if (proposalsWaiting > 0) 1 else 0) + (if (autoSend != null) 1 else 0)
  val onlySetup = total == setupItems.size
  val warning = setupItems.isNotEmpty() || autoSend != null
  Surface(shape = MaterialTheme.shapes.medium, color = colors.tertiaryContainer, contentColor = colors.onTertiaryContainer,
    modifier = Modifier.fillMaxWidth()) {
    Column {
      Row(
        Modifier.fillMaxWidth().clickable(role = Role.Button, onClick = onToggle).heightIn(min = 48.dp)
          .semantics { stateDescription = if (expanded) "Expandido" else "Contraído" }
          .padding(horizontal = 12.dp).testTag("overlay_setup_chip"),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
      ) {
        if (warning) Icon(Icons.Filled.WarningAmber, null, modifier = Modifier.size(18.dp))
        else Icon(painterResource(R.drawable.ic_chat_bubble), null, modifier = Modifier.size(18.dp))
        Text(
          if (onlySetup) pluralStringResource(R.plurals.overlay_setup_chip, total, total)
          else pluralStringResource(R.plurals.overlay_notices, total, total),
          modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelLarge,
        )
        Icon(if (expanded) Icons.Filled.ExpandLess else Icons.Filled.ExpandMore, null)
      }
      AnimatedVisibility(
        expanded,
        enter = if (reducedMotion) EnterTransition.None else
          expandVertically(tween(InstoMotion.Medium, easing = InstoMotion.Emphasized)) + fadeIn(tween(InstoMotion.Medium)),
        exit = if (reducedMotion) ExitTransition.None else
          shrinkVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit)) + fadeOut(tween(InstoMotion.Short)),
      ) {
        Column(Modifier.padding(start = 4.dp, end = 4.dp, bottom = 4.dp)) {
          setupItems.forEach { item ->
            TextButton(
              onClick = item.onClick, enabled = enabled,
              modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .then(item.tag?.let { Modifier.testTag(it) } ?: Modifier),
            ) { Text(item.label, modifier = Modifier.fillMaxWidth(), color = colors.onTertiaryContainer) }
          }
          if (proposalsWaiting > 0) Text(
            if (proposalsWaiting == 1) stringResource(R.string.overlay_proposal_waiting_one, com.example.phone.AgentIdentity.current)
            else stringResource(R.string.overlay_proposal_waiting_many, proposalsWaiting, com.example.phone.AgentIdentity.current),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp)
              .testTag("overlay_proposals_waiting"),
          )
          autoSend?.let { notice ->
            Column(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
              Text(notice.line, style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.testTag("overlay_autosend_health"))
              OutlinedButton(onClick = onManualSend, enabled = manualSendEnabled, shape = MaterialTheme.shapes.small,
                modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_manual_send")) {
                Text(stringResource(if (notice.review) R.string.overlay_manual_review else R.string.overlay_manual_send))
              }
            }
          }
        }
      }
    }
  }
}

/**
 * Suggestions at one touch: a few learned phrases, the history, then the built-in examples. Shown only when the panel
 * is idle and empty.
 */
@Composable
private fun SuggestionsRow(
  examples: List<String>,
  onOpenCatalog: () -> Unit,
  learnedPhrases: List<String>,
  reducedMotion: Boolean,
  onOpenRecent: () -> Unit,
  onPick: (String) -> Unit,
  habits: List<com.example.phone.HabitSuggestions.Suggestion> = emptyList(),
  onHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit = {},
  onMuteHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit = {},
  onSnoozeHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit = {},
  /** 1.74.0, the pill: plain words without a chip's border or fill. */
  quiet: Boolean = false,
) {
  val learned = learnedPhrases.distinct().take(3)
  val shownExamples = examples.filter { it !in learned }
  val recentLabel = stringResource(R.string.overlay_recent_open)
  // null marks the «Recientes» chip; [CATALOG_CHIP] the catalog's (1.44.0), at the end.
  val chips: List<String?> = learned + listOf<String?>(null) + shownExamples + CATALOG_CHIP
  // One cascade per showing of the row (1.42.0): a chip scrolled back into view does not come up again.
  val cascade = com.example.ui.theme.rememberCascade("suggestions")
  if (quiet) {
    EditorialSuggestions(habits, learned, chips, recentLabel, cascade, onPick, onOpenRecent, onOpenCatalog,
      onHabit, onMuteHabit, onSnoozeHabit)
    return
  }
  LazyRow(
    horizontalArrangement = Arrangement.spacedBy(8.dp),
    modifier = Modifier.fillMaxWidth().testTag("overlay_suggestions"),
  ) {
    // The habits first, in a tone of their own (1.39.0).
    itemsIndexed(habits, key = { _, habit -> "habit:${habit.key}" }) { index, habit ->
      HabitChip(habit, Modifier.cascadeIn(cascade, index, distance = 8.dp), onHabit, onMuteHabit, onSnoozeHabit)
    }
    itemsIndexed(chips, key = { index, phrase -> phrase ?: "recent:$index" }) { index, phrase ->
      val reveal = Modifier.cascadeIn(cascade, index + habits.size, distance = 8.dp)
      @Composable
      fun Chip(label: String, onClick: () -> Unit, modifier: Modifier) =
        SuggestionChip(onClick = onClick, label = { Text(label) }, shape = MaterialTheme.shapes.small, modifier = modifier)
      if (phrase == null) Chip(recentLabel, onOpenRecent, reveal.testTag("overlay_recent_open"))
      else if (phrase == CATALOG_CHIP) Chip(phrase, onOpenCatalog, reveal.testTag("overlay_catalog_open"))
      else Chip(phrase, { onPick(phrase) }, reveal)
    }
  }
}

/**
 * Insto Carbon (1.74.0): the pill's suggestions as an editorial line: each one a mono kicker (what kind it is) over
 * its phrase, no chip and no border. Two columns fill the width, so the first two (habits first, then the person's
 * learned phrases) are what shows; the rest, «Recientes» and the catalog included, are a scroll away, the third's edge
 * showing. Nothing is dropped: the same taps, long presses and menus as the chips.
 */
@Composable
private fun EditorialSuggestions(
  habits: List<com.example.phone.HabitSuggestions.Suggestion>,
  learned: List<String>,
  chips: List<String?>,
  recentLabel: String,
  cascade: com.example.ui.theme.Cascade,
  onPick: (String) -> Unit,
  onOpenRecent: () -> Unit,
  onOpenCatalog: () -> Unit,
  onHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit,
  onMuteHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit,
  onSnoozeHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit,
) {
  val habitKicker = stringResource(R.string.overlay_kicker_habit)
  val sceneKicker = stringResource(R.string.overlay_kicker_scene)
  val learnedKicker = stringResource(R.string.overlay_kicker_learned)
  val recentKicker = stringResource(R.string.overlay_kicker_recent)
  val exampleKicker = stringResource(R.string.overlay_kicker_example)
  val catalogKicker = stringResource(R.string.overlay_kicker_catalog)
  // Narrow (a small phone, a large font): one column and the next one's edge, so no phrase breaks inside a word.
  androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth()) {
  val share = if (maxWidth < EDITORIAL_NARROW) EDITORIAL_COLUMN_NARROW else EDITORIAL_COLUMN
  LazyRow(
    horizontalArrangement = Arrangement.spacedBy(16.dp),
    modifier = Modifier.fillMaxWidth().testTag("overlay_suggestions"),
  ) {
    itemsIndexed(habits, key = { _, habit -> "habit:${habit.key}" }) { index, habit ->
      var menu by remember { mutableStateOf(false) }
      val proactive = habit.kind == com.example.phone.HabitSuggestions.Kind.PROACTIVE
      val muteLabel = if (proactive) "Ahora no" else "No sugerir esto"
      EditorialSuggestion(
        kicker = if (proactive) sceneKicker else habitKicker, label = habit.label, primary = index < 2,
        onClick = { onHabit(habit) }, onLongClick = { menu = true }, onLongClickLabel = muteLabel,
        modifier = Modifier.fillParentMaxWidth(share).cascadeIn(cascade, index, distance = 8.dp)
          .testTag("overlay_habit"),
      ) {
        com.example.ui.theme.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
          habit.reason?.let { reason ->
            Text(reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
              modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("overlay_habit_reason"))
          }
          if (!proactive) com.example.ui.theme.DropdownMenuItem(text = { Text("Ahora no") }, onClick = { menu = false; onSnoozeHabit(habit) })
          com.example.ui.theme.DropdownMenuItem(text = { Text(muteLabel) }, onClick = { menu = false; onMuteHabit(habit) })
        }
      }
    }
    itemsIndexed(chips, key = { index, phrase -> phrase ?: "recent:$index" }) { index, phrase ->
      val position = index + habits.size
      val column = Modifier.fillParentMaxWidth(share).cascadeIn(cascade, position, distance = 8.dp)
      when {
        phrase == null -> EditorialSuggestion(recentKicker, recentLabel, position < 2, onOpenRecent,
          column.testTag("overlay_recent_open"))
        phrase == CATALOG_CHIP -> EditorialSuggestion(catalogKicker, phrase, position < 2, onOpenCatalog,
          column.testTag("overlay_catalog_open"))
        else -> EditorialSuggestion(if (phrase in learned) learnedKicker else exampleKicker, phrase, position < 2,
          { onPick(phrase) }, column)
      }
    }
  }
  }
}

/** Two of these fill the row, with the next one's edge in view (1.74.0). */
private const val EDITORIAL_COLUMN = 0.46f
/** Under [EDITORIAL_NARROW] of width, one column and the next one's edge. */
private const val EDITORIAL_COLUMN_NARROW = 0.82f
private val EDITORIAL_NARROW = 220.dp

/**
 * «¿Cuál?» (1.54.0): las opciones de Spotify cuando la mejor quedó en duda, con los chips del panel. Tocar una la
 * reproduce y la guarda como alias de lo oído. Desde 1.57.0, con una sola opción pregunta «¿Es esto?», «Ninguna» la
 * descarta y sin toque no suena nada ([com.example.phone.MusicChoices]).
 */
@Composable
private fun MusicChoiceRow() {
  val pending by com.example.phone.MusicChoices.pending.collectAsStateWithLifecycle()
  val choice = pending ?: return
  val keyboard = LocalSoftwareKeyboardController.current
  LaunchedEffect(choice.id) { keyboard?.hide() }
  val cascade = com.example.ui.theme.rememberCascade("music-choice:${choice.id}")
  Column(verticalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth().testTag("overlay_music_choice")) {
    Text(if (choice.options.size == 1) "¿Es esto?" else "¿Cuál?", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurface,
      modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
      itemsIndexed(choice.options, key = { index, _ -> "${choice.id}:$index" }) { index, option ->
        val label = listOfNotNull(option.title.takeIf { it.isNotBlank() }, option.artist?.takeIf { it.isNotBlank() }).joinToString(" · ")
        SuggestionChip(onClick = { com.example.phone.MusicChoices.choose(choice.id, index) }, label = { Text(label) },
          shape = MaterialTheme.shapes.small, modifier = Modifier.cascadeIn(cascade, index, distance = 8.dp))
      }
      item(key = "${choice.id}:none") {
        SuggestionChip(onClick = { com.example.phone.MusicChoices.dismiss(choice.id) }, label = { Text("Ninguna") },
          shape = MaterialTheme.shapes.small, modifier = Modifier.cascadeIn(cascade, choice.options.size, distance = 8.dp))
      }
    }
  }
}

/** The chip that opens «Qué puede hacer Insto» (1.44.0). */
private const val CATALOG_CHIP = "¿Qué podés hacer?"

/**
 * The phrase heard (1.44.0): [editable] makes a touch put it back in the field and a long press on a word offer
 * «Corregir esta palabra» and «Recordar cómo se escribe», each with a small field to write it right.
 */
@Composable
private fun HeardPhraseEditor(
  phrase: String,
  editable: Boolean,
  reducedMotion: Boolean,
  extras: com.example.ui.PanelExtrasCallbacks,
  modifier: Modifier = Modifier,
) {
  val colors = MaterialTheme.colorScheme
  var menuWord by remember(phrase) { mutableStateOf<com.example.ui.PhraseWords.Word?>(null) }
  // The word being written right, and whether it replaces the word (true) or joins the vocabulary (false).
  var editing by remember(phrase) { mutableStateOf<Pair<com.example.ui.PhraseWords.Word, Boolean>?>(null) }
  Box {
    com.example.ui.components.HeardPhrase(phrase, style = MaterialTheme.typography.titleMedium, color = colors.onSurface,
      reducedMotion = reducedMotion, modifier = modifier,
      onTap = if (editable) ({ extras.onEditHeard(phrase) }) else null,
      onLongPressWord = if (editable) ({ menuWord = it }) else null,
      underline = colors.outline)
    com.example.ui.theme.DropdownMenu(expanded = menuWord != null, onDismissRequest = { menuWord = null }) {
      com.example.ui.theme.DropdownMenuItem(text = { Text("Corregir esta palabra") },
        onClick = { editing = menuWord?.let { it to true }; menuWord = null })
      com.example.ui.theme.DropdownMenuItem(text = { Text("Recordar cómo se escribe") },
        onClick = { editing = menuWord?.let { it to false }; menuWord = null })
    }
  }
  editing?.let { (word, replace) ->
    var value by remember(word) { mutableStateOf(word.text) }
    CarbonDialog(
      onDismissRequest = { editing = null },
      title = { Text(if (replace) "Corregir «${word.text}»" else "Recordar cómo se escribe") },
      text = {
        com.example.ui.components.TracedTextField(value = value, onValueChange = { value = it }, maxLines = 1,
          modifier = Modifier.fillMaxWidth().testTag("overlay_word_field"))
      },
      dismissButton = { TextButton(onClick = { editing = null }) { Text(stringResource(R.string.overlay_cancel)) } },
      confirmButton = {
        TextButton(enabled = value.isNotBlank(), onClick = {
          editing = null
          if (replace) extras.onEditHeard(com.example.ui.PhraseWords.replace(phrase, word, value))
          else extras.onRememberWord(value)
        }, modifier = Modifier.testTag("overlay_word_confirm")) { Text(if (replace) "Corregir" else "Guardar") }
      },
    )
  }
}

/**
 * A habit chip: a tap shows it to confirm; a long press says why it is suggested (Ambient, 1.47.0) and offers «Ahora no»
 * (some hours) and «No sugerir esto» (for good, until Ajustes clears it).
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun HabitChip(
  habit: com.example.phone.HabitSuggestions.Suggestion,
  modifier: Modifier,
  onHabit: (com.example.phone.HabitSuggestions.Suggestion) -> Unit,
  onMute: (com.example.phone.HabitSuggestions.Suggestion) -> Unit,
  onSnooze: (com.example.phone.HabitSuggestions.Suggestion) -> Unit,
) {
  var menu by remember { mutableStateOf(false) }
  // A suggested scene (1.46.0): outlined, and «Ahora no» only for today.
  val proactive = habit.kind == com.example.phone.HabitSuggestions.Kind.PROACTIVE
  val muteLabel = if (proactive) "Ahora no" else "No sugerir esto"
  Box(modifier) {
    Surface(
      shape = MaterialTheme.shapes.small,
      color = MaterialTheme.colorScheme.secondaryContainer,
      contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
      border = if (proactive) androidx.compose.foundation.BorderStroke(1.dp, MaterialTheme.colorScheme.outline) else null,
      modifier = Modifier.heightIn(min = 32.dp).testTag("overlay_habit")
        .combinedClickable(onClick = { onHabit(habit) }, onLongClick = { menu = true }, onLongClickLabel = muteLabel),
    ) {
      // One line, never the whole panel's width: a long label ends in «…».
      Text(habit.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
        modifier = Modifier.widthIn(max = 220.dp).padding(horizontal = 12.dp, vertical = 7.dp))
    }
    com.example.ui.theme.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      habit.reason?.let { reason ->
        Text(reason, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
          modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp).testTag("overlay_habit_reason"))
      }
      if (!proactive) com.example.ui.theme.DropdownMenuItem(text = { Text("Ahora no") }, onClick = { menu = false; onSnooze(habit) })
      com.example.ui.theme.DropdownMenuItem(text = { Text(muteLabel) }, onClick = { menu = false; onMute(habit) })
    }
  }
}

/** The panel's size changes on the house curve (1.42.0), as its [animateContentSize] does: no spring. */
private fun PanelSizeTransform(clip: Boolean) =
  SizeTransform(clip) { _, _ -> tween(InstoMotion.Medium, easing = InstoMotion.Emphasized) }

/** The pill's field, a well darker than the slab (1.74.0). */
/** 1.81.0: Carbon's own well, not a copy of it. */
private val PILL_WELL = com.example.ui.theme.InstoCarbon.well

/** How dark the veil behind the panel gets (1.41.0). */
private const val VEIL_ALPHA = 0.45f

@Composable
private fun OptionRow(label: String, enabled: Boolean, index: Int = 0, onClick: () -> Unit) {
  val interaction = remember { MutableInteractionSource() }
  Surface(
    onClick = onClick, enabled = enabled, shape = MaterialTheme.shapes.small,
    color = MaterialTheme.colorScheme.surfaceVariant,
    interactionSource = interaction,
    // The house touch (1.42.0): Material's Surface only knows its ripple, which the theme turns off.
    modifier = Modifier.revealIn(index.coerceAtMost(8)).fillMaxWidth().heightIn(min = 48.dp)
      .indication(interaction, com.example.ui.theme.InstoIndication(MaterialTheme.shapes.small)),
  ) {
    Box(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), contentAlignment = Alignment.CenterStart) {
      Text(label, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
  }
}

private sealed interface StatusContent {
  data class Error(val message: String) : StatusContent
  data class Result(val card: com.example.phone.ActionResultCard) : StatusContent
  data class Answer(val answer: com.example.phone.InfoAnswer) : StatusContent
  data class Notes(val card: com.example.ui.NotesCard) : StatusContent
  data class Info(val line: String, val detail: String?, val wave: Boolean, val phase: AssistPhase? = null,
    /** 1.78.0: Carbon Alive's reading of [phase], for the mark and the announcement. */
    val activity: com.example.ui.CarbonActivity? = null) : StatusContent
}

/** The panel's state as plain facts for [AssistPhases.of]: nothing in the pipeline changes. */
internal fun assistPhase(state: FloatingAssistantState): AssistPhase? {
  val busy = state.mode == FloatingMode.SENDING
  val capture = state.mode == FloatingMode.LISTENING || state.mode == FloatingMode.RECORDING
  return AssistPhases.of(PhaseSignals(
    listening = state.mode == FloatingMode.LISTENING,
    recording = state.mode == FloatingMode.RECORDING,
    sending = busy,
    deciding = state.deciding,
    transcriptKnown = state.transcript != null,
    typedText = state.text.isNotBlank(),
    awaitingChoice = !busy && !capture && (state.needsConfirmation || state.appOptions.isNotEmpty() || state.repeatOptions.isNotEmpty() ||
      state.routineDraft != null ||
      state.contactOptions.isNotEmpty() || state.workflowCanContinue),
    // Done only when it happened or was handed over; «No pude confirmarlo» is not «Listo».
    completed = !busy && !capture && state.resultCard?.verdict.let {
      it == com.example.phone.OutcomeVerdict.VERIFIED || it == com.example.phone.OutcomeVerdict.NOT_OBSERVABLE
    },
    // A failed action shows «No se pudo» on its card: the phase is the error.
    error = state.error != null && state.resultCard?.takeIf { showsResult(state) }?.verdict.let {
      it == null || it == com.example.phone.OutcomeVerdict.NOT_ACHIEVED
    },
  ))
}

/**
 * The clock of the dock's sweep (1.78.0): 0 to 1 once per pass while [active]; -1 (the whole edge brighter, still)
 * with [calm]; null when nothing is working. The infinite transition exists only while [active].
 */
@Composable
private fun rememberDockSweep(active: Boolean, calm: Boolean): androidx.compose.runtime.State<Float>? {
  if (!active) return null
  if (calm) return remember { mutableStateOf(-1f) }
  return rememberInfiniteTransition(label = "dock_sweep").animateFloat(0f, 1f,
    infiniteRepeatable(tween(DOCK_SWEEP_MS, easing = LinearEasing), RepeatMode.Restart), label = "dock_sweep_t")
}

private const val DOCK_SWEEP_MS = 1_300

/**
 * Carbon Alive's reading of the panel (1.78.0): [phase], plus whether the status is the send to the agent and the
 * verdict of the result card on screen. Display only.
 */
internal fun carbonActivity(state: FloatingAssistantState, phase: AssistPhase?): com.example.ui.CarbonActivity {
  val card = state.resultCard?.takeIf { showsResult(state) }
  return com.example.ui.CarbonActivity.of(phase,
    sendingToAgent = state.mode == FloatingMode.SENDING && com.example.ui.AgentSendStatus.matches(state.status),
    verdict = card?.verdict, verifying = card?.verifying == true)
}

/** The answer with data is on screen: idle, and the status still is that answer (nothing newer replaced it). */
internal fun shownAnswer(state: FloatingAssistantState): com.example.phone.InfoAnswer? =
  state.answer?.takeIf { state.mode == FloatingMode.IDLE && state.error == null && state.status == it.spoken }

/** The list or the notes are on screen (1.40.0): idle, and the status still is the card's sentence. */
internal fun shownNotes(state: FloatingAssistantState): com.example.ui.NotesCard? =
  state.notes?.takeIf { state.mode == FloatingMode.IDLE && state.error == null && state.status == it.spoken }

/** The result card is on screen: nothing new is being captured or worked on. */
internal fun showsResult(state: FloatingAssistantState): Boolean = state.resultCard != null &&
  state.mode != FloatingMode.SENDING && state.mode != FloatingMode.LISTENING && state.mode != FloatingMode.RECORDING

/**
 * The single status area above the field: the phase (glyph and name) with what the pipeline says below. Errors look
 * different from states. TalkBack hears each phase change once, politely.
 */
@Composable
private fun StatusSpace(
  state: FloatingAssistantState,
  phase: AssistPhase?,
  hasAudioPermission: Boolean,
  onRetry: (() -> Unit)?,
  /** 1.78.0, Carbon Alive: the line and its mark; null keeps the phase's. */
  activity: com.example.ui.CarbonActivity? = null,
  onConfigureContact: (() -> Unit)?,
  modifier: Modifier = Modifier,
  onUndo: () -> Unit = {},
  onInfoAction: (com.example.phone.InfoAction) -> Unit = {},
  onClose: () -> Unit = {},
  onTouchCard: () -> Unit = {},
  extras: com.example.ui.PanelExtrasCallbacks = com.example.ui.PanelExtrasCallbacks(),
  /** 1.49.0: the panel is leaving; then the card does not dissolve (the panel's exit is the card's). */
  closing: () -> Boolean = { false },
  /**
   * 1.74.0, Insto Carbon: the phase in mono capitals, and a result, answer or list revealed from the top down (a clip
   * that opens with the house curve) instead of sliding in.
   */
  pill: Boolean = false,
) {
  val colors = MaterialTheme.colorScheme
  val busy = state.mode == FloatingMode.SENDING
  val reducedMotion = rememberReducedMotion()
  val sdk = android.os.Build.VERSION.SDK_INT
  val agent = state.contactName
  // One sampler for the whole status area: the wave keeps its history when the line above it changes.
  val waveClock = rememberWaveClock(
    capturing = state.mode == FloatingMode.LISTENING || state.mode == FloatingMode.RECORDING,
    reduced = rememberReducedMotion(),
    fallback = { state.amplitude },
  )
  val modeLine = when (state.mode) {
    FloatingMode.LISTENING -> stringResource(R.string.overlay_mode_listening)
    FloatingMode.RECORDING -> stringResource(R.string.overlay_mode_recording)
    FloatingMode.TYPING -> stringResource(R.string.overlay_mode_typing)
    FloatingMode.SENDING -> state.status ?: stringResource(R.string.overlay_mode_sending)
    FloatingMode.AUDIO_READY -> stringResource(R.string.overlay_mode_audio_ready)
    FloatingMode.IDLE -> when {
      hasAudioPermission -> stringResource(R.string.overlay_mode_idle)
      else -> stringResource(R.string.overlay_mode_idle_no_mic)
    }
  }
  // With a phase, its name is the line and what the pipeline says (the status) goes below it.
  // A finished action shows its result card instead (also for a failure: «No se pudo» and why).
  // A missing contact keeps the error with its «Configurar contacto» chip.
  val content: StatusContent = state.resultCard?.takeIf { showsResult(state) && onConfigureContact == null }?.let { StatusContent.Result(it) }
    ?: state.error?.let { StatusContent.Error(it) }
    ?: shownAnswer(state)?.let { StatusContent.Answer(it) }
    ?: shownNotes(state)?.let { StatusContent.Notes(it) }
    // «Seguir escuchando» (1.40.0): its own line while the microphone reopened by itself; a touch closes it.
    ?: StatusContent.Info("Te sigo escuchando…", "Decí lo que sigue o tocá para cerrar.", true, AssistPhase.LISTENING)
      .takeIf { state.followUp && state.mode == FloatingMode.LISTENING }
    ?: StatusContent.Info(phase?.let { activity?.line(it, agent) ?: it.label } ?: modeLine,
      // While sending, the line already says where: the status («Enviando a Dot…») is not repeated under it.
      (if (phase != null) state.status else state.status.takeIf { !busy })
        ?.takeUnless { activity == com.example.ui.CarbonActivity.SENDING && com.example.ui.AgentSendStatus.matches(it) },
      state.mode == FloatingMode.RECORDING || state.mode == FloatingMode.LISTENING, phase,
      activity?.takeIf { phase != null })

  // 1.123.1: what does not fit is reached by scrolling; each new content starts from its top.
  val scroll = rememberScrollState()
  val tall = content is StatusContent.Answer || content is StatusContent.Notes
  LaunchedEffect((content as? StatusContent.Answer)?.answer?.spoken, content::class) { scroll.scrollTo(0) }
  AnimatedContent(
    targetState = content,
    // Any touch on the card stops the reading aloud; the touch still reaches the card's buttons.
    modifier = modifier.pointerInput(Unit) {
      awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false)
        onTouchCard()
      }
    }.then(if (tall) Modifier.scrollFade(scroll) else Modifier).verticalScroll(scroll).testTag("overlay_status_scroll"),
    // Like a departures board: the new line comes up from below, the old one leaves upwards.
    // 1.49.0: a result card that leaves with the panel open dissolves in a dither instead ([StatusDissolve]); it stays
    // until its own dissolve ends (finite: [StatusDissolve.OUT_MILLIS]) and what comes in waits until it is halfway.
    // An undo's card builds itself up with the same dither, so it starts at once and draws itself in.
    transitionSpec = {
      val dissolve = com.example.ui.StatusDissolve.dissolvesOut(initialState is StatusContent.Result, closing(), sdk, reducedMotion)
      val assemble = com.example.ui.StatusDissolve.assemblesIn((targetState as? StatusContent.Result)?.card?.isUndo == true,
        initialState is StatusContent.Result, closing(), sdk, reducedMotion)
      val delay = if (dissolve) com.example.ui.StatusDissolve.IN_DELAY_MILLIS else 0
      val card = targetState is StatusContent.Result || targetState is StatusContent.Answer || targetState is StatusContent.Notes
      val enter = if (assemble) EnterTransition.None
        else if (pill && card && !reducedMotion)
          expandVertically(tween(PillMotion.RESIZE, delayMillis = delay, easing = InstoMotion.Emphasized), expandFrom = Alignment.Top) +
            fadeIn(tween(InstoMotion.Short, delayMillis = delay))
        else slideInVertically(tween(InstoMotion.Medium, delayMillis = delay, easing = InstoMotion.Emphasized)) { it / 2 } +
          fadeIn(tween(InstoMotion.Medium, delayMillis = delay))
      val exit = if (dissolve) ExitTransition.KeepUntilTransitionsFinished else
        slideOutVertically(tween(InstoMotion.Short, easing = InstoMotion.Exit)) { -it / 3 } + fadeOut(tween(InstoMotion.Short))
      enter togetherWith exit using PanelSizeTransform(clip = false)
    },
    contentKey = {
      when (it) {
        is StatusContent.Error -> "error:${it.message}"
        is StatusContent.Info -> "info:${it.line}"
        is StatusContent.Result -> "result:${it.card.id}:${it.card.isUndo}"
        is StatusContent.Answer -> "answer:${it.answer.spoken}"
        // By list, not by card (1.42.0): a toggle or an undo updates the same card in place, so the strike can be seen
        // drawing; a new card id each change used to slide the whole card in again.
        is StatusContent.Notes -> "notes:${it.card.listKey ?: "-"}"
      }
    },
    label = "overlay_status",
  ) { shown ->
    when (shown) {
      is StatusContent.Result -> Column(verticalArrangement = Arrangement.spacedBy(6.dp),
        modifier = Modifier.dither(rememberDissolve(this, shown.card.isUndo, sdk, reducedMotion, closing))) {
        val spotifyProblem = com.example.phone.SpotifyProblem.of(shown.card.fixError)
        val retry = onRetry?.takeIf { spotifyProblem == null }
        ResultCard(
          card = shown.card,
          primaryLabel = if (shown.card.verdict == com.example.phone.OutcomeVerdict.NOT_ACHIEVED && retry != null)
            com.example.phone.ResultCardText.RETRY else com.example.phone.ResultCardText.CLOSE,
          onPrimary = { if (shown.card.verdict == com.example.phone.OutcomeVerdict.NOT_ACHIEVED && retry != null) retry() else onClose() },
          onUndo = onUndo,
          onAction = onInfoAction,
          onFix = extras.onFix,
        )
        // «¿La próxima vez lo hago sin IA?» (1.40.0): only on «Hecho» or «Se lo pasé a la app» of that same card.
        state.learnOffer?.takeIf { offer -> offer.cardId == shown.card.id && !shown.card.verifying &&
          (shown.card.verdict == com.example.phone.OutcomeVerdict.VERIFIED || shown.card.verdict == com.example.phone.OutcomeVerdict.NOT_OBSERVABLE)
        }?.let {
          // After the card's own two steps (verdict, buttons), once per card (1.42.0).
          LearnChip(onLearn = extras.onLearn, onNever = extras.onLearnNever,
            modifier = Modifier.cascadeIn(com.example.ui.theme.rememberCascade("learn:${shown.card.id}"), 2, distance = 8.dp))
        }
      }
      is StatusContent.Notes -> com.example.ui.components.NotesCardView(
        card = shown.card,
        onToggle = { item -> extras.onNotesToggle(shown.card, item) },
        onShare = { extras.onNotesShare(shown.card) },
        onUndo = { extras.onNotesUndo(shown.card) },
        onClose = onClose,
      )
      is StatusContent.Answer -> AnswerCard(answer = shown.answer, onClose = onClose, onAction = onInfoAction)
      is StatusContent.Error -> Surface(
        shape = MaterialTheme.shapes.medium, color = colors.errorContainer, contentColor = colors.onErrorContainer,
        modifier = Modifier.fillMaxWidth().shakeOn(shown.message).testTag("overlay_error"),
      ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
          // TalkBack hears the change to «Error» once, politely, with its message.
          Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.clearAndSetSemantics {
              liveRegion = LiveRegionMode.Polite
              contentDescription = AssistPhases.announcement(AssistPhase.ERROR, shown.message)
              text = androidx.compose.ui.text.AnnotatedString(shown.message)
            }) {
            PhaseGlyph(AssistPhase.ERROR, Modifier.padding(top = 1.dp), size = 20.dp)
            Text(shown.message, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold,
              modifier = Modifier.weight(1f))
          }
          // Errores con arreglo a un toque (1.44.0): one button with the fix, in the panel's own button style.
          val fix = com.example.ui.PanelErrors.fixFor(shown.message)
            ?.takeIf { !(it == com.example.ui.PanelFix.Retry && onRetry != null) && onConfigureContact == null }
          if (fix != null) {
            LaunchedEffect(shown.message) { extras.onFixShown(shown.message) }
            OutlinedButton(onClick = { extras.onFix(fix) }, shape = MaterialTheme.shapes.small,
              modifier = Modifier.heightIn(min = 48.dp).testTag("overlay_error_fix")) {
              Text(com.example.ui.PanelErrors.label(fix, canWait = extras.fixCanWait()))
            }
          }
          if (onRetry != null || onConfigureContact != null) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
              onRetry?.let {
                AssistChip(onClick = it, label = { Text(stringResource(R.string.overlay_retry)) },
                  leadingIcon = { Icon(Icons.Filled.Replay, null, Modifier.size(AssistChipDefaults.IconSize)) },
                  modifier = Modifier.testTag("overlay_error_retry"))
              }
              onConfigureContact?.let {
                AssistChip(onClick = it, label = { Text(stringResource(R.string.overlay_configure_agent)) })
              }
            }
          }
        }
      }
      is StatusContent.Info -> Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Announced once per phase (the content key is the line): the detail below is read on focus, not repeated.
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp),
          modifier = Modifier.clearAndSetSemantics {
            liveRegion = LiveRegionMode.Polite
            contentDescription = shown.activity?.announcement(shown.phase, agent, shown.detail)
              ?: shown.phase?.let { AssistPhases.announcement(it, shown.detail) } ?: shown.line
            text = androidx.compose.ui.text.AnnotatedString(shown.line)
            // The destination tag's long press, for TalkBack (the row's semantics replace its children's).
            state.destinationLabel?.let {
              stateDescription = "Destino: ${it.lowercase()}"
              customActions = listOf(
                androidx.compose.ui.semantics.CustomAccessibilityAction(destinationDetailsLabel(it)) { extras.onExplainRoute(); true },
                androidx.compose.ui.semantics.CustomAccessibilityAction("Corregir interpretación") {
                  extras.onCorrectInterpretation(); true
                },
              )
            }
          }.testTag("overlay_phase")) {
          val mark = shown.activity
          if (mark != null) com.example.ui.components.CarbonGlyph(mark, phase = shown.phase)
          else shown.phase?.let { PhaseGlyph(it) }
          // 1.84.0: where the request is resolved, as a quiet tag; a long press explains it (never a success mark).
          state.destinationLabel?.let { label -> DestinationTag(label, extras.onExplainRoute, extras.onCorrectInterpretation) }
          // The pill: an instrument's readout, mono capitals in the secondary ink (TalkBack keeps the plain words).
          if (pill) Text(shown.line.uppercase(), color = colors.onSurfaceVariant, style = PillType.status(), maxLines = 2)
          else Text(shown.line, color = colors.onSurface, style = MaterialTheme.typography.titleSmall)
        }
        shown.detail?.let {
          // 1.113.0: a long message to confirm is read whole, scrolling here, with its buttons still on screen.
          Text(it, color = colors.onSurface, style = MaterialTheme.typography.bodyMedium,
            modifier = if (it.length > LONG_DETAIL) Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())
              .testTag("overlay_long_detail") else Modifier)
        }
        if (shown.wave) Waveform(state, waveClock)
      }
    }
  }
}

private const val LONG_DETAIL = 400

private fun destinationDetailsLabel(label: String) =
  if (label == com.example.ui.DestinationStatus.CHATGPT) "Ver última consulta" else "Por qué fue ahí"

/**
 * The destination of the request in progress (1.84.0): «LOCAL», «CHATGPT» or the agent's name, in the pill's mono
 * capitals and secondary ink, inside a hairline outline of the system's small shape. Read by TalkBack as «Destino: …»;
 * a long press opens a small context menu (1.85.0): «Por qué fue ahí» and «Corregir interpretación», which opens the
 * learning editor with that request (docs/APRENDIZAJE.md). TalkBack reaches both as the status row's actions.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun DestinationTag(label: String, onExplain: () -> Unit, onCorrect: () -> Unit) {
  val colors = MaterialTheme.colorScheme
  var menu by remember { mutableStateOf(false) }
  Box {
    Text(label, color = colors.onSurfaceVariant, style = PillType.status(), maxLines = 1,
      modifier = Modifier
        .border(androidx.compose.foundation.BorderStroke(1.dp, colors.outlineVariant), MaterialTheme.shapes.small)
        .combinedClickable(onClick = {}, onLongClick = { menu = true }, onLongClickLabel = "Opciones del destino")
        .padding(horizontal = 6.dp, vertical = 2.dp)
        .semantics { contentDescription = "Destino: ${label.lowercase()}" }
        .testTag("overlay_destination_tag"))
    com.example.ui.theme.DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
      com.example.ui.theme.DropdownMenuItem(text = { Text(destinationDetailsLabel(label)) }, onClick = { menu = false; onExplain() },
        modifier = Modifier.testTag("overlay_destination_why"))
      com.example.ui.theme.DropdownMenuItem(text = { Text("Corregir interpretación") }, onClick = { menu = false; onCorrect() },
        modifier = Modifier.testTag("overlay_destination_correct"))
    }
  }
}

/**
 * The dither of a result card in the status area (1.49.0): its dissolve on the way out, read from its own
 * [AnimatedVisibilityScope.transition] ([StatusDissolve.OUT_MILLIS], Exit) and, for an undo's card that comes in, its
 * build-up ([StatusDissolve.IN_MILLIS], Emphasized, after [StatusDissolve.IN_DELAY_MILLIS]). Null when it never
 * dissolves (before Android 13, reduced motion): today's transition.
 */
@Composable
private fun rememberDissolve(
  scope: androidx.compose.animation.AnimatedVisibilityScope,
  undo: Boolean,
  sdk: Int,
  reduced: Boolean,
  closing: () -> Boolean,
): androidx.compose.runtime.State<Float>? {
  if (sdk < com.example.ui.StatusDissolve.MIN_SDK || reduced) return null
  val transition = scope.transition
  // Entering (not the area's first content) as an undo's card: built up with the dither.
  val assemble = remember {
    undo && transition.currentState == androidx.compose.animation.EnterExitState.PreEnter &&
      com.example.ui.StatusDissolve.assemblesIn(true, true, closing(), sdk, reduced)
  }
  return transition.animateFloat(
    transitionSpec = {
      if (targetState == androidx.compose.animation.EnterExitState.PostExit)
        tween(com.example.ui.StatusDissolve.OUT_MILLIS, easing = InstoMotion.Exit)
      else tween(com.example.ui.StatusDissolve.IN_MILLIS, delayMillis = com.example.ui.StatusDissolve.IN_DELAY_MILLIS,
        easing = InstoMotion.Emphasized)
    },
    label = "result_dither",
  ) { state ->
    when (state) {
      androidx.compose.animation.EnterExitState.PreEnter -> if (assemble) 1f else 0f
      androidx.compose.animation.EnterExitState.Visible -> 0f
      // Closing: the panel's exit carries the card, which stays whole.
      androidx.compose.animation.EnterExitState.PostExit -> if (closing()) 0f else 1f
    }
  }
}

/** The live microphone level ([com.example.ui.MainViewModel.floatingAmplitude]); null falls back to the state's. */
val LocalFloatingLevel = androidx.compose.runtime.staticCompositionLocalOf<androidx.compose.runtime.State<Float>?> { null }

/** The panel's wave clock: [com.example.ui.components.rememberVoiceWaveClock] on the live microphone level. */
@Composable
private fun rememberWaveClock(capturing: Boolean, reduced: Boolean, fallback: () -> Float): com.example.ui.components.VoiceWaveClock? {
  val level = LocalFloatingLevel.current
  return com.example.ui.components.rememberVoiceWaveClock(capturing, reduced) { level?.value ?: fallback() }
}

@Composable
private fun Waveform(state: FloatingAssistantState, clock: com.example.ui.components.VoiceWaveClock?) {
  val level = LocalFloatingLevel.current
  val accent = if (state.mode == FloatingMode.RECORDING) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary
  Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    if (state.mode == FloatingMode.RECORDING) RecordingMark(accent)
    com.example.ui.components.VoiceWave(clock, { level?.value ?: state.amplitude }, accent, Modifier.weight(1f).height(26.dp))
    // The digits roll as they change (1.40.1); one node for TalkBack, never a live region.
    RollingDigits(if (state.mode == FloatingMode.RECORDING) "%d:%02d".format(state.elapsedMs / 60000, state.elapsedMs / 1000 % 60)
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
  reducedMotion: Boolean,
  onAttach: () -> Unit,
  onScreenshot: () -> Unit,
  onMicrophone: () -> Unit,
  onSend: () -> Unit,
  modifier: Modifier = Modifier,
  onCancelBusy: () -> Unit = {},
  onDiscardAudio: () -> Unit = {},
  /** A dictation holds the microphone: the circle (or the pencil) ends it and the other ways to capture wait. */
  dictating: Boolean = false,
  /** 1.108.0: it is still listening, so it can be ended; false while the last words are transcribed. */
  canFinishDictation: Boolean = false,
  onDictation: () -> Unit = {},
  /** 1.49.0: the microphone, wherever it is, is where the voice light rises from. */
  micAnchor: com.example.ui.theme.VoiceLightAnchor? = null,
  /**
   * 1.74.0: the pill's layout: [suggestions] above, the small tools on the left, the kinetic microphone on the right.
   * 1.77.0: Inicio's too (the flat white button is gone).
   */
  suggestions: (@Composable () -> Unit)? = null,
  /** Insto Carbon (1.74.0): who leads ([PillFocus]) sizes the circle and steps the tools back under a result. */
  pillFocus: PillFocus = PillFocus.VOICE,
  /** 1.77.0, Inicio: the circle at most [PillMetrics.CIRCLE_DOCKED] dp, so the docked composer stays low. */
  compactCircle: Boolean = false,
  micMotion: MicMotion = MicMotion.REST,
  /** 1.78.0, Carbon Alive: what the microphone's edge draws. */
  micActivity: com.example.ui.CarbonActivity? = null,
  /** The voice light's smoothed level, read only while drawing. */
  micLevel: androidx.compose.runtime.State<Float>? = null,
  successKey: Any? = null,
  errorKey: Any? = null,
  /** 1.82.0 (Carbon Main): Insto Main's state line, in the room between the tools and the circle. */
  status: (@Composable () -> Unit)? = null,
  /** 1.85.0: the quick destination selector's choice; null hides it (no callback wired). */
  onChooseDestination: ((com.example.phone.ChosenDestination) -> Unit)? = null,
) {
  val micEnabled = !busy && !recording && !listening && state.attachment == null && !dictating
  // The microphone becomes «Enviar» once there is written text.
  val showMic = state.text.isBlank() || state.screenshotSelected
  val role = primaryRole(state, canSend, dictating)
  val tools by animateFloatAsState(if (pillFocus == PillFocus.RESULT) 0.55f else 1f,
    tween(PillMotion.RESIZE), label = "pill_tools")
  Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
    // The editorial suggestions over the small tools, beside the circle: the row is never taller than they are.
    Column(Modifier.weight(1f)) {
      suggestions?.invoke()
      Row(Modifier.graphicsLayer { alpha = tools }, verticalAlignment = Alignment.CenterVertically) {
        if (!state.screenshotSelected) {
          IconButton(onClick = onAttach, enabled = !busy && !dictating, modifier = Modifier.size(48.dp).testTag("overlay_attach_button")) {
            Icon(Icons.Filled.Add, stringResource(R.string.overlay_attach), tint = MaterialTheme.colorScheme.onSurface)
          }
        }
        IconToggleButton(
          checked = state.screenshotSelected,
          onCheckedChange = { onScreenshot() },
          enabled = state.screenshotSelected || state.canSelectScreenshot,
          modifier = Modifier.size(48.dp).testTag("overlay_screenshot"),
        ) {
          Icon(Icons.Filled.CropSquare, stringResource(when {
            state.screenshotSelected -> R.string.screenshot_remove
            state.screenshotAvailable -> R.string.screenshot_add
            else -> R.string.screenshot_unavailable
          }), tint = when {
            state.screenshotSelected -> MaterialTheme.colorScheme.primary
            state.screenshotAvailable -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
          })
        }
        // Dictado: the pencil transcribes everything said until it is touched again.
        if (!state.screenshotSelected) {
          IconToggleButton(
            checked = dictating,
            onCheckedChange = { onDictation() },
            // Also while listening or recording: the pencil stops that capture and goes straight to dictation.
            enabled = dictating || (!busy && state.attachment == null),
            modifier = Modifier.size(48.dp).testTag("overlay_dictation"),
          ) {
            Icon(Icons.Filled.Edit, stringResource(if (dictating) R.string.dictation_stop else R.string.dictation_start),
              tint = if (dictating) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
          }
        }
        // 1.85.0: where the next request goes. Not for a screenshot (it goes to ChatGPT) nor while dictating.
        if (onChooseDestination != null && !state.screenshotSelected && !dictating) {
          DestinationSelector(state.chosenDestination, state.contactName,
            enabled = state.mode != FloatingMode.SENDING, onChoose = onChooseDestination)
        }
        if (status != null) Box(Modifier.weight(1f).padding(horizontal = 8.dp)) { status() }
        else Spacer(Modifier.weight(1f))
        if (state.mode == FloatingMode.SENDING) {
          TextButton(onClick = onCancelBusy, modifier = Modifier.height(48.dp).testTag("overlay_cancel_busy")) {
            Text(stringResource(R.string.overlay_cancel_busy), color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
        if (state.mode == FloatingMode.AUDIO_READY) {
          TextButton(onClick = onDiscardAudio, modifier = Modifier.height(48.dp).testTag("overlay_discard_audio")) {
            Text(stringResource(R.string.overlay_discard_audio), color = MaterialTheme.colorScheme.onSurfaceVariant)
          }
        }
        // 1.74.0: while capturing, the circle is the microphone (its ring or wave), so no small one beside it.
        if (showMic && role != PrimaryRole.TALK && role != PrimaryRole.DONE && role != PrimaryRole.FINISH_DICTATION) {
          IconButton(onClick = onMicrophone, enabled = micEnabled,
            modifier = Modifier.size(48.dp).voiceLightOrigin(micAnchor).testTag("overlay_microphone")) {
            Icon(Icons.Filled.Mic, stringResource(R.string.overlay_microphone))
          }
        }
      }
    }
    val (label, icon) = primaryButton(role)
    val talk = role == PrimaryRole.TALK
    val finish = role == PrimaryRole.FINISH_DICTATION
    KineticMic(
      label = label, icon = icon,
      enabled = when {
        finish -> canFinishDictation
        talk -> micEnabled
        else -> canSend && !busy
      },
      motion = micMotion, level = micLevel,
      diameter = (if (compactCircle) minOf(pillFocus.circle, PillMetrics.CIRCLE_DOCKED) else pillFocus.circle).dp,
      reducedMotion = reducedMotion,
      tag = when {
        finish -> "overlay_dictation_finish"
        talk -> "overlay_microphone"
        else -> "overlay_send_button"
      },
      onClick = when {
        finish -> onDictation
        talk -> onMicrophone
        else -> onSend
      },
      // The light rises from the circle while it is the microphone: to talk, or «Listo» while capturing.
      modifier = if (talk || finish || role == PrimaryRole.DONE) Modifier.voiceLightOrigin(micAnchor) else Modifier,
      successKey = successKey, errorKey = errorKey,
      activity = micActivity,
    )
  }
}

/**
 * 1.110.0: the dictation's controls in Insto Main, two circles of one family. The kinetic one in the middle, at its full
 * size, ends it; its satellite, graphite with a line of light for an edge, discards it. On opening, the circle travels
 * from the composer's corner to the middle and the satellite comes out from behind it (in place with reduced motion).
 */
@Composable
private fun DictationControls(
  canFinish: Boolean,
  motion: MicMotion,
  activity: com.example.ui.CarbonActivity,
  level: androidx.compose.runtime.State<Float>?,
  reducedMotion: Boolean,
  micAnchor: com.example.ui.theme.VoiceLightAnchor?,
  onFinish: () -> Unit,
  onCancel: () -> Unit,
) {
  val open = remember { Animatable(if (reducedMotion) 1f else 0f) }
  LaunchedEffect(reducedMotion) {
    if (reducedMotion) open.snapTo(1f) else open.animateTo(1f, tween(InstoMotion.Long, easing = InstoMotion.Emphasized))
  }
  // The room above and below holds the circle's edge, which is drawn outside it.
  androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 16.dp),
    contentAlignment = Alignment.Center) {
    val corner = (maxWidth - PillMetrics.CIRCLE.dp) / 2
    val apart = (PillMetrics.CIRCLE + PillMetrics.CIRCLE_SMALL).dp / 2 + 28.dp
    CarbonSatellite(stringResource(R.string.dictation_cancel), Icons.Filled.Close, onCancel, "overlay_dictation_discard",
      reducedMotion, Modifier.offset(x = -apart).graphicsLayer {
        translationX = (corner + apart).toPx() * (1f - open.value)
        alpha = open.value
      })
    KineticMic(
      label = stringResource(R.string.dictation_finish), icon = Icons.Filled.Check, enabled = canFinish,
      motion = motion, level = level, diameter = PillMetrics.CIRCLE.dp, reducedMotion = reducedMotion,
      tag = "overlay_dictation_finish", onClick = onFinish, activity = activity,
      modifier = Modifier.graphicsLayer { translationX = corner.toPx() * (1f - open.value) }.voiceLightOrigin(micAnchor),
    )
  }
}

/** What the panel's white button does right now. [TALK] is the microphone, when there is nothing to send yet. */
internal enum class PrimaryRole { TALK, DONE, FINISH_DICTATION, RETRY, SEND_SCREENSHOT, SEND }

/**
 * The primary button's job. The microphone takes it only with nothing to send, nothing being captured or worked on,
 * and no capture selected. 1.108.0: a dictation in progress ([dictating]) always has it, to end it.
 */
internal fun primaryRole(state: FloatingAssistantState, canSend: Boolean, dictating: Boolean = false): PrimaryRole {
  val capturing = state.mode == FloatingMode.RECORDING || state.mode == FloatingMode.LISTENING
  return when {
    dictating -> PrimaryRole.FINISH_DICTATION
    capturing -> PrimaryRole.DONE
    state.mode == FloatingMode.AUDIO_READY -> PrimaryRole.RETRY
    state.screenshotSelected -> PrimaryRole.SEND_SCREENSHOT
    !canSend && state.mode != FloatingMode.SENDING && state.text.isBlank() -> PrimaryRole.TALK
    else -> PrimaryRole.SEND
  }
}

@Composable
private fun primaryButton(role: PrimaryRole): Pair<String, ImageVector> = when (role) {
  PrimaryRole.TALK -> stringResource(R.string.overlay_button_talk) to Icons.Filled.Mic
  PrimaryRole.DONE -> stringResource(R.string.overlay_button_done) to Icons.Filled.Check
  PrimaryRole.FINISH_DICTATION -> stringResource(R.string.dictation_finish) to Icons.Filled.Check
  PrimaryRole.RETRY -> stringResource(R.string.overlay_button_retry) to Icons.Filled.Replay
  PrimaryRole.SEND_SCREENSHOT -> stringResource(R.string.screenshot_send) to Icons.AutoMirrored.Filled.Send
  PrimaryRole.SEND -> stringResource(R.string.overlay_button_send) to Icons.AutoMirrored.Filled.Send
}

/** The chip under a result the model resolved (1.40.0). A long press: «No preguntar por esto». */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun LearnChip(onLearn: () -> Unit, onNever: () -> Unit, modifier: Modifier = Modifier) {
  val colors = MaterialTheme.colorScheme
  Surface(
    shape = MaterialTheme.shapes.small, color = colors.surface, contentColor = colors.onSurface,
    border = BorderStroke(1.dp, colors.outlineVariant),
    modifier = modifier.heightIn(min = 40.dp).testTag("overlay_learn_chip"),
  ) {
    Box(
      Modifier.combinedClickable(
        role = androidx.compose.ui.semantics.Role.Button,
        onClickLabel = "Guardar la frase",
        onLongClickLabel = "No preguntar por esto",
        onClick = onLearn,
        onLongClick = onNever,
      ).padding(horizontal = 12.dp, vertical = 10.dp),
      contentAlignment = Alignment.CenterStart,
    ) {
      Text("¿La próxima vez lo hago sin IA?", style = MaterialTheme.typography.labelLarge)
    }
  }
}

/**
 * What Gemini Transcribe Live 1 hears while the person speaks: final segments in the usual colour, the provisional
 * rest (which may still change) in grey italics. It never looks like the phrase heard, and nothing is done with it.
 */
@Composable
private fun LiveTranscriptLine(partial: com.example.speech.LivePartial, pill: Boolean = false, reducedMotion: Boolean = false) {
  val colors = MaterialTheme.colorScheme
  // 1.74.0, the pill: the words take the question's place, larger; final ones in Paper, the provisional rest in Ash,
  // upright (an italic Plus Jakarta Sans would be synthesized): white and grey alone tell them apart.
  val text = androidx.compose.ui.text.buildAnnotatedString {
    if (partial.committed.isNotBlank()) {
      pushStyle(androidx.compose.ui.text.SpanStyle(color = if (pill) com.example.ui.theme.Paper else colors.onSurface))
      append(partial.committed)
      pop()
    }
    if (partial.interim.isNotBlank()) {
      if (partial.committed.isNotBlank()) append(" ")
      pushStyle(if (pill) androidx.compose.ui.text.SpanStyle(color = com.example.ui.theme.Ash)
        else androidx.compose.ui.text.SpanStyle(color = colors.onSurfaceVariant,
          fontStyle = androidx.compose.ui.text.font.FontStyle.Italic))
      append(partial.interim)
      pop()
    }
  }
  Text(text, style = if (pill) MaterialTheme.typography.titleLarge.copy(fontWeight = FontWeight.Normal)
      else MaterialTheme.typography.bodyMedium, maxLines = 4, overflow = TextOverflow.Ellipsis,
    modifier = (if (pill && !reducedMotion) Modifier.revealIn(0, distance = 6.dp, durationMillis = PillMotion.RESIZE) else Modifier)
      .semantics { liveRegion = LiveRegionMode.Polite }
      .testTag(if (partial.provisional) "overlay_live_transcript_provisional" else "overlay_live_transcript"))
}
