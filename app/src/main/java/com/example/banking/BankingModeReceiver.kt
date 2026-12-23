package com.example.banking

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Bundle
import com.example.ui.AccessibilitySetup

/**
 * The end of the pause and «+2 minutos», and the moments its alarm must be checked again (a boot, an update of
 * Insto, a change of the clock or the time zone), as [com.example.phone.TemporaryModeReceiver] does for its lease.
 * The end only updates the notification: it never opens a screen over the app in front.
 */
class BankingModeReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    runCatching {
      val manager = BankingModeAndroid.manager(context)
      when (intent.action) {
        BankingModeAndroid.ACTION_EXPIRE -> manager.expire(intent.getStringExtra(BankingModeAndroid.EXTRA_ID))
        BankingModeAndroid.ACTION_EXTEND -> manager.extend()
        BankingModeAndroid.ACTION_CHECK -> manager.checkForeground()
        // Boot, update, clock: the pause is read again; an end already past is noticed, one ahead is armed again.
        else -> manager.expire(null)
      }
    }.onFailure { com.example.phone.SwallowedFailures.note(com.example.phone.SwallowedFailures.Area.PROGRAMACION, it) }
  }
}

/**
 * «Reactivar accesibilidad» in the notification: Insto turns its service back on when it has the permission, or else
 * opens Android's page for it ([AccessibilitySetup]); then leaves. No window of its own (a notification may open an activity, not a receiver).
 */
class BankingModeReactivateActivity : Activity() {
  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    val result = runCatching { BankingModeAndroid.manager(this).reactivate() }
      .getOrDefault(BankingTapResult(openSettings = true))
    if (result.openSettings) AccessibilitySetup.open(this)
    result.message?.let { android.widget.Toast.makeText(applicationContext, it, android.widget.Toast.LENGTH_LONG).show() }
    finish()
  }
}
