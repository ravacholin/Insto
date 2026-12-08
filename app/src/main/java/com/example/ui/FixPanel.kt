package com.example.ui

import android.app.Application
import android.net.ConnectivityManager
import android.net.Network
import android.os.Handler
import android.os.Looper
import com.example.phone.LocalCounters

/**
 * Errores con arreglo a un toque (1.44.0), in the panel: the button under an error ([PanelErrors]) and the request
 * kept while the person applies the fix ([FixThenResume]). When the fix is met (the permission given, the service on
 * when coming back, the network back) the same request goes again through the usual path, so any confirmation is asked
 * again. Another request or a closed panel: nothing resumes. Only the text is held, in memory; never the audio.
 */
internal class FixPanel(private val app: Application, clock: () -> Long, private val host: Host) {
  interface Host {
    val generation: Long
    var state: FloatingAssistantState
    /** The request that failed: its text, [AUDIO] for an audio still in the panel, or null. */
    fun failedRequest(): String?
    fun resend(request: String)
    /** «Mandarlo cuando haya conexión»: into 1.43.0's queue. */
    fun keepPending()
    fun online(): Boolean
  }

  private val resume = FixThenResume(clock)
  private var offered: String? = null
  private var networkCallback: ConnectivityManager.NetworkCallback? = null
  private val main = Handler(Looper.getMainLooper())

  /** Counts an error shown with its fix, once per error. */
  fun shown(error: String?) {
    if (error == null || error == offered) return
    offered = error
    if (PanelErrors.fixFor(error) != null) LocalCounters.add(LocalCounters.Key.FIX_OFFERED)
  }

  /** Whether «Mandarlo cuando haya conexión» applies: a request there is to keep. */
  fun canWait(): Boolean = host.failedRequest() != null

  /** The person touched the fix. Returns whether the activity has something to open or ask (false: done here). */
  fun tapped(fix: PanelFix): Boolean {
    LocalCounters.add(LocalCounters.Key.FIX_TAPPED)
    if (fix is PanelFix.OpenSettings && fix.key == "spotify") {
      resume.drop()
      return true
    }
    val request = host.failedRequest()
    when (fix) {
      PanelFix.Retry -> { resume.drop(); request?.let(host::resend); return false }
      PanelFix.Network -> {
        if (request == null) return false
        if (host.online()) { resume.drop(); host.resend(request); return false }
        host.keepPending()
        resume.hold(fix, request, host.generation, host.state.error.orEmpty())
        host.state = host.state.copy(error = null, status = WAITING)
        watchNetwork()
        return false
      }
      else -> {
        if (request != null) resume.hold(fix, request, host.generation, host.state.error.orEmpty())
        return true
      }
    }
  }

  /**
   * The panel came back (or a permission was answered): [met] says whether the held fix is met now. Met: «Listo, sigo
   * con tu pedido» and the request again. Not met: the error stays as it was. The network waits for its own callback.
   */
  fun check(met: (PanelFix) -> Boolean) {
    val held = resume.held ?: return
    if (held.fix == PanelFix.Network) return
    if (!met(held.fix)) { resume.cancel(); return }
    resumeHeld()
  }

  private fun resumeHeld() {
    val taken = resume.take(host.generation) ?: return
    unwatchNetwork()
    LocalCounters.add(LocalCounters.Key.FIX_RESUMED)
    host.state = host.state.copy(error = null, status = FixThenResume.RESUMING)
    host.resend(taken.text)
  }

  private fun watchNetwork() {
    if (networkCallback != null) return
    val connectivity = app.getSystemService(ConnectivityManager::class.java) ?: return
    val callback = object : ConnectivityManager.NetworkCallback() {
      override fun onAvailable(network: Network) {
        // Android says «available» before Internet is validated: a moment later, checked again.
        main.postDelayed({ if (host.online() && resume.held?.fix == PanelFix.Network) resumeHeld() }, NETWORK_SETTLE_MILLIS)
      }
    }
    runCatching { connectivity.registerDefaultNetworkCallback(callback) }.onSuccess { networkCallback = callback }
  }

  private fun unwatchNetwork() {
    val callback = networkCallback ?: return
    networkCallback = null
    runCatching { app.getSystemService(ConnectivityManager::class.java)?.unregisterNetworkCallback(callback) }
  }

  /** Another request started or the panel closed: nothing resumes. */
  fun drop() {
    resume.drop()
    unwatchNetwork()
    offered = null
  }

  companion object {
    const val AUDIO = "\u0000audio"
    const val WAITING = "Queda en espera. Lo hago cuando vuelva la conexión, si el panel sigue abierto; si no, te aviso."
    private const val NETWORK_SETTLE_MILLIS = 1_500L
  }
}
