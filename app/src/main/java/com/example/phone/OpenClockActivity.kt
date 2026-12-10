package com.example.phone

import android.app.Activity
import android.app.NotificationManager
import android.content.Intent
import android.os.Bundle
import android.provider.AlarmClock

/**
 * «Abrir Reloj» and a tap on the holiday or working-day notice (1.62.0): takes the notice away and opens the clock's
 * alarms, with no screen of its own. An activity, not a broadcast: since Android 12 a notification may not open an
 * activity through a receiver.
 */
class OpenClockActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val id = intent?.getIntExtra(EXTRA_NOTIFICATION, 0) ?: 0
    if (id == ProactiveScheduler.HOLIDAY_NOTIFICATION || id == ProactiveScheduler.WORKDAY_NOTIFICATION)
      runCatching { getSystemService(NotificationManager::class.java)?.cancel(id) }
    runCatching { startActivity(Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION, it) }
    finish()
  }

  companion object {
    const val EXTRA_NOTIFICATION = "notification"
  }
}
