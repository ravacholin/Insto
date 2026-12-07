package com.example.assist

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import android.os.Build
import com.example.phone.InstinctProposalCenter
import com.example.whatsapp.PhoneNumberUtils

/**
 * An automatic send that could not be confirmed (1.43.0): instead of a 9-second Toast, a quiet notification that stays
 * with the same advice and «Abrir chat». It only opens the chat — it never sends nor offers to send again: when the
 * Send was touched the message may be there already. It goes away when touched, or when a later send to that chat is
 * confirmed. Where Insto cannot notify, the Toast of before.
 */
object ManualSendNotice {
  const val CHANNEL_ID = "insto-autosend-unconfirmed"
  private const val NOTIFICATION_ID = 7_351

  /** The chat of the notice on screen, as digits: a confirmed send to it withdraws the notice. In memory only. */
  @Volatile private var chatDigits: String? = null

  fun show(context: Context, pkg: String, phone: String?, text: String) {
    val app = context.applicationContext
    val shown = runCatching { notify(app, pkg, phone, text) }.getOrDefault(false)
    if (!shown) android.widget.Toast.makeText(app, text, android.widget.Toast.LENGTH_LONG).show()
  }

  private fun notify(app: Context, pkg: String, phone: String?, text: String): Boolean {
    if (!InstinctProposalCenter.canNotify(app, InstinctProposalCenter.NOTICE_CHANNEL_ID)) return false
    val manager = app.getSystemService(NotificationManager::class.java) ?: return false
    if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
      NotificationChannel(CHANNEL_ID, "Insto · envíos sin confirmar", NotificationManager.IMPORTANCE_LOW).apply {
        description = "Aviso silencioso cuando Insto no pudo confirmar un envío automático por WhatsApp."
        setSound(null, null)
        enableVibration(false)
      })
    val digits = phone?.let(PhoneNumberUtils::normalizeDigits)?.takeIf { it.isNotEmpty() }
    // Only opens the chat (whatsapp://send?phone=…, no text): never a draft, never a send.
    val chat = phone?.let(PhoneNumberUtils::toWhatsAppDirectSchemeUrl)?.let {
      Intent(Intent.ACTION_VIEW, it.toUri()).setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    } ?: app.packageManager.getLaunchIntentForPackage(pkg)?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    val open = chat?.let { PendingIntent.getActivity(app, NOTIFICATION_ID, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
    val notification = InstinctProposalCenter.builder(app, CHANNEL_ID).setSmallIcon(android.R.drawable.ic_dialog_info)
      .setContentTitle("Envío sin confirmar").setContentText(text)
      .setStyle(Notification.BigTextStyle().bigText(text))
      .setOnlyAlertOnce(true).setAutoCancel(true)
      .apply {
        if (open != null) {
          setContentIntent(open)
          addAction(Notification.Action.Builder(null, "Abrir chat", open).build())
        }
        if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") setPriority(Notification.PRIORITY_LOW)
      }.build()
    manager.notify(NOTIFICATION_ID, notification)
    chatDigits = digits
    return true
  }

  /** A confirmed send to [phone]: the notice of that chat goes away (and one whose chat this process forgot). */
  fun confirmed(context: Context, phone: String?) {
    val digits = phone?.let(PhoneNumberUtils::normalizeDigits)
    val shown = chatDigits
    if (shown != null && shown != digits) return
    chatDigits = null
    runCatching { context.applicationContext.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
  }
}
