package com.example.ui

import android.app.Application
import com.example.phone.PhoneCommand
import com.example.phone.SceneSuggestionRules
import com.example.phone.UntilCondition
import com.example.phone.UntilKind
import com.example.phone.UntilRules
import com.example.phone.UntilText
import com.example.phone.UntilWatch
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * «No molestar hasta que termine la clase» on the panel (1.48.0): before the mode runs, which event it waits for. One
 * fits: it runs with it. Two or more: chips to choose (the panel's option rows, as «lo de ayer» offers them). None:
 * «No veo ningún evento ahora.» and nothing changes. A chain or Instinct never asks: [UntilWatch.bind] decides there.
 */
internal class UntilPanel(
  private val app: Application,
  private val scope: CoroutineScope,
  private val host: Host,
  private val clock: () -> Long = System::currentTimeMillis,
) {
  interface Host {
    val generation: Long
    var state: FloatingAssistantState
    fun run(command: PhoneCommand)
    fun refuse(message: String)
  }

  private class Pending(val command: PhoneCommand, val rows: List<SceneSuggestionRules.CalendarRow>, val generation: Long)
  private var pending: Pending? = null

  /** True when [command] waits for an event still to choose: then this panel runs it (or refuses it). */
  fun intercept(command: PhoneCommand): Boolean {
    val until = until(command)?.takeIf { it.kind == UntilKind.EVENT_END && !it.bound } ?: return false
    val generation = host.generation
    host.state = host.state.copy(mode = FloatingMode.SENDING, error = null)
    scope.launch {
      val binding = withContext(Dispatchers.IO) { UntilWatch.bind(app, until, clock()) }
      if (generation != host.generation) return@launch
      when (binding) {
        is UntilRules.Binding.Bound -> host.run(with(command, binding.until))
        is UntilRules.Binding.Rejected -> host.refuse(binding.message)
        is UntilRules.Binding.Choose -> {
          pending = Pending(command, binding.rows, generation)
          host.state = host.state.copy(mode = FloatingMode.IDLE, status = UntilText.CHOOSE, error = null,
            repeatOptions = binding.rows.map { RepeatOption(PREFIX + it.key, UntilText.choice(it)) })
        }
      }
    }
    return true
  }

  /** A chip: true when it was one of these. */
  fun choose(option: RepeatOption): Boolean {
    if (!option.id.startsWith(PREFIX)) return false
    val waiting = pending ?: return true
    pending = null
    host.state = host.state.copy(repeatOptions = emptyList())
    val row = waiting.rows.firstOrNull { PREFIX + it.key == option.id }
    if (row == null || waiting.generation != host.generation) return true
    val until = until(waiting.command) ?: return true
    host.run(with(waiting.command, UntilRules.bindTo(until, row)))
    return true
  }

  fun drop() { pending = null }

  private fun until(command: PhoneCommand): UntilCondition? = when (command) {
    is PhoneCommand.TemporaryMode -> command.until
    is PhoneCommand.Scene -> command.until
    else -> null
  }

  private fun with(command: PhoneCommand, until: UntilCondition): PhoneCommand = when (command) {
    is PhoneCommand.TemporaryMode -> command.copy(until = until)
    is PhoneCommand.Scene -> command.copy(until = until)
    else -> command
  }

  companion object { const val PREFIX = "until:" }
}
