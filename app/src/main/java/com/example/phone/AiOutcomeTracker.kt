package com.example.phone

/**
 * Follows one panel request from its interpretation to its execution, for «Lo que resolvió la IA» and the rules on
 * trial ([LocalRules]). It never changes the route nor waits for anything: the caller reports what already happened
 * and applies the returned [Event]s to [MissedRequests.State] off the main thread. One request at a time; a new one
 * ends the previous without a verdict.
 */
internal class AiOutcomeTracker {
  sealed interface Event {
    /** A request the model resolved and that ran well. */
    data class Resolved(val text: String, val command: PhoneCommand, val stage: AiStage, val latencyMillis: Long,
      val origin: MissedRequests.Origin) : Event
    data class Shadow(val ruleId: String, val verdict: ShadowComparison.Verdict, val text: String,
      val origin: MissedRequests.Origin) : Event
  }

  private data class Pending(
    val text: String,
    val origin: MissedRequests.Origin,
    /** The model's single command waiting for its execution, with the stage that produced it; null when none. */
    val aiCommand: PhoneCommand?,
    val stage: AiStage?,
    val latencyMillis: Long,
    /** A rule on trial waiting for the execution to judge it; null once judged or when no rule proposed. */
    val proposal: LocalRules.Proposal?,
  )

  private var pending: Pending? = null

  /**
   * The final interpretation of [request]. [stage] is the last remote stage that ran (null: none ran). [proposal] is what
   * a SHADOW rule proposed for the same text, computed alongside.
   */
  @Synchronized fun interpreted(
    request: InterpretationRequest,
    result: InterpretationResult,
    stage: AiStage?,
    latencyMillis: Long,
    proposal: LocalRules.Proposal?,
    origin: MissedRequests.Origin = MissedRequests.Origin(),
  ): List<Event> {
    val events = abandon().toMutableList()
    val fromModel = stage != null && when (result) {
      is InterpretationResult.Direct -> !result.learned && !result.contextual
      else -> true
    }
    val shadow = proposal?.takeIf { it.rule.state == LocalRules.State.SHADOW && fromModel }
    val verdict = shadow?.let { ShadowComparison.interpretation(it.command, result) }
    if (shadow != null && verdict != null) events += Event.Shadow(shadow.rule.id, verdict, request.text, origin)
    val single = when (result) {
      is InterpretationResult.Direct -> result.command
      is InterpretationResult.Plan -> result.commands.singleOrNull()
      else -> null
    }
    val aiCommand = single?.takeIf { fromModel && request.draft == null && request.sourceContext == null }
    val waiting = shadow?.takeIf { verdict == null }
    if (aiCommand != null || waiting != null)
      pending = Pending(request.text, origin, aiCommand, stage, latencyMillis, waiting)
    return events
  }

  /** [command] ran with [result]. A pending confirmation keeps waiting for the same command. */
  @Synchronized fun executed(command: PhoneCommand, result: PhoneActionResult): List<Event> {
    val current = pending ?: return emptyList()
    val matches = current.aiCommand?.let { ShadowComparison.same(it, command) } == true ||
      current.proposal?.let { ShadowComparison.same(it.command, command) } == true
    // Something else ran (another step, a proposal of Instinct): the request it followed has no verdict.
    if (!matches) return abandon()
    if (result.confirmation != null) return emptyList()
    pending = null
    val events = mutableListOf<Event>()
    if (current.aiCommand != null && current.stage != null && ShadowComparison.same(current.aiCommand, command) &&
      AiResolved.succeeded(command, result))
      events += Event.Resolved(current.text, command, current.stage, current.latencyMillis, current.origin)
    current.proposal?.let { events += Event.Shadow(it.rule.id, ShadowComparison.execution(it.command, command, result), current.text, current.origin) }
    return events
  }

  /** The person cancelled, or another request began: a rule still waiting has no verdict. */
  @Synchronized fun abandon(): List<Event> {
    val current = pending ?: return emptyList()
    pending = null
    return listOfNotNull(current.proposal?.let {
      Event.Shadow(it.rule.id, ShadowComparison.Verdict.NO_VERDICT, current.text, current.origin)
    })
  }

  companion object {
    fun apply(state: MissedRequests.State, event: Event, now: Long): MissedRequests.State = when (event) {
      is Event.Resolved -> AiResolved.record(state, event.text, event.command, event.stage, event.latencyMillis, now, event.origin)
      is Event.Shadow -> AiResolved.shadow(state, event.ruleId, event.verdict, event.text, now, origin = event.origin)
    }
  }
}
