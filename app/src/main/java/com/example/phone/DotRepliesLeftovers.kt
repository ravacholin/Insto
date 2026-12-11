package com.example.phone

import android.app.NotificationManager
import android.content.Context
import java.io.File

/**
 * 1.69.0: 1.68.0 («respuestas del Dot en Insto») was taken out whole. What it may have left on the phone goes at the
 * start, silently: the saved conversations (storage without a copy), its counters, its «avisarme cuando conteste
 * tarde» setting and the notification channel of those notices. Nothing to do when none is there.
 */
object DotRepliesLeftovers {
  internal val FILES = listOf("dot-conversations.json", "dot-replies-stats.json", "dot-replies-settings.json")
  private const val CHANNEL_ID = "agent-replies"

  fun clean(context: Context) {
    val app = context.applicationContext
    for (name in FILES) {
      val file = File(app.noBackupFilesDir, name)
      runCatching { if (file.exists() || DurableFiles.previousOf(file).exists()) DurableFiles.delete(file) }
    }
    runCatching {
      val manager = app.getSystemService(NotificationManager::class.java)
      if (manager?.getNotificationChannel(CHANNEL_ID) != null) manager.deleteNotificationChannel(CHANNEL_ID)
    }
  }
}
