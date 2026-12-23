package com.example.phone

import android.app.job.JobParameters
import android.app.job.JobService

/**
 * The changes of the default network that the proactive suggestions care about (1.95.0): arriving on a wifi or leaving
 * it, and getting Internet back. Fed by the default network callback the process already keeps
 * ([CapabilityHealthRuntime]); the same state again says nothing. Android calls a callback from one thread at a time.
 * [wifi]: the wifi that is the default network, null on any other or none.
 */
internal class NetworkMoves(private var wifi: Long?, private var online: Boolean) {
  data class Move(val wifiChanged: Boolean, val backOnline: Boolean)

  fun seen(wifi: Long?, online: Boolean): Move? {
    val move = Move(wifi != this.wifi, online && !this.online)
    this.wifi = wifi
    this.online = online
    return move.takeIf { it.wifiChanged || it.backOnline }
  }

  fun lost(): Move? = seen(null, false)
}

/**
 * What stays registered with Android so that a closed Insto still hears of a wifi place (1.95.0). A PendingIntent
 * network callback tells only that a matching network is there, once, and Android releases it: registered while
 * already on wifi it was spent at once, and it never told of leaving. So it is armed only off wifi, again at each
 * evaluation there, and on wifi a one-time job waits for the mobile network instead. Armed only for what is not true
 * yet, neither fires at once: no loop. Pure.
 */
internal object NetworkWatch {
  data class Plan(val arrival: Boolean, val departure: Boolean)

  /** [onWifi] null: Android did not say. [onMobile]: the default network is the mobile one, with a wifi also there. */
  fun plan(wanted: Boolean, onWifi: Boolean?, onMobile: Boolean): Plan =
    Plan(arrival = wanted && onWifi == false, departure = wanted && onWifi == true && !onMobile)
}

/** The mobile network is back: the phone left its wifi (1.95.0). Evaluates once and does not repeat itself. */
class ProactiveNetworkJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL) {
      // Ended first: the evaluation may schedule this same job again, and that must not stop the one running.
      jobFinished(params, false)
      ProactiveScheduler.signal(applicationContext)
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean = false
}
