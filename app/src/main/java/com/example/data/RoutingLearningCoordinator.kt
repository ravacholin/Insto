package com.example.data

import com.example.phone.AgentIdentity
import com.example.phone.ConversationSession
import com.example.phone.Destination
import com.example.phone.DestinationCues
import com.example.phone.DestinationPreferences
import com.example.phone.InterpretationRequest
import com.example.phone.LearnedCorrection
import com.example.phone.LearnedPhraseIndex
import com.example.phone.LearningTarget
import com.example.phone.LocalCounters
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.PhoneCommandParser
import com.example.phone.PhoneRoute
import com.example.phone.PhraseCanonicalizer
import com.example.phone.RequestSafetyPolicy
import com.example.phone.RouteFollowUp
import com.example.phone.SemanticCommandGuard
import kotlinx.coroutines.CancellationException

/**
 * Bidirectional learning of intents and destinations (1.85.0, docs/APRENDIZAJE.md). One small coordinator over the two
 * sources of truth that already exist: [LearnedPhraseStore] for what the phone does and [DestinationPreferences] for
 * where a request that is not a phone action goes. It keeps no store of its own.
 *
 * It only validates, previews, saves, detects and resolves contradictions, and revokes. Saving never runs, sends or
 * resends anything: learning and executing are separate operations. A save across both stores is all or nothing: if a
 * write fails, what was already written is put back and the person is told.
 */
class RoutingLearningCoordinator(
  private val phrases: LearnedPhraseStore,
  private val destinations: DestinationPreferences,
  /** Takes the request with this canonical form off «Aprendizaje» ([com.example.phone.MissedRequests]). */
  private val resolvePending: (canonical: String) -> Unit = {},
  /** «Reformulaciones» ([PhraseRewrites]), for the list of what was learned. */
  private val rewrites: Rewrites = Rewrites.NONE,
  private val parser: PhoneCommandParser = PhoneCommandParser(),
  private val clock: () -> Long = System::currentTimeMillis,
  private val agent: () -> String = { AgentIdentity.current },
) {
  interface Rewrites {
    fun read(): List<PhraseRewrites.Rule>
    fun remove(from: String): Boolean

    companion object {
      val NONE = object : Rewrites {
        override fun read(): List<PhraseRewrites.Rule> = emptyList()
        override fun remove(from: String) = false
      }
    }
  }

  /** [EXACT]: only these words. [STRUCTURE]: the compatible structure, shown and authorized before saving. */
  enum class Scope { EXACT, STRUCTURE }

  /**
   * What the person says Insto should have done with [text]. For [LearningTarget.INSTO], [command] is an action the
   * phone already knows (from the action picker or a written request, [actionText]); [generalize] lets a phrase with a
   * value work with other values.
   */
  data class Draft(
    val text: String,
    val target: LearningTarget,
    val command: PhoneCommand? = null,
    val scope: Scope = Scope.EXACT,
    val actionText: String? = null,
  )

  sealed interface Preview {
    /**
     * [rule]: what is saved, in words. [structure]: the structure it learns, when [Scope.STRUCTURE]. [replaces]: the
     * contradicting rules that are removed when it is saved. [notes]: what stays and why (a broader structure that keeps
     * working for other requests, an exact phrase that stays an exception).
     */
    data class Ready(val rule: String, val structure: String?, val replaces: List<String>, val notes: List<String>) : Preview
    data class Invalid(val message: String) : Preview
  }

  sealed interface Outcome {
    data class Saved(val message: String, val resolved: Int) : Outcome
    data class Failed(val message: String) : Outcome
  }

  /** One learned rule, as «Lo aprendido» lists it. */
  data class Rule(
    val kind: Kind,
    /** The words or the structure, as shown. */
    val text: String,
    val target: LearningTarget,
    /** The action, the destination or the replacement text. */
    val detail: String,
    /** The stored key that [revoke] removes. */
    val key: String,
    /** Saved on purpose as a correction (precedence 4), not learned while using Insto. */
    val correction: Boolean = false,
    val manual: Boolean = false,
    val date: Long = 0,
    /** The saved action of an [Kind.INTERNAL] phrase or correction, to describe it with its device's current name. */
    val command: PhoneCommand? = null,
  )

  enum class Kind(val label: String) {
    INTERNAL("Acción interna"),
    EXTERNAL("Destino externo"),
    REWRITE("Reformulación"),
    STRUCTURE("Estructura"),
  }

  suspend fun preview(draft: Draft): Preview {
    validate(draft)?.let { return Preview.Invalid(it) }
    return when (draft.target) {
      LearningTarget.INSTO -> previewInternal(draft, checkNotNull(draft.command))
      else -> previewExternal(draft, checkNotNull(draft.target.destination))
    }
  }

  /**
   * Saves [draft] after validating it again, then removes the rules it contradicts. All or nothing: on a failed write
   * every store goes back to what it was. Only after the rule is saved does the request leave «Aprendizaje».
   */
  suspend fun save(draft: Draft): Outcome {
    val preview = preview(draft)
    if (preview is Preview.Invalid) return Outcome.Failed(preview.message)
    val savedDestinations = destinations.snapshot()
    val touched = linkedMapOf<String, LearnedPhraseStore.Entry?>()
    suspend fun remember(phrase: String) { if (phrase !in touched) touched[phrase] = phrases.entry(phrase) }
    var resolved = 0
    try {
      when (draft.target) {
        LearningTarget.INSTO -> {
          val command = checkNotNull(draft.command)
          val key = checkNotNull(internalKey(draft.text))
          remember(key)
          val others = contradictingCorrections(key, command)
          others.forEach { remember(it.phrase) }
          if (!phrases.teach(key, command, target = draft.actionText, replacing = null, display = draft.text,
              generalize = draft.scope == Scope.STRUCTURE, correction = true)) error("La frase no se pudo guardar.")
          others.forEach { phrases.delete(it.phrase); resolved++ }
          destinations.exact(draft.text)?.let { destinations.forget(it.phrase, pattern = false); resolved++ }
        }
        else -> {
          val destination = checkNotNull(draft.target.destination)
          val contradicting = contradictingPhrases(draft.text)
          contradicting.forEach { remember(it.phrase) }
          if (draft.scope == Scope.STRUCTURE) {
            val frame = checkNotNull(DestinationPreferences.template(draft.text))
            if (destinations.entries().any { it.pattern && it.phrase == frame && it.destination != destination }) resolved++
            if (!destinations.rememberPattern(draft.text, destination, clock())) error("La estructura no se pudo guardar.")
          } else {
            if (destinations.exact(draft.text)?.let { it.destination != destination } == true) resolved++
            if (!destinations.remember(draft.text, destination, clock(), correction = true)) error("El pedido no se pudo guardar.")
            contradicting.forEach { phrases.delete(it.phrase); resolved++ }
          }
        }
      }
    } catch (cancelled: CancellationException) {
      rollback(savedDestinations, touched)
      throw cancelled
    } catch (_: Exception) {
      val restored = rollback(savedDestinations, touched)
      LocalCounters.add(LocalCounters.Key.LEARNING_SAVE_FAILED)
      return Outcome.Failed(if (restored) "No pude guardar la corrección. No cambió nada: lo aprendido sigue como estaba."
        else "No pude guardar la corrección y quizás no se pudo deshacer del todo. Revisá «Lo aprendido».")
    }
    LocalCounters.add(LocalCounters.Key.LEARNING_SAVED)
    if (resolved > 0) LocalCounters.add(LocalCounters.Key.LEARNING_CONFLICT, resolved.toLong())
    runCatching { resolvePending(com.example.phone.MissedRequests.canonical(draft.text)) }
    val where = describeTarget(draft)
    val structure = (preview as Preview.Ready).structure
    val message = (if (structure != null) "Aprendí la estructura «$structure»: $where." else "Aprendí «${draft.text.trim()}»: $where.") +
      (if (resolved > 0) " Reemplacé lo que la contradecía." else "") + " No se ejecutó ni se envió nada."
    return Outcome.Saved(message, resolved)
  }

  /** What was learned, by kind: phrases, destinations, structures and rewrites. */
  suspend fun rules(): List<Rule> {
    val out = mutableListOf<Rule>()
    val entries = runCatching { phrases.entries() }.getOrDefault(emptyList())
    for (entry in entries) {
      val template = runCatching { phrases.template(entry) }.getOrNull()
      out += Rule(if (template != null) Kind.STRUCTURE else Kind.INTERNAL, template ?: (entry.display ?: entry.phrase),
        LearningTarget.INSTO, PhoneCommandCodec.summary(entry.command), entry.phrase, entry.correction,
        entry.source == LearnedPhraseStore.Source.MANUAL, entry.date, entry.command)
    }
    runCatching { phrases.backupData().patterns }.getOrDefault(emptyList()).filter { it.active }.forEach { pattern ->
      out += Rule(Kind.STRUCTURE, pattern.template, LearningTarget.INSTO, pattern.action.label, "pattern:${pattern.template}",
        date = pattern.date)
    }
    destinations.entries().forEach { entry ->
      out += Rule(if (entry.pattern) Kind.STRUCTURE else Kind.EXTERNAL, entry.label, LearningTarget.of(entry.destination),
        LearningTarget.of(entry.destination).label(agent()), (if (entry.pattern) "frame:" else "exact:") + entry.phrase,
        entry.correction, manual = true, date = entry.savedAt)
    }
    runCatching { rewrites.read() }.getOrDefault(emptyList()).forEach { rule ->
      out += Rule(Kind.REWRITE, rule.from, LearningTarget.INSTO, "se toma como «${rule.to}»", "rewrite:${rule.from}",
        manual = true, date = rule.at)
    }
    return out
  }

  /** Removes one learned rule. Nothing else changes. */
  suspend fun revoke(rule: Rule): Boolean {
    val done = runCatching {
      when {
        rule.key.startsWith("pattern:") -> phrases.deletePattern(rule.key.removePrefix("pattern:"))
        rule.key.startsWith("frame:") -> destinations.forget(rule.key.removePrefix("frame:"), pattern = true)
        rule.key.startsWith("exact:") -> destinations.forget(rule.key.removePrefix("exact:"), pattern = false)
        rule.key.startsWith("rewrite:") -> check(rewrites.remove(rule.key.removePrefix("rewrite:")))
        else -> phrases.delete(rule.key)
      }
    }.isSuccess
    if (done) LocalCounters.add(LocalCounters.Key.LEARNING_REVOKED)
    return done
  }

  // ---- Validation ----

  private fun validate(draft: Draft): String? {
    val text = draft.text.trim()
    if (text.isEmpty()) return "No hay pedido para enseñar."
    val normalized = PhoneCommandParser.normalize(text)
    if (normalized in PhraseTeaching.controls || PhraseVoiceCommands.parse(text, parser) != null || RouteFollowUp.parse(text, agent()) != null)
      return "«$text» es una orden de control de Insto: no se aprende."
    RequestSafetyPolicy.refusal(text)?.let {
      return "«$text» es una prohibición, una condición, una hipótesis o una cita. Eso no se aprende: Insto lo sigue respetando así."
    }
    if (ConversationSession.splitSteps(text).size != 1) return "«$text» tiene varios pasos. Enseñá un pedido de un solo paso."
    if (DestinationCues.explicit(text, agent()) != null)
      return "«$text» ya dice a dónde va. Un destino dicho en el pedido siempre gana; no hace falta enseñarlo."
    return when (draft.target) {
      LearningTarget.INSTO -> validateInternal(draft)
      else -> validateExternal(draft)
    }
  }

  private fun validateInternal(draft: Draft): String? {
    val command = draft.command ?: return "Elegí qué tiene que hacer Insto."
    if (!LearnedPhraseStore.allowsManual(command)) return "Esa acción no se puede asociar a un pedido. Las llamadas, los " +
      "mensajes, los archivos y los cambios de calendario siempre se piden completos."
    internalKey(draft.text) ?: return "Ese pedido no se puede aprender: tiene que ser de un solo paso, sin condiciones ni citas."
    val local = parser.parse(draft.text)
    if (local is PhoneRoute.Local && local.command == command) return "Insto ya lo resuelve así: ${PhoneCommandCodec.summary(command)}."
    when (val meaning = SemanticCommandGuard.check(draft.text, listOf(command), java.util.Calendar.getInstance(), grounded = false)) {
      SemanticCommandGuard.Verdict.Accepted -> Unit
      is SemanticCommandGuard.Verdict.Rejected -> return "El pedido incluye datos que esa acción no conserva. " +
        meaning.reason.substringBefore(" No se ejecut")
      is SemanticCommandGuard.Verdict.NeedsClarification -> return "El pedido tiene una hora ambigua. Elegí una acción sin hora o una hora completa."
    }
    if (draft.scope == Scope.STRUCTURE && structureOfInternal(draft.text, command) == null)
      return "Este pedido no tiene una estructura segura para generalizar. Guardalo solo con estas palabras."
    return null
  }

  private fun validateExternal(draft: Draft): String? {
    DestinationPreferences.key(draft.text) ?: return "Ese pedido es demasiado corto o demasiado largo para recordarlo."
    if (draft.scope == Scope.STRUCTURE) {
      DestinationPreferences.template(draft.text) ?: return "Este pedido no tiene una estructura segura (por ejemplo «revisá los " +
        "PR de …»). Guardalo solo con estas palabras."
      if (parser.parse(draft.text) is PhoneRoute.Local) return "Insto lee este pedido como una orden del teléfono: una " +
        "estructura no se aplica a órdenes del teléfono. Guardalo solo con estas palabras."
    }
    return null
  }

  // ---- Preview ----

  private suspend fun previewInternal(draft: Draft, command: PhoneCommand): Preview {
    val key = checkNotNull(internalKey(draft.text))
    val replaces = mutableListOf<String>()
    val notes = mutableListOf<String>()
    phrases.entry(key)?.takeIf { it.command != command }?.let { replaces += "«${it.display ?: it.phrase}» → ${PhoneCommandCodec.summary(it.command)}" }
    contradictingCorrections(key, command).forEach { replaces += "«${it.display ?: it.phrase}» → ${PhoneCommandCodec.summary(it.command)}" }
    destinations.exact(draft.text)?.let { replaces += "«${it.label}» → ${LearningTarget.of(it.destination).label(agent())}" }
    destinations.patternsFor(draft.text).forEach {
      notes += "«${it.label}» sigue yendo a ${LearningTarget.of(it.destination).label(agent())} para otros pedidos; este queda en Insto."
    }
    val structure = if (draft.scope == Scope.STRUCTURE) structureOfInternal(draft.text, command) else null
    if (parser.parse(draft.text) is PhoneRoute.Local) notes += "Antes Insto lo leía de otra forma: esta corrección tiene prioridad."
    return Preview.Ready("«${draft.text.trim()}» → Insto: ${PhoneCommandCodec.summary(command)}", structure, replaces.distinct(), notes)
  }

  private suspend fun previewExternal(draft: Draft, destination: Destination): Preview {
    val name = LearningTarget.of(destination).label(agent())
    val replaces = mutableListOf<String>()
    val notes = mutableListOf<String>()
    if (draft.scope == Scope.STRUCTURE) {
      val frame = checkNotNull(DestinationPreferences.template(draft.text))
      destinations.entries().filter { it.pattern && it.phrase == frame && it.destination != destination }
        .forEach { replaces += "«${it.label}» → ${LearningTarget.of(it.destination).label(agent())}" }
      contradictingPhrases(draft.text).forEach {
        notes += "«${it.display ?: it.phrase}» sigue siendo una acción de Insto: una frase exacta gana sobre la estructura."
      }
      destinations.entries().filter { !it.pattern && it.destination != destination && DestinationPreferences.matchesFrame(it.phrase, frame) }
        .forEach { notes += "«${it.label}» sigue yendo a ${LearningTarget.of(it.destination).label(agent())}: es una frase exacta." }
      notes += "Se aplica a pedidos que empiezan igual y siguen con 1 a ${DestinationPreferences.MAX_SLOT_WORDS} palabras. " +
        "Nunca a una orden del teléfono ni a un pedido con otro destino dicho."
      return Preview.Ready("«$frame …» → $name", "$frame …", replaces, notes)
    }
    destinations.exact(draft.text)?.takeIf { it.destination != destination }
      ?.let { replaces += "«${it.label}» → ${LearningTarget.of(it.destination).label(agent())}" }
    contradictingPhrases(draft.text).forEach { replaces += "«${it.display ?: it.phrase}» → Insto: ${PhoneCommandCodec.summary(it.command)}" }
    destinations.patternsFor(draft.text).filter { it.destination != destination }.forEach {
      notes += "«${it.label}» sigue yendo a ${LearningTarget.of(it.destination).label(agent())} para otros pedidos."
    }
    if (parser.parse(draft.text) is PhoneRoute.Local) notes += "Insto lo leía como una orden del teléfono: esta corrección tiene prioridad."
    return Preview.Ready("«${draft.text.trim()}» → $name", null, replaces.distinct(), notes)
  }

  private fun describeTarget(draft: Draft): String = when (draft.target) {
    LearningTarget.INSTO -> "Insto lo resuelve (${draft.command?.let(PhoneCommandCodec::summary)})"
    else -> "va a ${draft.target.label(agent())}"
  }

  // ---- Contradictions ----

  /** Phrases (any source) for the same words or canonical form as [text]: they contradict an external destination. */
  private suspend fun contradictingPhrases(text: String): List<LearnedPhraseStore.Entry> {
    val key = internalKey(text) ?: PhoneCommandParser.normalize(text)
    val canonical = PhraseCanonicalizer.canonical(key)
    return phrases.entries().filter { it.phrase == key || PhraseCanonicalizer.canonical(it.phrase) == canonical }
  }

  /** Other corrections with the same canonical form and another action: two would make the lookup ambiguous. */
  private suspend fun contradictingCorrections(key: String, command: PhoneCommand): List<LearnedPhraseStore.Entry> {
    val canonical = PhraseCanonicalizer.canonical(key)
    return phrases.entries().filter {
      it.phrase != key && it.correction && it.command != command && PhraseCanonicalizer.canonical(it.phrase) == canonical
    }
  }

  private suspend fun rollback(destinationsBefore: String?, touched: Map<String, LearnedPhraseStore.Entry?>): Boolean =
    runCatching {
      destinations.restore(destinationsBefore)
      touched.forEach { (phrase, entry) -> phrases.restore(phrase, entry) }
    }.isSuccess

  private fun internalKey(text: String): String? = LearnedPhraseStore.correctionKey(InterpretationRequest(text))

  /** «bajá la música al {número}» for a phrase whose value can change; null when there is no safe structure. */
  private fun structureOfInternal(text: String, command: PhoneCommand): String? {
    val key = internalKey(text) ?: return null
    if (LearnedPhraseStore.key(InterpretationRequest(text)) != key) return null
    return LearnedPhraseIndex.templateOf(LearnedPhraseIndex.Item(key, command, true))?.let { LearnedPhraseIndex.describe(it, text) }
  }

  companion object {
    /**
     * The correction for [request], read by the router (precedence 4): a phone action or an external destination the
     * person saved for exactly this request. Both at once (a restored backup) is ambiguous: normal routing goes on.
     */
    suspend fun correctionFor(request: InterpretationRequest, phrases: LearnedPhraseStore,
      destinations: DestinationPreferences): LearnedCorrection? {
      val internal = phrases.lookupCorrection(request)
      val external = runCatching { destinations.correction(request.text) }.getOrNull()
      return when {
        internal != null && external != null -> null
        internal != null -> LearnedCorrection.Internal(internal)
        external != null -> LearnedCorrection.External(external)
        else -> null
      }
    }
  }
}
