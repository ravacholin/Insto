package com.example.banking

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Where the pause is kept: written before Android is asked for anything. */
interface BankingModeStorage {
  fun read(): BankingRecord?
  fun write(record: BankingRecord?)
}

/** Insto's accessibility service, as Android reports it, and its own `disableSelf()`. */
interface BankingAccessibility {
  fun status(): AccessibilityStatus

  /**
   * Asks the connected service to stop its automations and call `disableSelf()`. [done] runs once, on the main
   * thread, with whether the call was made. False when no instance is connected ([done] is then never called).
   */
  fun disable(done: (Boolean) -> Unit): Boolean
}

/** The end of the pause, independent of every screen and of the service: an alarm of the system. */
interface BankingAlarms {
  fun schedule(id: String, at: Long)
  fun cancel()
}

/** The pause's ongoing notification. [show] is false when Android does not let Insto post it. */
interface BankingNotices {
  fun show(record: BankingRecord, now: Long): Boolean
  fun cancel()
  /** Whether Android lets Insto post it (permission and app notifications on). */
  fun allowed(): Boolean
}

/** The checks after `disableSelf()`, on virtual time in tests. */
fun interface BankingDelays {
  fun after(millis: Long, block: () -> Unit)
}

/** What a screen lets go of before the service goes: the panel, its microphone and its capture ([BankingModeManager.addReleaser]). */
fun interface BankingReleaser {
  fun releaseForBankingMode()
}

/** The state both buttons draw: the record and what Android said when it was last checked. */
data class BankingSnapshot(
  val record: BankingRecord?,
  val status: AccessibilityStatus,
  val button: BankingButton,
) {
  val phase: BankingPhase get() = record?.phase ?: BankingPhase.IDLE
}

/** What a tap did, for the screen to finish: open Android's page, or show a short text. */
data class BankingTapResult(val openSettings: Boolean = false, val message: String? = null)

/**
 * Modo bancario's single source of truth (one per process, [BankingModeAndroid.manager]). Every transition reads the
 * stored record, decides with [BankingModePolicy] and writes before acting, under one lock, so repeated or
 * simultaneous taps, a late check, a duplicated alarm and a reconnection cannot leave two pauses or a stale one.
 * The countdown lives in an alarm and a notification of the system: no screen, pill or service has to stay alive.
 * Separate from [com.example.phone.TemporaryModeManager], so both can run at once.
 */
class BankingModeManager(
  private val storage: BankingModeStorage,
  private val accessibility: BankingAccessibility,
  private val alarms: BankingAlarms,
  private val notices: BankingNotices,
  private val clock: () -> Long,
  private val delays: BankingDelays,
  private val newId: () -> String = { java.util.UUID.randomUUID().toString() },
  /** Notes a failure that is handled but worth counting (Centro de salud); never thrown. */
  private val swallowed: (Throwable) -> Unit = {},
) {
  private val lock = Any()
  private val releasers = java.util.concurrent.CopyOnWriteArraySet<BankingReleaser>()
  private val _state = MutableStateFlow(BankingSnapshot(null, AccessibilityStatus(false, false), BankingButton.SERVICE_OFF))
  val state: StateFlow<BankingSnapshot> = _state.asStateFlow()

  fun addReleaser(releaser: BankingReleaser) { releasers += releaser }
  fun removeReleaser(releaser: BankingReleaser) { releasers -= releaser }

  /** The record checked against Android now, with the alarm and the notice it needs. */
  fun refresh(): BankingSnapshot = synchronized(lock) {
    val now = clock()
    val stored = readSafely()
    val settled = BankingModePolicy.settle(stored, accessibility.status(), now)
    commit(stored, settled, now)
  }

  /**
   * A tap on a money button (main thread). Starting persists [BankingPhase.DEACTIVATING], lets every screen release
   * the panel, then asks the service to quiet down and call `disableSelf()`; Android's answer is checked after.
   */
  fun tap(): BankingTapResult {
    val snapshot = refresh()
    return when (BankingModePolicy.tap(snapshot.button)) {
      BankingTap.START -> start()
      BankingTap.REACTIVATE -> if (requestReactivation()) BankingTapResult(openSettings = true) else BankingTapResult()
      BankingTap.ACKNOWLEDGE -> { acknowledge(); BankingTapResult() }
      BankingTap.EXPLAIN -> BankingTapResult(message = BankingModeText.explanation(snapshot.button))
      BankingTap.NOTHING -> BankingTapResult()
    }
  }

  fun start(): BankingTapResult {
    val begun = synchronized(lock) {
      val now = clock()
      val stored = readSafely()
      when (val decision = BankingModePolicy.start(stored, accessibility.status(), now, newId())) {
        BankingModePolicy.Start.AlreadyActive -> return BankingTapResult()
        is BankingModePolicy.Start.Rejected -> {
          publish(stored, now)
          return BankingTapResult(message = BankingModeText.explanation(decision.button))
        }
        is BankingModePolicy.Start.Begin -> {
          // Persisted first: a process death from here on is recovered as this pause, never forgotten.
          try { storage.write(decision.record) } catch (t: Exception) {
            swallowed(t)
            return BankingTapResult(message = BankingModeText.explanation(BankingButton.ERROR))
          }
          publish(decision.record, now)
          decision.record
        }
      }
    }
    // Outside the lock: each screen closes its own panel (microphone, capture, pending request) on this thread.
    for (releaser in releasers) runCatching { releaser.releaseForBankingMode() }.onFailure(swallowed)
    val asked = runCatching { accessibility.disable { called -> onDisableCalled(begun.id, called) } }
      .onFailure(swallowed).getOrDefault(false)
    if (!asked) onDisableCalled(begun.id, false)
    // Without the notification the pause still runs; the way back is the money button or Android's settings.
    val noticed = runCatching { notices.allowed() }.getOrDefault(false)
    return BankingTapResult(message = if (noticed) null else BankingModeText.NOTIFICATIONS_OFF)
  }

  private fun onDisableCalled(id: String, called: Boolean) {
    if (!called) {
      synchronized(lock) {
        val now = clock()
        val stored = readSafely()
        commit(stored, BankingModePolicy.disableFailed(stored, id, accessibility.status(), now), now)
      }
      return
    }
    verify(id, attempt = 1)
  }

  private fun verify(id: String, attempt: Int) {
    val timedOut = attempt >= VERIFY_ATTEMPTS
    val wait = synchronized(lock) {
      val now = clock()
      val stored = readSafely()
      when (val result = BankingModePolicy.verify(stored, id, accessibility.status(), now, timedOut)) {
        BankingModePolicy.Verify.Stale -> false
        BankingModePolicy.Verify.Wait -> true
        is BankingModePolicy.Verify.Done -> { commit(stored, result.record, now); false }
      }
    }
    if (wait) delays.after(VERIFY_STEP_MS) { verify(id, attempt + 1) }
  }

  /** «+2 minutos» from the notification (or a voice of the future): true when the pause got longer. */
  fun extend(): Boolean = synchronized(lock) {
    val now = clock()
    val stored = BankingModePolicy.settle(readSafely(), accessibility.status(), now)
    val extended = BankingModePolicy.extend(stored, now) ?: run { commit(readSafely(), stored, now); return false }
    commit(stored, extended, now)
    true
  }

  /** The alarm of pause [id] (null: a boot or a clock change, any pause). */
  fun expire(id: String?): BankingSnapshot = synchronized(lock) {
    val now = clock()
    val stored = readSafely()
    val settled = BankingModePolicy.settle(stored, accessibility.status(), now)
    commit(stored, BankingModePolicy.expire(settled, id, now), now)
  }

  /** «Reactivar accesibilidad»: true when the person should be taken to Android's page. */
  fun requestReactivation(): Boolean = synchronized(lock) {
    val now = clock()
    val stored = readSafely()
    val settled = BankingModePolicy.settle(stored, accessibility.status(), now)
    val next = BankingModePolicy.requestReactivation(settled, now) ?: run { commit(stored, settled, now); return false }
    commit(stored, next, now)
    true
  }

  /** The person read the error: back to what Android says. */
  fun acknowledge() = synchronized(lock) {
    val now = clock()
    val stored = readSafely()
    commit(stored, if (stored?.phase == BankingPhase.ERROR) null else BankingModePolicy.settle(stored, accessibility.status(), now), now)
  }

  /**
   * `onServiceConnected()`: the reactivation is confirmed, the pause ends with its alarm and notice. True when a
   * pause (or a failed one) ended here, so the service drops whatever was armed before it instead of running it.
   */
  fun onServiceConnected(): Boolean = synchronized(lock) {
    val now = clock()
    val stored = readSafely()
    commit(stored, BankingModePolicy.connected(stored, now), now)
    stored != null
  }

  /** Writes [next] when it differs from [stored], then makes the alarm, the notice and the buttons match it. */
  private fun commit(stored: BankingRecord?, next: BankingRecord?, now: Long): BankingSnapshot {
    if (next != stored) runCatching { storage.write(next) }.onFailure(swallowed)
    effects(next, now)
    return publish(next, now)
  }

  private fun effects(record: BankingRecord?, now: Long) {
    when (record?.phase) {
      BankingPhase.PAUSED, BankingPhase.REACTIVATING -> {
        if (record.expiresAt > now) runCatching { alarms.schedule(record.id, record.expiresAt) }.onFailure(swallowed)
        else runCatching { alarms.cancel() }.onFailure(swallowed)
        runCatching { notices.show(record, now) }.onFailure(swallowed)
      }
      BankingPhase.AWAITING_REACTIVATION -> {
        runCatching { alarms.cancel() }.onFailure(swallowed)
        runCatching { notices.show(record, now) }.onFailure(swallowed)
      }
      // Deactivating: nothing to count yet. Error and idle: no pause, nothing left scheduled or on screen.
      BankingPhase.DEACTIVATING -> Unit
      null, BankingPhase.IDLE, BankingPhase.ERROR -> {
        runCatching { alarms.cancel() }.onFailure(swallowed)
        runCatching { notices.cancel() }.onFailure(swallowed)
      }
    }
  }

  private fun publish(record: BankingRecord?, now: Long): BankingSnapshot {
    val status = runCatching { accessibility.status() }.getOrDefault(AccessibilityStatus(false, false))
    return BankingSnapshot(record, status, BankingModePolicy.button(record, status, now)).also { _state.value = it }
  }

  /** An unreadable record is no pause: the service and Android's state decide, and the file is replaced on next write. */
  private fun readSafely(): BankingRecord? = runCatching { storage.read() }.onFailure(swallowed).getOrNull()

  companion object {
    const val VERIFY_STEP_MS = 250L
    /** 20 checks of 250 ms: [BankingModePolicy.DEACTIVATE_TIMEOUT_MS]. */
    const val VERIFY_ATTEMPTS = (BankingModePolicy.DEACTIVATE_TIMEOUT_MS / VERIFY_STEP_MS).toInt()
  }
}
