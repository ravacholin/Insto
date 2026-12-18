package com.example.data

import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute

/**
 * Checks what a user teaches explicitly: «cuando diga luz, prendé la linterna».
 *
 * The action always comes from a request the local parser already understands, so a taught phrase can never
 * do more than the full request would. The phrase follows [ExplicitAssociations]: any form of words is valid, and the
 * association is resolved locally before Insto's own reading. Only a technical reason refuses it.
 */
object PhraseTeaching {
  sealed interface Target {
    data class Valid(val command: PhoneCommand, val summary: String) : Target
    data class Invalid(val message: String) : Target
  }

  sealed interface Phrase {
    /**
     * [key] is the normalized form the store saves. [replaces] is true when another entry already uses it. [notes]
     * say how Insto reads the words without the association ([ExplicitAssociations.notes]); they never block saving.
     */
    data class Valid(val key: String, val replaces: Boolean = false, val notes: List<String> = emptyList()) : Phrase
    data class Invalid(val message: String) : Phrase
  }

  /** Words the assistant reads as controls of the current request before any lookup. */
  internal val controls = setOf(
    "si", "no", "dale", "ok", "listo", "acepto", "confirmar", "confirmo", "si confirmo", "ejecutar",
    "cancelar", "cancela", "descartar", "dejalo", "olvidalo", "nada", "continua", "continuar", "ya esta",
    "verificado", "reintenta", "reintentar", "intenta de nuevo", "omiti ese paso",
  )

  fun resolveTarget(target: String, parser: PhoneCommandParser = PhoneCommandParser()): Target {
    val text = target.trim()
    if (text.isEmpty()) return Target.Invalid("Escribí qué tiene que hacer Insto, por ejemplo «prendé la linterna».")
    val command = when (val route = parser.parse(text)) {
      is PhoneRoute.Local -> route.command
      is PhoneRoute.Clarify -> return Target.Invalid("Faltan datos en la acción: ${route.prompt}")
      else -> return Target.Invalid(
        "No reconozco «$text» como una acción del teléfono. Escribila como un pedido completo, " +
          "por ejemplo «prendé la linterna», «abrí Spotify» o «ejecutá la rutina Estudio».",
      )
    }
    if (!LearnedPhraseStore.allowsManual(command)) return Target.Invalid(
      "Esa acción no se puede asociar a una frase. Las llamadas, los mensajes, los archivos y los cambios " +
        "de calendario siempre se piden completos.",
    )
    return Target.Valid(command, PhoneCommandCodec.summary(command))
  }

  /** [existing] are the phrases already saved. [editing] is the phrase being edited, which may keep its text. */
  suspend fun checkPhrase(
    phrase: String,
    command: PhoneCommand,
    existing: Collection<String> = emptyList(),
    editing: String? = null,
    parser: PhoneCommandParser = PhoneCommandParser(),
  ): Phrase = when (val checked = ExplicitAssociations.check(phrase, parser)) {
    is ExplicitAssociations.Check.Unusable -> Phrase.Invalid(checked.message)
    is ExplicitAssociations.Check.Usable -> Phrase.Valid(checked.key, replaces = checked.key != editing && checked.key in existing,
      notes = ExplicitAssociations.notes(phrase, command, parser))
  }
}
