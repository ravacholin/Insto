package com.example.phone

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * «Latido del timbre»: the local notification for a doorbell that went «mudo», and the two one-tap fixes the card
 * and the health row offer. Silent (a low-importance channel, alerts once), at most one every 24 hours
 * ([InstinctDoorbellPolicy.shouldNotifyMuted]) and withdrawn as soon as a ring arrives. Never through WhatsApp.
 */
object DoorbellMutedNotice {
  const val CHANNEL_ID = "instinct-doorbell-muted"
  private const val NOTIFICATION_ID = 7_330

  fun show(context: Context) {
    val app = context.applicationContext
    if (!InstinctProposalCenter.canNotify(app, InstinctProposalCenter.NOTICE_CHANNEL_ID)) return
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Insto · timbre mudo", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Aviso silencioso cuando el timbre de Instinct deja de llegar."
        setSound(null, null)
        enableVibration(false)
      })
    val open = PendingIntent.getActivity(app, NOTIFICATION_ID,
      Intent(app, com.example.MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    val notification = InstinctProposalCenter.builder(app, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentTitle(InstinctDoorbellText.MUTED_TITLE).setContentText(InstinctDoorbellText.MUTED_BODY)
      .setStyle(Notification.BigTextStyle().bigText(InstinctDoorbellText.MUTED_BODY))
      .setOnlyAlertOnce(true).setContentIntent(open).setAutoCancel(true)
      .apply { if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") setPriority(Notification.PRIORITY_LOW) }
      .build()
    runCatching { manager.notify(NOTIFICATION_ID, notification) }
  }

  fun cancel(context: Context) {
    runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
  }

  /**
   * «Sin restricciones de batería»: the same pages as «Batería “Sin restricciones”» in AlarmVoiceSettings — the
   * distributor's (ntfy's) app info, where Battery → Unrestricted is; else the battery optimization list
   * ([InstinctReadiness.settingsIntent]). Only from a tap.
   */
  fun batteryIntent(context: Context): Intent {
    val distributor = runCatching { InstinctDoorbell.distributor(context) }.getOrNull()
    val details = distributor?.let {
      Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", it, null)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    return details?.takeIf { it.resolveActivity(context.packageManager) != null }
      ?: InstinctReadiness.settingsIntent(context, InstinctReadiness.Capability.BATTERY)!!
  }
}
