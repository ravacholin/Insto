package com.example.assist

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock

/**
 * The one way Insto hands something to the official ChatGPT app (1.84.0, docs/ENRUTAMIENTO-SEMANTICO.md «Entrega a
 * ChatGPT»): a text query ([ChatGptTextDispatcher]), a screenshot with its query ([ChatGptImageDispatcher]) and the web
 * search ([searchIntent]). What they shared, written twice before, lives here: whether ChatGPT takes a MIME type, and
 * the launch that arms the accessibility handoff first and ends it if the launch fails. No API, no server, no clipboard.
 */
internal object ChatGptDelivery {
  const val PACKAGE = ChatGptComposer.PACKAGE

  /** How a launch ended. «Opened» is never «sent»: only the handoff's verified look is ([ChatGptHandoff.Outcome]). */
  sealed interface Launch {
    /** [handoff]: the accessibility service watches the composer (writes once, sends once if allowed). */
    data class Opened(val handoff: Boolean) : Launch
    data object NotInstalled : Launch
    data object Failed : Launch
  }

  /** Whether an installed ChatGPT takes a share of [mime]. Needs the package in the manifest's queries. */
  fun available(context: Context, mime: String): Boolean = runCatching {
    val probe = Intent(Intent.ACTION_SEND).setPackage(PACKAGE).setType(mime)
    context.packageManager.queryIntentActivities(probe, 0).isNotEmpty()
  }.getOrDefault(false)

  /**
   * Starts [intent] with [text]'s handoff armed when the accessibility service is connected. Main thread. [beforeStart]
   * runs right before the launch (a URI grant); [undo] after a failed launch.
   */
  fun launch(context: Context, intent: Intent, mime: String, text: String, autoSend: Boolean, requiresImage: Boolean,
    requestId: String? = null, attempt: Int = 0, beforeStart: () -> Unit = {}, undo: () -> Unit = {}): Launch {
    if (!available(context, mime)) return Launch.NotInstalled
    val service = PingAutoSendAccessibilityService.isConnected()
    val handoff = if (service) ChatGptHandoff.arm(text, autoSend, SystemClock.uptimeMillis(), requiresImage, requestId, attempt) else null
    try {
      beforeStart()
      context.startActivity(intent)
    } catch (_: RuntimeException) {
      handoff?.let { ChatGptHandoff.end(it.id) }
      runCatching(undo)
      return Launch.Failed
    }
    if (handoff != null && PingAutoSendAccessibilityService.startChatGptHandoff(handoff.id)) return Launch.Opened(true)
    handoff?.let { ChatGptHandoff.end(it.id) }
    return Launch.Opened(false)
  }

  /** ChatGPT's web search for [query] («buscá en ChatGPT…»): opened by whichever app handles the link. */
  fun searchIntent(query: String): Intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://chatgpt.com/").buildUpon()
    .appendQueryParameter("q", query).appendQueryParameter("hints", "search").build())
    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
}

/**
 * ChatGPT's four settings, separate (1.84.0): opening ChatGPT for a query ([com.example.data.AssistantRoutingSettings]
 * «Consultas directas a ChatGPT»), sending a text query by itself ([autoSendText]), and sending a screenshot by itself
 * ([autoSendScreenshots], the 1.75.0 setting). A screenshot only opens ChatGPT when the person sends it, so its opening
 * needs no switch. Before 1.84.0 the text send followed the screenshot's switch: until the person sets it, the text send
 * inherits that value, written once so it no longer moves with it.
 */
internal class ChatGptSettings(context: Context) {
  private val routing = context.applicationContext.getSharedPreferences(ROUTING, Context.MODE_PRIVATE)
  private val screenshots = ScreenshotSettings(context)

  fun autoSendText(): Boolean {
    if (routing.contains(KEY_AUTO_SEND_TEXT)) return routing.getBoolean(KEY_AUTO_SEND_TEXT, true)
    val inherited = screenshots.chatGptAutoSend()
    routing.edit().putBoolean(KEY_AUTO_SEND_TEXT, inherited).apply()
    return inherited
  }

  fun setAutoSendText(value: Boolean) = routing.edit().putBoolean(KEY_AUTO_SEND_TEXT, value).apply()

  fun autoSendScreenshots(): Boolean = screenshots.chatGptAutoSend()

  companion object {
    const val ROUTING = "assistant_routing"
    const val KEY_AUTO_SEND_TEXT = "chatgpt_auto_send_text"
  }
}
