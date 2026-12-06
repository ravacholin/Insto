package com.example.ui

import android.app.Application
import com.example.assist.ScreenCapture
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * The panel's screenshot and file attachment before they are sent, extracted from [MainViewModel] without changing
 * behaviour: which capture this opening may attach ([screenshotInvocation]), its selection, and the chosen file.
 * Writes the view model's own [floatingState]; the session it stops is [floatingSession]. Sending stays in the view
 * model ([MainViewModel.sendFloatingAttachment]).
 */
internal class ScreenshotAttachments(
  private val application: Application,
  private val floatingSession: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val enterFloatingTextMode: () -> Unit,
) {
  private val sessions get() = floatingSession.lifecycle
  private var transcribingAudio: Boolean by floatingSession::transcribing
  private fun stopFloatingCapture(discard: Boolean) = floatingSession.stopCapture(discard)

  var screenshotInvocation: String? = null
    private set

  fun attachScreenshot(invocation: String?) {
    clearScreenshot()
    screenshotInvocation = invocation
    refreshScreenshot()
  }

  fun refreshScreenshot() {
    val available = ScreenCapture.image(screenshotInvocation) != null
    if (!available && floatingState.value.screenshotSelected) clearScreenshot()
    else floatingState.value = floatingState.value.copy(screenshotAvailable = available)
  }

  fun toggleScreenshot() {
    val state = floatingState.value
    if (state.screenshotSelected) {
      clearScreenshot()
      return
    }
    if (!state.canSelectScreenshot || ScreenCapture.image(screenshotInvocation) == null) return
    floatingState.value = state.copy(screenshotSelected = true, error = null, status = null, needsGroqKey = false)
  }

  fun clearScreenshot() {
    val id = screenshotInvocation
    screenshotInvocation = null
    if (id != null) ScreenCapture.clear(id)
    val state = floatingState.value
    if (state.screenshotSelected) {
      sessions.cancel()
      stopFloatingCapture(discard = true)
      transcribingAudio = false
      floatingSession.discardPending()
      floatingState.value = state.copy(mode = FloatingMode.TYPING, text = "", transcript = null, status = null,
        amplitude = 0f, error = null, needsGroqKey = false, screenshotAvailable = false, screenshotSelected = false)
    } else if (state.screenshotAvailable) {
      floatingState.value = state.copy(screenshotAvailable = false)
    }
  }

  fun selectFloatingAttachment(uri: android.net.Uri) {
    enterFloatingTextMode()
    runCatching {
      val resolver = application.contentResolver
      require(uri.scheme == "content")
      val name = resolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
        null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) cursor.getString(0) else null
      } ?: "Adjunto"
      resolver.openAssetFileDescriptor(uri, "r")?.use { } ?: error("Archivo no disponible")
      FloatingAttachment(uri, name, resolver.getType(uri) ?: "application/octet-stream")
    }.onSuccess {
      floatingState.value = floatingState.value.copy(attachment = it, error = null)
    }.onFailure {
      floatingState.value = floatingState.value.copy(error = "No se pudo abrir el archivo. Elegí otro adjunto.")
    }
  }

  fun removeFloatingAttachment() {
    if (floatingState.value.mode != FloatingMode.SENDING)
      floatingState.value = floatingState.value.copy(attachment = null)
  }
}
