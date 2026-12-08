package com.example.clock

import android.content.Context
import android.os.PowerManager
import android.util.Log

/**
 * 1.54.0: keeps the CPU awake between a timer's alarm and [TimerRingingService.onStartCommand]. [LocalClockReceiver]
 * finishes its `goAsync` before the service starts, and in that gap the phone could fall asleep again. Taken just
 * before the service is asked to start, released once it plays; [TIMEOUT_MS] makes sure it is never left held.
 */
internal object TimerWakeLock {
  private const val TAG = "insto:temporizador"
  private const val TIMEOUT_MS = 10_000L
  private var lock: PowerManager.WakeLock? = null

  @Synchronized fun acquire(context: Context) {
    runCatching {
      val held = lock ?: context.applicationContext.getSystemService(PowerManager::class.java)
        ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, TAG)?.apply { setReferenceCounted(false) }
        ?: return
      lock = held
      // Not reference counted: a second acquire only extends the timeout.
      held.acquire(TIMEOUT_MS)
    }.onFailure { Log.w("TimerWakeLock", "No se pudo tomar el wakelock del temporizador", it) }
  }

  @Synchronized fun release() {
    runCatching { lock?.takeIf { it.isHeld }?.release() }
  }
}
