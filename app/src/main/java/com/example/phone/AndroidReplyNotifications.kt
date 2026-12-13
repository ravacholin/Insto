package com.example.phone

import android.app.Notification
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.notification.StatusBarNotification

/**
 * Reads, from a WhatsApp notification, only what [WhatsAppReplyStore] keeps (1.79.0): the conversation, its title,
 * whether it is a group or a group summary, and the reply action with its [RemoteInput]. The messages
 * ([Notification.EXTRA_TEXT], [Notification.EXTRA_MESSAGES] and the like) are never read.
 */
internal object AndroidReplyNotifications {
  fun conversation(sbn: StatusBarNotification): String = sbn.notification.shortcutId?.takeIf { it.isNotBlank() } ?: sbn.key

  /** The Android profile that posted it: a work profile's WhatsApp is another chat even with the same shortcut. */
  fun profile(sbn: StatusBarNotification): Int = sbn.user.hashCode()

  /** A removed notification: only its identity is read, never its content. */
  fun removed(sbn: StatusBarNotification, store: WhatsAppReplyStore) =
    store.removed(sbn.packageName, profile(sbn), conversation(sbn), sbn.key)

  /** [context]: the application's, kept by the reply action to send through it later. */
  fun of(sbn: StatusBarNotification, context: Context): ReplyNotification {
    val notification = sbn.notification
    val summary = notification.flags and Notification.FLAG_GROUP_SUMMARY != 0
    val extras = notification.extras
    val conversationTitle = extras?.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()
    val group = extras?.getBoolean(Notification.EXTRA_IS_GROUP_CONVERSATION, false) == true
    val title = conversationTitle ?: extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString()
    return ReplyNotification(sbn.packageName, conversation(sbn), title, group, summary,
      if (summary) null else replyAction(notification)?.let { handle(it, context.applicationContext) },
      profile = profile(sbn), notificationKey = sbn.key, postedAt = sbn.postTime)
  }

  private fun replyAction(notification: Notification): Notification.Action? {
    val actions = notification.actions?.filter { action ->
      action.actionIntent != null && action.remoteInputs?.any { it.allowFreeFormInput } == true
    }.orEmpty()
    return actions.firstOrNull { it.semanticAction == Notification.Action.SEMANTIC_ACTION_REPLY } ?: actions.firstOrNull()
  }

  /** One send through the action: the text in every free-form input. False when the intent was cancelled. */
  private fun handle(action: Notification.Action, context: Context) = ReplyHandle { text: String ->
    val inputs = action.remoteInputs ?: return@ReplyHandle false
    val results = Bundle().apply { inputs.filter { it.allowFreeFormInput }.forEach { putCharSequence(it.resultKey, text) } }
    val intent = Intent().addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
    RemoteInput.addResultsToIntent(inputs, intent, results)
    try {
      action.actionIntent.send(context, 0, intent)
      true
    } catch (_: PendingIntent.CanceledException) {
      false
    }
  }
}
