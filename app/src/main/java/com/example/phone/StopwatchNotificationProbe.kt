package com.example.phone

import android.app.NotificationManager
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.SystemClock
import com.example.phone.StopwatchNotificationDiagnostics.Check
import com.example.phone.StopwatchNotificationDiagnostics.Found
import com.example.phone.StopwatchNotificationDiagnostics.Outcome
import com.example.phone.StopwatchNotificationDiagnostics.Pass
import com.example.phone.StopwatchNotificationDiagnostics.Variant

/**
 * 1.60.4: records each pass of [LiveUpdatePublisher.publish] for the stopwatch's notification (ID 53), reads Android's
 * active notifications [StopwatchNotificationDiagnostics.CHECK_AFTER_MS] after each publication (never at once: Android
 * posts them asynchronously) and runs «Probar variantes». Kept in `live_updates_diag`; never in the backup's way.
 */
internal object StopwatchNotificationProbe {
  private const val PREFS = "live_updates_diag"
  private val lock = Object()
  private var lastPass: Pass? = null
  private var lastCheck: Check? = null

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** One pass for the 53; a publication schedules the read of the active notifications. Never throws. */
  fun record(context: Context, pass: Pass) {
    runCatching {
      synchronized(lock) { lastPass = pass; lock.notifyAll() }
      prefs(context).edit().apply {
        putPass("pass", pass)
        if (pass.posted) putPass("published", pass)
      }.apply()
      if (pass.posted) LiveUpdates.later(context, StopwatchNotificationDiagnostics.CHECK_AFTER_MS) { check(it, pass.at) }
    }
  }

  private fun check(context: Context, publishedAt: Long) {
    runCatching {
      val check = read(context, publishedAt)
      synchronized(lock) { lastCheck = check; lock.notifyAll() }
      prefs(context).edit().putCheck(check).apply()
    }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
  }

  private fun read(context: Context, publishedAt: Long): Check {
    val manager = context.getSystemService(NotificationManager::class.java)
    val active = manager?.activeNotifications.orEmpty().filter { it.packageName == context.packageName }
    val watch = active.firstOrNull { it.id == LiveUpdates.STOPWATCH_NOTIFICATION_ID && it.tag == null }
    return Check(
      at = System.currentTimeMillis(), publishedAt = publishedAt,
      found = watch?.let { sbn ->
        val n = sbn.notification
        Found(n.flags, n.category, n.channelId, n.group ?: sbn.overrideGroupKey?.let { "automático ($it)" })
      },
      activeIds = active.map { it.id }.distinct(),
      channelImportance = manager?.getNotificationChannel(LiveUpdates.CHANNEL)?.importance,
      appEnabled = manager?.areNotificationsEnabled(),
    )
  }

  /**
   * After a start of the stopwatch: waits (off the main thread) for the first publication from [since] on and its read.
   * The reply's extra sentence, or null when it shows, when there was nothing to publish or when it took too long.
   */
  fun awaitReply(since: Long, timeoutMs: Long): String? {
    val deadline = SystemClock.elapsedRealtime() + timeoutMs
    synchronized(lock) {
      var left = timeoutMs
      while (left > 0) {
        lastCheck?.takeIf { it.publishedAt >= since }?.let { return StopwatchNotificationDiagnostics.notActiveReply(it) }
        lastPass?.takeIf { it.at >= since }?.let { pass ->
          if (!pass.posted) return null
          if (pass.failed) return StopwatchNotificationDiagnostics.failedReply(pass)
        }
        lock.wait(left)
        left = deadline - SystemClock.elapsedRealtime()
      }
      return lastCheck?.takeIf { it.publishedAt >= since }?.let(StopwatchNotificationDiagnostics::notActiveReply)
    }
  }

  /** The Centro de salud's row, from what is kept. */
  fun healthLines(context: Context): List<String> {
    val prefs = prefs(context)
    return StopwatchNotificationDiagnostics.healthLines(prefs.pass("published"), prefs.pass("pass"), prefs.check())
  }

  /**
   * «Probar variantes»: one at a time, with test IDs, the stopwatch's notification with one difference; read
   * [StopwatchNotificationDiagnostics.CHECK_AFTER_MS] later; cancelled at once and, at the end, all of them again.
   * About 25 s; call it off the main thread.
   */
  fun runVariants(context: Context, progress: (String) -> Unit): List<Outcome> {
    val app = context.applicationContext
    val manager = app.getSystemService(NotificationManager::class.java) ?: return emptyList()
    val variants = Variant.values()
    val outcomes = mutableListOf<Outcome>()
    try {
      variants.forEachIndexed { index, variant ->
        progress("Probando ${index + 1} de ${variants.size}: ${variant.label}")
        if (variant == Variant.PROGRESS && Build.VERSION.SDK_INT < 36) {
          outcomes += Outcome(variant, active = false, skipped = "la barra es de Android 16")
          return@forEachIndexed
        }
        val id = StopwatchNotificationDiagnostics.testId(variant)
        val error = runCatching {
          fun post(targetId: Int, shown: LiveUpdatePlan.Shown) =
            manager.notify(targetId, LiveUpdatePublisher.build(app, shown, System.currentTimeMillis()) { _, action ->
              LiveUpdateReceiver.testIntent(app, targetId, action)
            })
          val now = System.currentTimeMillis()
          val shown = StopwatchNotificationDiagnostics.apply(variant, StopwatchNotificationDiagnostics.stopwatchPlan(now), now)
          if (variant.afterOther) post(StopwatchNotificationDiagnostics.OTHER_ID, StopwatchNotificationDiagnostics.timerPlan(now))
          post(id, shown)
          if (variant.twice) { Thread.sleep(150L); post(id, shown) }
        }.exceptionOrNull()
        Thread.sleep(StopwatchNotificationDiagnostics.CHECK_AFTER_MS)
        val active = manager.activeNotifications.any { it.id == id && it.tag == null }
        outcomes += Outcome(variant, active, StopwatchNotificationDiagnostics.notifyResult(error))
        runCatching { manager.cancel(id); manager.cancel(StopwatchNotificationDiagnostics.OTHER_ID) }
        Thread.sleep(300L)
      }
    } finally {
      StopwatchNotificationDiagnostics.TEST_IDS.forEach { runCatching { manager.cancel(it) } }
    }
    return outcomes
  }

  private fun SharedPreferences.Editor.putPass(key: String, pass: Pass) {
    putLong("$key.at", pass.at).putString("$key.thread", pass.thread).putString("$key.plan", pass.plan)
      .putString("$key.notify", pass.notify).putBoolean("$key.cancelled", pass.cancelled)
  }

  private fun SharedPreferences.pass(key: String): Pass? {
    if (!contains("$key.at")) return null
    return Pass(getLong("$key.at", 0L), getString("$key.thread", null).orEmpty(), getString("$key.plan", null).orEmpty(),
      getString("$key.notify", null), getBoolean("$key.cancelled", false))
  }

  private fun SharedPreferences.Editor.putCheck(check: Check): SharedPreferences.Editor {
    putLong("check.at", check.at).putLong("check.published", check.publishedAt)
      .putString("check.ids", check.activeIds.joinToString(","))
      .putInt("check.importance", check.channelImportance ?: NONE)
      .putInt("check.enabled", when (check.appEnabled) { true -> 1; false -> 0; null -> NONE })
      .putBoolean("check.found", check.found != null)
    check.found?.let {
      putInt("check.flags", it.flags).putString("check.category", it.category).putString("check.channel", it.channel)
        .putString("check.group", it.group)
    }
    return this
  }

  private fun SharedPreferences.check(): Check? {
    if (!contains("check.at")) return null
    val found = if (!getBoolean("check.found", false)) null
    else Found(getInt("check.flags", 0), getString("check.category", null), getString("check.channel", null), getString("check.group", null))
    return Check(getLong("check.at", 0L), getLong("check.published", 0L), found,
      getString("check.ids", null).orEmpty().split(',').mapNotNull { it.toIntOrNull() },
      getInt("check.importance", NONE).takeIf { it != NONE },
      when (getInt("check.enabled", NONE)) { 1 -> true; 0 -> false; else -> null })
  }

  private const val NONE = Int.MIN_VALUE
}
