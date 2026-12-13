package com.example.assist

import android.content.Context
import android.content.Intent
import android.os.SystemClock

/**
 * A text query goes straight to the official ChatGPT app (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): one native
 * ACTION_SEND text/plain addressed to its package, with the whole query in EXTRA_TEXT. No API, no server, no
 * clipboard, no coordinates. It reuses the screenshot handoff ([ChatGptImageDispatcher]): if ChatGPT ignores
 * EXTRA_TEXT the accessibility service writes the query in the box once, never over another draft, and taps Send once
 * only with the automatic send on and the box verified ([ChatGptHandoffDriver]).
 *
 * Opening ChatGPT is never reported as «sent»: [Result.Opened] is «abierta»; only the driver's verified tap is
 * «enviada» ([ChatGptHandoff.Outcome]).
 *
 * The share target ChatGPT declares for text is read at run time ([available]); its behaviour on a real device is the
 * one part not covered by tests (see the document's «Pendiente de validación»).
 */
internal object ChatGptTextDispatcher {
  const val PACKAGE = ChatGptComposer.PACKAGE
  const val MIME = "text/plain"

  sealed interface Result {
    /** ChatGPT opened with the query. [handoff]: the accessibility service watches the composer. */
    data class Opened(val handoff: Boolean) : Result
    data object NotInstalled : Result
    data object Failed : Result
  }

  fun intent(text: String): Intent = Intent(Intent.ACTION_SEND).apply {
    setPackage(PACKAGE)
    type = MIME
    putExtra(Intent.EXTRA_TEXT, text)
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }

  /** Whether an installed ChatGPT takes a text share. Needs the package in the manifest's queries. */
  fun available(context: Context): Boolean = runCatching {
    val probe = Intent(Intent.ACTION_SEND).setPackage(PACKAGE).setType(MIME)
    context.packageManager.queryIntentActivities(probe, 0).isNotEmpty()
  }.getOrDefault(false)

  /** Opens ChatGPT with [text]. Main thread: it arms the accessibility handoff before the launch. */
  fun open(context: Context, text: String, autoSend: Boolean): Result {
    if (text.isBlank()) return Result.Failed
    if (!available(context)) return Result.NotInstalled
    val service = PingAutoSendAccessibilityService.isConnected()
    val handoff = if (service) ChatGptHandoff.arm(text, autoSend, SystemClock.uptimeMillis(), requiresImage = false) else null
    try {
      context.startActivity(intent(text))
    } catch (_: RuntimeException) {
      handoff?.let { ChatGptHandoff.end(it.id) }
      return Result.Failed
    }
    if (handoff != null && PingAutoSendAccessibilityService.startChatGptHandoff(handoff.id)) return Result.Opened(true)
    handoff?.let { ChatGptHandoff.end(it.id) }
    return Result.Opened(false)
  }
}
