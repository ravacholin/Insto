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
  /** The floating pill's window, gestures and animations ([FloatingPillOverlay]); when it shows is decided here. */
  private val pill by lazy {
    FloatingPillOverlay(this, mainHandler, { windowManager }) { record -> openFloatingAssistant(record) }
  }
  /** WhatsApp's armed sends, the PTT lock and the selectors check ([WhatsAppAutoSender]). */
  private val whatsApp = WhatsAppAutoSender(this, mainHandler, paused = { bankingPause },
    audioCues = { cachedPrefs.eyesFreeAudioCues }, boomerang = ::scheduleBoomerangReturn)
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
  private var fullscreenCheck: Runnable? = null
  @Volatile private var foregroundIsFullscreen = false

  @Volatile private var checkingScreenshot: String? = null
  private var screenshotPermission: Boolean? = null
  /**
   * Modo bancario: this instance quieted down and asked Android to disable it ([pauseForBankingMode]). From then on it
   * reads no event, holds no key, shows no pill and starts no automation until the system unbinds it.
   */
  @Volatile private var bankingPause = false

  /** Which events Android delivers: only window changes, unless something is armed ([AccessibilityEventScope]). */
  private val events = AccessibilityEventScope(apply = { wide -> requestEvents(this, wide) },
    busy = { !bankingPause && (AutoSendCoordinator.armedMillisLeft() > 0 || ChatGptHandoff.pending != null) })
  private val settleEvents = Runnable { events.sync() }

  /**
   * Something was armed or ended. The wide set is asked for right here, before the other app opens; the return to rest
   * waits for the current step (the touch that follows a disarm) and also comes when an armed window runs out.
   */
  private fun automationChanged() {
    mainHandler.removeCallbacks(settleEvents)
    val left = AutoSendCoordinator.armedMillisLeft()
    if (left > 0 || ChatGptHandoff.pending != null) events.sync()
    mainHandler.postDelayed(settleEvents, left)
  }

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
    AutomationArmed.listener = { connectedInstance?.automationChanged() }
    events.connected()
    // Something armed before this connection also ends, or runs out, with it.
    automationChanged()
  }

  /**
   * Modo bancario (main thread): the same releases as [onInterrupt] and [onDestroy] (polls, the held volume key, the
   * WhatsApp window, the ChatGPT handoff, the posted checks and gestures' follow-ups, the pending capture and the pill),
   * then [disableSelf]. Sends already dispatched are not repeated, and deliveries owned elsewhere (the outbox, the
   * agent) are not touched. False when Android refused the call: the service then goes on as before.
   */
  private fun pauseForBankingMode(): Boolean {
    bankingPause = true
    whatsApp.dropSendPoll()
    dropVolumeHold()
    volumeHoldTriggered = false
    AutoSendCoordinator.disarm()
    chatGpt.stop()
    dropFullscreenCheck()
    mainHandler.removeCallbacksAndMessages(null)
    checkingScreenshot = null
    ScreenCapture.clear()
    pill.remove(animate = false)
    events.sync()
    val called = runCatching { disableSelf(); true }.getOrDefault(false)
    if (!called) {
      bankingPause = false
      automationChanged()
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
      whatsApp.maybeCheckSelectors(pkg, event.className?.toString())
    }

    // Strict Zero-Trust gate: never act on any window unless explicitly armed for WhatsApp
    if (!AutoSendCoordinator.isArmedFor(pkg)) return
    whatsApp.onArmedEvent(event, pkg)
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
    whatsApp.dropSendPoll()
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
    pill.remove(animate = false)
    return super.onUnbind(intent)
  }

  private fun releaseConnection() {
    if (connectedRef?.get().let { it == null || it === this }) connectedRef = null
  }

  override fun onDestroy() {
    whatsApp.dropSendPoll()
    chatGpt.stop()
    dropVolumeHold()
    releaseConnection()
    dropFullscreenCheck()
    // The service is going away: no exit animation, the window must be gone now.
    pill.remove(animate = false)
    // Confirmation checks and the return to the previous app were posted without a handle: drop them with the service.
    mainHandler.removeCallbacksAndMessages(null)
    serviceScope.cancel()
    super.onDestroy()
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
    if (bankingPause) { pill.remove(animate = false); return }
    val prefs = cachedPrefs
    val shouldShow =
      when (prefs.floatingPillMode) {
        FloatingPillMode.OFF -> false
        FloatingPillMode.ALWAYS_ON -> true
        FloatingPillMode.ALWAYS_EXCEPT_FULLSCREEN -> !foregroundIsFullscreen
      }

    if (shouldShow) {
      pill.show()
    } else {
      pill.remove()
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
    val screen = pill.screenBounds()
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

  companion object {
    /** Weak (1.58.0): a service the system destroyed without [onDestroy] or [onUnbind] cannot stay retained here. */
    @Volatile private var connectedRef: java.lang.ref.WeakReference<PingAutoSendAccessibilityService>? = null
    private val connectedInstance: PingAutoSendAccessibilityService? get() = connectedRef?.get()

    /** The connected service, for tests that drive it. */
    @androidx.annotation.VisibleForTesting
    internal fun connectedForTest(): PingAutoSendAccessibilityService? = connectedInstance

    fun isConnected(): Boolean = connectedInstance != null

    /** At rest: which window is in front (boomerang, Modo banco, the selectors check) and what covers the screen. */
    internal const val REST_EVENTS = AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED or AccessibilityEvent.TYPE_WINDOWS_CHANGED
    /** With something armed: the same set the service declares. */
    internal const val ARMED_EVENTS = REST_EVENTS or AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED or
      AccessibilityEvent.TYPE_VIEW_CLICKED or AccessibilityEvent.TYPE_VIEW_TEXT_CHANGED

    /** Only the event types change: flags, capabilities and keys are what Android has. False when it refused. */
    @Volatile @androidx.annotation.VisibleForTesting
    internal var requestEvents: (AccessibilityService, Boolean) -> Boolean = ::askAndroidForEvents

    internal fun askAndroidForEvents(service: AccessibilityService, wide: Boolean): Boolean = runCatching {
      val info = service.serviceInfo ?: return@runCatching false
      info.eventTypes = if (wide) ARMED_EVENTS else REST_EVENTS
      service.serviceInfo = info
      // Android keeps the previous one without saying so when it does not take the change.
      service.serviceInfo?.eventTypes == info.eventTypes
    }.getOrDefault(false)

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
          service.whatsApp.scheduleTextSendPoll(pkg, request)
        }
      }
    }

    fun prepareShareSend(pkg: String, request: Long) {
      val service = connectedInstance ?: return
      if (!AutoSendCoordinator.isArmedFor(pkg) || AutoSendCoordinator.requestId != request) return
      // Record existing window identities before startActivity, never infer freshness from a later event alone.
      val ids = service.whatsApp.currentWindowIds()
      AutoSendCoordinator.prepareShareLaunch(request, ids)
    }

    fun requestShareSend(pkg: String, request: Long) {
      val service = connectedInstance?.takeUnless { it.bankingPause } ?: return
      service.mainHandler.post {
        if (AutoSendCoordinator.isArmedFor(pkg) && AutoSendCoordinator.requestId == request) {
          service.whatsApp.scheduleShareSendPoll(pkg, request)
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
