package com.example.assist

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.graphics.Rect
import android.os.Handler
import android.os.SystemClock
import android.util.TypedValue
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.example.audio.EyesFreeFeedbackManager

/**
 * WhatsApp's automation inside the accessibility service: the armed text and audio sends (their poll, the one touch on
 * Send, the share's confirmation steps and the check that the chat shows the message sent), the native PTT lock and
 * the selectors check after an update. Moved out of [PingAutoSendAccessibilityService], which keeps the service's
 * lifecycle, the key and window events, the pill and the ChatGPT handoff.
 *
 * Fail closed, as before: nothing is touched unless [AutoSendCoordinator] is armed for that package and request, and
 * every posted tick, gesture callback and confirmation check returns as soon as the coordinator moved to another request
 * or disarmed. While the service is paused for Modo banco ([paused]) no poll or confirmation is scheduled.
 */
internal class WhatsAppAutoSender(
  private val service: AccessibilityService,
  private val handler: Handler,
  /** Modo bancario: the service quieted down; nothing new is scheduled. */
  private val paused: () -> Boolean,
  /** «Avisos sonoros» of the preferences, read when a cue plays. */
  private val audioCues: () -> Boolean,
  /** Back to the app that was in front before WhatsApp, after a confirmed send. */
  private val boomerang: (String?) -> Unit,
) {
  /**
   * An event of a package the coordinator is armed for: a share window is noted, a pending check is brought forward,
   * and otherwise the armed action (the Send touch or the PTT lock) looks at the active window.
   */
  fun onArmedEvent(event: AccessibilityEvent, pkg: String) {
    if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && AutoSendCoordinator.expectedAudioFileName != null) {
      AutoSendCoordinator.observeShareWindow(pkg, event.className?.toString(), event.eventTime, event.windowId)
    }
    if (AutoSendCoordinator.expectedText != null || AutoSendCoordinator.expectedAudioFileName != null) {
      // Explicit successful launches drive the check; an event from the armed package only brings it forward.
      kickPoll()
      return
    }
    val root = service.rootInActiveWindow ?: return
    try {
      if (root.packageName?.toString() != pkg) return
      when (AutoSendCoordinator.currentMode()) {
        ArmedActionMode.CLICK_SEND -> handleAutoClickSend(root, pkg)
        ArmedActionMode.NATIVE_PTT_LOCK -> handleNativePttLock(root, pkg)
      }
    } finally {
      @Suppress("DEPRECATION")
      root.recycle()
    }
  }

  /** Window ids on screen now, recorded before a share is launched: freshness is never inferred from an event alone. */
  fun currentWindowIds(): Set<Int>? = runCatching {
    val current = service.windows.map { it.id }.toMutableSet()
    service.rootInActiveWindow?.let { root ->
      try { current.add(root.windowId) } finally {
        @Suppress("DEPRECATION")
        root.recycle()
      }
    }
    current.filter { it >= 0 }.toSet()
  }.getOrNull()

  private var autoSendPoll: Runnable? = null
  private var pollingRequestId = -1L
  private var textAttempt: TextSendAttempt? = null
  private var shareAttempt: ShareSendAttempt? = null
  private var nextPollAt = 0L

  /** «$pkg@$versionCode» already looked at, or not to be looked at, in this process. */
  private val selectorSettled: MutableSet<String> = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap())
  @Volatile private var nextSelectorLook = 0L

  /**
   * Selectors check without sending (1.43.0): when the person opens a WhatsApp chat whose version has no confirmed send
   * yet, after an update, Insto looks once for the message box and the Send or microphone button and records whether
   * it found them. It reads only which controls exist; it touches nothing, keeps no text and never opens WhatsApp.
   */
  fun maybeCheckSelectors(pkg: String, className: String?) {
    if (AutoSendMetrics.Flavor.of(pkg) == null) return
    val now = SystemClock.elapsedRealtime()
    if (now < nextSelectorLook) return
    nextSelectorLook = now + 3_000L
    val app = service.applicationContext
    com.example.BackgroundScope.submit(com.example.WorkPriority.MAINTENANCE, "selectors:$pkg") {
      val store = AutoSendMetricsStore(app)
      val installed = AutoSendMetricsStore.versionCode(app, pkg) ?: return@submit
      val key = "$pkg@$installed"
      if (key in selectorSettled) return@submit
      val version = runCatching { store.pendingSelectorCheck(pkg) }.getOrNull()
      if (version == null) { selectorSettled += key; return@submit }
      // The chat's controls appear a moment after the window: look once it settled.
      handler.postDelayed({ runCatching { inspectSelectors(pkg, className, version, key) } }, 700L)
    }
  }

  private fun inspectSelectors(pkg: String, className: String?, version: Long, key: String) {
    if (key in selectorSettled || AutoSendCoordinator.isArmedFor(pkg)) return
    val root = service.rootInActiveWindow ?: return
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
    AutoSendMetricsStore(service).recordSelectorCheck(pkg, version, found)
    if (!found) com.example.phone.CapabilityHealthRuntime.current()?.report("whatsapp.autosend",
      com.example.phone.HealthCode.LIMITED, stage = com.example.phone.HealthStage.DISPATCH)
  }

  private fun schedulePoll(poll: Runnable, delay: Long) {
    handler.removeCallbacks(poll)
    if (paused()) return
    nextPollAt = SystemClock.uptimeMillis() + delay
    handler.postDelayed(poll, delay)
  }

  /** Runs the pending check soon after WhatsApp changed its window, instead of waiting for the next fixed tick. */
  fun kickPoll() {
    val poll = autoSendPoll ?: return
    if (pollingRequestId != AutoSendCoordinator.requestId) return
    if (nextPollAt - SystemClock.uptimeMillis() > EVENT_DEBOUNCE_MS) schedulePoll(poll, EVENT_DEBOUNCE_MS)
  }

  fun scheduleTextSendPoll(pkg: String, request: Long) {
    if (pollingRequestId == request) return
    textAttempt = TextSendAttempt(request)
    scheduleSendPoll(pkg, request, { AutoSendCoordinator.textLaunchCommittedRequestId },
      "No se pudo acceder al chat visible de WhatsApp.") { root -> tryTextTouch(root, pkg, request) }
  }

  fun scheduleShareSendPoll(pkg: String, request: Long) {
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
    autoSendPoll?.let { handler.removeCallbacks(it) }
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
  fun dropSendPoll() {
    autoSendPoll?.let { handler.removeCallbacks(it) }
    autoSendPoll = null
    pollingRequestId = -1L
    textAttempt = null
    shareAttempt = null
  }

  /** The keyboard can own service.rootInActiveWindow; also inspect the focused application window. */
  private fun withWhatsAppWindow(pkg: String, action: (AccessibilityNodeInfo) -> Unit): Boolean {
    val primary = service.rootInActiveWindow
    if (primary != null) {
      try {
        if (primary.packageName?.toString() == pkg) { action(primary); return true }
      } finally { primary.recycle() }
    }
    for (window in service.windows.orEmpty().sortedByDescending { it.layer }) {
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

  private fun finish(request: Long, outcome: AutoSendMetrics.Outcome) = AutoSendCoordinator.finishReport(service, request, outcome)

  private fun tryTextTouch(root: AccessibilityNodeInfo, pkg: String, request: Long) {
    val text = AutoSendCoordinator.expectedText ?: return
    // 1.113.0: the whole message is compared. With the usual limit nothing over 512 characters could ever match.
    val tree = AccessibilityUiTree(root, AccessibilityUiTree.limitFor(text))
    if (!matchesArmedRecipient(tree, pkg)) {
      fail(request, "El nombre o número del chat no coincide con el contacto configurado.", AutoSendMetrics.Outcome.RECIPIENT_MISMATCH)
      return
    }
    val composer = WhatsAppSelectors.composer(tree, pkg, text)
    if (composer.node?.text != text) {
      fail(request, if (AutoSendGuard.cutText(text, composer.node?.text)) AutoSendGuard.CUT
        else "No se pudo verificar el mensaje en el cuadro de WhatsApp.",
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
    if (!bounds.intersect(0, 0, service.resources.displayMetrics.widthPixels, service.resources.displayMetrics.heightPixels) ||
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
    val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        confirmTextSubmitted(pkg, request, text, phone, name, boomerang, returnPkg)
      }
      override fun onCancelled(gestureDescription: GestureDescription?) {
        finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
        showUnconfirmedTextHint()
      }
    }, handler)
    if (!accepted) { finish(request, AutoSendMetrics.Outcome.UNCERTAIN); showUnconfirmedTextHint() }
  }

  private fun confirmTextSubmitted(pkg: String, request: Long, text: String, phone: String,
    name: String?, boomerang: Boolean, returnPkg: String?) {
    if (paused()) return
    val deadline = SystemClock.elapsedRealtime() + 3_000
    val check = object : Runnable {
      override fun run() {
        if (AutoSendCoordinator.requestId != request) return
        var cleared = false
        withWhatsAppWindow(pkg) { root ->
          val tree = AccessibilityUiTree(root, AccessibilityUiTree.limitFor(text))
          if (matchesRecipient(tree, pkg, phone, name, true)) {
            val composer = WhatsAppSelectors.composer(tree, pkg, text)
            cleared = WhatsAppSelectors.composerCleared(composer, text)
          }
        }
        if (cleared) {
          finish(request, AutoSendMetrics.Outcome.CONFIRMED)
          EyesFreeFeedbackManager.playSentCue(service, audioCues())
          if (boomerang) boomerang(returnPkg)
        } else if (SystemClock.elapsedRealtime() < deadline) handler.postDelayed(this, POLL_MS)
        else { finish(request, AutoSendMetrics.Outcome.UNCERTAIN); showUnconfirmedTextHint() }
      }
    }
    handler.postDelayed(check, 250L)
  }

  private fun showUnconfirmedTextHint() {
    android.widget.Toast.makeText(service,
      "No se pudo confirmar el envío. No se repetirá el toque para evitar duplicados.",
      android.widget.Toast.LENGTH_LONG).show()
  }

  fun handleAutoClickSend(root: AccessibilityNodeInfo, pkg: String) {
    val request = AutoSendCoordinator.requestId
    if (AutoSendCoordinator.expectsImageCaption && !ScreenCapture.unlocked(service)) {
      AutoSendCoordinator.finishUnsent(service, request)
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
        if (!ScreenCapture.unlocked(service) || button.windowId != root.windowId) return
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
    if (!bounds.intersect(0, 0, service.resources.displayMetrics.widthPixels, service.resources.displayMetrics.heightPixels) || bounds.width() < 8 || bounds.height() < 8) return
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
    val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        if (keepUntilSubmitted) {
          if (AutoSendCoordinator.requestId == request && AutoSendCoordinator.isArmedFor(pkg)) shareAttempt?.sendCompleted(request)
        } else if (phone != null) confirmShareSubmitted(pkg, request, phone, name, boomerang, returnPkg, imageCaption)
        else {
          EyesFreeFeedbackManager.playSentCue(service, audioCues())
          if (boomerang) boomerang(returnPkg)
        }
      }
      override fun onCancelled(gestureDescription: GestureDescription?) {
        if (AutoSendCoordinator.requestId != request) return
        finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
        AutoSendCoordinator.disarm()
        showUnconfirmedTextHint()
      }
    }, handler)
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
      EyesFreeFeedbackManager.playSentCue(service, audioCues())
      if (boomerang) boomerang(returnPkg)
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
    if (!bounds.intersect(0, 0, service.resources.displayMetrics.widthPixels, service.resources.displayMetrics.heightPixels) || bounds.width() < 8 || bounds.height() < 8) return true
    if (attempt.hasConfirmed && !postConfirmation) return true // Same old confirmation still on screen.
    if (!ShareConfirmationPolicy.isConfirmationLabel(label)) {
      touchFinalShareSend(bounds, pkg, request, root.windowId, surface, strategy)
      return true
    }
    if (!attempt.beginConfirmation(request, root.windowId, true, surface)) return true
    AutoSendCoordinator.reportFor(request)?.apply { this.strategy = strategy; touched = true }
    val path = Path().apply { moveTo(bounds.exactCenterX(), bounds.exactCenterY()) }
    val gesture = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(path, 0, 70)).build()
    val accepted = service.dispatchGesture(gesture, object : AccessibilityService.GestureResultCallback() {
      override fun onCompleted(gestureDescription: GestureDescription?) {
        if (AutoSendCoordinator.requestId == request && AutoSendCoordinator.isArmedFor(pkg)) attempt.confirmationCompleted(request)
      }
      override fun onCancelled(gestureDescription: GestureDescription?) {
        finish(request, AutoSendMetrics.Outcome.UNCERTAIN)
        if (AutoSendCoordinator.requestId == request) AutoSendCoordinator.disarm()
        showUnconfirmedTextHint()
      }
    }, handler)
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
    if (paused()) return
    val deadline = SystemClock.elapsedRealtime() + 3_000
    val check = object : Runnable {
      override fun run() {
        if (AutoSendCoordinator.requestId != request) return
        if (imageCaption != null && !ScreenCapture.unlocked(service)) {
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
          EyesFreeFeedbackManager.playSentCue(service, audioCues())
          if (boomerang) boomerang(returnPkg)
        } else if (SystemClock.elapsedRealtime() < deadline) handler.postDelayed(this, POLL_MS)
        else { finish(request, AutoSendMetrics.Outcome.UNCERTAIN); showUnconfirmedTextHint() }
      }
    }
    handler.postDelayed(check, 250L)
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

  fun handleNativePttLock(root: AccessibilityNodeInfo, pkg: String) {
    val micNode = WhatsAppSelectors.voiceMic(AccessibilityUiTree(root), pkg).node ?: return
    val bounds = micNode.bounds.toRect()

    if (bounds.width() <= 0 || bounds.height() <= 0) return

    // Disarm immediately so we only trigger the native mic lock gesture once
    AutoSendCoordinator.disarm()

    val startX = bounds.exactCenterX()
    val startY = bounds.exactCenterY()
    val slideOffsetPx =
      TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 84f, service.resources.displayMetrics)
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
    service.dispatchGesture(
      gesture,
      object : AccessibilityService.GestureResultCallback() {
        override fun onCompleted(gestureDescription: GestureDescription?) {
          EyesFreeFeedbackManager.playStartCue(
            service,
            audioCues(),
          )
        }
      },
      null,
    )
  }

  private companion object {
    const val FIRST_POLL_MS = 450L
    const val POLL_MS = 180L
    val AUDIO_CONTROL_IDS = listOf("audio", "waveform", "seekbar", "play_button", "play_btn")
    val AUDIO_CONTROL_LABELS = setOf("reproducir", "play", "pausar", "pause", "reproducir audio", "play audio")
    const val EVENT_DEBOUNCE_MS = 60L
  }
}
