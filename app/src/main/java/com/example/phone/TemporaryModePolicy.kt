package com.example.phone

/**
 * [until] (1.48.0): «hasta que…», kept with the lease so it goes with it (an end, a replacement, a restore). Then
 * [expiresAt] is its cap ([UntilRules.capAt]).
 */
data class ModeLease(val id: String, val kind: ModeKind, val original: Int, val applied: Int, val expiresAt: Long, val owned: Boolean, val exact: Boolean = false,
  val until: UntilCondition? = null)
object TemporaryModePolicy {
 fun canRestore(lease: ModeLease, current: Int) = lease.owned && lease.applied == current

 /**
  * Another temporary mode while one is on (1.48.0, the rule since 1.20.0): refused, and the active one stays as it is,
  * with its condition. Only ending it ([TemporaryModeManager.end]) lets a new one start, and that discards the condition.
  */
 fun admits(active: ModeLease?): Boolean = active == null
 fun expired(lease: ModeLease, now: Long) = now >= lease.expiresAt

 /**
  * A reboot or a new process (1.38.1): nobody watched the setting in the gap, but that proves no manual change.
  * Ownership is kept, and [canRestore] at expiry compares the current value with the applied one: unchanged restores,
  * different is a manual change and is kept.
  */
 fun afterRestart(lease: ModeLease): ModeLease = lease

 /** What expiry does with [current]: restore the original value or keep a manual change. */
 fun atExpiry(lease: ModeLease, current: Int): Expiry = if (canRestore(lease, current)) Expiry.RESTORE else Expiry.KEEP_MANUAL

 enum class Expiry { RESTORE, KEEP_MANUAL }

 /**
  * A voice correction of the active mode (1.38.1), changed in place on the same lease: its end moves by the difference
  * between the corrected and the previous duration and, for media volume, the applied level follows the new
  * percentage. The original value to restore never changes. Anything that does not prove it is the same, still owned
  * lease is rejected, and the caller then touches nothing.
  */
 fun edit(lease: ModeLease?, expectedId: String?, previous: PhoneCommand.TemporaryMode, corrected: PhoneCommand.TemporaryMode,
  now: Long, maxVolume: Int): Edit {
  if (lease == null || expectedId == null || lease.id != expectedId || lease.kind != previous.kind ||
   corrected.kind != lease.kind || previous.deadlineMillis != null || corrected.deadlineMillis != null ||
   previous.until != null || corrected.until != null || lease.until != null) return Edit.Rejected(GONE)
  if (expired(lease, now)) return Edit.Rejected(GONE)
  if (!lease.owned) return Edit.Rejected(MANUAL)
  val expiresAt = lease.expiresAt + (corrected.seconds.toLong() - previous.seconds) * 1000
  if (expiresAt - now !in 1..86_400_000) return Edit.Rejected(OUT_OF_RANGE)
  val applied = if (lease.kind == ModeKind.MEDIA_VOLUME) maxVolume * corrected.percent.coerceIn(0, 100) / 100 else lease.applied
  return Edit.Ready(lease.copy(expiresAt = expiresAt, applied = applied))
 }

 sealed interface Edit {
  data class Ready(val lease: ModeLease) : Edit
  data class Rejected(val message: String) : Edit
 }

 const val GONE = "El modo temporal que querías corregir ya terminó o es otro. No cambié nada."
 const val MANUAL = "Cambiaste ese ajuste a mano mientras el modo estaba activo. No cambié nada."
 const val OUT_OF_RANGE = "Con ese cambio la hora de fin ya pasó o queda fuera de las próximas 24 horas. El modo sigue como estaba."
}
