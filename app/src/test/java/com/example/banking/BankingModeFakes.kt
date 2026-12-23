package com.example.banking

/** Modo bancario's fakes, shared by its JVM tests and its flow test. Each test makes its own. */

internal class FakeBankingStorage : BankingModeStorage {
  var record: BankingRecord? = null
  var writes = 0
  var failWrites = false
  override fun read() = record
  override fun write(record: BankingRecord?) {
    if (failWrites) throw java.io.IOException("disk")
    writes++
    this.record = record
  }
}

/** The service: [disable] records the call; [answer] makes Android act on it later, as `disableSelf()` does. */
internal class FakeBankingService(var status: AccessibilityStatus = AccessibilityStatus(true, true)) : BankingAccessibility {
  val calls = mutableListOf<(Boolean) -> Unit>()
  var phaseAtCall: BankingPhase? = null
  var storage: FakeBankingStorage? = null
  /** `WRITE_SECURE_SETTINGS`, off as on a phone that never got it. */
  var permission = false
  var enables = 0
  var acceptsWrite = true
  /** What Android's list says after a write it took. */
  var listsAfterWrite = true
  var recordAtEnable: BankingRecord? = null
  override fun status() = status
  override fun canEnable() = permission
  override fun enable(): Boolean {
    enables++
    recordAtEnable = storage?.record
    if (acceptsWrite && listsAfterWrite) status = status.copy(enabled = true)
    return acceptsWrite
  }
  override fun disable(done: (Boolean) -> Unit): Boolean {
    if (!status.connected) return false
    phaseAtCall = storage?.record?.phase
    calls += done
    return true
  }
  fun answer(called: Boolean = true, androidDisables: Boolean = true) {
    if (called && androidDisables) status = AccessibilityStatus(false, false)
    calls.removeAt(0)(called)
  }
}

internal class FakeBankingAlarms : BankingAlarms {
  var at: Pair<String, Long>? = null
  var schedules = 0
  var check: Long? = null
  var checks = 0
  override fun schedule(id: String, at: Long) { this.at = id to at; schedules++ }
  override fun cancel() { at = null }
  override fun scheduleCheck(at: Long) { check = at; checks++ }
  override fun cancelCheck() { check = null }
}

/** Android's usage events: [sample] is what the next look finds; [available] is the usage access. */
internal class FakeBankingForeground(var available: Boolean = true, var sample: ForegroundSample = ForegroundSample.Unchanged) :
  BankingForeground {
  var looks = 0
  var from: Long? = null
  override fun available() = available
  override fun sample(banks: Set<String>, from: Long, now: Long): ForegroundSample {
    looks++
    this.from = from
    if (!available) return ForegroundSample.Unknown
    val s = sample
    return if (s is ForegroundSample.Bank && s.app !in banks) ForegroundSample.Other(now) else s
  }
}

internal class FakeBankingNotices(var allowedValue: Boolean = true) : BankingNotices {
  var shown: BankingRecord? = null
  var alone = false
  override fun show(record: BankingRecord, now: Long, alone: Boolean): Boolean {
    if (!allowedValue) return false
    shown = record
    this.alone = alone
    return true
  }
  override fun cancel() { shown = null }
  override fun allowed() = allowedValue
}

/** Virtual time: [advance] runs the checks that came due. */
internal class VirtualBankingClock(var now: Long = 1_000_000L) : BankingDelays {
  private val queue = mutableListOf<Pair<Long, () -> Unit>>()
  override fun after(millis: Long, block: () -> Unit) { queue += (now + millis) to block }
  fun advance(millis: Long) {
    val end = now + millis
    while (true) {
      val next = queue.filter { it.first <= end }.minByOrNull { it.first } ?: break
      queue.remove(next)
      now = next.first
      next.second()
    }
    now = end
  }
  val pending get() = queue.size
}

