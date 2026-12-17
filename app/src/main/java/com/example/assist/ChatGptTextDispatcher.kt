package com.example.assist

import android.content.Context
import android.content.Intent

/**
 * A text query goes straight to the official ChatGPT app (1.83.0, docs/ENRUTAMIENTO-SEMANTICO.md): one native
 * ACTION_SEND text/plain addressed to its package, with the whole query in EXTRA_TEXT. No API, no server, no
 * clipboard, no coordinates. It reuses the screenshot handoff ([ChatGptImageDispatcher]): if ChatGPT ignores
 * EXTRA_TEXT the accessibility service writes the query in the box once, never over another draft, and taps Send once
 * only with the automatic send on and the box verified ([ChatGptHandoffDriver]).
 *
 */
internal object ChatGptTextDispatcher {
  const val PACKAGE = ChatGptComposer.PACKAGE
  const val MIME = "text/plain"

  fun intent(text: String): Intent = Intent(Intent.ACTION_SEND).apply {
    setPackage(PACKAGE)
    type = MIME
    putExtra(Intent.EXTRA_TEXT, text)
    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
  }

  /** Whether an installed ChatGPT takes a text share. Needs the package in the manifest's queries. */
  fun available(context: Context): Boolean = ChatGptDelivery.available(context, MIME)

  /** Opens ChatGPT with [text]. Main thread: it arms the accessibility handoff before the launch. */
  fun open(context: Context, text: String, autoSend: Boolean): ChatGptDelivery.Launch {
    if (text.isBlank()) return ChatGptDelivery.Launch.FAILED
    return ChatGptDelivery.launch(context, intent(text), MIME, text, autoSend, requiresImage = false)
  }
}
