package com.example.ui

import android.app.Application
import com.example.assist.PendingScreenshot
import com.example.assist.ScreenCapture
import com.example.assist.ScreenshotFiles
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow

/** Owns the chosen document or screenshot and the preparing and handoff of its bytes. */
internal class ScreenshotAttachments(
  private val application: Application,
  private val floatingSession: FloatingSessionController,
  private val floatingState: MutableStateFlow<FloatingAssistantState>,
  private val gate: () -> OutboundGate,
  private val enterFloatingTextMode: () -> Unit,
) {
  private var screenshotInvocation: String? = null

  fun hasScreenshot() = ScreenCapture.image(screenshotInvocation) != null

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
      floatingSession.interrupt(discardAudio = true)
      floatingState.value = state.withoutVoiceCapture().copy(mode = FloatingMode.TYPING, text = "", status = null,
        error = null, deciding = false, needsGroqKey = false, screenshotAvailable = false, screenshotSelected = false)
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

  fun send(scope: CoroutineScope, io: CoroutineDispatcher, ready: suspend () -> Boolean, chat: InstinctChatPanel,
    finish: () -> Unit) {
    val state = floatingState.value
    if (state.mode == FloatingMode.SENDING) return
    if (state.screenshotSelected) {
      if (state.text.isBlank() || state.mode != FloatingMode.TYPING) return
      val screenshot = ScreenCapture.image(screenshotInvocation) ?: return clearScreenshot()
      val held = gate().held(com.example.phone.Destination.CHATGPT) {
        // The capture may have expired or been replaced while the phone was locked.
        if (ScreenCapture.image(screenshotInvocation) === screenshot) sendScreenshot(scope, io, state.text, screenshot, finish)
        else clearScreenshot()
      }
      if (!held) sendScreenshot(scope, io, state.text, screenshot, finish)
      return
    }
    val attachment = state.attachment ?: return
    clearScreenshot()
    val comment = state.text.takeIf { it.isNotBlank() }
    if (!gate().held(com.example.phone.Destination.DOT) { sendAttachment(scope, io, attachment, comment, ready, chat, finish) })
      sendAttachment(scope, io, attachment, comment, ready, chat, finish)
  }

  private fun sendAttachment(scope: CoroutineScope, io: CoroutineDispatcher, attachment: FloatingAttachment, comment: String?,
    ready: suspend () -> Boolean, chat: InstinctChatPanel, finish: () -> Unit) {
    // Lock before any suspension, so a second tap cannot start another share.
    val generation = floatingSession.generation
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null)
    floatingSession.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
      if (!ready() || !floatingSession.lifecycle.isCurrent(generation)) return@launch
      var staging: java.io.File? = null
      try {
        val local = withContext(io) {
          runCatching { AttachmentFiles.copy(application, attachment.uri, attachment.name).also { staging = it } }
            .getOrNull()
        }
        if (!isActive || !floatingSession.lifecycle.isCurrent(generation)) return@launch
        if (local == null) {
          floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING,
            error = application.getString(com.example.R.string.screenshot_prepare_failed))
          return@launch
        }
        if (chat.deliverFile(FloatingMode.TYPING, local, attachment.name, attachment.mimeType, comment)) finish()
      } finally {
        staging?.delete()
      }
    }
  }

  /**
   * A screenshot's request goes to the ChatGPT app with the original image (1.75.0), never to Slack: ChatGPT reads
   * the image, the agent cannot. A failure keeps the query and the capture for a retry and is never routed elsewhere.
   * The JPEG stays for ChatGPT after the pill closes, until its expiry ([ScreenshotFiles.CHATGPT_TTL_MS]).
   */
  private fun sendScreenshot(scope: CoroutineScope, io: CoroutineDispatcher, text: String, screenshot: PendingScreenshot,
    finish: () -> Unit) {
    // Lock before any suspension, so a second tap cannot open ChatGPT twice.
    floatingState.value = floatingState.value.copy(mode = FloatingMode.SENDING, error = null, status = "Preparando consulta…")
    val generation = floatingSession.generation
    floatingSession.job = scope.launch(start = CoroutineStart.UNDISPATCHED) {
      val app = application
      fun failed(message: String) {
        floatingState.value = floatingState.value.copy(mode = FloatingMode.TYPING, status = null, error = message)
      }
      if (!com.example.assist.ChatGptImageDispatcher.available(app)) {
        failed(MainViewModel.CHATGPT_MISSING)
        return@launch
      }
      var cleanup: (() -> Unit)? = null
      var handedOff = false
      try {
        val uri = withContext(io) {
          runCatching {
            val file = screenshot.writeJpeg(app, ScreenshotFiles.CHATGPT_PREFIX) ?: return@runCatching null
            try {
              ScreenshotFiles.uri(app, file).also { cleanup = ScreenshotFiles.cleanup(app, file, it) }
            } catch (failure: Exception) {
              file.delete()
              throw failure
            }
          }.getOrNull()
        }
        if (!floatingSession.lifecycle.isCurrent(generation) || !isActive) return@launch
        // Another invocation, a close, or a locked screen meanwhile: this capture is not sent.
        if (ScreenCapture.image(screenshotInvocation) !== screenshot || !ScreenCapture.unlocked(app)) {
          clearScreenshot()
          return@launch
        }
        if (uri == null) {
          failed(app.getString(com.example.R.string.screenshot_prepare_failed))
          return@launch
        }
        com.example.phone.ActionRepeatMemory.markOther()
        floatingState.value = floatingState.value.copy(status = "Abriendo ChatGPT…")
        val autoSend = com.example.assist.ScreenshotSettings(app).chatGptAutoSend()
        when (com.example.assist.ChatGptImageDispatcher.open(app, uri, text, autoSend)) {
          com.example.assist.ChatGptDelivery.Launch.HANDED_OFF -> {
            handedOff = true
            finish()
          }
          com.example.assist.ChatGptDelivery.Launch.NOT_INSTALLED -> failed(MainViewModel.CHATGPT_MISSING)
          com.example.assist.ChatGptDelivery.Launch.FAILED -> failed(MainViewModel.CHATGPT_FAILED)
        }
      } finally {
        // Only a launched ChatGPT keeps the file (until its expiry); a failure or a cancellation deletes it now.
        if (!handedOff) cleanup?.invoke()
      }
    }
  }

}
