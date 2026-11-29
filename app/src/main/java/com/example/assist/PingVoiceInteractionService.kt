package com.example.assist

import android.app.role.RoleManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService

class PingVoiceInteractionService : VoiceInteractionService() {
  override fun onReady() {
    super.onReady()
    setDisabledShowContext(VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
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
  private var showId = 0L
  override fun onCreate() {
    super.onCreate()
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) setUiEnabled(false)
    setDisabledShowContext(SHOW_WITH_ASSIST or SHOW_WITH_SCREENSHOT)
  }

  override fun onShow(args: Bundle?, showFlags: Int) {
    super.onShow(args, showFlags)
    val invocation = ++showId
    val allowed = userDisabledShowContext and SHOW_WITH_SCREENSHOT == 0
    PingAutoSendAccessibilityService.launchPanel(context, Intent.ACTION_ASSIST, capture = allowed,
      shouldOpen = { showId == invocation }) {
      if (showId == invocation) finish()
    }
    com.example.phone.CapabilityHealthRuntime.current()?.let {
      it.report("assistant.role", com.example.phone.HealthCode.VERIFIED)
      it.report("assistant.activation", com.example.phone.HealthCode.HANDOFF)
    }
  }

  override fun onHide() {
    showId++
    super.onHide()
  }

  override fun onDestroy() {
    showId++
    super.onDestroy()
  }

  override fun onHandleScreenshot(screenshot: Bitmap?) {
    // A platform callback already in flight has no invocation ID.
    screenshot?.recycle()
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
