package com.example.assist

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import android.widget.Toast

/**
 * A screenshot's request goes straight to the official ChatGPT app (1.75.0): one native ACTION_SEND with the original
 * JPEG (EXTRA_STREAM, from Insto's FileProvider) and the query (EXTRA_TEXT). No other provider, API or server.
 *
 * ChatGPT may ignore EXTRA_TEXT next to an image: then the accessibility service writes the query in its box
 * ([ChatGptHandoffDriver]), and without the service it goes to the clipboard, said so. The read grant is given to the
 * package itself, so ChatGPT can still read the file after the pill closed; [ScreenshotFiles.cleanup] revokes it.
 */
internal object ChatGptImageDispatcher {
  const val PACKAGE = ChatGptComposer.PACKAGE
  const val MIME = "image/jpeg"

  sealed interface Result {
    /** ChatGPT opened. [handoff]: the accessibility service finishes the message; otherwise the query was copied. */
    data class Opened(val handoff: Boolean) : Result
    data object NotInstalled : Result
    data object Failed : Result
  }

  fun intent(uri: Uri, text: String): Intent = Intent(Intent.ACTION_SEND).apply {
    setPackage(PACKAGE)
    type = MIME
    putExtra(Intent.EXTRA_STREAM, uri)
    putExtra(Intent.EXTRA_TEXT, text)
    clipData = ClipData(ClipDescription("Captura", arrayOf(MIME)), ClipData.Item(uri))
    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
  }

  /** Whether an installed ChatGPT takes an image share. Needs the package in the manifest's queries. */
  fun available(context: Context): Boolean = runCatching {
    val probe = Intent(Intent.ACTION_SEND).setPackage(PACKAGE).setType(MIME)
    context.packageManager.queryIntentActivities(probe, 0).isNotEmpty()
  }.getOrDefault(false)

  /** Opens ChatGPT with [uri] and [text]. Main thread: it arms the accessibility handoff before the launch. */
  fun open(context: Context, uri: Uri, text: String, autoSend: Boolean): Result {
    if (!available(context)) return Result.NotInstalled
    val service = PingAutoSendAccessibilityService.isConnected()
    val handoff = if (service) ChatGptHandoff.arm(text, autoSend, SystemClock.uptimeMillis()) else null
    try {
      // The package's own grant outlives the share activity (closed pill, ChatGPT restarted); revoked at cleanup.
      context.grantUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
      context.startActivity(intent(uri, text))
    } catch (_: RuntimeException) {
      handoff?.let { ChatGptHandoff.end(it.id) }
      runCatching { context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
      return Result.Failed
    }
    if (handoff != null && PingAutoSendAccessibilityService.startChatGptHandoff(handoff.id)) return Result.Opened(true)
    handoff?.let { ChatGptHandoff.end(it.id) }
    // Last resort: ChatGPT may have ignored EXTRA_TEXT and nothing can write it. Said, never implied as sent.
    copyQuery(context, text)
    Toast.makeText(context, ChatGptHandoffDriver.Messages.QUERY_COPIED, Toast.LENGTH_LONG).show()
    return Result.Opened(false)
  }

  /** The query to the clipboard, marked sensitive so Android does not preview it (13+). */
  fun copyQuery(context: Context, text: String) {
    runCatching {
      val clip = ClipData.newPlainText("Consulta para ChatGPT", text)
      if (Build.VERSION.SDK_INT >= 33) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
      }
      context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(clip)
    }
  }
}
