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
  /**
   * The next look at the app in front during an automatic pause: inexact and non-waking (a screen off waits for the
   * next wake-up), one at a time. Only while an automatic pause runs; cancelled with it.
   */
  fun scheduleCheck(at: Long) = Unit
  fun cancelCheck() = Unit
}

/** Which app is in front, from Android's usage events ([ForegroundSample]); needs the usage access the person grants. */
interface BankingForeground {
  /** Whether Android gave Insto usage access (Ajustes › Acceso de uso). */
  fun available(): Boolean
  /** The app in front among [banks], from the usage events of [from]..[now]. */
  fun sample(banks: Set<String>, from: Long, now: Long): ForegroundSample

  companion object {
    val NONE = object : BankingForeground {
      override fun available() = false
      override fun sample(banks: Set<String>, from: Long, now: Long) = ForegroundSample.Unknown
    }
  }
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
  /** Ajustes › Modo banco, read at each decision (no copy to keep in sync). */
  private val autoConfig: () -> BankingAutoConfig = { BankingAutoConfig.OFF },
  private val foreground: BankingForeground = BankingForeground.NONE,
) {
  private val lock = Any()
  /** Insto's own launches of a banking app waiting for pause [id] to be confirmed ([beforeLaunch]); under [lock]. */
  private val waiters = mutableMapOf<String, MutableList<(Boolean) -> Unit>>()
  private val releasers = java.util.concurrent.CopyOnWriteArraySet<BankingReleaser>()
  private val _state = MutableStateFlow(BankingSnapshot(null, AccessibilityStatus(false, false), BankingButton.SERVICE_OFF))
  val state: StateFlow<BankingSnapshot> = _state.asStateFlow()

  fun addReleaser(releaser: BankingReleaser) { releasers += releaser }
  fun removeReleaser(releaser: BankingReleaser) { releasers -= releaser }

  /** The record checked against Android now, with the alarm and the notice it needs. */
  fun refresh(): BankingSnapshot = synchronized(lock) {
    val now = clock()
    val stored = readSafely()
    val settled = BankingModePolicy.settle(promoted(stored, null, now), accessibility.status(), now)
    commit(stored, observed(settled, now), now)
  }.also { releaseWaiters() }

  /** The check alarm of an automatic pause: is the banking app still in front? */
  fun checkForeground(): BankingSnapshot = refresh()

  /**
   * A window of [app] came to the front (the accessibility service, main thread; only its package name is read). True
   * when [app] is a banking app of Ajustes › Modo banco with the automatic mode on: the pause starts (or a manual one
   * becomes automatic) and the service ignores the event.
   */
  fun onAppInFront(app: String): Boolean {
    val config = runCatching(autoConfig).onFailure(swallowed).getOrDefault(BankingAutoConfig.OFF)
    if (!config.enabled || app !in config.packages) return false
    startAuto(app, null)
    return true
  }

  /** Whether Insto must pause its service before opening [app] ([beforeLaunch]). */
  fun pausesBefore(app: String): Boolean =
    runCatching(autoConfig).onFailure(swallowed).getOrDefault(BankingAutoConfig.OFF).let { it.enabled && app in it.packages }

  /**
   * Insto was asked to open [app] (main thread). For a banking app of the list the pause starts first and [ready] runs
   * once Android dropped the service, or the attempt ended (error, timeout, the service came back), never before:
   * the banking app must not find the service still listed. [ready] gets whether Android no longer lists it. For any
   * other app, or with the automatic mode off, [ready] runs at once.
   */
  fun beforeLaunch(app: String, ready: (Boolean) -> Unit) {
    if (!pausesBefore(app)) { ready(serviceOff()); return }
    startAuto(app, ready)
  }

  private fun startAuto(app: String, waiter: ((Boolean) -> Unit)?) {
    var waiting = false
    val begun = synchronized(lock) {
      val now = clock()
      val stored = readSafely()
      val status = accessibility.status()
      val settled = BankingModePolicy.settle(stored, status, now)
      val next = when (val decision = BankingModePolicy.startAuto(settled, status, now, newId(), app)) {
        BankingModePolicy.Start.AlreadyActive, is BankingModePolicy.Start.Rejected -> { commit(stored, settled, now); settled }
        is BankingModePolicy.Start.Upgrade -> { commit(stored, decision.record, now); decision.record }
        is BankingModePolicy.Start.Begin -> {
          // Persisted first, as a tap: a process death from here on is recovered as this pause.
          val written = runCatching { storage.write(decision.record) }.onFailure(swallowed).isSuccess
          if (!written) null else {
            publish(decision.record, now)
            if (waiter != null) { waitFor(decision.record.id, waiter); waiting = true }
            return@synchronized decision.record
          }
        }
      }
      // Already being deactivated (a tap, or the same app a moment ago): the launch waits for that pause.
      if (waiter != null && next?.phase == BankingPhase.DEACTIVATING) { waitFor(next.id, waiter); waiting = true }
      null
    }
    if (begun != null) { disableNow(begun); return }
    // Nothing to wait for (already paused, refused, or the record could not be written): Android decides now.
    if (waiter != null && !waiting) runCatching { waiter(serviceOff()) }.onFailure(swallowed)
  }

  private fun waitFor(id: String, waiter: (Boolean) -> Unit) {
    waiters.getOrPut(id) { mutableListOf() } += waiter
  }

  /** Runs the launches whose pause is no longer being deactivated (confirmed, failed, interrupted or gone). */
  private fun releaseWaiters() {
    val due = synchronized(lock) {
      if (waiters.isEmpty()) return
      val record = readSafely()
      val ids = waiters.keys.filter { record == null || record.id != it || record.phase != BankingPhase.DEACTIVATING }
      ids.flatMap { waiters.remove(it).orEmpty() }
    }
    if (due.isEmpty()) return
    val off = serviceOff()
    for (ready in due) runCatching { ready(off) }.onFailure(swallowed)
  }

  private fun serviceOff(): Boolean =
    runCatching { accessibility.status() }.getOrNull()?.let { !it.enabled && !it.connected } ?: false

  /**
   * An automatic pause checked against the app in front. Usage events are read only for an automatic pause running,
   * and only package names and times.
   */
  private fun observed(record: BankingRecord?, now: Long): BankingRecord? {
    if (record == null || record.trigger != BankingTrigger.AUTO || record.phase != BankingPhase.PAUSED) return record
    val config = runCatching(autoConfig).onFailure(swallowed).getOrDefault(BankingAutoConfig.OFF)
    val sample = sample(config.packages + listOfNotNull(record.app), record.startedAt, now)
    return BankingModePolicy.observe(record, sample, config.graceMs, now)
  }

  private fun sample(banks: Set<String>, startedAt: Long, now: Long): ForegroundSample =
    runCatching { foreground.sample(banks, maxOf(startedAt - 1_000L, now - BankingModePolicy.LOOKBACK_MS), now) }
      .onFailure(swallowed).getOrDefault(ForegroundSample.Unknown)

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
        BankingModePolicy.Start.AlreadyActive, is BankingModePolicy.Start.Upgrade -> return BankingTapResult()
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
    disableNow(begun)
    // Without the notification the pause still runs; the way back is the money button or Android's settings.
    val noticed = runCatching { notices.allowed() }.getOrDefault(false)
    return BankingTapResult(message = if (noticed) null else BankingModeText.NOTIFICATIONS_OFF)
  }

  /** Pause [begun] was persisted: every screen lets go, then the service quiets down and calls `disableSelf()`. */
  private fun disableNow(begun: BankingRecord) {
    // Outside the lock: each screen closes its own panel (microphone, capture, pending request) on this thread.
    for (releaser in releasers) runCatching { releaser.releaseForBankingMode() }.onFailure(swallowed)
    val answered = java.util.concurrent.atomic.AtomicBoolean(false)
    val asked = runCatching {
      accessibility.disable { called -> if (answered.compareAndSet(false, true)) onDisableCalled(begun.id, called) }
    }.onFailure(swallowed).getOrDefault(false)
    if (!asked) { if (answered.compareAndSet(false, true)) onDisableCalled(begun.id, false); return }
    // The instance accepted but may die before it answers (Android killed it, the person turned it off): without an
    // answer nothing would ever settle the pause, and a launch waiting for it ([beforeLaunch]) would wait forever.
    // After the deactivation limit the last check runs as if the answer had come; a late answer then finds it settled.
    delays.after(BankingModePolicy.DEACTIVATE_TIMEOUT_MS + VERIFY_STEP_MS) {
      if (answered.compareAndSet(false, true)) verify(begun.id, attempt = VERIFY_ATTEMPTS)
    }
  }

  private fun onDisableCalled(id: String, called: Boolean) {
    if (!called) {
      synchronized(lock) {
        val now = clock()
        val stored = readSafely()
        commit(stored, BankingModePolicy.disableFailed(stored, id, accessibility.status(), now), now)
      }
      releaseWaiters()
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
    if (wait) delays.after(VERIFY_STEP_MS) { verify(id, attempt + 1) } else releaseWaiters()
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
    val settled = BankingModePolicy.settle(promoted(stored, id, now), accessibility.status(), now)
    commit(stored, observed(BankingModePolicy.expire(settled, id, now), now), now)
  }.also { releaseWaiters() }

  /**
   * The manual timer's end, seen before anything settles it: with the automatic mode on and a banking app of the list
   * in front (Android's usage events: the service is off, so only they know), the pause becomes automatic instead of
   * ending under the bank. Usage events are read only at that moment.
   */
  private fun promoted(record: BankingRecord?, id: String?, now: Long): BankingRecord? {
    if (record == null || (id != null && record.id != id) || record.trigger != BankingTrigger.MANUAL ||
      record.phase != BankingPhase.PAUSED || record.expiresAt > now) return record
    val config = runCatching(autoConfig).onFailure(swallowed).getOrDefault(BankingAutoConfig.OFF)
    if (!config.enabled || config.packages.isEmpty()) return record
    val bank = (sample(config.packages, record.startedAt, now) as? ForegroundSample.Bank)?.app ?: return record
    return BankingModePolicy.expire(record, id, now, bankInFront = bank)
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
  }.also { releaseWaiters() }

  /** Writes [next] when it differs from [stored], then makes the alarm, the notice and the buttons match it. */
  private fun commit(stored: BankingRecord?, next: BankingRecord?, now: Long): BankingSnapshot {
    if (next != stored) runCatching { storage.write(next) }.onFailure(swallowed)
    effects(next, now)
    return publish(next, now)
  }

  private fun effects(record: BankingRecord?, now: Long) {
    // The look at the app in front: only while an automatic pause runs, and only with usage access.
    val check = BankingModePolicy.nextCheck(record,
      runCatching(autoConfig).getOrDefault(BankingAutoConfig.OFF).graceMs, now)
    if (check != null && runCatching { foreground.available() }.getOrDefault(false)) {
      runCatching { alarms.scheduleCheck(check) }.onFailure(swallowed)
    } else runCatching { alarms.cancelCheck() }.onFailure(swallowed)
    when (record?.phase) {
      BankingPhase.PAUSED, BankingPhase.REACTIVATING -> {
        // An automatic pause has no end on the clock: no expiry alarm.
        if (record.trigger == BankingTrigger.MANUAL && record.expiresAt > now)
          runCatching { alarms.schedule(record.id, record.expiresAt) }.onFailure(swallowed)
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
