package com.example.phone

/**
 * Bidirectional learning of intents and destinations (1.85.0, docs/APRENDIZAJE.md): the types the router, the learning
 * coordinator ([com.example.data.RoutingLearningCoordinator]) and the screens share. Pure.
 */

/** Who should have resolved a request: the phone itself, ChatGPT or the configured agent (the Dot). */
enum class LearningTarget {
  INSTO, CHATGPT, DOT;

  /** The external destination, or null for [INSTO]. */
  val destination: Destination? get() = when (this) {
    INSTO -> null
    CHATGPT -> Destination.CHATGPT
    DOT -> Destination.DOT
  }

  fun label(agent: String = AgentIdentity.current): String = when (this) {
    INSTO -> "Insto"
    CHATGPT -> "ChatGPT"
    DOT -> agent
  }

  companion object {
    fun of(destination: Destination?): LearningTarget = when (destination) {
      Destination.CHATGPT -> CHATGPT
      Destination.DOT -> DOT
      null -> INSTO
    }

    fun parse(name: String?): LearningTarget? = entries.firstOrNull { it.name == name }
  }
}

/**
 * What a correction the person saved says a request is. Consulted by [GeminiCoordinator] right after safety, mixed
 * requests and explicit destinations, before the phone's own reading: a deliberate correction never loses to the
 * reading it corrects. Never a fuzzy match.
 */
sealed interface LearnedCorrection {
  data class Internal(val command: PhoneCommand) : LearnedCorrection
  data class External(val destination: Destination) : LearnedCorrection
}

/**
 * 2026-12 audit: the correction lookup already made for this turn ([GeminiCoordinator.correctionFor]), [correction]
 * null when there is none. The panel resolves it once, before its own capabilities, and the interpretation of the same
 * words applies that answer instead of looking it up a second time. [text]: the words it answers; any other text
 * looks up its own.
 */
data class ResolvedCorrection(val text: String, val correction: LearnedCorrection?)

/**
 * A request as Insto interpreted it, to correct it later: [text] as said, the [target] it went to and, for the phone,
 * a [summary] of the action. Built from the phone's own records ([RoutedRequests], [PanelHistory] and [ActionTrace]);
 * nothing is kept here.
 */
data class InterpretedRequest(val text: String, val target: LearningTarget, val summary: String?, val at: Long) {
  /** «Abrí ChatGPT con la consulta», «Temporizador: cuánto falta», «Lo mandé al Dot». */
  fun interpretation(agent: String = AgentIdentity.current): String = when (target) {
    LearningTarget.INSTO -> summary ?: "Una acción del teléfono"
    LearningTarget.CHATGPT -> "Consulta para ChatGPT"
    LearningTarget.DOT -> "Tarea para $agent"
  }

  companion object {
    /** How long after a request «corregí la interpretación» still refers to it. */
    const val WINDOW_MILLIS = RoutedRequests.CONTEXT_MILLIS

    /**
     * The latest of the routed request ([routed]) and the latest local action ([local]), when it is within
     * [WINDOW_MILLIS] of [now]. Null when neither is recent: a correction never lands on an unrelated old request.
     */
    fun latest(routed: InterpretedRequest?, local: InterpretedRequest?, now: Long): InterpretedRequest? =
      listOfNotNull(routed, local).filter { now - it.at in 0 until WINDOW_MILLIS && it.text.isNotBlank() }.maxByOrNull { it.at }
  }
}
