package com.example.assist

import android.os.SystemClock

enum class ArmedActionMode {
  CLICK_SEND,
  NATIVE_PTT_LOCK,
}

/**
 * Coordinates short-lived, explicit automation windows between PingAssist and the optional
 * PingAutoSendAccessibilityService.
 */
object AutoSendCoordinator {

  @Volatile var requestId: Long = 0
    private set

  @Volatile var armedAtUptimeMs: Long = 0
    private set

  @Volatile var textLaunchCommittedRequestId: Long = -1
    private set
  @Volatile var shareLaunchCommittedRequestId: Long = -1
    private set
  @Volatile private var shareLaunchPreparedRequestId: Long = -1
  @Volatile private var shareLaunchStartedAtUptimeMs: Long = -1
  @Volatile private var sharePrelaunchWindows: Set<Int>? = null
  @Volatile private var freshShareWindows: Set<Int> = emptySet()
  @Volatile var audioPreviewRequestId: Long = -1
    private set
  @Volatile var audioPreviewWindowId: Int = -1
    private set
  @Volatile var textWaitReason: String = "Esperando el chat de WhatsApp."

  private const val DEFAULT_ARM_WINDOW_MS = 10_000L

  @Volatile private var armedUntilElapsedMs: Long = 0L

  @Volatile private var expectedPackage: String? = null

  @Volatile private var armedMode: ArmedActionMode = ArmedActionMode.CLICK_SEND

  @Volatile private var boomerangEnabled: Boolean = false

  @Volatile var recipientName: String? = null
    private set
  @Volatile var recipientPhone: String? = null
    private set
  @Volatile var expectedAudioFileName: String? = null
    private set
  @Volatile var expectedAttachmentCaption: String? = null
    private set
  @Volatile var expectsImageCaption: Boolean = false
    private set
  @Volatile var expectedText: String? = null
    private set

  @Volatile private var returnPackageName: String? = null

  @Volatile var lastKnownForegroundPackage: String? = null

  /**
   * Outcome bookkeeping of one automatic send, kept after [disarm] because confirmation arrives later. Holds no
   * content: only the package, the kind and selector strategy ids. Exactly one outcome is recorded per request.
   */
  class Report(val request: Long, val packageName: String, val kind: AutoSendMetrics.Kind, val onConfirmed: (() -> Unit)? = null) {
    @Volatile var strategy: String? = null
    /** The last reason a check could not proceed, recorded if the request ends without a touch. */
    @Volatile var failure: AutoSendMetrics.Outcome? = null
    /** A send or confirmation gesture was dispatched: from then on the result can only be confirmed or uncertain. */
    @Volatile var touched: Boolean = false
    private val finished = java.util.concurrent.atomic.AtomicBoolean(false)
    fun finish(): Boolean = finished.compareAndSet(false, true)
  }

  @Volatile var report: Report? = null
    private set

  fun reportFor(request: Long): Report? = report?.takeIf { it.request == request }

  fun arm(
    targetPackage: String,
    mode: ArmedActionMode = ArmedActionMode.CLICK_SEND,
    boomerangReturn: Boolean = false,
    durationMs: Long = DEFAULT_ARM_WINDOW_MS,
    recipientName: String? = null,
    recipientPhone: String? = null,
    expectedText: String? = null,
    expectedAudioFileName: String? = null,
    returnPackage: String? = null,
    expectedAttachmentCaption: String? = null,
    expectsImageCaption: Boolean = false,
    onConfirmed: (() -> Unit)? = null,
  ): Boolean {
    // A Send touch is armed only for a known chat and a known payload (no more "legacy" arming without them).
    if (mode == ArmedActionMode.CLICK_SEND && !AutoSendGuard.canArmClickSend(recipientPhone, expectedText, expectedAudioFileName)) {
      disarm()
      return false
    }
    requestId++
    textLaunchCommittedRequestId = -1
    shareLaunchCommittedRequestId = -1
    shareLaunchPreparedRequestId = -1
    shareLaunchStartedAtUptimeMs = -1
    sharePrelaunchWindows = null
    freshShareWindows = emptySet()
    audioPreviewRequestId = -1
    audioPreviewWindowId = -1
    textWaitReason = "Esperando el chat de WhatsApp."
    armedAtUptimeMs = SystemClock.uptimeMillis()
    this.recipientName = recipientName
    this.recipientPhone = recipientPhone
    this.expectedAttachmentCaption = expectedAttachmentCaption
    this.expectsImageCaption = expectsImageCaption
    this.expectedText = expectedText
    this.expectedAudioFileName = expectedAudioFileName
    expectedPackage = targetPackage
    armedMode = mode
    boomerangEnabled = boomerangReturn
    returnPackageName = if (boomerangReturn) returnPackage ?: lastKnownForegroundPackage else null
    armedUntilElapsedMs = SystemClock.elapsedRealtime() + durationMs
    report = if (mode == ArmedActionMode.CLICK_SEND && (expectedText != null || expectedAudioFileName != null)) {
      val kind = when {
        expectedText != null -> AutoSendMetrics.Kind.TEXT
        expectedAudioFileName?.startsWith("instinct_") == true -> AutoSendMetrics.Kind.AUDIO
        else -> AutoSendMetrics.Kind.FILE
      }
      Report(requestId, targetPackage, kind, onConfirmed)
    } else null
    // Before the caller opens WhatsApp: its first event already finds the service listening.
    AutomationArmed.changed()
    return true
  }

  fun markTextLaunchCommitted(request: Long) {
    if (requestId == request && expectedText != null) textLaunchCommittedRequestId = request
  }

  fun markShareLaunchCommitted(request: Long) {
    if (requestId == request && expectedAudioFileName != null) {
      shareLaunchCommittedRequestId = request
    }
  }

  fun prepareShareLaunch(request: Long, windowIds: Set<Int>?) {
    if (requestId == request && shareLaunchCommittedRequestId != request) {
      sharePrelaunchWindows = windowIds?.toSet()
      shareLaunchStartedAtUptimeMs = SystemClock.uptimeMillis()
      shareLaunchPreparedRequestId = request
    }
  }

  fun observeShareWindow(packageName: String, className: String?, eventTime: Long, windowId: Int) {
    if (!isArmedFor(packageName) || !AutoSendGuard.freshShareWindowMatches(requestId,
        shareLaunchPreparedRequestId, shareLaunchStartedAtUptimeMs, eventTime, windowId,
        sharePrelaunchWindows)) return
    // Events may be created/delivered inside startActivity. Remember them now; sending
    // still requires markShareLaunchCommitted after startActivity returns successfully.
    freshShareWindows = freshShareWindows + windowId
    if (className?.endsWith(".AudioPreviewActivity") == true) {
      audioPreviewRequestId = requestId
      audioPreviewWindowId = windowId
    }
  }

  fun isFreshShareWindow(request: Long, windowId: Int): Boolean =
    requestId == request && shareLaunchCommittedRequestId == request && windowId in freshShareWindows

  fun isArmedFor(packageName: String?): Boolean {
    if (packageName == null) return false
    val until = armedUntilElapsedMs
    val expected = expectedPackage ?: return false
    if (SystemClock.elapsedRealtime() > until) {
      disarm()
      return false
    }
    return packageName == expected
  }

  fun currentMode(): ArmedActionMode = armedMode

  fun shouldBoomerangReturn(): Boolean = boomerangEnabled

  fun consumeReturnPackage(): String? {
    val pkg = returnPackageName
    returnPackageName = null
    boomerangEnabled = false
    return pkg
  }

  fun disarm() {
    armedUntilElapsedMs = 0L
    expectedPackage = null
    recipientName = null
    recipientPhone = null
    expectedAttachmentCaption = null
    expectsImageCaption = false
    expectedText = null
    textLaunchCommittedRequestId = -1
    shareLaunchCommittedRequestId = -1
    shareLaunchPreparedRequestId = -1
    shareLaunchStartedAtUptimeMs = -1
    sharePrelaunchWindows = null
    freshShareWindows = emptySet()
    audioPreviewRequestId = -1
    audioPreviewWindowId = -1
    expectedAudioFileName = null
    AutomationArmed.changed()
  }

  /** Milliseconds left of the armed window; 0 when nothing is armed. */
  fun armedMillisLeft(): Long =
    if (expectedPackage == null) 0L else (armedUntilElapsedMs - SystemClock.elapsedRealtime() + 1).coerceAtLeast(0L)
}
