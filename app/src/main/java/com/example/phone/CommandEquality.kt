package com.example.phone

/**
 * Whether two commands are the same order: app aliases and packages resolved away, percentages and durations (seconds)
 * as the codec writes them. Used by what the AI resolved ([AiOutcomeTracker]) and what may be learned ([AiLearnPolicy]).
 */
object CommandEquality {
  /** The command as the codec writes it, without what only the executor resolves (packages, an app's spelling). */
  fun normalized(command: PhoneCommand): String {
    val json = PhoneCommandCodec.encode(when (command) {
      is PhoneCommand.OpenApp -> PhoneCommand.OpenApp(PhoneCommandParser.normalize(command.name))
      is PhoneCommand.Media -> command.copy(packageName = null)
      is PhoneCommand.Timer -> command.copy(label = PhoneCommandParser.normalize(command.label))
      else -> command
    })
    return json.keys().asSequence().sorted().joinToString(",") { "$it=${json.get(it)}" }
  }

  fun same(a: PhoneCommand, b: PhoneCommand): Boolean = normalized(a) == normalized(b)
}
