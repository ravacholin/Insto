package com.example.phone

/**
 * Follows one panel request from its interpretation to its execution, for «Lo que resolvió la IA». It never changes the
 * route nor waits for anything: the caller reports what already happened and applies the returned [Resolved] to
 * [MissedRequests.State] off the main thread. One request at a time; a new one ends the previous.
 */
internal class AiOutcomeTracker {
  /** A request the model resolved and that ran well. */
  data class Resolved(val text: String, val command: PhoneCommand, val stage: AiStage, val latencyMillis: Long,
    val origin: MissedRequests.Origin)

  /** The model's single command waiting for its execution. */
  private var pending: Resolved? = null

  /** The final interpretation of [request]. [stage] is the last remote stage that ran (null: none ran). */
  @Synchronized fun interpreted(
    request: InterpretationRequest,
    result: InterpretationResult,
    stage: AiStage?,
    latencyMillis: Long,
    origin: MissedRequests.Origin = MissedRequests.Origin(),
  ) {
    pending = null
    if (stage == null || request.draft != null || request.sourceContext != null) return
    val command = when (result) {
      is InterpretationResult.Direct -> result.command.takeIf { !result.learned && !result.contextual }
      is InterpretationResult.Plan -> result.commands.singleOrNull()
      else -> null
    } ?: return
    pending = Resolved(request.text, command, stage, latencyMillis, origin)
  }

  /** [command] ran with [result]: what the model resolved, when it was that and it ran well. A pending confirmation keeps waiting. */
  @Synchronized fun executed(command: PhoneCommand, result: PhoneActionResult): Resolved? {
    val current = pending ?: return null
    val same = CommandEquality.same(current.command, command)
    if (same && result.confirmation != null) return null
    // Something else ran (another step, a proposal of Instinct): the request it followed taught nothing.
    pending = null
    return current.copy(command = command).takeIf { same && AiResolved.succeeded(command, result) }
  }

  /** The person cancelled, or another request began. */
  @Synchronized fun abandon() { pending = null }

  companion object {
    fun apply(state: MissedRequests.State, resolved: Resolved, now: Long): MissedRequests.State =
      AiResolved.record(state, resolved.text, resolved.command, resolved.stage, resolved.latencyMillis, now, resolved.origin)
  }
}
