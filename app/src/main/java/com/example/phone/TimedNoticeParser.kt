package com.example.phone

import com.example.clock.LocalTimers

/**
 * 1.90.0: «avisame en 10 minutos», «recordame en 10 minutos sacar la pizza», «haceme acordar en 10 minutos de sacar la
 * pizza»: one of Insto's own timers, named with the text as it was said. A notice at a time or a date, one that depends
 * on something and one that asks for information («avisame en una hora cómo salió Boca») are not read here. Pure.
 */
internal object TimedNoticeParser {
  private val notice = Regex("^(avisame|recordame|hace(?:me)? acordar(?:me)?),? (?:en|dentro de) (${CommandDuration.PATTERN})(?:,? (?:(que|de|para) )?(.+?))?[.!?]*$")
  /** After the duration: another moment, a repetition, a condition or a question, not what to be reminded of. */
  private val notAText = Regex("^(?:y|o|a las?|a el|hoy|manana|pasado|todos|todas|cada|si|cuando|mientras|hasta|por|como|cuanto|cuanta|cual|quien|donde|mas|menos)\\b")
  private val unaccentedQuestion = Regex("^(?:paso|tal|onda)\\b")

  private val counted = Regex("^(?:conta|contame) (${CommandDuration.PATTERN})$")

  /** «Contame 10 minutos», «contá 5 minutos», whole: a timer. [syntax] is normalized. */
  fun countdown(syntax: String): PhoneCommand.Timer? = counted.matchEntire(syntax)
    ?.let { CommandDuration.seconds(it.groupValues[1]) }?.takeIf { it in 1..LocalTimers.MAX_SECONDS }?.let { PhoneCommand.Timer(it) }

  fun parse(request: FoldedRequest): PhoneCommand.Timer? {
    val match = notice.matchEntire(request.text) ?: return null
    val (verb, duration, connector, text) = match.destructured
    val seconds = CommandDuration.seconds(duration)?.takeIf { it in 1..LocalTimers.MAX_SECONDS } ?: return null
    if (text.isEmpty()) return PhoneCommand.Timer(seconds).takeIf { connector.isEmpty() }
    // «Avisame en una hora el resultado» asks for news; only «que…» names what to be told.
    if (verb == "avisame" && connector != "que") return null
    if (notAText.containsMatchIn(text) || RequestSafetyPolicy.hasCondition(text) || RequestSafetyPolicy.hasJoinedActions(text)) return null
    if (connector == "que" && (request.capture(match, 3).contains('é', ignoreCase = true) || unaccentedQuestion.containsMatchIn(text))) return null
    return PhoneCommand.Timer(seconds, request.capture(match, 4))
  }
}
