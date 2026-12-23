package com.example.banking

import org.json.JSONObject

/**
 * Modo bancario: a real pause of «Insto · accesibilidad» ([com.example.assist.PingAutoSendAccessibilityService]) so a
 * banking app that refuses to run next to an accessibility service can be used. [IDLE] has no record; every other
 * phase is persisted before anything changes.
 */
enum class BankingPhase { IDLE, DEACTIVATING, PAUSED, AWAITING_REACTIVATION, REACTIVATING, ERROR }

/**
 * Who started the pause. [MANUAL]: the money key, two minutes on a timer. [AUTO]: a banking app chosen in Ajustes ›
 * Modo banco came to the front (or Insto was asked to open one); no timer, it lasts while that app is in front.
 */
enum class BankingTrigger { MANUAL, AUTO }

/** Why a pause ended in [BankingPhase.ERROR]. */
enum class BankingError {
  /** Android kept the service enabled after `disableSelf()`, or the call failed. */
  DISABLE_FAILED,
  /** The service connected again (a new instance) before the pause was confirmed. */
  INTERRUPTED,
}

/** How Insto's own attempt to turn its service back on ended (Ajustes › Modo banco shows the last one). */
enum class BankingReactivationResult {
  /** `onServiceConnected()` after Insto's write. */
  CONFIRMED,
  /** Android refused the write (the permission was taken away, or the phone's maker blocks it). */
  REJECTED,
  /** Written, but the service did not connect, not even after the one retry. */
  NOT_CONNECTED,
  /** The service left Android's list after Insto put it there: someone turned it off, so Insto leaves it off. */
  TURNED_OFF,
  /** A banking app came to the front before the retry: the pause goes on. */
  BANK_IN_FRONT,
}

/**
 * Insto's own attempt to turn its service back on, kept in the record so a process death never repeats it. [number]: 1,
 * or 2 for the one retry. [askedAt]: when the first one was made. [listed]: Android's list had the service after the
 * write. [result]: null while it runs; once set, this pause gets no other attempt and the way back is by hand.
 */
data class BankingAttempt(
  val number: Int,
  val askedAt: Long,
  val byPerson: Boolean,
  val listed: Boolean = false,
  val result: BankingReactivationResult? = null,
) {
  /** Whether a connection now is still the answer to this attempt, even a late one. */
  val answerable: Boolean get() = result == null || result == BankingReactivationResult.NOT_CONNECTED ||
    result == BankingReactivationResult.BANK_IN_FRONT

  internal fun json(): JSONObject = JSONObject().put("number", number).put("askedAt", askedAt).put("byPerson", byPerson)
    .put("listed", listed).apply { result?.let { put("result", it.name) } }

  internal companion object {
    fun parse(o: JSONObject) = BankingAttempt(o.getInt("number"), o.getLong("askedAt"), o.getBoolean("byPerson"),
      o.getBoolean("listed"), o.optString("result").takeIf { it.isNotEmpty() }?.let { BankingReactivationResult.valueOf(it) })
  }
}

/** The last reactivation Insto tried: [tookMs] from the first write to the connection, only when it was confirmed. */
data class BankingReactivation(val at: Long, val result: BankingReactivationResult, val tookMs: Long? = null)

/**
 * One pause. Times are wall-clock ([System.currentTimeMillis]) so the notification's native countdown
 * ([android.app.Notification.Builder.setChronometerCountDown]) and the alarm share them across a process death or a
 * reboot. [updatedAt] is the moment of the last transition (timeouts and grace periods are measured from it).
 */
data class BankingRecord(
  val id: String,
  val phase: BankingPhase,
  val startedAt: Long,
  val expiresAt: Long,
  val updatedAt: Long,
  val error: BankingError? = null,
  val trigger: BankingTrigger = BankingTrigger.MANUAL,
  /** [BankingTrigger.AUTO]: the package of the banking app last seen in front. Never anything read from its screen. */
  val app: String? = null,
  /**
   * [BankingTrigger.AUTO]: since when another app is in front (the person left the banking app); null while it is in
   * front. The pause counts as over once this is older than the configured wait.
   */
  val leftAt: Long? = null,
  /**
   * Insto's own `disableSelf()` made this pause. Only then may Insto turn the service back on: false for a service the
   * person turned off, one they started turning on by hand, and a pause kept by a version before this field.
   */
  val own: Boolean = false,
  /** [BankingTrigger.AUTO]: Insto was asked to open [app] and it has not been seen in front yet. */
  val unseen: Boolean = false,
  /** Ajustes › Modo banco › «Probar»: the service is turned back on as soon as the pause is confirmed. */
  val test: Boolean = false,
  val attempt: BankingAttempt? = null,
) {
  /** Insto wrote (or is about to write) Android's list and waits for `onServiceConnected()`. */
  val reactivating: Boolean get() = phase == BankingPhase.REACTIVATING && attempt != null && attempt.result == null

  fun json(): String = JSONObject().put("id", id).put("phase", phase.name).put("startedAt", startedAt)
    .put("expiresAt", expiresAt).put("updatedAt", updatedAt).apply {
      error?.let { put("error", it.name) }
      if (trigger != BankingTrigger.MANUAL) put("trigger", trigger.name)
      app?.let { put("app", it) }
      leftAt?.let { put("leftAt", it) }
      if (own) put("own", true)
      if (unseen) put("unseen", true)
      if (test) put("test", true)
      attempt?.let { put("attempt", it.json()) }
    }.toString()

  companion object {
    /** Null for an unreadable or unknown record: it is treated as no pause at all, never as a pause. */
    fun parse(text: String): BankingRecord? = runCatching {
      val o = JSONObject(text)
      val phase = BankingPhase.valueOf(o.getString("phase"))
      if (phase == BankingPhase.IDLE) return null
      BankingRecord(o.getString("id"), phase, o.getLong("startedAt"), o.getLong("expiresAt"), o.getLong("updatedAt"),
        o.optString("error").takeIf { it.isNotEmpty() }?.let { BankingError.valueOf(it) },
        o.optString("trigger").takeIf { it.isNotEmpty() }?.let { BankingTrigger.valueOf(it) } ?: BankingTrigger.MANUAL,
        o.optString("app").takeIf { it.isNotEmpty() },
        if (o.has("leftAt")) o.getLong("leftAt") else null,
        o.optBoolean("own"), o.optBoolean("unseen"), o.optBoolean("test"),
        o.optJSONObject("attempt")?.let(BankingAttempt::parse))
    }.getOrNull()
  }
}

/**
 * What Android says about the service right now: [enabled] is its entry in `ENABLED_ACCESSIBILITY_SERVICES`,
 * [connected] whether an instance is bound and connected in this process.
 */
data class AccessibilityStatus(val enabled: Boolean, val connected: Boolean)

/** What both money buttons (pill and Insto Main) show: always the persisted phase checked against Android. */
enum class BankingButton {
  /** Service connected, no pause: a tap starts one. */
  AVAILABLE,
  /** No pause, and Insto's accessibility is off anyway: nothing to pause. */
  SERVICE_OFF,
  /** Enabled in Android's settings but not connected yet: `disableSelf()` needs a connected instance. */
  NOT_CONNECTED,
  DEACTIVATING,
  PAUSED,
  /** An automatic pause: a banking app is (or was just) in front. */
  AUTO,
  EXPIRED,
  /** An automatic pause whose banking app was left: the service is still off until the person turns it back on. */
  AUTO_ENDED,
  REACTIVATING,
  ERROR,
}

/**
 * Ajustes › Modo banco: whether a banking app in front starts the pause, which apps, and how long another app may be in
 * front before the automatic pause counts as over.
 */
data class BankingAutoConfig(
  val enabled: Boolean,
  val packages: Set<String>,
  val graceMs: Long,
  /** «Reactivar al salir del banco»: whether Insto turns its service back on by itself (with the permission). */
  val reactivate: Boolean = true,
) {
  companion object {
    const val MERCADO_PAGO = "com.mercadopago.wallet"
    const val DEFAULT_GRACE_MS = 30_000L
    val GRACE_OPTIONS = listOf(10_000L, 30_000L, 60_000L, 120_000L, 300_000L)
    val OFF = BankingAutoConfig(false, emptySet(), DEFAULT_GRACE_MS, reactivate = false)

    /**
     * The stored values (null: never set). On by default with Mercado Pago, the app this was asked for; a package that
     * is not installed never comes to the front, so it costs nothing. A wait outside the options falls back to the default.
     */
    fun from(enabled: Boolean?, packages: Set<String>?, graceMs: Long?, reactivate: Boolean? = null) = BankingAutoConfig(
      enabled ?: true,
      packages ?: setOf(MERCADO_PAGO),
      graceMs?.takeIf { it in GRACE_OPTIONS } ?: DEFAULT_GRACE_MS,
      reactivate ?: true,
    )
  }
}

/**
 * Which app is in front, as Android's usage events say ([android.app.usage.UsageStatsManager]): only package names
 * and times, never anything on screen.
 */
sealed interface ForegroundSample {
  /** No usage access, or Android could not answer: nothing is known. */
  data object Unknown : ForegroundSample
  /** No app came to the front in the window looked at: whatever was in front still is. */
  data object Unchanged : ForegroundSample
  data class Bank(val app: String) : ForegroundSample
  /**
   * Another app is in front, since [since] (the first one after the banking app). [bankAt]: when a banking app last
   * came to the front in the window looked at; null when none did.
   */
  data class Other(val since: Long, val bankAt: Long? = null) : ForegroundSample
}

/** Reads Android's usage events: pure, so the screen locks, system dialogs and the recents screen are tested on the JVM. */
object BankingForegroundReader {
  /**
   * Surfaces that come and go over any app without the person leaving it: the status bar, the notification shade and
   * the lock screen (systemui), Android's own dialogs and choosers (android), the permission dialogs and keyboards.
   * The launcher and the recents screen are not here: going home is leaving, and the wait covers a quick switch.
   */
  private val SYSTEM_SURFACES = setOf("com.android.systemui", "android", "com.android.permissioncontroller",
    "com.google.android.permissioncontroller")

  fun ignored(pkg: String): Boolean = pkg in SYSTEM_SURFACES || pkg.contains("inputmethod")

  /** [resumed]: (package, time) of each activity that came to the front, in time order. */
  fun read(resumed: List<Pair<String, Long>>, banks: Set<String>): ForegroundSample {
    val relevant = resumed.filterNot { ignored(it.first) }
    val last = relevant.lastOrNull() ?: return ForegroundSample.Unchanged
    if (last.first in banks) return ForegroundSample.Bank(last.first)
    val lastBank = relevant.indexOfLast { it.first in banks }
    return ForegroundSample.Other(relevant[lastBank + 1].second, relevant.getOrNull(lastBank)?.second)
  }
}

/** What a tap on a money button does. */
enum class BankingTap { START, REACTIVATE, ACKNOWLEDGE, EXPLAIN, NOTHING }

/** What asks Insto to turn its own service back on. Nothing else can: no order, scene, agent or model. */
enum class BankingCause {
  /** The wait after leaving the bank ran out, or the manual timer did. */
  AUTOMATIC,
  /** Insto Main came to the front: no wait. */
  MAIN_OPENED,
  /** «Reactivar accesibilidad», the money key or «Probar». */
  PERSON,
}

/** What the last look at the app in front allows, right before Insto writes. */
sealed interface BankingFront {
  data object Clear : BankingFront
  /** A banking app is in front ([app], null when it is the one already in the record): the pause goes on. */
  data class Bank(val app: String?) : BankingFront
  /** Not known, or not the moment: nothing is written and the pause stays as it was. */
  data object Undecided : BankingFront
}

/** The transitions of Modo bancario, pure: no Android, no clock, no storage. */
object BankingModePolicy {
  const val PAUSE_MS = 120_000L
  const val EXTEND_MS = 120_000L
  /** «+2 minutos» never pushes the end further than this from now. */
  const val MAX_AHEAD_MS = 30 * 60_000L
  /** How long Android gets to drop the service after `disableSelf()`. */
  const val DEACTIVATE_TIMEOUT_MS = 5_000L
  /** A reactivation just asked for (the person is on Android's page) is not undone by a check in that moment. */
  const val REACTIVATION_GRACE_MS = 3_000L
  /** While a banking app is in front, how often Android's usage events are read again (an inexact, non-waking alarm). */
  const val AUTO_CHECK_MS = 20_000L
  /** After an automatic pause failed, the same banking app does not try again before this: no loop of attempts. */
  const val AUTO_RETRY_MS = 60_000L
  /** How far back the usage events are read. */
  const val LOOKBACK_MS = 15 * 60_000L
  /** How long Android gets to connect the service after Insto wrote its list. */
  const val RECONNECT_TIMEOUT_MS = 10_000L
  /** The first write and one retry; then the way back is by hand. */
  const val MAX_ATTEMPTS = 2
  /** A connection later than this after the first write is not counted as Insto's reactivation. */
  const val LATE_ANSWER_MS = 60_000L

  sealed interface Start {
    data class Begin(val record: BankingRecord) : Start
    data class Rejected(val button: BankingButton) : Start
    /** A pause is already in progress: a repeated or simultaneous tap changes nothing. */
    data object AlreadyActive : Start
    /** The service is already off (a manual pause): it becomes automatic, so its timer cannot end it under the bank. */
    data class Upgrade(val record: BankingRecord) : Start
  }

  /**
   * A banking app of the list is in front (or Insto is about to open it): [current] already settled against Android.
   * A manual pause still running becomes automatic; one being reactivated is left alone (the person is turning the
   * service back on); a failed one is not tried again for [AUTO_RETRY_MS].
   */
  fun startAuto(current: BankingRecord?, status: AccessibilityStatus, now: Long, id: String, app: String,
    launching: Boolean = false): Start {
    when (current?.phase) {
      null, BankingPhase.IDLE -> Unit
      BankingPhase.ERROR -> if (elapsed(current, now) <= AUTO_RETRY_MS) return Start.AlreadyActive
      BankingPhase.REACTIVATING -> return Start.AlreadyActive
      BankingPhase.DEACTIVATING, BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION -> {
        val phase = if (current.phase == BankingPhase.DEACTIVATING) BankingPhase.DEACTIVATING else BankingPhase.PAUSED
        val next = current.copy(phase = phase, trigger = BankingTrigger.AUTO, app = app, leftAt = null,
          unseen = launching, test = false, updatedAt = if (phase == current.phase) current.updatedAt else now)
        return if (next == current) Start.AlreadyActive else Start.Upgrade(next)
      }
    }
    if (!status.enabled) return Start.Rejected(BankingButton.SERVICE_OFF)
    if (!status.connected) return Start.Rejected(BankingButton.NOT_CONNECTED)
    return Start.Begin(BankingRecord(id, BankingPhase.DEACTIVATING, now, now, now, trigger = BankingTrigger.AUTO, app = app,
      unseen = launching))
  }

  /**
   * An automatic pause checked against the app in front: the banking app (this one or another of the list) keeps it;
   * another app for [graceMs] ends it ([BankingPhase.AWAITING_REACTIVATION]: the service is still off, until Insto
   * turns it back on ([mayReactivate]) or the person does). Nothing known keeps the record, but a departure already seen still counts down.
   */
  fun observe(record: BankingRecord?, sample: ForegroundSample, graceMs: Long, now: Long): BankingRecord? {
    if (record == null || record.trigger != BankingTrigger.AUTO || record.phase != BankingPhase.PAUSED) return record
    val leftAt = when (sample) {
      is ForegroundSample.Bank ->
        return if (record.app == sample.app && record.leftAt == null && !record.unseen) record
          else record.copy(app = sample.app, leftAt = null, unseen = false)
      is ForegroundSample.Other -> minOf(sample.since, now)
      ForegroundSample.Unchanged, ForegroundSample.Unknown -> record.leftAt ?: return record
    }
    if (now - leftAt >= graceMs) return record.copy(phase = BankingPhase.AWAITING_REACTIVATION, leftAt = leftAt, updatedAt = now)
    return if (record.leftAt == leftAt) record else record.copy(leftAt = leftAt)
  }

  /**
   * When the pause must be looked at again: an automatic pause running (the app in front), or a reactivation of
   * Insto's whose answer may never come (the process may have died waiting). Null for everything else.
   */
  fun nextCheck(record: BankingRecord?, graceMs: Long, now: Long): Long? {
    if (record != null && record.reactivating)
      return (record.updatedAt + RECONNECT_TIMEOUT_MS).coerceIn(now + 1_000L, now + RECONNECT_TIMEOUT_MS)
    if (record == null || record.trigger != BankingTrigger.AUTO || record.phase != BankingPhase.PAUSED) return null
    val left = record.leftAt ?: return now + AUTO_CHECK_MS
    return (left + graceMs).coerceIn(now + 1_000L, now + AUTO_CHECK_MS)
  }

  fun start(current: BankingRecord?, status: AccessibilityStatus, now: Long, id: String, test: Boolean = false): Start {
    if (current != null && current.phase != BankingPhase.ERROR) return Start.AlreadyActive
    if (!status.enabled) return Start.Rejected(BankingButton.SERVICE_OFF)
    if (!status.connected) return Start.Rejected(BankingButton.NOT_CONNECTED)
    return Start.Begin(BankingRecord(id, BankingPhase.DEACTIVATING, now, now + PAUSE_MS, now, test = test))
  }

  sealed interface Verify {
    /** Another pause, or this one already moved on: the check is dropped. */
    data object Stale : Verify
    data object Wait : Verify
    data class Done(val record: BankingRecord) : Verify
  }

  /**
   * The check after `disableSelf()` of pause [id]: done once Android no longer lists the service and no instance is
   * connected; at [timedOut] Android's list decides (the instance may take a moment more to unbind).
   */
  fun verify(record: BankingRecord?, id: String, status: AccessibilityStatus, now: Long, timedOut: Boolean): Verify {
    if (record == null || record.id != id || record.phase != BankingPhase.DEACTIVATING) return Verify.Stale
    if (!status.enabled && !status.connected) return Verify.Done(timed(record, now))
    if (!timedOut) return Verify.Wait
    return Verify.Done(if (!status.enabled) timed(record, now) else failed(record, BankingError.DISABLE_FAILED, now))
  }

  /**
   * Pause [id]'s `disableSelf()` was really called: from here on it is Insto's own pause. A check may have settled the
   * record a moment before this answer, so the phase does not matter.
   */
  fun disableCalled(record: BankingRecord?, id: String): BankingRecord? =
    if (record == null || record.id != id || record.phase == BankingPhase.ERROR) record else record.copy(own = true)

  /** `disableSelf()` could not be called (no instance any more, or it threw). */
  fun disableFailed(record: BankingRecord?, id: String, status: AccessibilityStatus, now: Long): BankingRecord? {
    if (record == null || record.id != id || record.phase != BankingPhase.DEACTIVATING) return record
    // Gone anyway (the person turned it off in the same moment): that is the pause asked for.
    return if (!status.enabled && !status.connected) timed(record, now) else failed(record, BankingError.DISABLE_FAILED, now)
  }

  /**
   * The record checked against Android (a screen resumes, a boot, a clock change, the alarm): null is [BankingPhase.IDLE].
   * A connected service ends any pause; an enabled one that has not connected yet is a reactivation on its way. While
   * Insto's own attempt runs only `onServiceConnected()` ends the pause (it also drops whatever was armed before), and
   * its limit is [attemptDue]'s; a service that leaves Android's list after the write was turned off by someone.
   */
  fun settle(record: BankingRecord?, status: AccessibilityStatus, now: Long): BankingRecord? {
    record ?: return null
    return when (record.phase) {
      BankingPhase.IDLE -> null
      BankingPhase.DEACTIVATING -> when {
        !status.enabled && !status.connected -> timed(record, now)
        elapsed(record, now) > DEACTIVATE_TIMEOUT_MS ->
          if (!status.enabled) timed(record, now) else failed(record, BankingError.DISABLE_FAILED, now)
        else -> record
      }
      BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION, BankingPhase.REACTIVATING -> when {
        record.reactivating && status.connected -> record
        status.connected -> null
        record.attempt?.listed == true && !status.enabled -> turnedOff(record, now)
        record.reactivating -> if (status.enabled) listed(record) else record
        // Not Insto's doing: the person is turning it on, so from here on it is theirs.
        status.enabled && record.attempt == null -> moved(record, BankingPhase.REACTIVATING, now).copy(own = false)
        record.phase == BankingPhase.REACTIVATING && elapsed(record, now) <= REACTIVATION_GRACE_MS -> record
        else -> timed(record, now)
      }
      // Kept until the person reads it (a tap) or a new instance of the service connects.
      BankingPhase.ERROR -> record
    }
  }

  /** `onServiceConnected()`: the service is back, so any pause ends; one still deactivating was interrupted. */
  fun connected(record: BankingRecord?, now: Long): BankingRecord? = when (record?.phase) {
    null, BankingPhase.IDLE -> null
    BankingPhase.DEACTIVATING -> failed(record, BankingError.INTERRUPTED, now)
    else -> null
  }

  /** Whether Insto may still turn the service back on in this pause, whoever asks. */
  fun reactivatable(record: BankingRecord?): Boolean = record != null && record.own && record.attempt == null &&
    record.phase in setOf(BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION, BankingPhase.REACTIVATING)

  /**
   * Whether [cause] may turn the service back on now. The person's tap needs only the permission. By itself Insto also
   * needs the switch and the usage access (without it nobody knows whether the bank is still open).
   */
  fun mayReactivate(record: BankingRecord?, cause: BankingCause, reactivate: Boolean, usageAccess: Boolean): Boolean =
    reactivatable(record) && when (cause) {
      BankingCause.PERSON -> true
      BankingCause.AUTOMATIC -> reactivate && usageAccess && record?.phase == BankingPhase.AWAITING_REACTIVATION
      BankingCause.MAIN_OPENED -> reactivate && usageAccess
    }

  /** The last look before writing. A manual pause starts in Insto, so nothing new in front means Insto still is. */
  fun front(record: BankingRecord, cause: BankingCause, sample: ForegroundSample): BankingFront = when (sample) {
    is ForegroundSample.Bank -> BankingFront.Bank(sample.app)
    ForegroundSample.Unknown -> if (cause == BankingCause.PERSON) BankingFront.Clear else BankingFront.Undecided
    ForegroundSample.Unchanged -> when {
      record.trigger == BankingTrigger.AUTO && !record.unseen && record.leftAt == null &&
        record.phase == BankingPhase.PAUSED -> BankingFront.Bank(null)
      cause == BankingCause.MAIN_OPENED && record.leftAt == null -> BankingFront.Undecided
      else -> BankingFront.Clear
    }
    // Insto Main in front before the bank was ever opened (a manual pause just started, a launch on its way) is not
    // coming back from it.
    is ForegroundSample.Other ->
      if (cause == BankingCause.MAIN_OPENED && (record.trigger == BankingTrigger.MANUAL || record.unseen) &&
        (sample.bankAt == null || sample.bankAt < record.startedAt)) BankingFront.Undecided
      else BankingFront.Clear
  }

  /** Attempt [number], persisted before Android's list is written. */
  fun attempting(record: BankingRecord, number: Int, byPerson: Boolean, now: Long): BankingRecord = record.copy(
    phase = BankingPhase.REACTIVATING, updatedAt = now, test = false,
    attempt = BankingAttempt(number, record.attempt?.askedAt ?: now, byPerson, record.attempt?.listed ?: false))

  fun listed(record: BankingRecord): BankingRecord =
    record.attempt?.let { if (it.listed) record else record.copy(attempt = it.copy(listed = true)) } ?: record

  /** Whether the running attempt ran out of time. */
  fun attemptDue(record: BankingRecord, now: Long): Boolean = record.reactivating && elapsed(record, now) >= RECONNECT_TIMEOUT_MS

  /** The attempt is over without a connection: the service is off (or unconnected) and the way back is by hand. */
  fun attemptFailed(record: BankingRecord, result: BankingReactivationResult, now: Long): BankingRecord = record.copy(
    phase = BankingPhase.AWAITING_REACTIVATION, updatedAt = now, expiresAt = minOf(record.expiresAt, now), test = false,
    attempt = record.attempt?.copy(result = result))

  /**
   * A banking app is in front: the pause goes on as an automatic one, whatever started it, so leaving it is noticed.
   * A retry held here keeps what Android already has listed: its connection, when it comes, pauses again.
   */
  fun held(record: BankingRecord, app: String?, now: Long): BankingRecord {
    val attempt = record.attempt?.takeIf { it.listed }?.copy(result = BankingReactivationResult.BANK_IN_FRONT)
    val bank = app ?: record.app
    if (record.phase == BankingPhase.PAUSED && record.trigger == BankingTrigger.AUTO)
      return record.copy(app = bank, leftAt = null, unseen = false, test = false, attempt = attempt)
    return record.copy(phase = BankingPhase.PAUSED, trigger = BankingTrigger.AUTO, app = bank, leftAt = null,
      unseen = false, test = false, attempt = attempt, updatedAt = now)
  }

  /** Someone took the service out of Android's list after Insto put it there: Insto never puts it back again. */
  private fun turnedOff(record: BankingRecord, now: Long): BankingRecord =
    attemptFailed(record, BankingReactivationResult.TURNED_OFF, now).let {
      it.copy(own = false, attempt = it.attempt?.copy(listed = false))
    }

  /** Whether a connection now answers a write of Insto's in this pause (then a bank in front pauses it again). */
  fun answersInsto(record: BankingRecord?): Boolean = record?.attempt?.answerable == true

  /** What to keep as «última reactivación» when [before] becomes [after]; null when nothing ended. */
  fun outcome(before: BankingRecord?, after: BankingRecord?, now: Long): BankingReactivation? {
    val asked = before?.attempt ?: return null
    if (after == null) {
      val took = now - asked.askedAt
      return if (asked.answerable && took in 0..LATE_ANSWER_MS)
        BankingReactivation(now, BankingReactivationResult.CONFIRMED, took) else null
    }
    val result = after.attempt?.result ?: return null
    return if (after.id != before.id || result == asked.result) null else BankingReactivation(now, result)
  }

  /** «+2 minutos»: two more minutes from the current end, or from now once it passed. Null: nothing to extend. */
  fun extend(record: BankingRecord?, now: Long): BankingRecord? {
    record ?: return null
    if (record.trigger == BankingTrigger.AUTO || record.reactivating) return null
    if (record.phase !in setOf(BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION, BankingPhase.REACTIVATING)) return null
    val end = (maxOf(record.expiresAt, now) + EXTEND_MS).coerceAtMost(now + MAX_AHEAD_MS)
    val phase = if (record.phase == BankingPhase.REACTIVATING) record.phase else BankingPhase.PAUSED
    return record.copy(phase = phase, expiresAt = end, updatedAt = now)
  }

  /**
   * The alarm of pause [id]: a pause whose end really came is awaiting reactivation. A late, early (clock changed,
   * «+2 minutos») or duplicated alarm returns the record unchanged, and the caller arms the end again if it is ahead.
   */
  fun expire(record: BankingRecord?, id: String?, now: Long, bankInFront: String? = null): BankingRecord? {
    if (record == null || (id != null && record.id != id)) return record
    if (record.trigger == BankingTrigger.AUTO) return record
    if (record.phase != BankingPhase.PAUSED || record.expiresAt > now) return record
    // The manual timer never ends a banking session in progress: with a banking app of the list in front (and the
    // automatic mode on, the caller's check) the pause becomes automatic and lasts while that app is in front.
    if (bankInFront != null) return record.copy(trigger = BankingTrigger.AUTO, app = bankInFront, leftAt = null, updatedAt = now)
    return moved(record, BankingPhase.AWAITING_REACTIVATION, now)
  }

  /** «Reactivar accesibilidad»: the person goes to Android's page. Only a pause can be reactivated. */
  fun requestReactivation(record: BankingRecord?, now: Long): BankingRecord? {
    record ?: return null
    if (record.phase !in setOf(BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION, BankingPhase.REACTIVATING)) return null
    return moved(record, BankingPhase.REACTIVATING, now)
  }

  fun button(record: BankingRecord?, status: AccessibilityStatus, now: Long): BankingButton = when (record?.phase) {
    null, BankingPhase.IDLE -> when {
      status.connected -> BankingButton.AVAILABLE
      status.enabled -> BankingButton.NOT_CONNECTED
      else -> BankingButton.SERVICE_OFF
    }
    BankingPhase.DEACTIVATING -> BankingButton.DEACTIVATING
    BankingPhase.PAUSED -> when {
      record.trigger == BankingTrigger.AUTO -> BankingButton.AUTO
      record.expiresAt > now -> BankingButton.PAUSED
      else -> BankingButton.EXPIRED
    }
    BankingPhase.AWAITING_REACTIVATION -> if (record.trigger == BankingTrigger.AUTO) BankingButton.AUTO_ENDED else BankingButton.EXPIRED
    BankingPhase.REACTIVATING -> BankingButton.REACTIVATING
    BankingPhase.ERROR -> BankingButton.ERROR
  }

  fun tap(button: BankingButton): BankingTap = when (button) {
    BankingButton.AVAILABLE -> BankingTap.START
    BankingButton.PAUSED, BankingButton.EXPIRED, BankingButton.REACTIVATING, BankingButton.AUTO,
    BankingButton.AUTO_ENDED -> BankingTap.REACTIVATE
    BankingButton.ERROR -> BankingTap.ACKNOWLEDGE
    BankingButton.SERVICE_OFF, BankingButton.NOT_CONNECTED -> BankingTap.EXPLAIN
    BankingButton.DEACTIVATING -> BankingTap.NOTHING
  }

  /** A paused service, by the clock: before its end [BankingPhase.PAUSED], after it awaiting reactivation. */
  private fun timed(record: BankingRecord, now: Long): BankingRecord {
    val phase = when {
      // An automatic pause has no timer: it ends when the banking app is left ([observe]), never by the clock.
      record.trigger == BankingTrigger.AUTO ->
        if (record.phase == BankingPhase.AWAITING_REACTIVATION) BankingPhase.AWAITING_REACTIVATION else BankingPhase.PAUSED
      record.expiresAt > now -> BankingPhase.PAUSED
      else -> BankingPhase.AWAITING_REACTIVATION
    }
    return if (record.phase == phase && record.error == null) record else record.copy(phase = phase, updatedAt = now, error = null)
  }

  private fun moved(record: BankingRecord, phase: BankingPhase, now: Long) =
    if (record.phase == phase) record else record.copy(phase = phase, updatedAt = now)

  private fun failed(record: BankingRecord, error: BankingError, now: Long) =
    record.copy(phase = BankingPhase.ERROR, error = error, updatedAt = now)

  /** Time since the last transition; a clock moved back counts as long ago, so nothing waits forever. */
  private fun elapsed(record: BankingRecord, now: Long): Long =
    (now - record.updatedAt).let { if (it < 0) Long.MAX_VALUE else it }
}

/**
 * `ENABLED_ACCESSIBILITY_SERVICES` with Insto's service in it: every other entry stays exactly as it was (order,
 * spelling, repetitions), and Insto's is added at the end only when it is missing.
 */
object EnabledServices {
  fun with(current: String?, component: String): String {
    if (current.isNullOrEmpty()) return component
    if (current.split(':').any { full(it.trim()) == full(component) }) return current
    return if (current.endsWith(':')) current + component else "$current:$component"
  }

  /** Android accepts «pkg/.Class» for «pkg/pkg.Class». */
  private fun full(component: String): String {
    val slash = component.indexOf('/')
    if (slash < 0 || component.getOrNull(slash + 1) != '.') return component
    return component.substring(0, slash + 1) + component.substring(0, slash) + component.substring(slash + 1)
  }
}

/** The texts of Modo bancario, in one place for the buttons, the toasts and the notification. */
object BankingModeText {
  const val TITLE = "Insto · Modo bancario"
  const val EXTEND = "+2 minutos"
  const val REACTIVATE = "Reactivar accesibilidad"
  const val PAUSED = "Accesibilidad de Insto desactivada. Tocá «Reactivar accesibilidad» al terminar."
  const val EXPIRED = "La pausa terminó, pero la accesibilidad de Insto sigue desactivada. Reactivala para volver a usar " +
    "el pill y los envíos automáticos."
  const val REACTIVATING = "Activá «Insto · accesibilidad» en la página de Android para terminar el modo bancario."
  const val AUTO_PAUSED = "Accesibilidad de Insto desactivada mientras uses la app bancaria. Al salir, tocá " +
    "«Reactivar accesibilidad»: sin el permiso de Ajustes › Modo banco, Insto no la puede reactivar solo."
  const val AUTO_ENDED = "Saliste de la app bancaria, pero la accesibilidad de Insto sigue desactivada. Reactivala para " +
    "volver a usar el pill y los envíos automáticos."
  const val PAUSED_ALONE = "Accesibilidad de Insto desactivada. Insto la reactiva al terminar los 2 minutos, si no tenés una app " +
    "bancaria adelante."
  const val AUTO_PAUSED_ALONE = "Accesibilidad de Insto desactivada mientras uses la app bancaria. Insto la reactiva cuando salgas."
  const val REACTIVATING_ALONE = "Insto está reactivando su accesibilidad…"
  const val FAILED = "Insto intentó reactivar su accesibilidad y Android no la conectó. Tocá «Reactivar accesibilidad» para hacerlo " +
    "desde Ajustes."
  const val STILL_IN_BANK = "Hay una app bancaria adelante: la accesibilidad de Insto sigue en pausa. Salí de ella para reactivarla."
  const val PERMISSION_MISSING = "Falta el permiso para que Insto reactive su accesibilidad."
  const val NOTIFICATIONS_OFF_ALONE = "Las notificaciones de Insto están desactivadas: no vas a ver la pausa, pero la accesibilidad " +
    "vuelve sola al terminar."
  const val NOTIFICATIONS_OFF = "Las notificaciones de Insto están desactivadas: para reactivar la accesibilidad volvé a " +
    "Insto y tocá el ícono de dinero, o entrá a Ajustes › Accesibilidad."

  /**
   * The notification's text. [alone]: Insto turns the service back on by itself when this pause ends (the permission,
   * the switch and the usage access are there, and the pause is its own); otherwise the person does it, as always.
   */
  fun notice(record: BankingRecord, now: Long, alone: Boolean): String {
    val auto = record.trigger == BankingTrigger.AUTO
    val ended = record.phase == BankingPhase.AWAITING_REACTIVATION
    return when {
      record.reactivating -> REACTIVATING_ALONE
      record.phase == BankingPhase.REACTIVATING -> REACTIVATING
      ended && record.attempt?.result.let { it == BankingReactivationResult.NOT_CONNECTED || it == BankingReactivationResult.REJECTED } -> FAILED
      auto && ended -> AUTO_ENDED
      auto -> if (alone) AUTO_PAUSED_ALONE else AUTO_PAUSED
      !ended && record.expiresAt > now -> if (alone) PAUSED_ALONE else PAUSED
      else -> EXPIRED
    }
  }

  fun description(button: BankingButton): String = when (button) {
    BankingButton.AVAILABLE -> "Modo bancario: pausar la accesibilidad de Insto 2 minutos"
    BankingButton.SERVICE_OFF -> "Modo bancario no disponible: la accesibilidad de Insto está desactivada"
    BankingButton.NOT_CONNECTED -> "Modo bancario no disponible: la accesibilidad de Insto todavía no está conectada"
    BankingButton.DEACTIVATING -> "Modo bancario: desactivando la accesibilidad de Insto"
    BankingButton.PAUSED -> "Modo bancario activo, accesibilidad desactivada. Tocá para reactivarla"
    BankingButton.AUTO -> "Modo bancario automático: app bancaria en primer plano, accesibilidad desactivada. Tocá para reactivarla"
    BankingButton.AUTO_ENDED -> "Modo bancario automático: saliste de la app bancaria y la accesibilidad sigue desactivada. " +
      "Tocá para reactivarla"
    BankingButton.EXPIRED -> "Modo bancario: la pausa terminó y la accesibilidad sigue desactivada. Tocá para reactivarla"
    BankingButton.REACTIVATING -> "Modo bancario: esperando que Android reactive la accesibilidad de Insto"
    BankingButton.ERROR -> "Modo bancario: no se pudo desactivar la accesibilidad. Tocá para descartar el aviso"
  }

  /** The toast after a tap that changes nothing, or a failure; null when the button itself says enough. */
  fun explanation(button: BankingButton, error: BankingError? = null): String? = when (button) {
    BankingButton.SERVICE_OFF -> "La accesibilidad de Insto ya está desactivada: no hace falta el modo bancario."
    BankingButton.NOT_CONNECTED -> "La accesibilidad de Insto está habilitada, pero Android todavía no la conectó. " +
      "Probá de nuevo en unos segundos."
    BankingButton.ERROR -> when (error) {
      BankingError.INTERRUPTED -> "La accesibilidad de Insto volvió a conectarse antes de terminar la pausa. Sigue activa."
      else -> "Android no desactivó la accesibilidad de Insto. Sigue activa; podés desactivarla en Ajustes › Accesibilidad."
    }
    else -> null
  }
}
