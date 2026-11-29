package com.example.assist

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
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
  private var awaiting = false
  private val timeout = Runnable {
    if (!awaiting) return@Runnable
    awaiting = false
    invocationId?.let { ScreenCaptureWorker.unavailable(context.applicationContext, it) }
    finish()
  }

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
    awaiting = true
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

  private fun receive(structure: AssistStructure?, content: AssistContent?) {
    if (!awaiting) return
    awaiting = false
    handler.removeCallbacks(timeout)
    val id = invocationId ?: return finish()
    val app = context.applicationContext
    if (structure == null) {
      ScreenCaptureWorker.unavailable(app, id)
      finish()
      return
    }
    ScreenCaptureWorker.read(app, id, structure, content) { handler.post { finish() } }
  }

  override fun onDestroy() {
    handler.removeCallbacks(timeout)
    awaiting = false
    super.onDestroy()
  }

  companion object {
    /** How long the session waits for the screen after opening the panel. */
    const val ASSIST_WAIT_MS = 1_500L
  }
}

/** Off the main thread: settings, flattening and the app label. Publishes to [ScreenContextBridge] only. */
internal object ScreenCaptureWorker {
  private val executor = java.util.concurrent.Executors.newSingleThreadExecutor { runnable ->
    Thread(runnable, "insto-screen").apply { isDaemon = true }
  }

  fun read(context: Context, invocationId: String, structure: AssistStructure, content: AssistContent?, done: () -> Unit) {
    executor.execute {
      try {
        val settings = ScreenContextSettings(context)
        val capture = if (!settings.enabled()) ScreenContextBridge.Capture.Skipped else {
          val now = SystemClock.elapsedRealtime()
          runCatching { AssistStructureReader.read(context, structure, content, settings.excludedPackages(), now) }
            .getOrNull()?.let { ScreenContextBridge.Capture.Read(it) } ?: ScreenContextBridge.Capture.Skipped
        }
        ScreenContextBridge.publish(invocationId, capture, SystemClock.elapsedRealtime())
      } finally {
        done()
      }
    }
  }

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
