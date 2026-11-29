package com.example.assist

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import androidx.annotation.RequiresApi
import com.example.context.ScreenContextBridge
import com.example.context.ScreenContextSettings

class PingVoiceInteractionService : VoiceInteractionService() {
  override fun onReady() {
    super.onReady()
    com.example.phone.AndroidShortcutEngine.of(this).requestRefresh()
  }

  override fun onShutdown() {
    com.example.phone.AndroidShortcutEngine.of(this).requestRefresh()
    super.onShutdown()
  }
}

class PingVoiceInteractionSessionService : VoiceInteractionSessionService() {
  override fun onNewSession(args: Bundle?): VoiceInteractionSession {
    return PingVoiceInteractionSession(this)
  }
}

class PingVoiceInteractionSession(context: Context) : VoiceInteractionSession(context) {
  private val handler = Handler(Looper.getMainLooper())
  private var invocationId: String? = null
  /** Waiting for the structure and, with SHOW_WITH_SCREENSHOT, for the capture: both, at most [ASSIST_WAIT_MS]. */
  private var awaitingStructure = false
  private var awaitingShot = false
  private var structure: AssistStructure? = null
  private var content: AssistContent? = null
  private var structureArrived = false
  /** The capture being reduced on the screen worker; only its JPEG survives, never the Bitmap. */
  private var shot: java.util.concurrent.Future<ReducedCapture?>? = null
  private val timeout = Runnable { complete() }

  override fun onCreate() {
    super.onCreate()
    // No window of its own: the session only stays alive to receive the screen, invisible and without touches.
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setUiEnabled(false)
  }

  override fun onShow(args: Bundle?, showFlags: Int) {
    super.onShow(args, showFlags)
    // The panel opens first, at once; the screen arrives later, if the system sends it.
    val capture = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && showFlags and SHOW_WITH_ASSIST != 0
    val id = if (capture) java.util.UUID.randomUUID().toString() else null
    val intent =
      Intent(context, AssistActivity::class.java).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        putExtra(AssistActivity.EXTRA_FROM_SYSTEM_ASSIST, true)
        id?.let { putExtra(AssistActivity.EXTRA_SCREEN_INVOCATION, it) }
      }
    context.startActivity(intent)
    com.example.phone.CapabilityHealthRuntime.current()?.let {
      it.report("assistant.role", com.example.phone.HealthCode.VERIFIED)
      it.report("assistant.activation", com.example.phone.HealthCode.HANDOFF)
    }
    if (id == null) {
      finish()
      return
    }
    invocationId = id
    awaitingStructure = true
    awaitingShot = showFlags and SHOW_WITH_SCREENSHOT != 0
    handler.postDelayed(timeout, ASSIST_WAIT_MS)
  }

  @RequiresApi(Build.VERSION_CODES.Q)
  override fun onHandleAssist(state: AssistState) {
    // With several windows the system sends one state per activity: only the focused one is read.
    if (state.isFocused || state.count <= 1) receive(state.assistStructure, state.assistContent)
  }

  @Deprecated("Called by the platform before Android 10")
  override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
    receive(structure, content)
  }

  /** A null Bitmap is not an error: «Usar captura de pantalla» is off, or the window is secure. */
  override fun onHandleScreenshot(screenshot: Bitmap?) {
    if (!awaitingShot) {
      // Late or unwanted: freed on the worker, never kept.
      screenshot?.let { ScreenCaptureWorker.discard(it) }
      return
    }
    awaitingShot = false
    shot = screenshot?.let { ScreenCaptureWorker.reduce(context.applicationContext, it) }
    if (!awaitingStructure) complete()
  }

  private fun receive(structure: AssistStructure?, content: AssistContent?) {
    if (!awaitingStructure) return
    awaitingStructure = false
    structureArrived = true
    this.structure = structure
    this.content = content
    if (!awaitingShot) complete()
  }

  /** Both arrived, or the wait ended: publishes whatever there is and ends the session. */
  private fun complete() {
    handler.removeCallbacks(timeout)
    val id = invocationId ?: return finish()
    invocationId = null
    awaitingStructure = false
    awaitingShot = false
    val app = context.applicationContext
    val structure = this.structure
    val content = this.content
    val shot = this.shot
    this.structure = null
    this.content = null
    this.shot = null
    if (structure == null) {
      // Without the structure Insto cannot tell the app, exclusions or passwords apart: the capture is dropped too.
      shot?.let { ScreenCaptureWorker.drop(it) }
      ScreenCaptureWorker.unavailable(app, id)
      finish()
      return
    }
    ScreenCaptureWorker.read(app, id, structure, content, shot) { handler.post { finish() } }
  }

  override fun onDestroy() {
    handler.removeCallbacks(timeout)
    awaitingStructure = false
    awaitingShot = false
    structure = null
    content = null
    shot?.let { ScreenCaptureWorker.drop(it) }
    shot = null
    super.onDestroy()
  }

  companion object {
    /** How long the session waits for the screen (structure and capture) after opening the panel. */
    const val ASSIST_WAIT_MS = 1_500L
  }
}

/**
 * Off the main thread: settings, flattening, the app label, reducing and compressing the capture. One thread, so a
 * capture handed over before the structure is always reduced before it is read. Publishes to [ScreenContextBridge].
 */
internal object ScreenCaptureWorker {
  private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "insto-screen").apply { isDaemon = true }
  }

  /** Copies and reduces [bitmap] at once and recycles it: only the reduced JPEG remains. */
  fun reduce(context: Context, bitmap: Bitmap): java.util.concurrent.Future<ReducedCapture?> = executor.submit<ReducedCapture?> {
    try {
      if (ScreenContextSettings(context).imageMode() == com.example.context.ScreenImageMode.NEVER) null
      else runCatching { ScreenBitmaps.reduce(bitmap) }.getOrNull()
    } finally {
      bitmap.recycle()
    }
  }

  /** The Accessibility capture: wraps, reduces and closes the [buffer] whatever happens. */
  @RequiresApi(Build.VERSION_CODES.R)
  fun publishAccessibility(context: Context, invocationId: String, tree: ScreenTree?, buffer: android.hardware.HardwareBuffer?,
    colorSpace: android.graphics.ColorSpace?) {
    executor.execute {
      val shot = try {
        buffer?.let { hardware ->
          Bitmap.wrapHardwareBuffer(hardware, colorSpace)?.let { wrapped ->
            try { ScreenBitmaps.reduce(wrapped) } finally { wrapped.recycle() }
          }
        }
      } catch (_: Exception) {
        null
      } finally {
        runCatching { buffer?.close() }
      }
      publish(context, invocationId, tree, shot)
    }
  }

  fun discard(bitmap: Bitmap) { executor.execute { bitmap.recycle() } }

  /** A reduced capture that will not be used: its bytes are simply let go. */
  fun drop(future: java.util.concurrent.Future<ReducedCapture?>) { future.cancel(false) }

  fun read(context: Context, invocationId: String, structure: AssistStructure, content: AssistContent?,
    shot: java.util.concurrent.Future<ReducedCapture?>?, done: () -> Unit) {
    executor.execute {
      try {
        val tree = runCatching { AssistStructureReader.read(context, structure, content) }.getOrNull()
        // Already done: the reduction was queued on this same thread before this task.
        val reduced = shot?.let { runCatching { it.get() }.getOrNull() }
        publish(context, invocationId, tree, reduced)
      } finally {
        done()
      }
    }
  }

  private fun publish(context: Context, invocationId: String, tree: ScreenTree?, shot: ReducedCapture?) {
    val capture = runCatching { ScreenCaptureAssembler.capture(context, tree, shot) }
      .getOrDefault(ScreenContextBridge.Capture.Skipped)
    ScreenContextBridge.publish(invocationId, capture, SystemClock.elapsedRealtime())
  }

  /** For the pill and the tile, when there was nothing to read. */
  fun skipped(invocationId: String) {
    executor.execute { ScreenContextBridge.publish(invocationId, ScreenContextBridge.Capture.Skipped, SystemClock.elapsedRealtime()) }
  }

  /** Accessibility tree without a capture. */
  fun publishTree(context: Context, invocationId: String, tree: ScreenTree?) {
    executor.execute { publish(context, invocationId, tree, null) }
  }

  /** Warms the settings file off the main thread, so the service never reads it from disk there. */
  fun warm(context: Context) { executor.execute { ScreenContextSettings(context).enabled() } }

  /** No structure arrived. The hint is shown only when Insto was meant to look. */
  fun unavailable(context: Context, invocationId: String) {
    executor.execute {
      val capture = if (ScreenContextSettings(context).enabled()) ScreenContextBridge.Capture.Unavailable
        else ScreenContextBridge.Capture.Skipped
      ScreenContextBridge.publish(invocationId, capture, SystemClock.elapsedRealtime())
    }
  }
}

object AssistantRoleHelper {

  fun isDefaultAssistant(context: Context): Boolean {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val roleManager = context.getSystemService(RoleManager::class.java)
      if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
        return roleManager.isRoleHeld(RoleManager.ROLE_ASSISTANT)
      }
    }
    val current =
      Settings.Secure.getString(context.contentResolver, "assistant") ?: return false
    val parsed = ComponentName.unflattenFromString(current)
    return parsed?.packageName == context.packageName
  }

  fun buildSetDefaultAssistantIntent(context: Context): Intent {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
      val roleManager = context.getSystemService(RoleManager::class.java)
      if (roleManager != null && roleManager.isRoleAvailable(RoleManager.ROLE_ASSISTANT)) {
        return roleManager.createRequestRoleIntent(RoleManager.ROLE_ASSISTANT)
      }
    }
    return Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
  }
}
