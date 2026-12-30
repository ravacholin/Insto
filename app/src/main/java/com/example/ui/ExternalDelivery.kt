package com.example.ui

import com.example.phone.DeliveryMode
import com.example.phone.Destination
import com.example.phone.DestinationBasis
import com.example.phone.ExternalReason
import com.example.phone.InterpretationResult
import com.example.phone.LocalCounters

/**
 * Whether an external request is delivered by itself or waits on the destination card (1.83.0,
 * docs/ENRUTAMIENTO-SEMANTICO.md). Classification proposes; this decides with what only the panel knows: the settings,
 * whether ChatGPT is installed, a local transcription that may be wrong, the dictation mode. It never upgrades a
 * request: a suggestion to confirm or an undetermined destination always asks, and a failure never delivers.
 * Pure, so the rules are tested without Android.
 */
internal object ExternalDelivery {
  class Context(
    /** Ajustes → Enrutamiento automático, for this destination. */
    val allowsAuto: (Destination) -> Boolean,
    val chatGptInstalled: () -> Boolean,
    /** The text came from the on-device recognizer, whose mistakes are not caught by Groq: always asks. */
    val localTranscription: Boolean,
    /** Dictation stays dictation unless the person names a destination. */
    val dictation: Boolean,
  )

  sealed interface Decision {
    data class Deliver(val destination: Destination) : Decision
    /** The card, with what to say about why it asks (null: the card's own line says it). */
    data class Ask(val reason: String?) : Decision
  }

  fun decide(result: InterpretationResult.External, context: Context): Decision {
    val destination = result.destination
    if (destination == null || result.mode != DeliveryMode.AUTO) return Decision.Ask(reasonOf(result))
    val explicit = result.basis == DestinationBasis.EXPLICIT
    if (context.dictation && !explicit) return Decision.Ask(null)
    if (context.localTranscription && !explicit) return Decision.Ask("Reconocimiento local: revisá el texto antes de enviarlo.")
    // An explicit address is the person's own choice; anything else follows the automatic routing settings.
    if (!explicit && !context.allowsAuto(destination)) return Decision.Ask(null)
    // A destination that is not available is said, never replaced by another one.
    if (destination == Destination.CHATGPT && !context.chatGptInstalled())
      return Decision.Ask("ChatGPT no está instalado o no acepta texto. Elegí otro destino o editá el pedido.")
    return Decision.Deliver(destination)
  }

  private fun reasonOf(result: InterpretationResult.External): String? = when (result.reason) {
    ExternalReason.TECHNICAL_FAILURE -> null // the failure's own message is shown
    ExternalReason.FALLBACK -> (result.mainFailure?.let { "$it. Lo sugirió" } ?: "Lo sugirió") +
      " el intérprete de respaldo; confirmá el destino."
    ExternalReason.UNVERIFIED_SAFETY -> "No quedó claro que sea un pedido para hacer ahora."
    ExternalReason.OFFLINE -> null
    else -> null
  }

  /** How the destination was decided, for the Centro de salud. Counts only, never the text. */
  fun record(result: InterpretationResult.External) {
    val key = when {
      result.failure != null || result.reason == ExternalReason.TECHNICAL_FAILURE -> LocalCounters.Key.ROUTE_FAILURE
      result.basis == DestinationBasis.EXPLICIT -> LocalCounters.Key.ROUTE_EXPLICIT
      result.basis == DestinationBasis.LEARNED -> LocalCounters.Key.ROUTE_LEARNED
      result.basis == DestinationBasis.LOCAL_RULE -> LocalCounters.Key.ROUTE_LOCAL_RULE
      result.basis == DestinationBasis.FALLBACK -> LocalCounters.Key.ROUTE_FALLBACK
      result.destination == null -> LocalCounters.Key.ROUTE_AMBIGUOUS
      result.destination == Destination.CHATGPT -> LocalCounters.Key.ROUTE_CHATGPT
      else -> LocalCounters.Key.ROUTE_DOT
    }
    LocalCounters.add(key)
  }

  /** The person chose on the card: a confirmation of the suggestion, or a correction. */
  fun chosen(card: PanelDestinationChoice.Pending, destination: Destination) {
    LocalCounters.add(if (card.suggested == destination) LocalCounters.Key.ROUTE_CONFIRMED else LocalCounters.Key.ROUTE_CORRECTED)
  }
}
