package com.example.banking

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.example.MainActivity
import com.example.assist.PingAutoSendAccessibilityService
import java.io.File

/**
 * Modo bancario on Android: the one [BankingModeManager] of the process and its pieces, built the way
 * [com.example.phone.TemporaryModeManager] keeps its lease (an [AtomicFile] in no-backup storage, an RTC alarm to a
 * receiver, an ongoing low-importance notification).
 */
object BankingModeAndroid {
  const val NOTIFICATION_ID = 7_421
  const val CHANNEL = "banking-mode"
  const val ACTION_EXPIRE = "com.example.banking.EXPIRE"
  const val ACTION_EXTEND = "com.example.banking.EXTEND"
  const val EXTRA_ID = "id"

  @Volatile private var shared: BankingModeManager? = null

  fun manager(context: Context): BankingModeManager = shared ?: synchronized(this) {
    shared ?: create(context.applicationContext).also { shared = it }
  }

  /** Tests put a manager on fakes here, and null back in their teardown. */
  @androidx.annotation.VisibleForTesting
  internal fun installForTest(manager: BankingModeManager?) { shared = manager }

  private fun create(app: Context): BankingModeManager {
    val main = Handler(Looper.getMainLooper())
    return BankingModeManager(
      storage = FileStorage(File(app.noBackupFilesDir, "banking-mode.json")),
      accessibility = ServiceAccessibility(app),
      alarms = SystemAlarms(app),
      notices = SystemNotices(app),
      clock = System::currentTimeMillis,
      delays = { millis, block -> main.postDelayed(block, millis) },
      swallowed = { com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.PROGRAMACION, it) },
    )
  }

  internal class FileStorage(file: File) : BankingModeStorage {
    private val atomic = AtomicFile(file)
    override fun read(): BankingRecord? {
      if (!atomic.baseFile.exists()) return null
      return BankingRecord.parse(atomic.openRead().bufferedReader().use { it.readText() })
    }
    override fun write(record: BankingRecord?) {
      if (record == null) { atomic.delete(); return }
      val stream = atomic.startWrite()
      try { stream.write(record.json().toByteArray(Charsets.UTF_8)); atomic.finishWrite(stream) }
      catch (t: Exception) { atomic.failWrite(stream); throw t }
    }
  }

  /** Android's list of enabled services and the connected instance: the same checks the rest of Insto uses. */
  private class ServiceAccessibility(private val app: Context) : BankingAccessibility {
    override fun status() = AccessibilityStatus(PingAutoSendAccessibilityService.isEnabled(app),
      PingAutoSendAccessibilityService.isConnected())
    override fun disable(done: (Boolean) -> Unit): Boolean = PingAutoSendAccessibilityService.enterBankingPause(done)
  }

  private class SystemAlarms(private val app: Context) : BankingAlarms {
    private val alarms = app.getSystemService(AlarmManager::class.java)
    private fun pending(id: String?) = PendingIntent.getBroadcast(app, REQUEST_EXPIRE,
      Intent(app, BankingModeReceiver::class.java).setAction(ACTION_EXPIRE).apply { id?.let { putExtra(EXTRA_ID, it) } },
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    // One alarm at a time: the same PendingIntent replaces the previous end (an extension, a reboot, a clock change).
    override fun schedule(id: String, at: Long) {
      if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(id))
      else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pending(id))
    }
    override fun cancel() = alarms.cancel(pending(null))
  }

  private class SystemNotices(private val app: Context) : BankingNotices {
    private val manager = app.getSystemService(NotificationManager::class.java)
    override fun allowed(): Boolean =
      app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED &&
        manager.areNotificationsEnabled()
    override fun show(record: BankingRecord, now: Long): Boolean {
      if (!allowed()) return false
      manager.createNotificationChannel(NotificationChannel(CHANNEL, BankingModeText.TITLE, NotificationManager.IMPORTANCE_LOW))
      manager.notify(NOTIFICATION_ID, notification(app, record, now))
      return true
    }
    override fun cancel() = manager.cancel(NOTIFICATION_ID)
  }

  /**
   * Low importance and alert-once: neither the start nor the end interrupts the banking app in front. While the pause
   * runs, the system's own countdown chronometer counts to [BankingRecord.expiresAt]: nothing updates it each second.
   */
  fun notification(context: Context, record: BankingRecord, now: Long): Notification {
    val running = record.expiresAt > now && record.phase != BankingPhase.AWAITING_REACTIVATION
    val text = when {
      record.phase == BankingPhase.REACTIVATING -> BankingModeText.REACTIVATING
      running -> BankingModeText.PAUSED
      else -> BankingModeText.EXPIRED
    }
    val extend = PendingIntent.getBroadcast(context, REQUEST_EXTEND,
      Intent(context, BankingModeReceiver::class.java).setAction(ACTION_EXTEND),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val reactivate = PendingIntent.getActivity(context, REQUEST_REACTIVATE,
      Intent(context, BankingModeReactivateActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    val open = PendingIntent.getActivity(context, REQUEST_OPEN, Intent(context, MainActivity::class.java)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    return Notification.Builder(context, CHANNEL)
      .setSmallIcon(android.R.drawable.ic_lock_idle_lock)
      .setContentTitle(BankingModeText.TITLE)
      .setContentText(text)
      .setStyle(Notification.BigTextStyle().bigText(text))
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setCategory(Notification.CATEGORY_STATUS)
      .setContentIntent(open)
      .setWhen(if (running) record.expiresAt else now)
      .setShowWhen(running)
      .setUsesChronometer(running)
      .setChronometerCountDown(running)
      .addAction(Notification.Action.Builder(null, BankingModeText.EXTEND, extend).build())
      .addAction(Notification.Action.Builder(null, BankingModeText.REACTIVATE, reactivate).build())
      .build()
  }

  private const val REQUEST_EXPIRE = 7_421
  private const val REQUEST_EXTEND = 7_422
  private const val REQUEST_REACTIVATE = 7_423
  private const val REQUEST_OPEN = 7_424
}
