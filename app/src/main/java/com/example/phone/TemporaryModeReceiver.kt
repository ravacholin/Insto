package com.example.phone

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * The end of a temporary mode, and the moments its alarm must be checked again (1.43.0): a boot, an update of Insto
 * and a change of the clock or the time zone. The lease keeps an absolute end ([ModeLease.expiresAt], RTC), so after a
 * clock change [TemporaryModeManager.reconcile] ends a mode that is already over or arms its end again.
 */
class TemporaryModeReceiver : BroadcastReceiver() {
 override fun onReceive(context:Context,intent:Intent) {
  if(intent.action==TemporaryModeManager.EXPIRE) runCatching { Punctuality.observe(context,intent,Punctuality.Kind.TEMPORARY_MODE) }
  runCatching {
   val manager=TemporaryModeManager(context)
   if(intent.action==Intent.ACTION_BOOT_COMPLETED) manager.reconcile(boot=true)
   else manager.reconcile()
  }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.PROGRAMACION,it) }
 }
}
