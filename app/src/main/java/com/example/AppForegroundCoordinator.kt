package com.example

import android.app.Activity
import android.os.SystemClock

/**
 * What Insto does each time its main screen comes to the foreground, in one place. The work that reads the
 * mailbox, recovers questions and republishes state is spaced: a resume closer than [MIN_SPACING_MILLIS] to the
 * last one (rotation, a permission dialog, coming back from a settings screen) does not repeat it. Each call does
 * exactly what it did when it was made from `MainActivity.onResume`.
 *
 * The shortcut engine's foreground registration is not spaced: `onPause` clears it, so skipping it after a short
 * pause would leave the shortcuts without an activity to launch from.
 */
object AppForegroundCoordinator {
  const val MIN_SPACING_MILLIS = 5_000L

  internal var clock: () -> Long = SystemClock::elapsedRealtime
  @Volatile internal var lastOpenedAt = 0L

  fun onAppOpened(activity: Activity) {
    com.example.phone.AndroidShortcutEngine.of(activity).visible(activity)
    com.example.phone.LiveUpdates.refresh(activity)
    val now = clock()
    synchronized(this) {
      if (lastOpenedAt != 0L && now - lastOpenedAt in 0 until MIN_SPACING_MILLIS) return
      lastOpenedAt = now
    }
    // Insto opened: the signed mailbox is read at once (off the main thread, at most every 20 seconds).
    runCatching { com.example.phone.InstinctMailbox.pollSoon(activity, com.example.phone.MailboxPollOrigin.APP_OPENED) }
    com.example.phone.InstinctQuestionNotifications.recoverSoon(activity)
    com.example.phone.NotificationAccessService.connected?.calendarPermissionChanged()
    com.example.phone.InstinctContextScheduler.signal(activity)
    com.example.phone.TimeReminders.refreshSoon(activity)
    com.example.phone.InstinctCatalogPublisher.changed(activity)
    com.example.phone.InstinctPlanEngine.prerequisitesChanged(activity)
  }
}
