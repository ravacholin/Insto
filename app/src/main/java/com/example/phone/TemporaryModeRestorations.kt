package com.example.phone

import android.content.Context

/**
 * A temporary mode's restoration as an execution of its own (1.20.0): recorded once per lease in the journal,
 * dispatched, and checked against the original value. A manual change made meanwhile is kept (the existing rule of
 * [TemporaryModePolicy.canRestore]) and recorded as such, never reported as restored.
 */
object TemporaryModeRestorations {
  const val LINE = "restaurar el modo temporal"
  const val KEPT = "se conservó el cambio manual del teléfono; no se restauró."
  const val RESTORED = "Modo terminado y estado anterior restaurado."

  fun restore(context: Context, manager: TemporaryModeManager, lease: ModeLease): PhoneActionResult {
    val app = context.applicationContext
    val journal = runCatching { InstinctExecutions.journal(app) }.getOrNull()
    // Once per lease: a second expiry (a process that died while restoring) restores again only if nothing changed.
    val execution = runCatching {
      (journal?.admit("restore:${lease.id}", ExecutionTransport.RESTORE, listOf(LINE)) as? InstinctExecutionJournal.Admission.Admitted)
        ?.records?.single()?.executionId
    }.getOrNull()
    InstinctExecutions.begin(app, execution, PhoneCommand.EndMode)
    // Decided on the stored lease at this moment, not on the copy the caller read: the record and the message say
    // what was done (1.38.1: a reboot no longer turns an untouched mode into a «kept manual change»).
    val expiry = manager.expire(lease.id)
    val now = runCatching { manager.current(lease.kind) }.getOrNull()
    val result = when (expiry) {
      null -> PhoneActionResult("No hay un modo temporal activo.")
      TemporaryModePolicy.Expiry.KEEP_MANUAL -> PhoneActionResult("Modo terminado. Conservé el cambio manual del teléfono.")
      TemporaryModePolicy.Expiry.RESTORE -> PhoneActionResult("Modo terminado y estado anterior restaurado.")
    }
    when {
      expiry == null -> InstinctExecutions.move(app, execution, ExecutionState.CANCELLED, reason = "El modo temporal ya no estaba activo.")
      expiry == TemporaryModePolicy.Expiry.KEEP_MANUAL -> InstinctExecutions.move(app, execution, ExecutionState.CANCELLED, reason = KEPT)
      now == lease.original -> InstinctExecutions.move(app, execution, ExecutionState.VERIFIED, result = RESTORED,
        attribution = ExecutionAttribution.CAUSED)
      else -> InstinctExecutions.move(app, execution, ExecutionState.UNCERTAIN, reason = "Android no confirmó el valor restaurado.")
    }
    return result
  }
}
