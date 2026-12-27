package com.example.phone

/**
 * What can be said of a capability with all its evidence together. [HealthState] is the reason of the last observation
 * and the protocol's word; this is the conclusion, the only one the summary, the badge, the screen, the voice answer
 * and the report show.
 */
internal enum class HealthVerdict(val label: String) {
  FAILING("Fallando"), DEGRADED("Degradada"), BLOCKED("Bloqueada"), STALE("Evidencia desactualizada"),
  UNKNOWN("Sin verificar"), AVAILABLE("Disponible, por verificar"), VERIFIED("Operativa y verificada"),
  UNSUPPORTED("No compatible"), DISABLED("Desactivada por vos"),
}

internal enum class HealthSeverity { NONE, LOW, MEDIUM, HIGH }

internal data class HealthAssessment(
  val id: String, val verdict: HealthVerdict, val code: HealthCode, val reason: String,
  val evidence: HealthEvidence, val at: Long?, val since: Long? = null, val severity: HealthSeverity = HealthSeverity.NONE,
) {
  /** Worth a notice: not an isolated failure, nor something the person chose or the phone cannot do. */
  val issue get() = severity >= HealthSeverity.MEDIUM
  /** Nothing current proves that it works: [HealthSafety.pending] says why. */
  val pending get() = verdict == HealthVerdict.UNKNOWN || verdict == HealthVerdict.STALE || verdict == HealthVerdict.AVAILABLE

  companion object {
    const val DEGRADED_AFTER = 2
    const val FAILING_AFTER = 3
    /** An unresolved failure older than this describes the past, not the present. */
    const val HOLD_MILLIS = HealthHistory.WEEK
    private const val UNSTABLE_SAMPLE = 6L
    private const val UNSTABLE_RATE = .5

    private val blocked = setOf(HealthState.PERMISSION_MISSING, HealthState.INCOMPLETE, HealthState.INVALID_CREDENTIALS,
      HealthState.SYSTEM_RESTRICTED, HealthState.USER_REQUIRED, HealthState.VERSION_MISMATCH)
    /** One failure is enough: repeating the use would only repeat it. */
    private val conclusiveCodes = setOf(HealthCode.QUOTA, HealthCode.MODEL, HealthCode.VERSION)
    /** Without them most of what the person asks cannot be done. */
    private val central = setOf("ai.router", "ai.gemini", "microphone", "instinct.channel", "agent.slack.send", "media")

    /**
     * [now] null: [row] was already read ([HealthDiagnostic.at]) and its observation counts as current.
     *
     * In order: what the person or the phone decides, what blocks it, what its executions say, and only then the
     * preflight. A valid configuration never hides executions that keep failing.
     */
    fun of(row: HealthDiagnostic, now: Long? = null): HealthAssessment {
      val seen = if (now == null) row else row.at(now)
      val code = seen.observation.code
      val state = seen.state
      fun result(verdict: HealthVerdict, reason: String, severity: HealthSeverity = HealthSeverity.NONE, shown: HealthCode = code,
        evidence: HealthEvidence = row.observation.evidence, at: Long? = row.checkedAt.takeIf { it > 0 }, since: Long? = null) =
        HealthAssessment(row.id, verdict, shown, reason, evidence, at, since, severity)

      if (state == HealthState.OFF) return result(HealthVerdict.DISABLED, code.detail)
      if (state == HealthState.UNSUPPORTED) return result(HealthVerdict.UNSUPPORTED, code.detail)
      if (state in blocked && code.outcome != HealthOutcome.SEMANTIC)
        // A locked phone is how it should be, not something to fix.
        return result(HealthVerdict.BLOCKED, code.detail,
          if (code == HealthCode.UNLOCK || code == HealthCode.CONSENT) HealthSeverity.LOW else HealthSeverity.MEDIUM)

      val streak = row.operationStreak
      if (row.unresolved(now)) {
        val shown = row.operationCode ?: HealthCode.NO_RESULT
        val conclusive = shown.outcome == HealthOutcome.AUTH || shown in conclusiveCodes
        val times = if (streak == 1) "Falló la última vez que se usó." else "Falló las últimas $streak veces que se usó."
        fun failing(verdict: HealthVerdict, severity: HealthSeverity) = result(verdict, "$times ${shown.detail}", severity, shown,
          HealthEvidence.EXECUTION, row.operationAt, row.streakSince)
        if (shown.state in blocked) return failing(HealthVerdict.BLOCKED, HealthSeverity.MEDIUM)
        if (streak >= FAILING_AFTER)
          return failing(HealthVerdict.FAILING, if (row.id in central) HealthSeverity.HIGH else HealthSeverity.MEDIUM)
        if (streak >= DEGRADED_AFTER || conclusive) return failing(HealthVerdict.DEGRADED, HealthSeverity.MEDIUM)
        return result(HealthVerdict.AVAILABLE, "$times Un fallo aislado no alcanza para darla por caída.", HealthSeverity.LOW, shown,
          HealthEvidence.EXECUTION, row.operationAt, row.streakSince)
      }
      // Failures of more than a week, or of a version before 1.103.0: they describe the past, and a valid configuration
      // does not say that it works again. A problem a check has found since then is current, and goes on below.
      val foundSince = row.observation.evidence == HealthEvidence.PREFLIGHT || row.checkedAt > (row.operationAt ?: 0)
      if (streak > 0 && !(state.isProblem && foundSince))
        return result(HealthVerdict.STALE, when {
          row.inherited -> "Falló en una versión anterior; falta un uso nuevo."
          streak == 1 -> "Su último uso falló hace más de una semana. Falta un uso reciente."
          else -> "Sus últimos usos fallaron hace más de una semana. Falta un uso reciente."
        }, shown = row.operationCode ?: HealthCode.UNKNOWN, evidence = HealthEvidence.EXECUTION, at = row.operationAt, since = row.streakSince)
      // A suspension lasts seconds and protects the quota: it is said, never a notice.
      if (code == HealthCode.CIRCUIT_OPEN) return result(HealthVerdict.DEGRADED, code.detail, HealthSeverity.LOW)
      if (state.isProblem && code.outcome != HealthOutcome.SEMANTIC)
        return result(HealthVerdict.DEGRADED, code.detail, HealthSeverity.MEDIUM)

      if (code == HealthCode.PARTIAL && state == HealthState.LIMITED) {
        val partial = if (now == null) 0 else row.history.window(HealthHistory.WEEK, now).count(HealthOutcome.PARTIAL)
        return result(HealthVerdict.DEGRADED, if (partial > 1) "Quedó a medias $partial veces en los últimos 7 días." else code.detail,
          if (partial >= FAILING_AFTER) HealthSeverity.MEDIUM else HealthSeverity.LOW)
      }

      val recent = now?.let { row.history.window(HealthHistory.DAY, it) }
      if (recent != null && recent.ran >= UNSTABLE_SAMPLE && recent.failed >= recent.ran * UNSTABLE_RATE)
        return result(HealthVerdict.DEGRADED, "Funciona de a ratos: fallaron ${recent.failed} de ${recent.ran} usos en las últimas 24 horas.",
          HealthSeverity.MEDIUM, row.lastFailureCode ?: code, HealthEvidence.EXECUTION, row.operationAt)
      return when (state) {
        HealthState.VERIFIED -> result(HealthVerdict.VERIFIED, code.detail)
        HealthState.AVAILABLE, HealthState.LIMITED -> result(HealthVerdict.AVAILABLE, code.detail)
        else -> if (row.lastSuccess != null || row.operationAt != null)
          result(HealthVerdict.STALE, "Funcionó antes, pero la comprobación ya venció.", at = row.lastSuccess ?: row.operationAt)
        else result(HealthVerdict.UNKNOWN, HealthCode.UNKNOWN.detail)
      }
    }
  }
}
