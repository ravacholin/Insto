package com.example.phone

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.example.phone.StopwatchNotificationDiagnostics.Pass

/**
 * 1.62.0: the passive record of the stopwatch's notification (ID 53) for the Centro de salud: the last pass of
 * [LiveUpdatePublisher.publish] and the last one that called notify(), each with its plan and outcome. Kept in
 * `live_updates_diag` with [SharedPreferences.Editor.apply] (never waits); never in the backup's way. It replaces the
 * 1.60.4 probe (the read of the active notifications 2.5 s later, the waiting reply and «Probar variantes»).
 */
internal object StopwatchNotificationLog {
  private const val PREFS = "live_updates_diag"

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  /** One pass for the 53. Never throws. */
  fun record(context: Context, pass: Pass) {
    runCatching {
      prefs(context).edit {
        putPass("pass", pass)
        if (pass.posted) putPass("published", pass)
      }
    }
  }

  /** The Centro de salud's row, from what is kept. */
  fun healthLines(context: Context): List<String> {
    val prefs = prefs(context)
    return StopwatchNotificationDiagnostics.healthLines(prefs.pass("published"), prefs.pass("pass"))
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
}
