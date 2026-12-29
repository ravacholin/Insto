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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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
  /**
   * 1.86.0, the pill only: its pencil opens Insto Main's transcriber ([DictationHandoff]) instead of dictating in the
   * panel. Null in Insto Main, whose pencil dictates on its own page.
   */
  val openDictation: (() -> Unit)? = null,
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
  ownerId: String,
  hasMic: MutableState<Boolean>,
  autoSendEnabled: Boolean,
  autoFocusText: Boolean,
  motion: PanelMotion?,
  layout: PanelLayout = PanelLayout.PILL,
  onExpand: (() -> Unit)? = null,
  fullHeader: (@Composable () -> Unit)? = null,
  fullContent: (@Composable ColumnScope.() -> Unit)? = null,
  /** 1.82.0: Insto Main's sections track, docked on the composer's slab ([AssistOverlayScreen]'s `fullDock`). */
  fullDock: (@Composable () -> Unit)? = null,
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
  var microphoneToken by rememberSaveable { mutableStateOf<String?>(null) }
  fun consumeMicrophoneRequest(): Boolean {
    val token = microphoneToken ?: return false
    microphoneToken = null
    return viewModel.consumeMicrophonePermission(ownerId, token)
  }
  val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    hasMic.value = granted
    val start = consumeMicrophoneRequest()
    val now = viewModel.floatingAssistant.value
    if (granted && start && (now.screenshotSelected || now.mode != FloatingMode.TYPING)) {
      viewModel.startFloatingListening(host.onListeningDispatched)
    }
  }
  // Dictado: with the microphone allowed, the pencil's touch goes on where it was asked (only if nothing is dictated
  // meanwhile); denied, the page says so and nothing records.
  val dictationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    hasMic.value = granted
    viewModel.dictationPermissionResult(granted)
  }
  val dictation by viewModel.dictation.collectAsStateWithLifecycle()
  // 1.86.0: Insto Main consumes the pill's order once it is resumed (opened, or brought to the front): it shows the
  // dictation going on, or starts one, asking for the microphone at most once. Never in the pill.
  if (layout == PanelLayout.FULL) {
    val handoff by viewModel.dictationHandoff.collectAsStateWithLifecycle()
    val handoffLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(handoffLifecycle, handoff) {
      if (handoff == null) return@LaunchedEffect
      handoffLifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
        hasMic.value = hasMicrophonePermission(context)
        if (viewModel.consumeDictationHandoff(hasMic.value) == DictationHandoff.Step.ASK_PERMISSION) {
          try {
            dictationPermission.launch(Manifest.permission.RECORD_AUDIO)
          } catch (_: IllegalStateException) {
            viewModel.dictationPermissionResult(false)
          }
        }
      }
    }
  }
  val groqSetup = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
    if (result.resultCode == Activity.RESULT_OK && viewModel.floatingAssistant.value.needsGroqKey) {
      viewModel.sendFloatingAudio(host.onDispatched)
    }
  }
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  LaunchedEffect(lifecycle, state.openSettings) {
    val target = state.openSettings ?: return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      if (viewModel.consumeSettingsRequest(target)) host.openSettingsTarget(target)
    }
  }
  LaunchedEffect(lifecycle, state.openCatalog) {
    val category = state.openCatalog ?: return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      if (viewModel.consumeCatalogRequest(category)) host.openCatalog(category)
    }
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
  SurfacePermissionEffect(viewModel, ownerId, SurfacePermission.CAMERA, state.needsCamera, Manifest.permission.CAMERA)
  SurfacePermissionEffect(viewModel, ownerId, SurfacePermission.NOTIFICATIONS, state.needsNotifications, Manifest.permission.POST_NOTIFICATIONS)
  SurfacePermissionEffect(viewModel, ownerId, SurfacePermission.CONTACTS, state.needsContacts, Manifest.permission.READ_CONTACTS)
  SurfacePermissionEffect(viewModel, ownerId, SurfacePermission.CALENDAR, state.needsCalendarRead, Manifest.permission.READ_CALENDAR)
  SurfacePermissionEffect(viewModel, ownerId, SurfacePermission.WEATHER, state.needsWeatherLocation,
    Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION)
  LaunchedEffect(lifecycle, state.unlockRequest) {
    val operation = state.unlockRequest ?: return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      if (activity != null) requestUnlock(activity, viewModel, operation)
    }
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
          onAct = { item -> viewModel.runNowItem(item, dispatched) }, onDiscard = viewModel::discardNowItem,
          onSendAll = viewModel::sendAllPendingRequests),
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
        onExplainRoute = viewModel::explainRoute,
        onChooseDestination = viewModel::chooseDestination,
        onCorrectInterpretation = { viewModel.correctInterpretation(dispatched) },
        onContextChip = viewModel::tapContextChip, onContextKeep = viewModel::keepContextChip,
        onContextDiscard = viewModel::discardContextChip, onContextCorrect = viewModel::correctContextChip,
        routine = com.example.ui.components.RoutineDraftActions(onRename = viewModel::renameRoutineDraft,
          onToggle = viewModel::toggleRoutineDraftStep, onSave = viewModel::saveRoutineDraft, onCancel = viewModel::cancelRoutineDraft)),
      hasAudioPermission = hasMic.value,
      autoSendEnabled = autoSendEnabled,
      autoFocusText = autoFocusText,
      consumeTextFocusRequest = viewModel::consumeTextFocusRequest,
      onTextFocus = {
        consumeMicrophoneRequest()
        viewModel.enterFloatingTextMode()
      },
      onTextChange = viewModel::updateFloatingText,
      onMicrophone = {
        hasMic.value = hasMicrophonePermission(context)
        if (hasMic.value) viewModel.startFloatingListening(host.onListeningDispatched)
        else viewModel.claimMicrophonePermission(ownerId)?.let { token ->
          microphoneToken = token
          try {
            permission.launch(Manifest.permission.RECORD_AUDIO)
          } catch (_: IllegalStateException) {
            consumeMicrophoneRequest()
          }
        }
      },
      onAttach = {
        consumeMicrophoneRequest()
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
      onCancelBusy = viewModel::cancelBusyRequest,
      onDiscardAudio = viewModel::discardFloatingAudio,
      onInstinct = { viewModel.openFloatingInstinct(dispatched) },
      onManualSend = { viewModel.openFloatingInstinctManually(dispatched) },
      onInstinctChoice = { choice -> viewModel.chooseInstinctSend(choice, dispatched) },
      onOpenRecent = viewModel::openRecentActions,
      recentCallbacks = rememberRecentCallbacks(viewModel),
      onDismissOverlay = host.onDismiss,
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
      fullDock = fullDock,
      dictation = dictation,
      onDictation = host.openDictation ?: {
        hasMic.value = hasMicrophonePermission(context)
        if (hasMic.value || dictation.active) viewModel.toggleDictation()
        else try {
          dictationPermission.launch(Manifest.permission.RECORD_AUDIO)
        } catch (_: IllegalStateException) {
        }
        Unit
      },
      onCloseDictation = viewModel::closeDictation,
      onDiscardDictation = viewModel::discardDictation,
      onEditDictation = { viewModel.editDictation(it) },
      onRewriteDictation = { viewModel.rewriteDictation(it) },
      onUndoDictation = viewModel::undoDictation,
      onRetryDictation = viewModel::retryDictation,
      onDictationDestination = viewModel::chooseDictationDestination,
    )
  }
}

@Composable
private fun SurfacePermissionEffect(
  viewModel: MainViewModel,
  ownerId: String,
  kind: SurfacePermission,
  pending: Boolean,
  vararg permissions: String,
) {
  val lifecycle = LocalLifecycleOwner.current.lifecycle
  var token by rememberSaveable { mutableStateOf<String?>(null) }
  val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { grants ->
    val launched = token
    token = null
    if (launched != null) {
      viewModel.completeSurfacePermission(kind, ownerId, launched, grants.values.any { it })
    }
  }
  LaunchedEffect(lifecycle, pending) {
    if (!pending) return@LaunchedEffect
    lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
      val claimed = viewModel.claimSurfacePermission(kind, ownerId) ?: return@repeatOnLifecycle
      token = claimed
      try {
        launcher.launch(arrayOf(*permissions))
      } catch (_: IllegalStateException) {
        token = null
        viewModel.completeSurfacePermission(kind, ownerId, claimed, false)
      }
    }
  }
}

/** The history's buttons, the same on both surfaces. */
@Composable
fun rememberRecentCallbacks(viewModel: MainViewModel): com.example.ui.components.RecentActionsCallbacks = remember(viewModel) {
  com.example.ui.components.RecentActionsCallbacks(onClose = viewModel::closeRecentActions,
    onRepeat = viewModel::repeatRecentAction, onCheck = viewModel::checkRecentAction,
    onEdit = viewModel::editRecentAction, onPin = viewModel::pinRecentAction,
    onRunQuick = viewModel::runQuickAction, onUnpinQuick = viewModel::unpinQuickAction,
    onDelete = viewModel::deleteRecentActions, onClear = viewModel::clearRecentActions,
    onCorrect = viewModel::correctRecentAction)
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
