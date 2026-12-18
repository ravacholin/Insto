package com.example.banking

import org.json.JSONObject

/**
 * Modo bancario: a real pause of «Insto · accesibilidad» ([com.example.assist.PingAutoSendAccessibilityService]) so a
 * banking app that refuses to run next to an accessibility service can be used. [IDLE] has no record; every other
 * phase is persisted before anything changes.
 */
enum class BankingPhase { IDLE, DEACTIVATING, PAUSED, AWAITING_REACTIVATION, REACTIVATING, ERROR }

/** Why a pause ended in [BankingPhase.ERROR]. */
enum class BankingError {
  /** Android kept the service enabled after `disableSelf()`, or the call failed. */
  DISABLE_FAILED,
  /** The service connected again (a new instance) before the pause was confirmed. */
  INTERRUPTED,
}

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
) {
  fun json(): String = JSONObject().put("id", id).put("phase", phase.name).put("startedAt", startedAt)
    .put("expiresAt", expiresAt).put("updatedAt", updatedAt).apply { error?.let { put("error", it.name) } }.toString()

  companion object {
    /** Null for an unreadable or unknown record: it is treated as no pause at all, never as a pause. */
    fun parse(text: String): BankingRecord? = runCatching {
      val o = JSONObject(text)
      val phase = BankingPhase.valueOf(o.getString("phase"))
      if (phase == BankingPhase.IDLE) return null
      BankingRecord(o.getString("id"), phase, o.getLong("startedAt"), o.getLong("expiresAt"), o.getLong("updatedAt"),
        o.optString("error").takeIf { it.isNotEmpty() }?.let { BankingError.valueOf(it) })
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
  EXPIRED,
  REACTIVATING,
  ERROR,
}

/** What a tap on a money button does. */
enum class BankingTap { START, REACTIVATE, ACKNOWLEDGE, EXPLAIN, NOTHING }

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

  sealed interface Start {
    data class Begin(val record: BankingRecord) : Start
    data class Rejected(val button: BankingButton) : Start
    /** A pause is already in progress: a repeated or simultaneous tap changes nothing. */
    data object AlreadyActive : Start
  }

  fun start(current: BankingRecord?, status: AccessibilityStatus, now: Long, id: String): Start {
    if (current != null && current.phase != BankingPhase.ERROR) return Start.AlreadyActive
    if (!status.enabled) return Start.Rejected(BankingButton.SERVICE_OFF)
    if (!status.connected) return Start.Rejected(BankingButton.NOT_CONNECTED)
    return Start.Begin(BankingRecord(id, BankingPhase.DEACTIVATING, now, now + PAUSE_MS, now))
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

  /** `disableSelf()` could not be called (no instance any more, or it threw). */
  fun disableFailed(record: BankingRecord?, id: String, status: AccessibilityStatus, now: Long): BankingRecord? {
    if (record == null || record.id != id || record.phase != BankingPhase.DEACTIVATING) return record
    // Gone anyway (the person turned it off in the same moment): that is the pause asked for.
    return if (!status.enabled && !status.connected) timed(record, now) else failed(record, BankingError.DISABLE_FAILED, now)
  }

  /**
   * The record checked against Android (a screen resumes, a boot, a clock change, the alarm): null is [BankingPhase.IDLE].
   * A connected service ends any pause; an enabled one that has not connected yet is a reactivation on its way.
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
        status.connected -> null
        status.enabled -> moved(record, BankingPhase.REACTIVATING, now)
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

  /** «+2 minutos»: two more minutes from the current end, or from now once it passed. Null: nothing to extend. */
  fun extend(record: BankingRecord?, now: Long): BankingRecord? {
    record ?: return null
    if (record.phase !in setOf(BankingPhase.PAUSED, BankingPhase.AWAITING_REACTIVATION, BankingPhase.REACTIVATING)) return null
    val end = (maxOf(record.expiresAt, now) + EXTEND_MS).coerceAtMost(now + MAX_AHEAD_MS)
    val phase = if (record.phase == BankingPhase.REACTIVATING) record.phase else BankingPhase.PAUSED
    return record.copy(phase = phase, expiresAt = end, updatedAt = now)
  }

  /**
   * The alarm of pause [id]: a pause whose end really came is awaiting reactivation. A late, early (clock changed,
   * «+2 minutos») or duplicated alarm returns the record unchanged, and the caller arms the end again if it is ahead.
   */
  fun expire(record: BankingRecord?, id: String?, now: Long): BankingRecord? {
    if (record == null || (id != null && record.id != id)) return record
    if (record.phase != BankingPhase.PAUSED || record.expiresAt > now) return record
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
    BankingPhase.PAUSED -> if (record.expiresAt > now) BankingButton.PAUSED else BankingButton.EXPIRED
    BankingPhase.AWAITING_REACTIVATION -> BankingButton.EXPIRED
    BankingPhase.REACTIVATING -> BankingButton.REACTIVATING
    BankingPhase.ERROR -> BankingButton.ERROR
  }

  fun tap(button: BankingButton): BankingTap = when (button) {
    BankingButton.AVAILABLE -> BankingTap.START
    BankingButton.PAUSED, BankingButton.EXPIRED, BankingButton.REACTIVATING -> BankingTap.REACTIVATE
    BankingButton.ERROR -> BankingTap.ACKNOWLEDGE
    BankingButton.SERVICE_OFF, BankingButton.NOT_CONNECTED -> BankingTap.EXPLAIN
    BankingButton.DEACTIVATING -> BankingTap.NOTHING
  }

  /** A paused service, by the clock: before its end [BankingPhase.PAUSED], after it awaiting reactivation. */
  private fun timed(record: BankingRecord, now: Long): BankingRecord {
    val phase = if (record.expiresAt > now) BankingPhase.PAUSED else BankingPhase.AWAITING_REACTIVATION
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

/** The texts of Modo bancario, in one place for the buttons, the toasts and the notification. */
object BankingModeText {
  const val TITLE = "Insto · Modo bancario"
  const val EXTEND = "+2 minutos"
  const val REACTIVATE = "Reactivar accesibilidad"
  const val PAUSED = "Accesibilidad de Insto desactivada. No se reactiva sola: tocá «Reactivar accesibilidad» al terminar."
  const val EXPIRED = "La pausa terminó, pero la accesibilidad de Insto sigue desactivada. Reactivala para volver a usar " +
    "el pill y los envíos automáticos."
  const val REACTIVATING = "Activá «Insto · accesibilidad» en la página de Android para terminar el modo bancario."
  const val NOTIFICATIONS_OFF = "Las notificaciones de Insto están desactivadas: para reactivar la accesibilidad volvé a " +
    "Insto y tocá el ícono de dinero, o entrá a Ajustes › Accesibilidad."

  fun description(button: BankingButton): String = when (button) {
    BankingButton.AVAILABLE -> "Modo bancario: pausar la accesibilidad de Insto 2 minutos"
    BankingButton.SERVICE_OFF -> "Modo bancario no disponible: la accesibilidad de Insto está desactivada"
    BankingButton.NOT_CONNECTED -> "Modo bancario no disponible: la accesibilidad de Insto todavía no está conectada"
    BankingButton.DEACTIVATING -> "Modo bancario: desactivando la accesibilidad de Insto"
    BankingButton.PAUSED -> "Modo bancario activo, accesibilidad desactivada. Tocá para reactivarla"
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
