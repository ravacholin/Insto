package com.example.ui

import android.app.Application
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner

/**
 * Inicio (1.63.0): the assistant's one session for the whole process. The pill ([com.example.assist.AssistActivity])
 * and Inicio ([com.example.MainActivity]) take the same [MainViewModel] from here instead of one each: the same
 * [FloatingAssistantState], the same voice capture (one microphone, never two listenings), the same request in
 * progress, result card, confirmations, follow-up and workflow. Both surfaces draw that state; neither keeps a copy.
 *
 * Its lifetime is the one each activity's own store gave before: the view model is cleared (its [MainViewModel.onCleared]
 * lets go of the session exactly as when the panel finished) when no surface holds it any more and no handoff is on
 * its way. A handoff ([beginHandoff]) keeps it alive between the moment one surface leaves for the other and the moment
 * the other takes it, bounded by [HANDOFF_MILLIS] in case the other never comes.
 *
 * Main thread only.
 */
class AssistantSession(private val app: Application) : ViewModelStoreOwner {
  override val viewModelStore: ViewModelStore = ViewModelStore()

  /** Where the session is drawn. */
  enum class Surface { PILL, HOME }

  private val ledger = AssistantSessionLedger(SystemClock::elapsedRealtime)
  private val main = Handler(Looper.getMainLooper())
  private val expiry = Runnable { expireOwners() }
  private var model: MainViewModel? = null

  private fun expireOwners() {
    val clear = ledger.expire { model?.abandonSurfacePermissions(it) }
    if (clear) clearSession()
    scheduleExpiry()
  }

  private fun clearSession() {
    model = null
    viewModelStore.clear()
  }

  /**
   * The view model of the session; created on first use with this process's [Application]. A new factory each time,
   * never AndroidX's shared one, which keeps the first Application it saw.
   */
  fun viewModel(): MainViewModel =
    ViewModelProvider(this, ViewModelProvider.AndroidViewModelFactory(app))[MainViewModel::class.java].also { model = it }

  /** A surface's activity took the session ([android.app.Activity.onCreate]); [owner] survives recreation. */
  fun acquire(owner: String, surface: Surface): Boolean {
    expireOwners()
    val retained = ledger.acquire(owner, surface)
    scheduleExpiry()
    return retained
  }

  /** 1.63.0: the replacement activity has the same time to reclaim its owner as a handoff. */
  fun recreating(owner: String) {
    ledger.recreating(owner)
    scheduleExpiry()
  }

  /**
   * That activity is gone for good (destroyed, not recreated). True when the session was cleared with it: nothing else
   * holds it and no handoff waits.
   */
  fun release(owner: String): Boolean {
    model?.abandonSurfacePermissions(owner)
    val clear = ledger.release(owner) { model?.abandonSurfacePermissions(it) }
    if (clear) clearSession()
    scheduleExpiry()
    return clear
  }

  /** Whether another surface than [owner]'s still holds the session. */
  fun heldByOthers(owner: String): Boolean = ledger.heldByOthers(owner)

  /** One surface is about to hand the session to [to]: neither its stop nor its end may touch the session. */
  fun beginHandoff(to: Surface) {
    ledger.beginHandoff(to)
    scheduleExpiry()
  }

  private fun scheduleExpiry() {
    main.removeCallbacks(expiry)
    ledger.nextExpiry()?.let { main.postDelayed(expiry, (it - SystemClock.elapsedRealtime()).coerceAtLeast(0)) }
  }

  /** A handoff towards [surface] is on its way (or [surface] null: towards any). */
  fun handingOff(surface: Surface? = null): Boolean = ledger.handingOff(surface)

  /** [surface] arrived: the handoff it was waiting for is done. True when there was one. */
  fun completeHandoff(surface: Surface): Boolean = ledger.completeHandoff(surface).also { scheduleExpiry() }

  fun started(owner: String) = ledger.started(owner)
  fun stopped(owner: String) = ledger.stopped(owner)
  /** Whether [surface] is on screen now (between its start and its stop). */
  fun isStarted(surface: Surface): Boolean = ledger.isStarted(surface)

  companion object {
    const val OWNER_STATE = "assistant_session_owner"
    const val HANDOFF_MILLIS = 5_000L

    /** The process's session, or null outside [com.example.InstoApplication] (some tests): each activity then keeps its own. */
    fun of(context: Context): AssistantSession? = (context.applicationContext as? com.example.InstoApplication)?.assistantSession
  }
}

/**
 * The pure rule of [AssistantSession]: who holds the session, which surfaces are visible, and the handoff in flight.
 * A JVM test checks it ([AssistantSessionLedgerTest]).
 */
class AssistantSessionLedger(private val clock: () -> Long) {
  private val holders = LinkedHashMap<String, AssistantSession.Surface>()
  private val recreating = HashMap<String, Long>()
  private val visible = HashSet<String>()
  private var handoff: Pair<AssistantSession.Surface, Long>? = null

  fun acquire(owner: String, surface: AssistantSession.Surface): Boolean {
    recreating.remove(owner)
    return holders.put(owner, surface) != null
  }

  fun recreating(owner: String) {
    visible.remove(owner)
    if (owner in holders) recreating[owner] = clock() + AssistantSession.HANDOFF_MILLIS
  }

  fun release(owner: String, onExpired: (String) -> Unit = {}): Boolean {
    holders.remove(owner)
    recreating.remove(owner)
    visible.remove(owner)
    return expire(onExpired)
  }

  fun heldByOthers(owner: String): Boolean = holders.keys.any { it != owner }

  fun beginHandoff(to: AssistantSession.Surface) {
    handoff = to to clock() + AssistantSession.HANDOFF_MILLIS
  }

  fun handingOff(surface: AssistantSession.Surface?): Boolean {
    val (to, until) = handoff ?: return false
    if (clock() >= until) return false
    return surface == null || surface == to
  }

  fun completeHandoff(surface: AssistantSession.Surface): Boolean {
    if (!handingOff(surface)) return false
    handoff = null
    return true
  }

  /** Drops expired owners and handoffs. True when the session can end. */
  fun nextExpiry(): Long? = listOfNotNull(recreating.values.minOrNull(), handoff?.second).minOrNull()

  fun expire(onExpired: (String) -> Unit = {}): Boolean {
    val now = clock()
    if (handoff?.second?.let { it <= now } == true) handoff = null
    recreating.entries.removeAll { (owner, deadline) ->
      if (now < deadline) false
      else {
        holders.remove(owner)
        visible.remove(owner)
        onExpired(owner)
        true
      }
    }
    return !handingOff(null) && holders.isEmpty()
  }

  fun started(owner: String) { if (owner in holders) visible += owner }
  fun stopped(owner: String) { visible -= owner }
  fun isStarted(surface: AssistantSession.Surface): Boolean = visible.any { holders[it] == surface }
}
