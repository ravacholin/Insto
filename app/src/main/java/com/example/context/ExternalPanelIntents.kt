package com.example.context

import android.content.ComponentName
import android.content.Intent
import android.net.Uri
import androidx.core.content.IntentCompat

/**
 * What another app may hand to the panel. [com.example.assist.AssistActivity] is not exported: an intent whose component
 * is not that activity itself came through one of its exported aliases, and may only bring selected text or shared
 * content. Its other actions and extras are Insto's own orders and are never read.
 */
object ExternalPanelIntents {
  fun isExternal(intent: Intent, panelClass: Class<*>): Boolean = intent.component?.className != panelClass.name

  /**
   * [intent] with its text or shared content only, addressed to the panel itself so that a rotation, once the content
   * is consumed, does not check it again; null when it brings neither.
   */
  fun contentOnly(intent: Intent, panel: ComponentName): Intent? {
    if (!SharedTextIntents.supports(intent) && !SharedContentIntents.isImage(intent)) return null
    return Intent(intent.action).setComponent(panel).setType(intent.type).apply {
      clipData = intent.clipData
      if (intent.action == Intent.ACTION_PROCESS_TEXT) putExtra(Intent.EXTRA_PROCESS_TEXT, intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT))
      else {
        intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.let { putExtra(Intent.EXTRA_TEXT, it) }
        IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)?.let { putExtra(Intent.EXTRA_STREAM, it) }
      }
    }
  }
}
