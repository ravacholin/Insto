package com.example.phone

import java.util.UUID

enum class StepStatus { PENDING, EXECUTING, COMPLETED, HANDED_OFF, WAITING_INPUT, FAILED, UNCERTAIN, CANCELLED }
data class WorkflowStep(val command: PhoneCommand, val status: StepStatus = StepStatus.PENDING, val message: String = "")
data class WorkflowSnapshot(val id: String = UUID.randomUUID().toString(), val steps: List<WorkflowStep>, val cursor: Int = 0, val confirmed: Boolean = false, val cancelled: Boolean = false) {
  val finished: Boolean get() = cancelled || cursor >= steps.size
}

/** The pre-dispatch write is synchronous. Persistence failure prevents the side effect. */
class WorkflowRunner(initial: WorkflowSnapshot? = null, private val save: (WorkflowSnapshot?) -> Unit = {}) {
  // A finished plan left on disk has nothing to resume; showing it again days later only misleads.
  var snapshot: WorkflowSnapshot? = initial?.takeUnless { it.finished }?.let { old -> old.copy(steps = old.steps.map {
    if (it.status == StepStatus.EXECUTING) it.copy(status = StepStatus.UNCERTAIN, message = "La ejecución se interrumpió. Revisá la app antes de continuar.") else it
  }) }; private set
  init {
    if (initial != snapshot) runCatching { save(snapshot) }
      .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
  }
  private fun update(value: WorkflowSnapshot?) { save(value); snapshot = value }
  fun prepare(commands: List<PhoneCommand>) {
    require(commands.size in 1..10)
    // SMN queries are asynchronous answers, not steps with an Android result.
    require(commands.none(::isWeatherQuery)) { "Las consultas al SMN no forman parte de secuencias" }
    update(WorkflowSnapshot(steps = commands.map { WorkflowStep(it) }))
  }
  fun invalidatePreview() {if(snapshot?.confirmed == false) clear()}
  fun confirm() { snapshot?.let { update(it.copy(confirmed = true)) } }
  fun next(): PhoneCommand? {
    val s = snapshot ?: return null
    if (!s.confirmed || s.finished) return null
    val step = s.steps[s.cursor]
    if (step.status != StepStatus.PENDING) return null
    replace(step.copy(status = StepStatus.EXECUTING))
    return step.command
  }
  fun beginReplacement(command: PhoneCommand) {
    val s = snapshot ?: return
    if (s.finished || !s.confirmed) return
    val step = s.steps[s.cursor]
    if (step.command == command && step.status == StepStatus.EXECUTING) return
    replace(step.copy(command = command, status = StepStatus.EXECUTING))
  }
  fun accept(result: PhoneActionResult) {
    val s = snapshot ?: return
    if (s.finished) return
    val step = s.steps[s.cursor]
    // 1.59.0: one criterion for every path ([ActionAssurance]): a failure whose effect is unverified is UNCERTAIN, so
    // «Reintentar» (which only takes FAILED or WAITING_INPUT) can never send it again.
    val status = ActionAssurance.stepStatus(result)
    replace(step.copy(status = status, message = result.message), advance = status == StepStatus.COMPLETED)
  }
  fun resumeHandoff() {
    val s = snapshot ?: return
    if (!s.finished && s.steps[s.cursor].status == StepStatus.HANDED_OFF) update(s.copy(cursor = s.cursor + 1))
  }
  /**
   * «Reintentar» on a failed or waiting step. [mayRepeat] is the dispatch record's word ([com.example.session.ActionExecutionLedger]):
   * a command whose last dispatch is uncertain is not sent again here, whatever the step says. False when nothing
   * changed.
   */
  fun retry(mayRepeat: (PhoneCommand) -> Boolean = { true }): Boolean {
    val s = snapshot ?: return false
    if (s.finished) return false
    val step = s.steps[s.cursor]
    if (step.status !in listOf(StepStatus.FAILED, StepStatus.WAITING_INPUT) || !mayRepeat(step.command)) return false
    replace(step.copy(status = StepStatus.PENDING))
    return true
  }
  /** Explicitly acknowledge an uncertain effect; never replay it. */
  fun acknowledgeUncertain() {
    val s = snapshot ?: return
    if (!s.finished && s.steps[s.cursor].status == StepStatus.UNCERTAIN) update(s.copy(cursor = s.cursor + 1))
  }
  fun markUncertainInMemory() {
    val s=snapshot?:return
    if(!s.finished) snapshot=s.copy(steps=s.steps.mapIndexed {i,step -> if(i==s.cursor)step.copy(status=StepStatus.UNCERTAIN,message="No se pudo guardar el resultado; revisá la app.") else step})
  }
  fun cancel() { snapshot?.let { original ->
    val cancelled=original.copy(cancelled = true,steps=original.steps.map {step ->
      when(step.status){StepStatus.PENDING,StepStatus.FAILED,StepStatus.WAITING_INPUT -> step.copy(status=StepStatus.CANCELLED);StepStatus.EXECUTING -> step.copy(status=StepStatus.UNCERTAIN);else -> step}
    })
    snapshot=cancelled
    save(cancelled)
  } }
  fun clear() { update(null) }
  private fun replace(step: WorkflowStep, advance: Boolean = false) {
    val s = snapshot ?: return
    update(s.copy(steps = s.steps.mapIndexed { i, old -> if (i == s.cursor) step else old }, cursor = s.cursor + if (advance) 1 else 0))
  }

  companion object {
    fun isWeatherQuery(command: PhoneCommand): Boolean = command is PhoneCommand.Platform &&
      command.action in setOf(PlatformAction.WEATHER_TEMPERATURE, PlatformAction.WEATHER_RAIN, PlatformAction.WEATHER_FORECAST,
        PlatformAction.WEATHER_LOCATION)
  }
}
