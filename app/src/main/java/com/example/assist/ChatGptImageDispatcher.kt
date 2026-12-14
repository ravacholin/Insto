package com.example.assist

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * A screenshot's request goes straight to the official ChatGPT app (1.75.0): one native ACTION_SEND with the original
 * JPEG (EXTRA_STREAM, from Insto's FileProvider) and the query (EXTRA_TEXT). No other provider, API or server.
 *
 * ChatGPT may ignore EXTRA_TEXT next to an image: then the accessibility service writes the query in its box
 * ([ChatGptHandoffDriver]). The query never goes to the clipboard. The read grant is given to the
 * package itself, so ChatGPT can still read the file after the pill closed; [ScreenshotFiles.cleanup] revokes it.
 */
internal object ChatGptImageDispatcher {
  const val PACKAGE = ChatGptComposer.PACKAGE
  const val MIME = "image/jpeg"

  sealed interface Result {
    /** ChatGPT opened. [handoff]: the accessibility service finishes the message; otherwise only EXTRA_TEXT carries it. */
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
  fun available(context: Context): Boolean = ChatGptDelivery.available(context, MIME)

  /** Opens ChatGPT with [uri] and [text]. Main thread: it arms the accessibility handoff before the launch. */
  fun open(context: Context, uri: Uri, text: String, autoSend: Boolean): Result =
    when (val launched = ChatGptDelivery.launch(context, intent(uri, text), MIME, text, autoSend, requiresImage = true,
      // The package's own grant outlives the share activity (closed pill, ChatGPT restarted); revoked at cleanup.
      beforeStart = { context.grantUriPermission(PACKAGE, uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) },
      undo = { context.revokeUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) })) {
      is ChatGptDelivery.Launch.Opened -> Result.Opened(launched.handoff)
      ChatGptDelivery.Launch.NotInstalled -> Result.NotInstalled
      ChatGptDelivery.Launch.Failed -> Result.Failed
    }
}
