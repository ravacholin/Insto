package com.example.phone

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.example.alarmvoice.AlarmVoiceCoordinator
import com.example.alarmvoice.AlarmVoiceSettings
import com.example.alarmvoice.AlarmVolumeDucker

/**
 * Separate opt-in from media access. Content is queried for an explicit notification intent. Since 1.67.0, with the
 * switch «Recibir órdenes» on, a notification from Slack is only a trigger: its package is read, never its text, and
 * Insto then reads the agent's DM through the Slack API ([DotSlackInbox]). With that switch off a posted notification
 * is not read at all. 1.79.0: with «Responder WhatsApp desde Insto» on, a WhatsApp notification's conversation title
 * and reply action are kept in memory to answer it ([WhatsAppReplyStore]); its messages are never read.
 */
class NotificationAccessService : NotificationListenerService() {
  /** The phone's state for the agent (1.16.0): system changes signal a publication; nothing is read from notifications. */
  private val state by lazy { InstinctStateWatcher(applicationContext) }

  override fun onListenerConnected() {
    connected=this; runCatching { state.start() }
    CapabilityHealthRuntime.current()?.report("notifications.listener", HealthCode.VERIFIED)
    // «Responder WhatsApp» (1.80.0): rebuilt from what Android still shows, after a restart or a reconnection.
    WhatsAppReplyStore.shared.connected()
    // Off the main thread, merged with any other pending rebuild.
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL, "whatsapp-reply-reconcile") {
      runCatching { reconcileWhatsApp() }
    }
    // «Callar alarma con la voz»: a volume lowered by a process that died is restored here.
    runCatching { AlarmVolumeDucker.restoreLeftover(this) }
  }
  override fun onListenerDisconnected() {
    if (connected === this) connected = null
    runCatching { state.stop() }
    // Removals are no longer seen: nothing kept for direct replies can be trusted until the next reconciliation.
    WhatsAppReplyStore.shared.disconnected()
    CapabilityHealthRuntime.current()?.report("notifications.listener", HealthCode.PROVIDER_DOWN)
  }
  override fun onDestroy() { if(connected===this) connected=null; runCatching { state.stop() }; super.onDestroy() }

  internal fun calendarPermissionChanged() { state.watchCalendar() }

  /**
   * «Responder WhatsApp desde Insto» (1.80.0): rebuilds [WhatsAppReplyStore] from the notifications Android still shows.
   * Runs when the listener connects, when the switch is turned on and when a reply finds the store not rebuilt yet; never
   * on a timer. Off, nothing of WhatsApp is read and the store is emptied. Only what [AndroidReplyNotifications] reads.
   */
  internal fun reconcileWhatsApp(): Int {
    val enabled = WhatsAppReplySettings.isEnabled(this)
    val active = if (!enabled) emptyList() else runCatching { activeNotifications.orEmpty().toList() }.getOrNull() ?: return 0
    val replies = active.filter { it.packageName in WhatsAppReplyStore.PACKAGES }
      .mapNotNull { runCatching { AndroidReplyNotifications.of(it, this) }.getOrNull() }
    return WhatsAppReplyStore.shared.reconcile(replies, enabled)
  }

  override fun onNotificationPosted(sbn: StatusBarNotification?) {
    // «Callar alarma con la voz» (1.25.0): its own branch, before the proposals' early return and independent of it.
    // With its switch off nothing runs; on, only the package is read first, and only a known clock's category,
    // structural flags and action titles after that.
    if (sbn != null && AlarmVoiceSettings(this).isEnabled()) runCatching { AlarmVoiceCoordinator.onPosted(this, sbn) }
    // «Responder WhatsApp desde Insto» (1.79.0): its own branch. The switch is checked first and the package next; off,
    // nothing of a WhatsApp notification is read. On, only its conversation title, group flags and reply action are
    // kept, in memory ([WhatsAppReplyStore]); never the messages' text.
    if (sbn != null && WhatsAppReplySettings.isEnabled(this) && sbn.packageName in WhatsAppReplyStore.PACKAGES)
      runCatching { WhatsAppReplyStore.shared.capture(AndroidReplyNotifications.of(sbn, this), enabled = true) }
    // Checked before touching the notification: with the switch off nothing of it is read.
    if (sbn == null || !InstinctProposalSettings(this).isEnabled()) return
    // Only the package: a Slack notification wakes the Slack reader; its title and text are never read.
    runCatching { DotSlackInbox.onNotification(this, sbn.packageName) }
  }

  override fun onNotificationRemoved(sbn: StatusBarNotification?) {
    // Only compares the key with the ringing alarm kept in memory; nothing of the notification is read.
    val key = sbn?.key ?: return
    if (WhatsAppReplySettings.enabledNow && sbn.packageName in WhatsAppReplyStore.PACKAGES)
      runCatching { AndroidReplyNotifications.removed(sbn, WhatsAppReplyStore.shared) }
    if (AlarmVoiceCoordinator.active != null) runCatching { AlarmVoiceCoordinator.onRemoved(this, key) }
  }

  companion object {
    @Volatile internal var connected:NotificationAccessService?=null
      private set
  }
}
