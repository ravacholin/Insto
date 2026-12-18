package com.example.data

import com.example.phone.AgentIdentity
import com.example.phone.ConversationSession
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.RejectionReason
import com.example.phone.RequestSafetyPolicy
import com.example.phone.RouteFollowUp
import com.example.phone.SemanticCommandGuard

/**
 * Exact associations the person sets on purpose (docs/APRENDIZAJE.md, «Asociaciones exactas»): «SMN» → el clima,
 * «¿Cuándo termina el temporizador?» → estado del temporizador, «No quiero escuchar más música» → pausar.
 *
 * One rule for every way of teaching (Enseñar a Insto, Corregir interpretación, Frases aprendidas, Lo aprendido, the
 * pill and Insto Main). It keeps apart what the request mixes:
 * - **the phrase**: the words the person will say, stored as [key] (normalized: no accents, capitals or punctuation);
 * - **the action**: what the person chose; [LearnedPhraseStore.allowsManual] says which actions can be bound;
 * - **the conditions of execution**: permissions and confirmations stay with the executor, as for any request;
 * - **generalization** to other phrases: a separate, stricter rule ([LearnedPhraseStore.key]) that never decides
 *   whether an exact association can be saved.
 *
 * The shape of the words is never a reason to refuse: one word, an acronym, a question, a condition, a negation, a
 * quote or an unfinished sentence are all valid. The phrase is refused only for a concrete technical reason ([check]).
 * How Insto would read the words otherwise ([reading]) is shown before saving ([notes]), never used to refuse.
 */
object ExplicitAssociations {
  /** Longest phrase kept, in normalized characters: the store's limit for any learned phrase ([LearnedPhraseStore.key]). */
  const val MAX_LENGTH = 2000

  /** The stored form of [text]: its normalized words. Null when nothing is left or it is longer than [MAX_LENGTH]. */
  fun key(text: String): String? = PhoneCommandParser.normalize(text).takeIf { it.isNotBlank() && it.length <= MAX_LENGTH }

  sealed interface Check {
    data class Usable(val key: String) : Check
    /** [message] names the concrete reason: what would stop working, or what Insto could not store. */
    data class Unusable(val message: String) : Check
  }

  /**
   * Whether [text] can be stored as an exact phrase. The only reasons are technical: nothing to recognize, a phrase too
   * long to store, or words Insto already reserves for its own controls (confirming, cancelling, managing phrases,
   * redirecting the last request), which are read before any learned phrase and would stop working.
   */
  fun check(text: String, parser: PhoneCommandParser = PhoneCommandParser(), agent: String = AgentIdentity.current): Check {
    val written = text.trim()
    if (written.isEmpty()) return Check.Unusable("Escribí la frase que vas a decir.")
    val normalized = PhoneCommandParser.normalize(written)
    if (normalized.isEmpty()) return Check.Unusable(
      "«$written» no tiene letras ni números: Insto no tendría qué reconocer al escucharla o leerla.")
    if (normalized.length > MAX_LENGTH) return Check.Unusable(
      "La frase tiene ${normalized.length} caracteres y Insto guarda frases de hasta $MAX_LENGTH. Acortala.")
    if (normalized in PhraseTeaching.controls) return Check.Unusable(
      "Insto usa «$written» para confirmar, cancelar o seguir un pedido pendiente, y lo lee antes que cualquier frase " +
        "aprendida: si la asociara, esa respuesta dejaría de funcionar. Elegí otra frase.")
    if (PhraseVoiceCommands.parse(written, parser) != null) return Check.Unusable(
      "«$written» es la orden con la que Insto enseña, corrige, muestra u olvida frases, y se lee antes que las frases " +
        "aprendidas. Elegí otra frase.")
    if (RouteFollowUp.parse(written, agent) != null) return Check.Unusable(
      "«$written» es la respuesta con la que redirigís o corregís el último pedido, y se lee antes que las frases " +
        "aprendidas. Elegí otra frase.")
    return Check.Usable(normalized)
  }

  /** How the words read without an association. Informative only: every form can be associated. */
  enum class Form {
    /** A name, a word, a statement or a request: «SMN», «Luz», «Quiero escuchar música». */
    ALIAS,
    /** «¿Cuándo va a llover?», «¿Y si escuchamos música?», «¿Qué pasa si llueve mañana?». */
    QUESTION,
    /** «Si llueve, abrí el clima»: an order that would wait for an event or check a condition. */
    CONDITION,
    /** «No abras WhatsApp». */
    PROHIBITION,
    /** «No quiero escuchar más música»: a negation that is neither an order nor a prohibition. */
    NEGATION,
    /** «Quiero escuchar música sin abrir YouTube»: an order that excludes another action. */
    RESTRICTION,
    /** «Suponete que…», or words that start with a quote. */
    HYPOTHESIS,
    /** «Prendé la luz y poné música»: several actions. */
    STEPS,
  }

  /**
   * The [Form] of [text]. A question is a question even when it holds «si» or «cuando»: those words only make a
   * [Form.CONDITION] when the policy reads an order that depends on them ([RequestSafetyPolicy.refusal]).
   */
  fun reading(text: String): Form {
    if (text.any { it == '?' || it == '¿' } || RequestSafetyPolicy.isQuestion(text) || RequestSafetyPolicy.isExplicitQuery(text))
      return Form.QUESTION
    when (RequestSafetyPolicy.refusal(text)?.reason) {
      RejectionReason.PROHIBITED, RejectionReason.CANCELLED -> return Form.PROHIBITION
      RejectionReason.BLOCKING_CONDITION -> return Form.CONDITION
      RejectionReason.UNSAFE_OR_HYPOTHETICAL -> return Form.HYPOTHESIS
      else -> Unit
    }
    if (ConversationSession.splitSteps(text).size > 1) return Form.STEPS
    if (RequestSafetyPolicy.excludedActions(text).isNotEmpty()) return Form.RESTRICTION
    if (RequestSafetyPolicy.isNegatedStatement(text)) return Form.NEGATION
    return Form.ALIAS
  }

  /**
   * What the person should know before saving «[text]» → [command]: how the words read otherwise, what the
   * association replaces in Insto's own reading, and what it does not do (wait for a condition, run several steps).
   * Never a refusal: the association is saved as chosen. Nothing here calls a model.
   */
  fun notes(text: String, command: PhoneCommand, parser: PhoneCommandParser = PhoneCommandParser(),
    now: java.util.Calendar = java.util.Calendar.getInstance()): List<String> {
    val written = text.trim()
    val action = PhoneCommandCodec.summary(command)
    val notes = mutableListOf<String>()
    when (reading(written)) {
      Form.QUESTION -> notes += "Es una pregunta: cuando la digas con estas palabras, Insto va a hacer «$action» en lugar de responderla."
      Form.CONDITION -> notes += "La frase incluye una condición. Una frase exacta hace la acción apenas la decís: Insto no " +
        "espera ese momento ni comprueba la condición."
      Form.PROHIBITION -> notes += "Sin esta asociación, Insto lee esas palabras como una prohibición y no hace nada. " +
        "Con ella, decirlas hace «$action»."
      Form.HYPOTHESIS -> notes += "Sin esta asociación, Insto lee esas palabras como una cita o una hipótesis. Con ella, " +
        "decirlas hace «$action»."
      Form.STEPS -> notes += "La frase nombra varios pasos, pero una asociación hace una sola acción: «$action». " +
        "Para varios pasos, asociala a una rutina."
      Form.RESTRICTION -> {
        val excluded = RequestSafetyPolicy.excludedActions(written)
        val route = excluded.firstNotNullOfOrNull { (parser.parse(it) as? PhoneRoute.Local)?.command }
        notes += if (route != null && sameKind(route, command))
          "Ojo: la frase pide no hacer justamente esta acción («${excluded.first()}»). Revisá la acción elegida."
        else "La frase excluye «${excluded.joinToString("», «")}»: la asociación hace solo «$action»."
      }
      Form.NEGATION, Form.ALIAS -> Unit
    }
    val local = parser.parse(written)
    when (local) {
      is PhoneRoute.Local -> notes += if (local.command == command) "Insto ya lo resolvía así; la asociación lo fija aunque " +
        "cambie la interpretación."
      else "Sin la asociación, Insto lo leía como «${PhoneCommandCodec.summary(local.command)}». La asociación tiene prioridad."
      is PhoneRoute.Clarify -> notes += "Sin la asociación, Insto pedía más datos. La asociación tiene prioridad."
      else -> Unit
    }
    // Insto's own reading already says what the words would have done; otherwise, what of them the action leaves out.
    if (local is PhoneRoute.Local || local is PhoneRoute.Clarify) return notes.distinct()
    val meaning = SemanticCommandGuard.check(written, listOf(command), now, grounded = false)
    if (meaning is SemanticCommandGuard.Verdict.Rejected && meaning.kind != RejectionReason.PROHIBITED)
      notes += "Las palabras mencionan datos que la acción elegida no usa: se hace «$action» tal como la elegiste."
    if (meaning is SemanticCommandGuard.Verdict.NeedsClarification)
      notes += "Las palabras mencionan una hora: se hace «$action» tal como la elegiste, sin tomar esa hora."
    return notes.distinct()
  }

  private fun sameKind(a: PhoneCommand, b: PhoneCommand): Boolean =
    a::class == b::class && (a !is PhoneCommand.OpenApp || b !is PhoneCommand.OpenApp ||
      PhoneCommandParser.normalize(a.name) == PhoneCommandParser.normalize(b.name))
}
