package com.example.ui

import android.app.Application
import com.example.phone.CapabilityRequirements
import com.example.phone.PhoneCommand
import com.example.phone.StepStatus
import com.example.phone.SwallowedFailures
import com.example.phone.WorkflowRunner
import com.example.phone.WorkflowStore
import kotlinx.coroutines.flow.MutableStateFlow

/** The panel's durable workflow and the review screen derived from its persisted steps. */
internal class PanelWorkflows(
  private val app: Application,
  private val state: MutableStateFlow<FloatingAssistantState>,
  private val summary: (PhoneCommand) -> String,
  private val appExists: (String) -> Boolean,
) {
  private val store = WorkflowStore(app)
  var loadError: String? = null
    private set
  val runner = WorkflowRunner(runCatching { store.read() }.getOrElse { loadError = it.message; null }, store::write)
  var invalidated = false
    private set

  fun active() = runner.snapshot?.takeUnless { it.finished }

  fun render(confirmation: PhoneCommand?, hold: (List<PhoneCommand>) -> Boolean) {
    val snapshot = runner.snapshot
    val active = active()
    val step = active?.steps?.getOrNull(active.cursor)
    state.value = state.value.copy(
      workflowLines = snapshot?.steps?.mapIndexed { index, item ->
        val requirements = CapabilityRequirements.missing(app, item.command)
        val details = requirements.joinToString(separator = " · ", prefix = " · ").takeIf { requirements.isNotEmpty() }.orEmpty()
        "${index + 1}. ${summary(item.command)}$details · ${label(item.status)}"
      }.orEmpty(),
      workflowActive = active != null,
      needsConfirmation = active?.confirmed == false || confirmation != null,
      confirmHold = hold(if (active?.confirmed == false) active.steps.map { it.command } else listOfNotNull(confirmation)),
      workflowCanContinue = step?.status in listOf(StepStatus.HANDED_OFF, StepStatus.UNCERTAIN) ||
        active?.confirmed == true && step?.status == StepStatus.PENDING,
      workflowCanRetry = step?.status in listOf(StepStatus.FAILED, StepStatus.WAITING_INPUT),
    )
  }

  private fun label(status: StepStatus): String = when (status) {
    StepStatus.PENDING -> "pendiente"
    StepStatus.EXECUTING -> "en curso"
    StepStatus.COMPLETED -> "completado"
    StepStatus.HANDED_OFF -> "entregado · revisá la app"
    StepStatus.WAITING_INPUT -> "requiere tu respuesta"
    StepStatus.FAILED -> "falló"
    StepStatus.UNCERTAIN -> "resultado incierto · revisá antes de seguir"
    StepStatus.CANCELLED -> "cancelado"
  }

  fun prepare(commands: List<PhoneCommand>): String? {
    if (commands.any(WorkflowRunner::isWeatherQuery))
      return "Las consultas al SMN se hacen de a una, fuera de secuencias. Pedila sola."
    return try {
      if (commands.size > 1) {
        val missing = commands.filterIsInstance<PhoneCommand.OpenApp>().firstOrNull { !appExists(it.name) }
        if (missing != null) return "No encontré la aplicación «${missing.name}». Revisá ese paso antes de confirmar el plan."
      }
      runner.prepare(commands)
      invalidated = false
      state.value = state.value.copy(mode = FloatingMode.IDLE, text = "", error = null,
        status = "Revisá los pasos. Podés corregir el pedido o decir dale para ejecutarlo.", phoneActionCompletion = null)
      null
    } catch (_: Exception) {
      "No se pudo guardar el plan. No se ejecutó ninguna acción."
    }
  }

  fun invalidateEdited() {
    invalidated = true
    runCatching { runner.invalidatePreview() }.onFailure {
      state.value = state.value.copy(error = "No se pudo guardar la edición. El plan anterior no se ejecutará.")
    }
  }

  fun confirm() = runCatching { runner.confirm() }.isSuccess

  fun cancel() = runCatching { runner.cancel() }
    .onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }.isSuccess

  fun discardUnreadable(): Boolean = runCatching {
    runner.clear()
    loadError = null
  }.isSuccess

  fun discardFinished(): Boolean {
    if (runner.snapshot?.finished != true) return false
    runCatching { runner.clear() }
    return true
  }

  sealed interface Progress {
    data object None : Progress
    data object Advance : Progress
    data object Finished : Progress
    data object Pending : Progress
    data class Refused(val message: String) : Progress
  }

  fun continueCurrent(): Progress {
    val active = active() ?: return Progress.None
    return try {
      if (active.steps[active.cursor].status == StepStatus.UNCERTAIN) runner.acknowledgeUncertain()
      else runner.resumeHandoff()
      if (runner.snapshot?.finished == true) Progress.Finished else Progress.Advance
    } catch (_: Exception) {
      Progress.Refused("No se pudo guardar el progreso. Revisá la app antes de continuar.")
    }
  }

  fun retry(allowed: (PhoneCommand) -> Boolean): Progress {
    if (active() == null) return Progress.None
    return try {
      if (runner.retry(allowed)) Progress.Advance else Progress.Pending
    } catch (_: Exception) {
      Progress.Refused("No se pudo guardar el reintento. No se ejecutó ninguna acción.")
    }
  }
}
