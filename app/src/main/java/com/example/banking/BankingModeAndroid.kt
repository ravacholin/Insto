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
  const val ACTION_CHECK = "com.example.banking.CHECK"
  /** How long a background thread waits for the pause before opening a banking app anyway. */
  const val LAUNCH_WAIT_MS = BankingModePolicy.DEACTIVATE_TIMEOUT_MS + 1_000L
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
      autoConfig = BankingAutoSettings(app)::config,
      foreground = UsageForeground(app),
    )
  }

  /** The accessibility service saw a window of [pkg] come to the front: true when it started (or kept) the pause. */
  fun onAppInFront(context: Context, pkg: String): Boolean = manager(context).onAppInFront(pkg)

  /**
   * Insto opens [pkg] (a command, a shortcut, a scene): a banking app of the list is opened only once its pause is
   * confirmed, so it never finds the service still enabled. On the main thread [launch] runs later, from the
   * confirmation; on any other thread this one waits, at most [LAUNCH_WAIT_MS], and then opens it in every case.
   */
  fun launchAfterPause(context: Context, pkg: String, launch: () -> Unit) {
    val manager = runCatching { manager(context) }.getOrNull()
    if (manager == null || !manager.pausesBefore(pkg)) { launch(); return }
    if (Looper.myLooper() == Looper.getMainLooper()) {
      manager.beforeLaunch(pkg) { launch() }
      return
    }
    val ready = java.util.concurrent.CountDownLatch(1)
    Handler(Looper.getMainLooper()).post { manager.beforeLaunch(pkg) { ready.countDown() } }
    runCatching { ready.await(LAUNCH_WAIT_MS, java.util.concurrent.TimeUnit.MILLISECONDS) }
    launch()
  }

  /** Whether the person gave Insto usage access: without it the automatic pause cannot notice the banking app was left. */
  fun hasUsageAccess(context: Context): Boolean = UsageForeground(context.applicationContext).available()

  /** Android's «Acceso de uso» page, where the person lets Insto see which app is in front (Insto's entry if possible). */
  fun openUsageAccess(context: Context): Boolean {
    val flags = Intent.FLAG_ACTIVITY_NEW_TASK
    val own = Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS,
      android.net.Uri.fromParts("package", context.packageName, null)).addFlags(flags)
    return runCatching { context.startActivity(own); true }.getOrElse {
      runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_USAGE_ACCESS_SETTINGS).addFlags(flags)); true }
        .getOrDefault(false)
    }
  }

  /** Ajustes › Modo banco, in shared preferences of this phone (the apps are the ones installed here). */
  class BankingAutoSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun config(): BankingAutoConfig = BankingAutoConfig.from(
      if (prefs.contains(KEY_ENABLED)) prefs.getBoolean(KEY_ENABLED, true) else null,
      if (prefs.contains(KEY_PACKAGES)) prefs.getStringSet(KEY_PACKAGES, emptySet()).orEmpty().toSet() else null,
      if (prefs.contains(KEY_GRACE)) prefs.getLong(KEY_GRACE, BankingAutoConfig.DEFAULT_GRACE_MS) else null,
    )
    fun setEnabled(value: Boolean) = prefs.edit().putBoolean(KEY_ENABLED, value).apply()
    fun setPackages(value: Set<String>) = prefs.edit().putStringSet(KEY_PACKAGES, value.toSet()).apply()
    fun setGraceMs(value: Long) = prefs.edit().putLong(KEY_GRACE, value).apply()

    companion object {
      const val FILE = "banking_auto"
      private const val KEY_ENABLED = "enabled"
      private const val KEY_PACKAGES = "packages"
      private const val KEY_GRACE = "grace_ms"
    }
  }

  /**
   * Which app is in front, from [UsageStatsManager] events: only `ACTIVITY_RESUMED` package names and times, read
   * when an automatic pause asks (its check alarm, a screen resuming, the manual timer's end). Without usage access it
   * knows nothing ([ForegroundSample.Unknown]) and the pause simply waits for the person.
   */
  private class UsageForeground(private val app: Context) : BankingForeground {
    override fun available(): Boolean = runCatching {
      val ops = app.getSystemService(android.app.AppOpsManager::class.java)
      val mode = ops.unsafeCheckOpNoThrow(android.app.AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), app.packageName)
      if (mode == android.app.AppOpsManager.MODE_DEFAULT)
        app.checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) == PackageManager.PERMISSION_GRANTED
      else mode == android.app.AppOpsManager.MODE_ALLOWED
    }.getOrDefault(false)

    override fun sample(banks: Set<String>, from: Long, now: Long): ForegroundSample {
      if (!available()) return ForegroundSample.Unknown
      val usage = app.getSystemService(android.app.usage.UsageStatsManager::class.java) ?: return ForegroundSample.Unknown
      val events = usage.queryEvents(from, now) ?: return ForegroundSample.Unknown
      val resumed = ArrayList<Pair<String, Long>>()
      val event = android.app.usage.UsageEvents.Event()
      while (events.hasNextEvent()) {
        events.getNextEvent(event)
        if (event.eventType == android.app.usage.UsageEvents.Event.ACTIVITY_RESUMED) resumed += event.packageName to event.timeStamp
      }
      return BankingForegroundReader.read(resumed, banks)
    }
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
    private fun check() = PendingIntent.getBroadcast(app, REQUEST_CHECK,
      Intent(app, BankingModeReceiver::class.java).setAction(ACTION_CHECK),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    // Wall clock like the rest of the record, but RTC (not RTC_WAKEUP): a screen off never wakes the phone for it.
    override fun scheduleCheck(at: Long) = alarms.setWindow(AlarmManager.RTC, at, CHECK_WINDOW_MS, check())
    override fun cancelCheck() = alarms.cancel(check())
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
    val auto = record.trigger == BankingTrigger.AUTO
    // An automatic pause has no countdown and no «+2 minutos»: it lasts while the banking app is in front.
    val running = !auto && record.expiresAt > now && record.phase != BankingPhase.AWAITING_REACTIVATION
    val text = when {
      record.phase == BankingPhase.REACTIVATING -> BankingModeText.REACTIVATING
      auto && record.phase == BankingPhase.AWAITING_REACTIVATION -> BankingModeText.AUTO_ENDED
      auto -> BankingModeText.AUTO_PAUSED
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
      .apply { if (!auto) addAction(Notification.Action.Builder(null, BankingModeText.EXTEND, extend).build()) }
      .addAction(Notification.Action.Builder(null, BankingModeText.REACTIVATE, reactivate).build())
      .build()
  }

  private const val REQUEST_EXPIRE = 7_421
  private const val REQUEST_EXTEND = 7_422
  private const val REQUEST_REACTIVATE = 7_423
  private const val REQUEST_OPEN = 7_424
  private const val REQUEST_CHECK = 7_425
  /** The check may come this much later, so Android can batch it with other work. */
  private const val CHECK_WINDOW_MS = 5_000L
}
