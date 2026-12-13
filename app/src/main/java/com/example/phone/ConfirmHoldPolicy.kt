package com.example.phone

/**
 * «Mantener para confirmar» (1.49.0): which confirmations ask to hold the button instead of a tap. Only what leaves the
 * phone or cannot be undone: a call or a dial, a message, «avisale a X que llego», deleting or moving a file, deleting
 * an event and dismissing a notification; a chain, a routine or an Instinct proposal when any of its steps is one of
 * those. Never what already has «Deshacer» ([ResultUndoPolicy]). Pure: the panel reads its switch apart.
 */
object ConfirmHoldPolicy {
  private val risky = setOf(
    PlatformAction.CALL_DIRECT, PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.FILE_DELETE, PlatformAction.FILE_MOVE,
    PlatformAction.CALENDAR_DELETE, PlatformAction.NOTIFICATION_DISMISS,
  )

  fun requiresHold(command: PhoneCommand?): Boolean = when (command) {
    null -> false
    // What «Deshacer» can put back is never held.
    else -> runCatching { ResultUndoPolicy.kind(command) }.getOrNull() == null && when (command) {
      is PhoneCommand.Dial -> true
      is PhoneCommand.Arrival -> true
      is PhoneCommand.Platform -> command.action in risky
      else -> false
    }
  }

  /** A chain, a routine's steps or a plan: held when any step is. */
  fun requiresHold(commands: List<PhoneCommand>): Boolean = commands.any { requiresHold(it) }
}
