package com.example.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.speech.GroqSettingsActivity
import com.example.ui.screens.AssistOverlayScreen
import com.example.ui.screens.PanelLayout
import com.example.ui.screens.PanelMotion

/**
 * What differs between the two places the assistant is drawn (1.63.0): the pill ([com.example.assist.AssistActivity])
 * and Inicio ([com.example.MainActivity]). Everything else of [AssistSurface] is the same code for both.
 */
@Stable
class AssistSurfaceHost(
  /**
   * A request was handed to another app or finished there (a send, an app opened, a confirmed action). The pill
   * finishes, as it always did; Inicio stays where it is.
   */
  val onDispatched: () -> Unit,
  /** The same for a listening started here: the pill's [com.example.assist.AssistActivity] closes its window. */
  val onListeningDispatched: () -> Unit,
  /** The person's close (the X, a tap outside, the result card's close). */
  val onDismiss: () -> Unit,
  /** «Abrí los ajustes del clima» ([FloatingAssistantState.openSettings]): already acknowledged when called. */
  val openSettingsTarget: (String) -> Unit,
  /** The pill header's gear. */
  val onGear: () -> Unit,
  /** «¿Qué podés hacer?» ([FloatingAssistantState.openCatalog]); «» all of it. */
  val openCatalog: (String) -> Unit,
  /** No contact configured for the request. */
  val onConfigureContact: () -> Unit,
)

/**
 * The assistant's surface (1.63.0), extracted from the pill's activity without changing what it does: its permission
 * requests, the effects that follow the session's state, and [AssistOverlayScreen] with every callback wired to the
 * one [MainViewModel] of the process ([AssistantSession]). The pill draws it as the floating panel; Inicio draws it
 * stretched to the whole screen ([PanelLayout.FULL]) with its own sections above.
 */
@Composable
fun AssistSurface(
  viewModel: MainViewModel,
  state: FloatingAssistantState,
  host: AssistSurfaceHost,
  hasMic: MutableState<Boolean>,
  autoSendEnabled: Boolean,
  autoFocusText: Boolean,
  simpleMode: Boolean,
  motion: PanelMotion?,
  layout: PanelLayout = PanelLayout.PILL,
  onExpand: (() -> Unit)? = null,
  fullHeader: (@Composable () -> Unit)? = null,
  fullContent: (@Composable ColumnScope.() -> Unit)? = null,
) {
  val context = LocalContext.current
  val activity = context as? ComponentActivity
  val learnedPhrases by remember {
    com.example.data.LearnedPhraseStore(context).uiSettings
  }.collectAsStateWithLifecycle(initialValue = null)
  val phraseSuggestions = remember(learnedPhrases) {
    learnedPhrases?.takeIf { it.enabled }?.entries.orEmpty().sortedByDescending { it.uses }
      .take(3).map { it.display ?: it.phrase }
  }
  var startAfterPermission by remember { mutableStateOf(false) }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    hasMic.value = granted
    val now = viewModel.floatingAssistant.value
    if (granted && startAfterPermission && (now.screenshotSelected || now.mode != FloatingMode.TYPING)) {
      viewModel.startFloatingListening(host.onListeningDispatched)
    }
    startAfterPermission = false
  }
  val groqSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if (result.resultCode == Activity.RESULT_OK && viewModel.floatingAssistant.value.needsGroqKey) {
      viewModel.sendFloatingAudio(host.onDispatched)
    }
  }
  val cameraPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    viewModel.onFloatingCameraPermission(granted)
  }
  LaunchedEffect(state.openSettings) {
    val target = state.openSettings ?: return@LaunchedEffect
    viewModel.settingsOpened()
    host.openSettingsTarget(target)
  }
  // «¿Qué podés hacer?» (1.44.0): the catalog, opened once.
  LaunchedEffect(state.openCatalog) {
    val category = state.openCatalog ?: return@LaunchedEffect
    viewModel.catalogOpened()
    host.openCatalog(category)
  }
  // Ejemplos con tus datos (1.44.0): read again when the learned chips change; off the main thread.
  LaunchedEffect(learnedPhrases) {
    val all = learnedPhrases?.takeIf { it.enabled }?.entries.orEmpty().sortedByDescending { it.uses }.map { it.display ?: it.phrase }
    viewModel.refreshExamples(all.drop(3), phraseSuggestions)
  }
  // A finished action may have ended a timer or a mode: the strip reads its sources again.
  LaunchedEffect(state.resultCard?.id) { if (state.resultCard != null) viewModel.refreshNowStrip() }
  var pendingFixPermission by remember { mutableStateOf<String?>(null) }
  val fixPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    val asked = pendingFixPermission
    pendingFixPermission = null
    if (!granted && asked != null && activity?.shouldShowRequestPermissionRationale(asked) != true) {
      // Denied for good: Android's page for Insto; coming back checks it again.
      viewModel.pauseFloatingAssistant()
      PhoneReadiness.appDetails(context)
    } else viewModel.checkFix { PhoneReadiness.met(context, it) }
  }
  LaunchedEffect(state.needsCamera) {
    if (state.needsCamera) cameraPermission.launch(Manifest.permission.CAMERA)
  }
  val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    viewModel.onFloatingNotificationsPermission(granted)
  }
  LaunchedEffect(state.needsNotifications) {
    if (state.needsNotifications) notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
  }
  val contactsPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    viewModel.onFloatingContactsPermission(granted)
  }
  LaunchedEffect(state.needsContacts) {
    if (state.needsContacts) contactsPermission.launch(Manifest.permission.READ_CONTACTS)
  }
  val calendarPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
    viewModel.onFloatingCalendarPermission(it)
  }
  LaunchedEffect(state.needsCalendarRead) {
    if (state.needsCalendarRead) calendarPermission.launch(Manifest.permission.READ_CALENDAR)
  }
  val weatherPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
    viewModel.onFloatingWeatherPermission()
  }
  LaunchedEffect(state.needsWeatherLocation) {
    if (state.needsWeatherLocation) weatherPermission.launch(arrayOf(
      Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION,
    ))
  }
  // «Desbloquear y seguir»: the same rule on both surfaces.
  LaunchedEffect(state.unlockRequest) {
    val operation = state.unlockRequest ?: return@LaunchedEffect
    if (activity != null) requestUnlock(activity, viewModel, operation)
  }
  val attachmentPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
    if (uri != null) viewModel.selectFloatingAttachment(uri)
  }
  val level = viewModel.floatingAmplitude.collectAsStateWithLifecycle()
  val dispatched = host.onDispatched
  androidx.compose.runtime.CompositionLocalProvider(com.example.ui.screens.LocalFloatingLevel provides level) {
    AssistOverlayScreen(
      state = state,
      extras = PanelExtrasCallbacks(
        onNotesToggle = viewModel::toggleNote, onNotesShare = viewModel::shareNotes, onNotesUndo = viewModel::undoNotes,
        onLearn = viewModel::learnFromAi, onLearnNever = viewModel::neverLearnFromAi,
        onRechooseContact = viewModel::rechooseContact, onStopFollowUp = viewModel::stopAnswerSpeech,
        onEditHeard = { viewModel.editHeardPhrase(it) }, onRememberWord = viewModel::rememberWord,
        now = com.example.ui.components.NowStripActions(onToggle = viewModel::toggleNowStrip,
          onAct = { item -> viewModel.runNowItem(item, dispatched) }, onDiscard = viewModel::discardNowItem),
        onFix = { fix ->
          if (viewModel.applyFix(fix, dispatched)) {
            if (fix is PanelFix.Permission) {
              pendingFixPermission = fix.permission
              fixPermission.launch(fix.permission)
            } else {
              viewModel.pauseFloatingAssistant()
              PhoneReadiness.open(context, fix)
            }
          }
        },
        fixCanWait = viewModel::fixCanWait, onFixShown = viewModel::fixShown,
        onOpenCatalog = { host.openCatalog("") },
        onContextChip = viewModel::tapContextChip, onContextKeep = viewModel::keepContextChip,
        onContextDiscard = viewModel::discardContextChip, onContextCorrect = viewModel::correctContextChip,
        routine = com.example.ui.components.RoutineDraftActions(onRename = viewModel::renameRoutineDraft,
          onToggle = viewModel::toggleRoutineDraftStep, onSave = viewModel::saveRoutineDraft, onCancel = viewModel::cancelRoutineDraft)),
      hasAudioPermission = hasMic.value,
      autoSendEnabled = autoSendEnabled,
      autoFocusText = autoFocusText,
      consumeTextFocusRequest = viewModel::consumeTextFocusRequest,
      onTextFocus = {
        startAfterPermission = false
        viewModel.enterFloatingTextMode()
      },
      onTextChange = viewModel::updateFloatingText,
      onMicrophone = {
        hasMic.value = hasMicrophonePermission(context)
        if (hasMic.value) viewModel.startFloatingListening(host.onListeningDispatched)
        else {
          startAfterPermission = true
          permission.launch(Manifest.permission.RECORD_AUDIO)
        }
      },
      onAttach = {
        startAfterPermission = false
        viewModel.enterFloatingTextMode()
        attachmentPicker.launch(arrayOf("*/*"))
      },
      onRemoveAttachment = viewModel::removeFloatingAttachment,
      onRemoveContext = { viewModel.setFloatingContext(null) },
      onScreenshot = viewModel::toggleScreenshot,
      onSend = {
        if (state.screenshotSelected && state.mode == FloatingMode.TYPING || state.attachment != null) {
          viewModel.sendFloatingAttachment(dispatched)
        } else if (state.mode == FloatingMode.TYPING) viewModel.sendFloatingText(dispatched)
        else viewModel.sendFloatingAudio(dispatched)
      },
      onConfigureGroq = {
        viewModel.pauseFloatingAssistant()
        groqSetup.launch(
          Intent(context, GroqSettingsActivity::class.java)
            .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.PROVIDER_GROQ),
        )
      },
      onOpenSettings = host.onGear,
      onConfigureContact = host.onConfigureContact,
      onConfirm = { accepted -> viewModel.confirmFloatingAction(accepted, dispatched) },
      onChooseApp = viewModel::chooseFloatingApp,
      onChooseRepeat = viewModel::chooseRepeatOption,
      onCancelUnlock = viewModel::cancelUnlock,
      onChooseContact = viewModel::chooseFloatingContact,
      onContinueWorkflow = viewModel::continueFloatingWorkflow,
      onRetryWorkflow = viewModel::retryFloatingWorkflow,
      onCancelWorkflow = viewModel::cancelFloatingWorkflow,
      onInstinct = { viewModel.openFloatingInstinct(dispatched) },
      onManualSend = { viewModel.openFloatingInstinctManually(dispatched) },
      onInstinctChoice = { choice -> viewModel.chooseInstinctSend(choice, dispatched) },
      onInstinctLocalAction = viewModel::runInstinctLocalAction,
      onOpenRecent = viewModel::openRecentActions,
      recentCallbacks = rememberRecentCallbacks(viewModel),
      onDismissOverlay = host.onDismiss,
      simpleMode = simpleMode,
      learnedPhrases = phraseSuggestions,
      onUndo = viewModel::undoFloatingResult,
      onInfoAction = viewModel::runInfoAction,
      onTouchCard = viewModel::stopAnswerSpeech,
      onHabit = viewModel::chooseHabit,
      onMuteHabit = viewModel::muteHabit,
      onSnoozeHabit = viewModel::snoozeHabit,
      onRunPending = { id -> viewModel.runPendingRequest(id, dispatched) },
      onDiscardPending = viewModel::discardPendingRequest,
      motion = motion,
      layout = layout,
      onExpand = onExpand,
      fullHeader = fullHeader,
      fullContent = fullContent,
    )
  }
}

/** The history's buttons, the same on both surfaces. */
@Composable
fun rememberRecentCallbacks(viewModel: MainViewModel): com.example.ui.components.RecentActionsCallbacks = remember(viewModel) {
  com.example.ui.components.RecentActionsCallbacks(onClose = viewModel::closeRecentActions,
    onRepeat = viewModel::repeatRecentAction, onCheck = viewModel::checkRecentAction,
    onEdit = viewModel::editRecentAction, onPin = viewModel::pinRecentAction,
    onRunQuick = viewModel::runQuickAction, onUnpinQuick = viewModel::unpinQuickAction,
    onDelete = viewModel::deleteRecentActions, onClear = viewModel::clearRecentActions)
}

internal fun hasMicrophonePermission(context: android.content.Context) =
  androidx.core.content.ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
    android.content.pm.PackageManager.PERMISSION_GRANTED

/**
 * «Desbloquear y seguir»: asks the system to dismiss the lock screen over [activity] for the request the view model
 * holds; its answer resumes it or leaves it as it was. Asked once per attempt. Inicio is never shown over the lock
 * screen, so there it answers at once, by the same rule.
 */
fun requestUnlock(activity: Activity, viewModel: MainViewModel, operation: Long) {
  if (!viewModel.claimUnlockRequest(operation)) return
  val keyguard = activity.getSystemService(android.app.KeyguardManager::class.java)
  if (keyguard == null || !keyguard.isKeyguardLocked) { viewModel.onUnlockResult(operation, true); return }
  keyguard.requestDismissKeyguard(activity, object : android.app.KeyguardManager.KeyguardDismissCallback() {
    override fun onDismissSucceeded() = viewModel.onUnlockResult(operation, true)
    override fun onDismissCancelled() = viewModel.onUnlockResult(operation, false)
    override fun onDismissError() = viewModel.onUnlockResult(operation, false)
  })
}
