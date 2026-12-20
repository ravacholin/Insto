package com.example.assist

import android.Manifest
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.widget.ImageView
import androidx.core.content.ContextCompat
import com.example.R
import com.example.audio.EyesFreeFeedbackManager
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.data.FloatingPillMode
import com.example.data.VolumeKeyTrigger
import com.example.whatsapp.WhatsAppDispatcher
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Optional accessibility orchestrator handling:
 * 1) Zero-tap WhatsApp "Send / Enviar" auto-click when armed after recording.
 * 2) Native WhatsApp PTT microphone press-and-lock gesture when armed.
 * 3) Optional Volume-hold entry to the same floating assistant as the Android assist gesture.
 * 4) Floating Accessibility Pill: tap/hold opens that assistant (no separate background sender).
 * 5) Boomerang auto-return to the previous foreground app (e.g., Maps / Waze) after sending.
 */
class PingAutoSendAccessibilityService : AccessibilityService() {

  private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
  private val mainHandler = Handler(Looper.getMainLooper())
  private var autoSendPoll: Runnable? = null
  private var pollingRequestId = -1L
  private var textAttempt: TextSendAttempt? = null
  private var shareAttempt: ShareSendAttempt? = null
  /** A query or a screenshot handed to ChatGPT (1.75.0): its own driver, never armed by WhatsApp's coordinator. */
  private val chatGpt by lazy {
    val traces = ChatGptTraceStore(this)
    ChatGptHandoffDriver(AccessibilityChatGptScreen(this, mainHandler), HandlerScheduler(mainHandler),
      trace = { traces.save(it) })
  }


  private lateinit var repository: AssistantPreferencesRepository

  @Volatile private var cachedPrefs = AssistantPreferences()

  // Volume key hold state
  private var volumeHoldRunnable: Runnable? = null
  private var volumeHoldTriggered = false

  // Floating pill overlay state
  private var windowManager: WindowManager? = null
  private var pillView: ImageView? = null
  private var pillParams: WindowManager.LayoutParams? = null
  private var pillHoldRunnable: Runnable? = null
  private var isPillRecording = false
  private var pillDimRunnable: Runnable? = null
  private var pillSnapAnimator: android.animation.ValueAnimator? = null
  private var pillPulseAnimator: android.animation.ValueAnimator? = null
  /** A pill playing its exit animation; removed at once if the service stops first. */
  private var pillExiting: View? = null
  private var fullscreenCheck: Runnable? = null
  @Volatile private var foregroundIsFullscreen = false

  @Volatile private var checkingScreenshot: String? = null
  private var screenshotPermission: Boolean? = null
  /**
   * Modo bancario: this instance quieted down and asked Android to disable it ([pauseForBankingMode]). From then on it
   * reads no event, holds no key, shows no pill and starts no automation until the system unbinds it.
   */
  @Volatile private var bankingPause = false

  override fun onServiceConnected() {
    super.onServiceConnected()
    repository = AssistantPreferencesRepository(this)
    windowManager = getSystemService(Context.WINDOW_SERVICE) as? WindowManager

    serviceScope.launch {
      repository.preferencesFlow.collect { prefs ->
        cachedPrefs = prefs
        syncFloatingPillVisibility()
        scheduleFullscreenCheck()
      }
    }

    screenshotPermission = canTakeScreenshot()
    connectedRef = java.lang.ref.WeakReference(this)
    // Modo bancario: a connection confirms the reactivation and ends the pause (its alarm and notification). Whatever
    // was armed before the pause is dropped, never run now; the pill follows the preferences, which the pause never changed.
    val endedPause = runCatching { com.example.banking.BankingModeAndroid.manager(this).onServiceConnected() }.getOrDefault(false)
    if (endedPause) {
      AutoSendCoordinator.disarm()
      chatGpt.stop()
    }
  }

  /**
   * Modo bancario (main thread): the same releases as [onInterrupt] and [onDestroy] (polls, the held volume key, the
   * WhatsApp window, the ChatGPT handoff, the posted checks and gestures' follow-ups, the pending capture and the pill),
   * then [disableSelf]. Sends already dispatched are not repeated, and deliveries owned elsewhere (the outbox, the
   * agent) are not touched. False when Android refused the call: the service then goes on as before.
   */
  private fun pauseForBankingMode(): Boolean {
    bankingPause = true
    dropSendPoll()
    dropVolumeHold()
    volumeHoldTriggered = false
    AutoSendCoordinator.disarm()
    chatGpt.stop()
    dropFullscreenCheck()
    mainHandler.removeCallbacksAndMessages(null)
    checkingScreenshot = null
    ScreenCapture.clear()
    removeFloatingPill(animate = false)
    val called = runCatching { disableSelf(); true }.getOrDefault(false)
    if (!called) {
      bankingPause = false
      syncFloatingPillVisibility()
    }
    return called
  }

  override fun onAccessibilityEvent(event: AccessibilityEvent?) {
    com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.ACCESSIBILITY_EVENTS)
    if (bankingPause) return
    val type = event?.eventType ?: return
    val windowChange = type == AccessibilityEvent.TYPE_WINDOWS_CHANGED || type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
    if (windowChange) scheduleFullscreenCheck()
    val pkg = event.packageName?.toString()

    if (pkg == null) return
    // Modo banco automático: a banking app of Ajustes › Modo banco came to the front. Only its package name is read,
    // never its windows; the pause starts at once (this instance quiets down and calls disableSelf()).
    if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pkg != packageName &&
      runCatching { com.example.banking.BankingModeAndroid.onAppInFront(this, pkg) }.getOrDefault(false)) return
    if (pkg == ChatGptComposer.PACKAGE && ChatGptHandoff.pending != null) {
      // A touch of the person's own ends the handoff (Insto's own click and tap come after it ended); any other change
      // of ChatGPT's window only brings the next look forward.
      if (type == AccessibilityEvent.TYPE_VIEW_CLICKED) chatGpt.tookOver() else chatGpt.kick()
      return
    }
    if (type == AccessibilityEvent.TYPE_VIEW_CLICKED && AutoSendCoordinator.isArmedFor(pkg) &&
      AutoSendCoordinator.expectsImageCaption && AutoSendCoordinator.isFreshShareWindow(AutoSendCoordinator.requestId, event.windowId)) {
      // The person has interacted with this preview. They can complete it manually.
      AutoSendCoordinator.disarm()
      return
    }

    // Track last non-WhatsApp foreground app for Boomerang return
    if (
      event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED &&
        pkg != packageName &&
        pkg != WhatsAppDispatcher.PACKAGE_WHATSAPP &&
        pkg != WhatsAppDispatcher.PACKAGE_WHATSAPP_BUSINESS &&
        pkg != "com.android.systemui" &&
        !pkg.contains("inputmethod")
    ) {
      AutoSendCoordinator.lastKnownForegroundPackage = pkg
    }

    // 1.43.0: a WhatsApp updated after a confirmed send gets one look at its chat screen, without touching anything.
    if (type == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && !AutoSendCoordinator.isArmedFor(pkg)) {
      maybeCheckSelectors(pkg, event.className?.toString())
    }

    // Strict Zero-Trust gate: never act on any window unless explicitly armed for WhatsApp
    if (!AutoSendCoordinator.isArmedFor(pkg)) return

    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && AutoSendCoordinator.expectedAudioFileName != null) {
      AutoSendCoordinator.observeShareWindow(pkg, event.className?.toString(), event.eventTime, event.windowId)
    }
    if (AutoSendCoordinator.expectedText != null || AutoSendCoordinator.expectedAudioFileName != null) {
      // Explicit successful launches drive the check; an event from the armed package only brings it forward.
      kickPoll()
      return
    }
    val root = rootInActiveWindow ?: return
    try {
      if (root.packageName?.toString() != pkg) return
      when (AutoSendCoordinator.currentMode()) {
        ArmedActionMode.CLICK_SEND -> handleAutoClickSend(root, pkg)
        ArmedActionMode.NATIVE_PTT_LOCK -> handleNativePttLock(root, pkg)
      }
    } finally { root.recycle() }
  }

  private var nextPollAt = 0L

  /** «$pkg@$versionCode» already looked at, or not to be looked at, in this process. */
  private val selectorSettled: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
  @Volatile private var nextSelectorLook = 0L

  /**
   * Selectors check without sending (1.43.0): when the person opens a WhatsApp chat whose version has no confirmed send
   * yet, after an update, Insto looks once for the message box and the Send or microphone button and records whether
   * it found them. It reads only which controls exist; it touches nothing, keeps no text and never opens WhatsApp.
   */
  private fun maybeCheckSelectors(pkg: String, className: String?) {
    if (AutoSendMetrics.Flavor.of(pkg) == null) return
    val now = SystemClock.elapsedRealtime()
    if (now < nextSelectorLook) return
    nextSelectorLook = now + 3_000L
    val app = applicationContext
    com.example.BackgroundScope.submit(com.example.WorkPriority.MAINTENANCE, "selectors:$pkg") {
      val store = AutoSendMetricsStore(app)
      val installed = AutoSendMetricsStore.versionCode(app, pkg) ?: return@submit
      val key = "$pkg@$installed"
      if (key in selectorSettled) return@submit
      val version = runCatching { store.pendingSelectorCheck(pkg) }.getOrNull()
      if (version == null) { selectorSettled += key; return@submit }
      // The chat's controls appear a moment after the window: look once it settled.
      mainHandler.postDelayed({ runCatching { inspectSelectors(pkg, className, version, key) } }, 700L)
    }
  }

  private fun inspectSelectors(pkg: String, className: String?, version: Long, key: String) {
    if (key in selectorSettled || AutoSendCoordinator.isArmedFor(pkg)) return
    val root = rootInActiveWindow ?: return
    val found = try {
      if (root.packageName?.toString() != pkg) return
      val tree = AccessibilityUiTree(root)
      val composer = WhatsAppSelectors.composer(tree, pkg, "") is WhatsAppSelectors.Result.Found
      val button = WhatsAppSelectors.sendButton(tree, pkg) is WhatsAppSelectors.Result.Found ||
        WhatsAppSelectors.voiceMic(tree, pkg) is WhatsAppSelectors.Result.Found
      when {
        composer && button -> true
        // Only a screen known to be a chat counts as «not found»; any other screen (the chat list) says nothing.
        className?.endsWith(".Conversation") == true -> false
        else -> return
      }
    } finally { root.recycle() }
    selectorSettled += key
    AutoSendMetricsStore(this).recordSelectorCheck(pkg, version, found)
    if (!found) com.example.phone.CapabilityHealthRuntime.current()?.report("whatsapp.autosend",
      com.example.phone.HealthCode.LIMITED, stage = com.example.phone.HealthStage.DISPATCH)
  }

  private fun schedulePoll(poll: Runnable, delay: Long) {
    mainHandler.removeCallbacks(poll)
    if (bankingPause) return
    nextPollAt = SystemClock.uptimeMillis() + delay
    mainHandler.postDelayed(poll, delay)
  }

  /** Runs the pending check soon after WhatsApp changed its window, instead of waiting for the next fixed tick. */
  private fun kickPoll() {
    val poll = autoSendPoll ?: return
    if (pollingRequestId != AutoSendCoordinator.requestId) return
    if (nextPollAt - SystemClock.uptimeMillis() > EVENT_DEBOUNCE_MS) schedulePoll(poll, EVENT_DEBOUNCE_MS)
  }

  private fun scheduleTextSendPoll(pkg: String, request: Long) {
    if (pollingRequestId == request) return
    textAttempt = TextSendAttempt(request)
    scheduleSendPoll(pkg, request, { AutoSendCoordinator.textLaunchCommittedRequestId },
      "No se pudo acceder al chat visible de WhatsApp.") { root -> tryTextTouch(root, pkg, request) }
  }

  private fun scheduleShareSendPoll(pkg: String, request: Long) {
    if (pollingRequestId == request) return
    shareAttempt = ShareSendAttempt(request)
    scheduleSendPoll(pkg, request, { AutoSendCoordinator.shareLaunchCommittedRequestId },
      "No se pudo acceder a la vista de audio de WhatsApp.") { root -> handleAutoClickSend(root, pkg) }
  }

  /**
   * The one poll of an armed WhatsApp send (text or audio): it looks at the window only once the launch of [request] was
   * committed, and stops by itself as soon as the coordinator moved to another request or disarmed. Replaces any
   * earlier poll, so a late tick of a previous request never acts.
   */
  private fun scheduleSendPoll(pkg: String, request: Long, committed: () -> Long, unreachable: String,
    step: (AccessibilityNodeInfo) -> Unit) {
    autoSendPoll?.let { mainHandler.removeCallbacks(it) }
    pollingRequestId = request
    val poll = object : Runnable {
      override fun run() {
        if (AutoSendCoordinator.requestId != request || !AutoSendCoordinator.isArmedFor(pkg)) return
        if (committed() == request && !withWhatsAppWindow(pkg, step)) AutoSendCoordinator.textWaitReason = unreachable
        if (AutoSendCoordinator.requestId == request && AutoSendCoordinator.isArmedFor(pkg)) schedulePoll(this, POLL_MS)
      }
    }
    autoSendPoll = poll
    schedulePoll(poll, FIRST_POLL_MS)
  }

  /** Drops the armed send's poll and its attempt: nothing of an earlier request can run after this. */
  private fun dropSendPoll() {
    autoSendPoll?.let { mainHandler.removeCallbacks(it) }
    autoSendPoll = null
    pollingRequestId = -1L
    textAttempt = null
    shareAttempt = null
  }

  /** A volume key still held when the service stops or pauses must not open the assistant afterwards. */
  private fun dropVolumeHold() {
    volumeHoldRunnable?.let { mainHandler.removeCallbacks(it) }
    volumeHoldRunnable = null
    HotkeyHoldTracker.reset()
  }

  private fun dropFullscreenCheck() {
    fullscreenCheck?.let { mainHandler.removeCallbacks(it) }
    fullscreenCheck = null
  }

  /** The keyboard can own rootInActiveWindow; also inspect the focused application window. */
  private fun withWhatsAppWindow(pkg: String, action: (AccessibilityNodeInfo) -> Unit): Boolean {
    val primary = rootInActiveWindow
    if (primary != null) {
      try {
        if (primary.packageName?.toString() == pkg) { action(primary); return true }
      } finally { primary.recycle() }
    }
    for (window in windows.orEmpty().sortedByDescending { it.layer }) {
      if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION || (!window.isActive && !window.isFocused)) continue
      val root = window.root ?: continue
      try {
        if (root.packageName?.toString() == pkg) { action(root); return true }
      } finally { root.recycle() }
    }
    return false
  }

  private fun fail(request: Long, reason: String, outcome: AutoSendMetrics.Outcome) {
    AutoSendCoordinator.textWaitReason = reason
    AutoSendCoordinator.reportFor(request)?.failure = outcome
  }

  private fun WhatsAppSelectors.Result.missing(): AutoSendMetrics.Outcome =
    if (this is WhatsAppSelectors.Result.Ambiguous) AutoSendMetrics.Outcome.AMBIGUOUS else AutoSendMetrics.Outcome.NOT_FOUND

  private fun UiNode.Box.toRect() = Rect(left, top, right, bottom)

  private fun finish(request: Long, outcome: AutoSendMetrics.Outcome) = AutoSendCoordinator.finishReport(this, request, outcome)

  private fun tryTextTouch(root: AccessibilityNodeInfo, pkg: String, request: Long) {
    val tree = AccessibilityUiTree(root)
    if (!matchesArmedRecipient(tree, pkg)) {
      fail(request, "El nombre o número del chat no coincide con el contacto configurado.", AutoSendMetrics.Outcome.RECIPIENT_MISMATCH)
      return
    }
    val text = AutoSendCoordinator.expectedText ?: return
    val composer = WhatsAppSelectors.composer(tree, pkg, text)
    if (composer.node?.text != text) {
      fail(request, "No se pudo verificar el mensaje en el cuadro de WhatsApp.",
        if (composer is WhatsAppSelectors.Result.Ambiguous) AutoSendMetrics.Outcome.AMBIGUOUS else AutoSendMetrics.Outcome.UNVERIFIED_CONTENT)
      return
    }
    val button = WhatsAppSelectors.sendButton(tree, pkg)
    if (button !is WhatsAppSelectors.Result.Found) {
      fail(request, if (button is WhatsAppSelectors.Result.Ambiguous) "Hay más de un botón Enviar posible; no se tocó ninguno."
        else "No se encontró el botón Enviar de WhatsApp.", button.missing())
      return
    }
    val bounds = button.node.bounds.toRect()
    if (!bounds.intersect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) ||
        bounds.width() < 8 || bounds.height() < 8) return
    if (textAttempt?.beginTouch(request, true, true, true) != true) return
    val phone = AutoSendCoordinator.recipientPhone ?: return
    val name = AutoSendCoordinator.recipientName
    val boomerang = AutoSendCoordinator.shouldBoomerangReturn()
    val returnPkg = AutoSendCoordinator.consumeReturnPackage()
    AutoSendCoordinator.reportFor(request)?.apply { strategy = button.strategy; touched = true }
    AutoSendCoordinator.disarm() // One gesture only; an uncertain outcome must never send twice.
    val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
    val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 70)).build()
    val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        confirmTextSubmitted(pkg, request, text, phone, name, boomerang, returnPkg)
      }
      override fun onCancelled(gestureDescription: GestureDescription?) {
        finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
        showUnconfirmedTextHint()
      }
    }, mainHandler)
    if (!accepted) { finish(request, AutoSendMetrics.Outcome.UNCERTAIN); showUnconfirmedTextHint() }
  }

  private fun confirmTextSubmitted(pkg: String, request: Long, text: String, phone: String,
    name: String?, boomerang: Boolean, returnPkg: String?) {
    if (bankingPause) return
    val deadline = SystemClock.elapsedRealtime() + 3_000
    val check = object : Runnable {
      override fun run() {
        if (AutoSendCoordinator.requestId != request) return
        var cleared = false
        withWhatsAppWindow(pkg) { root ->
          val tree = AccessibilityUiTree(root)
          if (matchesRecipient(tree, pkg, phone, name, true)) {
            val composer = WhatsAppSelectors.composer(tree, pkg, text)
            cleared = WhatsAppSelectors.composerCleared(composer, text)
          }
        }
        if (cleared) {
          finish(request, AutoSendMetrics.Outcome.CONFIRMED)
          EyesFreeFeedbackManager.playSentCue(this@PingAutoSendAccessibilityService, cachedPrefs.eyesFreeAudioCues)
          if (boomerang) scheduleBoomerangReturn(returnPkg)
        } else if (SystemClock.elapsedRealtime() < deadline) mainHandler.postDelayed(this, POLL_MS)
        else { finish(request, AutoSendMetrics.Outcome.UNCERTAIN); showUnconfirmedTextHint() }
      }
    }
    mainHandler.postDelayed(check, 250L)
  }

  private fun showUnconfirmedTextHint() {
    android.widget.Toast.makeText(this,
      "No se pudo confirmar el envío. No se repetirá el toque para evitar duplicados.",
      android.widget.Toast.LENGTH_LONG).show()
  }

  override fun onKeyEvent(event: KeyEvent?): Boolean {
    if (event == null || bankingPause) return super.onKeyEvent(event)
    // Observe only (never consume): lets the assist hotkey tell a tap from a hold.
    HotkeyHoldTracker.onKeyEvent(event)
    val trigger = cachedPrefs.volumeKeyTrigger
    if (trigger == VolumeKeyTrigger.DISABLED) return super.onKeyEvent(event)

    val targetKeyCode =
      when (trigger) {
        VolumeKeyTrigger.VOLUME_DOWN_HOLD -> KeyEvent.KEYCODE_VOLUME_DOWN
        VolumeKeyTrigger.VOLUME_UP_HOLD -> KeyEvent.KEYCODE_VOLUME_UP
        VolumeKeyTrigger.DISABLED -> return super.onKeyEvent(event)
      }

    if (event.keyCode != targetKeyCode) return super.onKeyEvent(event)

    when (event.action) {
      KeyEvent.ACTION_DOWN -> {
        if (event.repeatCount == 0) {
          volumeHoldRunnable?.let { mainHandler.removeCallbacks(it) }
          volumeHoldTriggered = false
          val holdTask = Runnable {
            volumeHoldTriggered = openFloatingAssistant()
          }
          volumeHoldRunnable = holdTask
          mainHandler.postDelayed(holdTask, 420L)
          return false // Let normal short taps adjust volume seamlessly
        }
        return volumeHoldTriggered
      }
      KeyEvent.ACTION_UP -> {
        volumeHoldRunnable?.let { mainHandler.removeCallbacks(it) }
        volumeHoldRunnable = null
        if (volumeHoldTriggered) {
          volumeHoldTriggered = false
          return true
        }
      }
    }
    return super.onKeyEvent(event)
  }

  override fun onInterrupt() {
    // The coordinator is disarmed below: the poll and its attempt go with it, not only the posted tick.
    dropSendPoll()
    dropVolumeHold()
    AutoSendCoordinator.disarm()
    chatGpt.stop()
  }

  /**
   * The system unbinds before destroying, but may destroy without [onDestroy] reaching the end (or unbind without a
   * later destroy): both drop the static handle and the pill's windows, so neither keeps the service alive.
   */
  override fun onUnbind(intent: Intent?): Boolean {
    chatGpt.stop()
    releaseConnection()
    removeFloatingPill(animate = false)
    return super.onUnbind(intent)
  }

  private fun releaseConnection() {
    if (connectedRef?.get().let { it == null || it === this }) connectedRef = null
  }

  override fun onDestroy() {
    dropSendPoll()
    chatGpt.stop()
    dropVolumeHold()
    releaseConnection()
    dropFullscreenCheck()
    // The service is going away: no exit animation, the window must be gone now.
    removeFloatingPill(animate = false)
    // Confirmation checks and the return to the previous app were posted without a handle: drop them with the service.
    mainHandler.removeCallbacksAndMessages(null)
    serviceScope.cancel()
    super.onDestroy()
  }

  private fun handleAutoClickSend(root: AccessibilityNodeInfo, pkg: String) {
    val request = AutoSendCoordinator.requestId
    if (AutoSendCoordinator.expectsImageCaption && !ScreenCapture.unlocked(this)) {
      AutoSendCoordinator.finishUnsent(this, request)
      AutoSendCoordinator.disarm()
      return
    }
    val tree = AccessibilityUiTree(root)
    val imageCaption = AutoSendCoordinator.expectedAttachmentCaption?.takeIf { AutoSendCoordinator.expectsImageCaption }
    if (imageCaption != null) {
      if (!AutoSendCoordinator.isFreshShareWindow(request, root.windowId)) return
      val phone = AutoSendCoordinator.recipientPhone ?: return
      if (!AutoSendGuard.imageRecipientMatches(phone, WhatsAppSelectors.headers(tree, pkg))) {
        fail(request, "Verificá el número del destinatario en WhatsApp.", AutoSendMetrics.Outcome.RECIPIENT_MISMATCH)
        return
      }
      val send = WhatsAppSelectors.imagePreviewSend(tree, pkg, imageCaption)
      if (send !is WhatsAppSelectors.Result.Found) {
        fail(request, "Verificá que la imagen tenga tu texto en WhatsApp.", send.missing())
        return
      }
      val buttons = root.findAccessibilityNodeInfosByViewId("$pkg:id/media_caption_send_btn")
      try {
        val button = buttons.singleOrNull { it.isVisibleToUser && it.isEnabled && it.isClickable } ?: return
        if (!ScreenCapture.unlocked(this) || button.windowId != root.windowId) return
        touchFinalShareSend(send.node.bounds.toRect(), pkg, request, root.windowId, send.strategy, send.strategy) {
          button.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
      } finally {
        @Suppress("DEPRECATION")
        buttons.forEach { it.recycle() }
      }
      return
    }
    if (trySharePositiveStep(root, tree, pkg, request)) return
    if (!matchesArmedRecipient(tree, pkg)) {
      fail(request, "El nombre o número del destinatario del audio no coincide con el contacto elegido.", AutoSendMetrics.Outcome.RECIPIENT_MISMATCH)
      return
    }
    val composerText = tree.byId("$pkg:id/entry").firstOrNull { it.visible }?.text
    val attachmentLabels = WhatsAppSelectors.attachmentLabels(tree, pkg).toMutableList()
    // Audio titles may use a different view ID; require this recording's unique name.
    val fileName = AutoSendCoordinator.expectedAudioFileName
    if (fileName != null && AutoSendGuard.isOwnedAudioFileName(fileName) &&
      tree.walk().any { it.visible && (it.text == fileName || it.description == fileName) }) attachmentLabels.add(fileName)
    val exactFileMatches = AutoSendGuard.payloadMatches(AutoSendCoordinator.expectedText ?: AutoSendCoordinator.expectedAttachmentCaption,
      fileName, composerText, attachmentLabels)
    val ownedAudioPreview = AutoSendGuard.ownedAudioPreviewMatches(request,
      AutoSendCoordinator.shareLaunchCommittedRequestId, AutoSendCoordinator.audioPreviewRequestId,
      AutoSendCoordinator.audioPreviewWindowId, root.windowId, fileName, composerText,
      AutoSendCoordinator.expectedAttachmentCaption)
    if (!exactFileMatches && !ownedAudioPreview) {
      fail(request, "No se pudo verificar esta grabación en la vista de WhatsApp.", AutoSendMetrics.Outcome.UNVERIFIED_CONTENT)
      return
    }
    val sendNode = WhatsAppSelectors.sendButton(tree, pkg)
    if (sendNode !is WhatsAppSelectors.Result.Found) {
      fail(request, if (sendNode is WhatsAppSelectors.Result.Ambiguous) "Hay más de un botón Enviar posible; no se tocó ninguno."
        else "No se encontró el botón Enviar del audio.", sendNode.missing())
      return
    }
    val bounds = sendNode.node.bounds.toRect()
    val surface = "${sendNode.node.id}|${sendNode.node.label}"
    if (!bounds.intersect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) || bounds.width() < 8 || bounds.height() < 8) return
    touchFinalShareSend(bounds, pkg, request, root.windowId, surface, sendNode.strategy)
  }

  private fun touchFinalShareSend(bounds: Rect, pkg: String, request: Long, window: Int, surface: String, strategy: String,
    click: (() -> Boolean)? = null) {
    if (AutoSendCoordinator.expectedAudioFileName != null) {
      val attempt = shareAttempt?.takeIf { it.requestId == request } ?: return
      if (attempt.hasConfirmed && !attempt.isPostConfirmationSurface(window, surface)) return
      if (!attempt.beginSend(request, true, true, true, window, surface)) return
    }
    val fileName = AutoSendCoordinator.expectedAudioFileName
    val keepUntilSubmitted = fileName?.startsWith("instinct_") == true && fileName.endsWith(".m4a")
    val imageCaption = AutoSendCoordinator.expectedAttachmentCaption?.takeIf { AutoSendCoordinator.expectsImageCaption }
    val phone = AutoSendCoordinator.recipientPhone
    val name = AutoSendCoordinator.recipientName
    val boomerang = if (!keepUntilSubmitted) AutoSendCoordinator.shouldBoomerangReturn() else false
    val returnPkg = if (!keepUntilSubmitted) AutoSendCoordinator.consumeReturnPackage() else null
    AutoSendCoordinator.reportFor(request)?.apply { this.strategy = strategy; touched = true }
    if (!keepUntilSubmitted) AutoSendCoordinator.disarm()
    if (click != null && phone != null) {
      if (runCatching(click).onFailure { com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.ENVIO_WHATSAPP, it) }
          .getOrDefault(false)) confirmShareSubmitted(pkg, request, phone, name, boomerang, returnPkg, imageCaption)
      else {
        finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
        showUnconfirmedTextHint()
      }
      return
    }
    val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
    val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 70)).build()
    val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        if (keepUntilSubmitted) {
          if (AutoSendCoordinator.requestId == request && AutoSendCoordinator.isArmedFor(pkg)) shareAttempt?.sendCompleted(request)
        } else if (phone != null) confirmShareSubmitted(pkg, request, phone, name, boomerang, returnPkg, imageCaption)
        else {
          EyesFreeFeedbackManager.playSentCue(this@PingAutoSendAccessibilityService, cachedPrefs.eyesFreeAudioCues)
          if (boomerang) scheduleBoomerangReturn(returnPkg)
        }
      }
      override fun onCancelled(gestureDescription: GestureDescription?) {
        if (AutoSendCoordinator.requestId != request) return
        finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
        AutoSendCoordinator.disarm()
        showUnconfirmedTextHint()
      }
    }, mainHandler)
    if (!accepted && AutoSendCoordinator.requestId == request) {
      finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
      AutoSendCoordinator.disarm()
      showUnconfirmedTextHint()
    }
  }

  private data class ShareUiEvidence(val labels: List<String>, val hasAudioControls: Boolean)

  /**
   * From the check's own walk ([UiTree.walk]: the same limits, 800 nodes and depth 28, and the same copied fields),
   * instead of walking the live window a second time.
   */
  private fun collectShareUi(tree: UiTree): ShareUiEvidence {
    val labels = mutableListOf<String>()
    var audioControls = false
    for (node in tree.walk()) {
      if (!node.visible) continue
      node.text?.let { labels.add(it) }
      node.description?.let { labels.add(it) }
      val id = node.id.orEmpty().lowercase(java.util.Locale.ROOT)
      if (AUDIO_CONTROL_IDS.any { id.contains(it) }) audioControls = true
      val controlLabel = (node.description ?: node.text).orEmpty().lowercase(java.util.Locale.ROOT).trim()
      if ((node.clickable || node.className?.endsWith("Button") == true) && controlLabel in AUDIO_CONTROL_LABELS) audioControls = true
    }
    return ShareUiEvidence(labels, audioControls)
  }

  /** OK/Accept is part of this share, not a reason to disarm before WhatsApp's final Send. */
  private fun trySharePositiveStep(root: AccessibilityNodeInfo, tree: UiTree, pkg: String, request: Long): Boolean {
    val attempt = shareAttempt ?: return false
    val file = AutoSendCoordinator.expectedAudioFileName ?: return false
    if (!file.startsWith("instinct_") || !file.endsWith(".m4a")) return false
    if (attempt.stepInFlight) return true
    val chatCandidate = attempt.hasCompletedStep && shareSubmittedInChat(tree, pkg)
    if (attempt.observeSubmittedChat(root.windowId, SystemClock.elapsedRealtime(), chatCandidate)) {
      finish(request, AutoSendMetrics.Outcome.CONFIRMED)
      val boomerang = AutoSendCoordinator.shouldBoomerangReturn()
      val returnPkg = AutoSendCoordinator.consumeReturnPackage()
      AutoSendCoordinator.disarm()
      EyesFreeFeedbackManager.playSentCue(this, cachedPrefs.eyesFreeAudioCues)
      if (boomerang) scheduleBoomerangReturn(returnPkg)
      return true
    }
    if (chatCandidate) return true // Let the chat settle; inline chat buttons are not share confirmations.
    val found = WhatsAppSelectors.sharePositive(tree, pkg)
    if (found is WhatsAppSelectors.Result.Ambiguous) AutoSendCoordinator.reportFor(request)?.failure = AutoSendMetrics.Outcome.AMBIGUOUS
    val positive = found.node ?: return false
    val strategy = (found as WhatsAppSelectors.Result.Found).strategy
    val label = positive.label?.takeIf { it.isNotBlank() } ?: if (positive.id?.contains("send") == true) "Enviar" else null
    val surface = "${positive.id}|$label"
    val postConfirmation = attempt.isPostConfirmationSurface(root.windowId, surface)
    val postSend = attempt.isPostSendSurface(root.windowId, surface)
    val evidence = collectShareUi(tree)
    val composerText = WhatsAppSelectors.composer(tree, pkg, "").node?.text
    val allowed = ShareConfirmationPolicy.canConfirm(request, AutoSendCoordinator.shareLaunchCommittedRequestId,
      AutoSendCoordinator.isFreshShareWindow(request, root.windowId) || evidence.labels.any { it == file } || postConfirmation || postSend,
      file, AutoSendCoordinator.expectedAttachmentCaption, composerText, AutoSendCoordinator.recipientName,
      AutoSendCoordinator.recipientPhone.orEmpty(), evidence.labels, label, evidence.hasAudioControls,
      recipientPreviouslyVerified = postConfirmation || postSend)
    val bounds = positive.bounds.toRect()
    if (!allowed) return false
    if (!bounds.intersect(0, 0, resources.displayMetrics.widthPixels, resources.displayMetrics.heightPixels) || bounds.width() < 8 || bounds.height() < 8) return true
    if (attempt.hasConfirmed && !postConfirmation) return true // Same old confirmation still on screen.
    if (!ShareConfirmationPolicy.isConfirmationLabel(label)) {
      touchFinalShareSend(bounds, pkg, request, root.windowId, surface, strategy)
      return true
    }
    if (!attempt.beginConfirmation(request, root.windowId, true, surface)) return true
    AutoSendCoordinator.reportFor(request)?.apply { this.strategy = strategy; touched = true }
    val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
    val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 70)).build()
    val accepted = dispatchGesture(gesture, object : GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        if (AutoSendCoordinator.requestId == request && AutoSendCoordinator.isArmedFor(pkg)) attempt.confirmationCompleted(request)
      }
      override fun onCancelled(gestureDescription: GestureDescription?) {
        finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
        if (AutoSendCoordinator.requestId == request) AutoSendCoordinator.disarm()
        showUnconfirmedTextHint()
      }
    }, mainHandler)
    if (!accepted) { finish(request, AutoSendMetrics.Outcome.UNCERTAIN); AutoSendCoordinator.disarm(); showUnconfirmedTextHint() }
    return true
  }

  private fun shareSubmittedInChat(tree: UiTree, pkg: String): Boolean {
    val phone = AutoSendCoordinator.recipientPhone ?: return false
    if (!matchesRecipient(tree, pkg, phone, AutoSendCoordinator.recipientName, true)) return false
    val composer = WhatsAppSelectors.composer(tree, pkg, "")
    // An ambiguous Send still counts as present: the chat is not shown as submitted.
    return composer is WhatsAppSelectors.Result.Found &&
      (composer.node.text.isNullOrEmpty() || composer.node.showingHint) &&
      WhatsAppSelectors.sendButton(tree, pkg) == WhatsAppSelectors.Result.NotFound &&
      WhatsAppSelectors.voiceMic(tree, pkg) is WhatsAppSelectors.Result.Found
  }

  private fun confirmShareSubmitted(pkg: String, request: Long, phone: String, name: String?, boomerang: Boolean,
    returnPkg: String?, imageCaption: String?) {
    if (bankingPause) return
    val deadline = SystemClock.elapsedRealtime() + 3_000
    val check = object : Runnable {
      override fun run() {
        if (AutoSendCoordinator.requestId != request) return
        if (imageCaption != null && !ScreenCapture.unlocked(this@PingAutoSendAccessibilityService)) {
          finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
          return
        }
        var submitted = false
        withWhatsAppWindow(pkg) { root ->
          val tree = AccessibilityUiTree(root)
          if (matchesRecipient(tree, pkg, phone, name, true)) {
            val composer = WhatsAppSelectors.composer(tree, pkg, "")
            submitted = (composer is WhatsAppSelectors.Result.Found &&
              (composer.node.text.isNullOrEmpty() || composer.node.showingHint)) &&
              WhatsAppSelectors.sendButton(tree, pkg) == WhatsAppSelectors.Result.NotFound &&
              (imageCaption == null || WhatsAppSelectors.voiceMic(tree, pkg) is WhatsAppSelectors.Result.Found &&
                WhatsAppSelectors.hasMediaCaption(tree, pkg, imageCaption))
          }
        }
        if (submitted) {
          finish(request, AutoSendMetrics.Outcome.CONFIRMED)
          EyesFreeFeedbackManager.playSentCue(this@PingAutoSendAccessibilityService, cachedPrefs.eyesFreeAudioCues)
          if (boomerang) scheduleBoomerangReturn(returnPkg)
        } else if (SystemClock.elapsedRealtime() < deadline) mainHandler.postDelayed(this, POLL_MS)
        else { finish(request, AutoSendMetrics.Outcome.UNCERTAIN); showUnconfirmedTextHint() }
      }
    }
    mainHandler.postDelayed(check, 250L)
  }

  /** Fail closed: never click Send in a different chat or an unrecognized share screen. */
  private fun matchesArmedRecipient(tree: UiTree, pkg: String): Boolean {
    // No armed recipient, no Send touch: there is no chat to compare with.
    val phone = AutoSendCoordinator.recipientPhone ?: return false
    return matchesRecipient(tree, pkg, phone, AutoSendCoordinator.recipientName,
      AutoSendGuard.launchMatches(AutoSendCoordinator.requestId, AutoSendCoordinator.expectedText,
        AutoSendCoordinator.expectedAudioFileName, AutoSendCoordinator.textLaunchCommittedRequestId,
        AutoSendCoordinator.shareLaunchCommittedRequestId))
  }

  private fun matchesRecipient(tree: UiTree, pkg: String, phone: String,
    name: String?, launchCommitted: Boolean): Boolean {
    val headers = WhatsAppSelectors.headers(tree, pkg)
    return AutoSendGuard.recipientMatches(phone, headers, name, openedConversation = launchCommitted)
  }

  private fun handleNativePttLock(root: AccessibilityNodeInfo, pkg: String) {
    val micNode = WhatsAppSelectors.voiceMic(AccessibilityUiTree(root), pkg).node ?: return
    val bounds = micNode.bounds.toRect()

    if (bounds.width() <= 0 || bounds.height() <= 0) return

    // Disarm immediately so we only trigger the native mic lock gesture once
    AutoSendCoordinator.disarm()

    val startX = bounds.exactCenterX()
    val startY = bounds.exactCenterY()
    val slideOffsetPx =
      TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 84f, resources.displayMetrics)
    val endY = (startY - slideOffsetPx).coerceAtLeast(40f)

    // Hold briefly on mic then slide up to lock WhatsApp's native voice recorder
    val holdPath = Path().apply { moveTo(startX, startY) }
    val lockPath =
      Path().apply {
        moveTo(startX, startY)
        lineTo(startX, endY)
      }

    val holdStroke = GestureDescription.StrokeDescription(holdPath, 0L, 260L, true)
    val slideStroke = holdStroke.continueStroke(lockPath, 0L, 280L, false)

    val gesture = GestureDescription.Builder().addStroke(holdStroke).addStroke(slideStroke).build()
    dispatchGesture(
      gesture,
      object : GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
          EyesFreeFeedbackManager.playStartCue(
            this@PingAutoSendAccessibilityService,
            cachedPrefs.eyesFreeAudioCues,
          )
        }
      },
      null,
    )
  }

  private fun openFloatingAssistant(record: Boolean = false): Boolean =
    launchPanel(this, if (record) AssistActivity.ACTION_RECORD_AUDIO else Intent.ACTION_ASSIST)

  /**
   * Takes the screenshot right before the panel opens. No privacy scan of the screen: only the person's own choices
   * are honoured (capture on open turned off, apps they excluded), so a heavy or changing screen still gets its image.
   */
  private fun captureBeforePanel(id: String, open: (android.graphics.Bitmap?) -> Unit) {
    var done = false
    val timeout = Runnable {
      if (done) return@Runnable
      done = true
      if (checkingScreenshot == id) checkingScreenshot = null
      open(null)
    }
    ScreenCapture.handler.postDelayed(timeout, ScreenCapture.remainingMs(id))
    fun complete(image: android.graphics.Bitmap?) {
      ScreenCapture.handler.removeCallbacks(timeout)
      if (checkingScreenshot == id) checkingScreenshot = null
      if (done) {
        image?.recycle()
        return
      }
      done = true
      open(image)
    }
    checkingScreenshot = id
    serviceScope.launch(Dispatchers.IO) {
      val allowed = runCatching {
        val settings = ScreenshotSettings(this@PingAutoSendAccessibilityService)
        settings.enabled() && run {
          val displays = windowsOnAllDisplays
          try {
            ScreenCapture.permits(displays[android.view.Display.DEFAULT_DISPLAY].orEmpty(), packageName,
              settings.excludedPackages())
          } finally {
            for (i in 0 until displays.size()) {
              @Suppress("DEPRECATION")
              displays.valueAt(i).forEach { it.recycle() }
            }
          }
        }
      }.getOrDefault(false)
      kotlinx.coroutines.withContext(Dispatchers.Main.immediate) {
        if (!allowed || !ScreenCapture.waiting(id)) return@withContext complete(null)
        try {
          takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(result: ScreenshotResult) {
              val image = result.hardwareBuffer.use { buffer ->
                runCatching { android.graphics.Bitmap.wrapHardwareBuffer(buffer, result.colorSpace) }.getOrNull()
              }
              complete(image)
            }

            override fun onFailure(errorCode: Int) = complete(null)
          })
        } catch (_: RuntimeException) {
          complete(null)
        }
      }
    }
  }

  /** Whether the bound service was granted «canTakeScreenshot»; null while the service info is not there. */
  private fun canTakeScreenshot(): Boolean? {
    val info = serviceInfo ?: return null
    return info.capabilities and android.accessibilityservice.AccessibilityServiceInfo.CAPABILITY_CAN_TAKE_SCREENSHOT != 0
  }

  private fun scheduleBoomerangReturn(returnPkg: String?) {
    if (bankingPause) return
    mainHandler.postDelayed(
      {
        if (returnPkg != null) {
          val launch = packageManager.getLaunchIntentForPackage(returnPkg)
          if (launch != null) {
            launch.addFlags(
              android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                android.content.Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            )
            val launched = runCatching { startActivity(launch); true }.getOrDefault(false)
            if (launched) return@postDelayed
          }
        }
        performGlobalAction(GLOBAL_ACTION_BACK)
      },
      750L,
    )
  }

  private fun syncFloatingPillVisibility() {
    if (bankingPause) { removeFloatingPill(animate = false); return }
    val prefs = cachedPrefs
    val shouldShow =
      when (prefs.floatingPillMode) {
        FloatingPillMode.OFF -> false
        FloatingPillMode.ALWAYS_ON -> true
        FloatingPillMode.ALWAYS_EXCEPT_FULLSCREEN -> !foregroundIsFullscreen
      }

    if (shouldShow) {
      showFloatingPill()
    } else {
      removeFloatingPill()
    }
  }

  /**
   * Only for [FloatingPillMode.ALWAYS_EXCEPT_FULLSCREEN]: window bounds and types, never window content. Full screen
   * means no system bar window is on screen while an app window covers the display (video, games, immersive mode).
   */
  private fun scheduleFullscreenCheck() {
    if (cachedPrefs.floatingPillMode != FloatingPillMode.ALWAYS_EXCEPT_FULLSCREEN) return
    fullscreenCheck?.let { mainHandler.removeCallbacks(it) }
    val check = Runnable {
      fullscreenCheck = null
      val now = detectFullscreen()
      if (now != foregroundIsFullscreen) {
        foregroundIsFullscreen = now
        syncFloatingPillVisibility()
      }
    }
    fullscreenCheck = check
    mainHandler.postDelayed(check, 250L)
  }

  private fun detectFullscreen(): Boolean = runCatching {
    val screen = screenBounds()
    val all = windows
    val appCoversScreen = all.any { window ->
      if (window.type != AccessibilityWindowInfo.TYPE_APPLICATION) return@any false
      val bounds = Rect().also { window.getBoundsInScreen(it) }
      bounds.width() >= screen.width() && bounds.height() >= screen.height()
    }
    val systemBarVisible = all.any { window ->
      if (window.type != AccessibilityWindowInfo.TYPE_SYSTEM) return@any false
      val bounds = Rect().also { window.getBoundsInScreen(it) }
      !bounds.isEmpty && bounds.height() < screen.height() / 4 && bounds.width() >= screen.width() / 2
    }
    appCoversScreen && !systemBarVisible
  }.getOrDefault(false)

  private fun dp(value: Float): Int =
    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, resources.displayMetrics).toInt()

  private fun screenBounds(): Rect {
    val wm = windowManager
    if (wm != null) {
      return Rect(wm.currentWindowMetrics.bounds)
    }
    val metrics = resources.displayMetrics
    return Rect(0, 0, metrics.widthPixels, metrics.heightPixels)
  }

  /** Top and bottom space taken by the status and navigation bars, so the pill never sits under them. */
  private fun systemBarInsets(): Pair<Int, Int> {
    val wm = windowManager
    if (wm != null) {
      val insets = wm.currentWindowMetrics.windowInsets.getInsetsIgnoringVisibility(
        android.view.WindowInsets.Type.systemBars() or android.view.WindowInsets.Type.displayCutout()
      )
      return insets.top to insets.bottom
    }
    fun dimen(name: String): Int {
      val id = resources.getIdentifier(name, "dimen", "android")
      return if (id > 0) resources.getDimensionPixelSize(id) else 0
    }
    return dimen("status_bar_height") to dimen("navigation_bar_height")
  }

  /** The area the pill may occupy: inside every edge, below the status bar and above the navigation bar. */
  private fun pillLimits(sizePx: Int): Rect {
    val screen = screenBounds()
    val (top, bottom) = systemBarInsets()
    val margin = dp(PILL_EDGE_MARGIN_DP)
    val maxX = (screen.width() - sizePx - margin).coerceAtLeast(margin)
    val maxY = (screen.height() - bottom - sizePx - margin).coerceAtLeast(top + margin)
    return Rect(margin, top + margin, maxX, maxY)
  }

  private val pillPositions by lazy { getSharedPreferences(PILL_PREFS, Context.MODE_PRIVATE) }

  private fun savePillPosition(params: WindowManager.LayoutParams, sizePx: Int) {
    val limits = pillLimits(sizePx)
    val onRight = params.x > (limits.left + limits.right) / 2
    val fraction = if (limits.height() > 0) (params.y - limits.top).toFloat() / limits.height() else 0f
    pillPositions.edit().putBoolean(KEY_PILL_RIGHT, onRight).putFloat(KEY_PILL_Y, fraction.coerceIn(0f, 1f)).apply()
  }

  private fun restorePillPosition(params: WindowManager.LayoutParams, sizePx: Int) {
    val limits = pillLimits(sizePx)
    val onRight = pillPositions.getBoolean(KEY_PILL_RIGHT, true)
    val fraction = pillPositions.getFloat(KEY_PILL_Y, DEFAULT_PILL_Y)
    params.x = if (onRight) limits.right else limits.left
    params.y = (limits.top + fraction * limits.height()).toInt().coerceIn(limits.top, limits.bottom)
  }

  private fun showFloatingPill() {
    if (pillView != null) return
    val wm = windowManager ?: return

    val sizePx = dp(52f)
    val view =
      PillView(this).apply {
        setImageResource(R.drawable.ic_mic_pulse)
        scaleType = ImageView.ScaleType.CENTER_INSIDE
        val pad = (sizePx * 0.24f).toInt()
        setPadding(pad, pad, pad, pad)
        background = buildPillDrawable(isRecording = false)
        contentDescription = getString(R.string.pill_description)
        isClickable = true
        isFocusable = true
        // A plain click (TalkBack double tap, Switch Access, a keyboard) opens the assistant like a tap.
        setOnClickListener { openFloatingAssistant() }
      }
    androidx.core.view.ViewCompat.addAccessibilityAction(view, getString(R.string.pill_action_open)) { _, _ ->
      openFloatingAssistant()
    }
    androidx.core.view.ViewCompat.addAccessibilityAction(view, getString(R.string.pill_action_record)) { _, _ ->
      openFloatingAssistant(record = true)
    }

    val params =
      WindowManager.LayoutParams(
          sizePx,
          sizePx,
          WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
          WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
          PixelFormat.TRANSLUCENT,
        )
        .apply {
          gravity = Gravity.TOP or Gravity.LEFT
        }
    restorePillPosition(params, sizePx)

    attachPillTouchListener(view, params, wm, sizePx)

    runCatching {
      // Arrives small and transparent and opens to full size with a slight overshoot.
      view.alpha = 0f
      view.scaleX = PILL_ENTER_SCALE
      view.scaleY = PILL_ENTER_SCALE
      wm.addView(view, params)
      pillView = view
      pillParams = params
      view.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(PILL_ENTER_MS)
        .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
      scheduleIdleDim(view)
    }
  }

  private fun animationsEnabled(): Boolean =
    android.animation.ValueAnimator.areAnimatorsEnabled()

  /** While the pill records it breathes, so it reads as live even at a glance. */
  private fun startPillPulse(view: View) {
    stopPillPulse(view)
    if (!animationsEnabled()) return
    pillPulseAnimator = android.animation.ValueAnimator.ofFloat(1f, PILL_PULSE_SCALE).apply {
      duration = 560L
      repeatMode = android.animation.ValueAnimator.REVERSE
      repeatCount = android.animation.ValueAnimator.INFINITE
      interpolator = android.view.animation.AccelerateDecelerateInterpolator()
      addUpdateListener {
        val scale = it.animatedValue as Float
        view.scaleX = scale
        view.scaleY = scale
      }
      start()
    }
  }

  private fun stopPillPulse(view: View?) {
    pillPulseAnimator?.cancel()
    pillPulseAnimator = null
    view?.animate()?.scaleX(1f)?.scaleY(1f)?.setDuration(160L)
      ?.setInterpolator(android.view.animation.DecelerateInterpolator())?.start()
  }

  /** After a few seconds untouched the pill fades so it covers less of the app below. */
  private fun scheduleIdleDim(view: View) {
    pillDimRunnable?.let { mainHandler.removeCallbacks(it) }
    val dim = Runnable { view.animate().alpha(PILL_IDLE_ALPHA).setDuration(300L).start() }
    pillDimRunnable = dim
    mainHandler.postDelayed(dim, PILL_IDLE_DIM_MS)
  }

  private fun wakePill(view: View) {
    pillDimRunnable?.let { mainHandler.removeCallbacks(it) }
    pillDimRunnable = null
    view.animate().cancel()
    view.alpha = 1f
  }

  /** The finger presses the pill in; on release it springs back. */
  private fun pressPill(view: View, pressed: Boolean) {
    if (pressed) {
      view.animate().scaleX(PILL_PRESSED_SCALE).scaleY(PILL_PRESSED_SCALE).setDuration(90L)
        .setInterpolator(android.view.animation.DecelerateInterpolator()).start()
    } else {
      view.animate().scaleX(1f).scaleY(1f).setDuration(220L)
        .setInterpolator(android.view.animation.OvershootInterpolator(2f)).start()
    }
  }

  /** On release the pill snaps to the nearer side edge with a short animation, then its position is saved. */
  private fun snapPillToEdge(view: View, params: WindowManager.LayoutParams, wm: WindowManager, sizePx: Int) {
    val limits = pillLimits(sizePx)
    params.y = params.y.coerceIn(limits.top, limits.bottom)
    val target = if (params.x + sizePx / 2 > (limits.left + limits.right + sizePx) / 2) limits.right else limits.left
    pillSnapAnimator?.cancel()
    pillSnapAnimator = android.animation.ValueAnimator.ofInt(params.x, target).apply {
      duration = 260L
      // Lands against the edge with a small give, like a magnet catching it.
      interpolator = android.view.animation.OvershootInterpolator(0.9f)
      addUpdateListener {
        if (pillView !== view) return@addUpdateListener
        params.x = it.animatedValue as Int
        runCatching { wm.updateViewLayout(view, params) }
      }
      addListener(object : android.animation.AnimatorListenerAdapter() {
        override fun onAnimationEnd(animation: android.animation.Animator) {
          if (pillView === view) savePillPosition(params, sizePx)
        }
      })
      start()
    }
  }

  private fun attachPillTouchListener(
    view: PillView,
    params: WindowManager.LayoutParams,
    wm: WindowManager,
    sizePx: Int,
  ) {
    val touchSlopPx = ViewConfiguration.get(this).scaledTouchSlop.toFloat().coerceAtLeast(36f)
    var downRawX = 0f
    var downRawY = 0f
    var startX = 0
    var startY = 0
    var moved = false

    view.setOnTouchListener { touched, event ->
      when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
          wakePill(view)
          pressPill(view, pressed = true)
          pillSnapAnimator?.cancel()
          downRawX = event.rawX
          downRawY = event.rawY
          startX = params.x
          startY = params.y
          moved = false
          isPillRecording = false

          val holdTask = Runnable {
            if (!moved) {
              isPillRecording = openFloatingAssistant()
              if (isPillRecording) {
                view.background = buildPillDrawable(isRecording = true)
                startPillPulse(view)
              }
            }
          }
          pillHoldRunnable = holdTask
          mainHandler.postDelayed(holdTask, 320L)
          true
        }
        MotionEvent.ACTION_MOVE -> {
          val dx = event.rawX - downRawX
          val dy = event.rawY - downRawY
          if (!isPillRecording && (moved || abs(dx) > touchSlopPx || abs(dy) > touchSlopPx)) {
            if (!moved) pressPill(view, pressed = false)
            moved = true
            pillHoldRunnable?.let { mainHandler.removeCallbacks(it) }
            val limits = pillLimits(sizePx)
            params.x = (startX + dx.toInt()).coerceIn(limits.left, limits.right)
            params.y = (startY + dy.toInt()).coerceIn(limits.top, limits.bottom)
            runCatching { wm.updateViewLayout(view, params) }
          }
          true
        }
        MotionEvent.ACTION_UP,
        MotionEvent.ACTION_CANCEL -> {
          pillHoldRunnable?.let { mainHandler.removeCallbacks(it) }
          pillHoldRunnable = null

          if (isPillRecording) {
            isPillRecording = false
            view.background = buildPillDrawable(isRecording = false)
            stopPillPulse(view)
          } else if (moved) {
            snapPillToEdge(view, params, wm, sizePx)
          } else {
            pressPill(view, pressed = false)
            if (event.actionMasked == MotionEvent.ACTION_UP) {
              // Goes through the click listener, so accessibility services see the same click.
              touched.performClick()
            }
          }
          scheduleIdleDim(view)
          true
        }
        else -> false
      }
    }
  }

  private fun removeFloatingPill(animate: Boolean = true) {
    pillHoldRunnable?.let { mainHandler.removeCallbacks(it) }
    pillHoldRunnable = null
    pillDimRunnable?.let { mainHandler.removeCallbacks(it) }
    pillDimRunnable = null
    pillSnapAnimator?.cancel()
    pillSnapAnimator = null
    pillPulseAnimator?.cancel()
    pillPulseAnimator = null
    val wm = windowManager
    // Only one pill leaves at a time: an older one still fading goes now (or when the service stops).
    if (!animate || pillView != null) pillExiting?.let { leaving ->
      leaving.animate().cancel()
      runCatching { wm?.removeView(leaving) }
      pillExiting = null
    }
    val view = pillView ?: return
    pillView = null
    pillParams = null
    view.setOnTouchListener(null)
    view.animate().cancel()
    if (animate && animationsEnabled() && view.isAttachedToWindow) {
      // Shrinks and fades before the window goes, instead of vanishing mid-frame.
      pillExiting = view
      view.animate().alpha(0f).scaleX(PILL_ENTER_SCALE).scaleY(PILL_ENTER_SCALE).setDuration(PILL_EXIT_MS)
        .setInterpolator(android.view.animation.AccelerateInterpolator())
        .withEndAction {
          if (pillExiting === view) {
            pillExiting = null
            runCatching { wm?.removeView(view) }
          }
        }
        .start()
    } else {
      runCatching { wm?.removeView(view) }
    }
  }

  private fun buildPillDrawable(isRecording: Boolean): GradientDrawable {
    val strokePx = dp(1f)
    return GradientDrawable().apply {
      shape = GradientDrawable.OVAL
      setColor(
        ContextCompat.getColor(
          this@PingAutoSendAccessibilityService,
          if (isRecording) R.color.insto_signal else R.color.insto_surface_translucent,
        )
      )
      setStroke(
        strokePx,
        ContextCompat.getColor(
          this@PingAutoSendAccessibilityService,
          if (isRecording) R.color.insto_on_signal else R.color.insto_accent,
        ),
      )
    }
  }

  companion object {
    private const val PILL_PREFS = "insto_floating_pill"
    private const val KEY_PILL_RIGHT = "right_edge"
    private const val KEY_PILL_Y = "y_fraction"
    private const val DEFAULT_PILL_Y = 0.3f
    private const val PILL_EDGE_MARGIN_DP = 8f
    private const val PILL_IDLE_DIM_MS = 4_000L
    private const val PILL_IDLE_ALPHA = 0.45f
    private const val PILL_ENTER_SCALE = 0.6f
    private const val PILL_ENTER_MS = 280L
    private const val PILL_EXIT_MS = 160L
    private const val PILL_PRESSED_SCALE = 0.88f
    private const val PILL_PULSE_SCALE = 1.1f
    private const val FIRST_POLL_MS = 450L
    private const val POLL_MS = 180L
    private val AUDIO_CONTROL_IDS = listOf("audio", "waveform", "seekbar", "play_button", "play_btn")
    private val AUDIO_CONTROL_LABELS = setOf("reproducir", "play", "pausar", "pause", "reproducir audio", "play audio")
    private const val EVENT_DEBOUNCE_MS = 60L
    /** Weak (1.58.0): a service the system destroyed without [onDestroy] or [onUnbind] cannot stay retained here. */
    @Volatile private var connectedRef: java.lang.ref.WeakReference<PingAutoSendAccessibilityService>? = null
    private val connectedInstance: PingAutoSendAccessibilityService? get() = connectedRef?.get()

    /** The connected service, for tests that drive it. */
    @androidx.annotation.VisibleForTesting
    internal fun connectedForTest(): PingAutoSendAccessibilityService? = connectedInstance

    fun isConnected(): Boolean = connectedInstance != null

    /** Android may require reconnecting a service installed before capture support was added. */
    fun needsReactivationForImages(): Boolean = connectedInstance?.screenshotPermission == false

    internal fun launchPanel(
      context: Context,
      action: String,
      capture: Boolean = true,
      waitMs: Long = ScreenCapture.WAIT_MS,
      shouldOpen: () -> Boolean = { true },
      onOpened: () -> Unit = {},
    ): Boolean {
      val screenInteractiveAtLaunch = context.getSystemService(PowerManager::class.java)?.isInteractive == true
      val id = ScreenCapture.begin(waitMs)
      var opened = false
      fun open(bitmap: android.graphics.Bitmap?): Boolean {
        if (opened) {
          bitmap?.recycle()
          return false
        }
        opened = true
        if (!ScreenCapture.isCurrent(id) || !shouldOpen()) {
          ScreenCapture.clear(id)
          bitmap?.recycle()
          onOpened()
          return false
        }
        ScreenCapture.complete(id, bitmap)
        return try {
          context.startActivity(Intent(context, AssistActivity::class.java).apply {
            this.action = action
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            putExtra(AssistActivity.EXTRA_SCREEN_INVOCATION, id)
            putExtra(AssistActivity.EXTRA_SCREEN_INTERACTIVE_AT_LAUNCH, screenInteractiveAtLaunch)
          })
          true
        } catch (_: RuntimeException) {
          ScreenCapture.clear(id)
          connectedInstance?.let { EyesFreeFeedbackManager.playErrorCue(context, it.cachedPrefs.eyesFreeAudioCues) }
          android.widget.Toast.makeText(context, R.string.pill_open_failed, android.widget.Toast.LENGTH_LONG).show()
          false
        } finally {
          onOpened()
        }
      }
      val service = connectedInstance?.takeUnless { it.bankingPause }
      if (capture && service?.screenshotPermission == true &&
        service.checkingScreenshot == null && ScreenCapture.waiting(id) && !ScreenCapture.panelVisible &&
        ScreenCapture.unlocked(context)) {
        service.captureBeforePanel(id) { open(it) }
        return true
      }
      return open(null)
    }

    fun requestTextSend(pkg: String, request: Long) {
      val service = connectedInstance?.takeUnless { it.bankingPause } ?: return
      service.mainHandler.post {
        if (AutoSendCoordinator.isArmedFor(pkg) && AutoSendCoordinator.requestId == request) {
          service.scheduleTextSendPoll(pkg, request)
        }
      }
    }

    fun prepareShareSend(pkg: String, request: Long) {
      val service = connectedInstance ?: return
      if (!AutoSendCoordinator.isArmedFor(pkg) || AutoSendCoordinator.requestId != request) return
      // Record existing window identities before startActivity, never infer freshness from a later event alone.
      val ids = runCatching {
        val current = service.windows.map { it.id }.toMutableSet()
        service.rootInActiveWindow?.let { root ->
          try { current.add(root.windowId) } finally { root.recycle() }
        }
        current.filter { it >= 0 }.toSet()
      }.getOrNull()
      AutoSendCoordinator.prepareShareLaunch(request, ids)
    }

    fun requestShareSend(pkg: String, request: Long) {
      val service = connectedInstance?.takeUnless { it.bankingPause } ?: return
      service.mainHandler.post {
        if (AutoSendCoordinator.isArmedFor(pkg) && AutoSendCoordinator.requestId == request) {
          service.scheduleShareSendPoll(pkg, request)
        }
      }
    }

    /** Starts the ChatGPT handoff [id] ([ChatGptHandoff]); false without a connected service. */
    fun startChatGptHandoff(id: Long): Boolean {
      val service = connectedInstance?.takeUnless { it.bankingPause } ?: return false
      service.mainHandler.post { if (ChatGptHandoff.pending?.id == id) service.chatGpt.start(id) }
      return true
    }

    /**
     * Modo bancario: the connected instance quiets down and calls [disableSelf] on its own thread; [done] gets whether
     * the call was made. False without a connected instance (or one already pausing): [done] is not called.
     */
    fun enterBankingPause(done: (Boolean) -> Unit): Boolean {
      val service = connectedInstance?.takeUnless { it.bankingPause } ?: return false
      service.mainHandler.post { done(service.pauseForBankingMode()) }
      return true
    }

    fun isEnabled(context: Context): Boolean {
      val expected = ComponentName(context, PingAutoSendAccessibilityService::class.java)
      val enabledServices =
        Settings.Secure.getString(
          context.contentResolver,
          Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
        ) ?: return false

      val splitter = TextUtils.SimpleStringSplitter(':')
      splitter.setString(enabledServices)
      while (splitter.hasNext()) {
        val component = ComponentName.unflattenFromString(splitter.next())
        if (component == expected) {
          return true
        }
      }
      return false
    }
  }
}

/**
 * The floating pill: an [ImageView] whose touch listener ends a tap in [performClick], so accessibility services see
 * the same click (1.58.0, lint ClickableViewAccessibility). Looks and behaves as before.
 */
private class PillView(context: android.content.Context) : ImageView(context) {
  override fun performClick(): Boolean = super.performClick()
}
