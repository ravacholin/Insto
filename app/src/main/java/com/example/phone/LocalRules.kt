package com.example.phone

/**
 * Local rules on trial (docs/LOCAL-INTENTS.md, «Reglas en prueba»): closed families of requests that the local grammar
 * does not understand yet and that still go to the model. Each rule has a stable [Rule.id] and a [State]. A [State.SHADOW]
 * rule never runs anything: the request follows its usual path to the model and the rule's proposal is only compared with
 * what the model ended up doing ([ShadowComparison]). A [State.ACTIVE] rule resolves the request on the phone like any
 * local rule. Every rule enters as SHADOW; it becomes ACTIVE only in a later change, after [ShadowStats.ready].
 *
 * A rule is a closed set of verb forms followed by a closed set of tails, anchored at both ends, over the request
 * without its courtesy («che», «porfa»), wrapper («¿podés…?», «quiero que…») and trailing courtesy. No open patterns.
 * Every proposal passes [RequestSafetyPolicy] before and [SemanticCommandGuard] after, like any other interpretation.
 */
object LocalRules {
  enum class State { SHADOW, ACTIVE }

  data class Rule(
    val id: String,
    val state: State,
    /** Verb forms after accents are removed: voseo, tuteo, infinitive and the subjunctive of «quiero que…». */
    val verbs: Set<String>,
    /** What follows the verb, word for word. */
    val tails: Set<String>,
    val command: PhoneCommand,
  )

  data class Proposal(val rule: Rule, val command: PhoneCommand)

  private fun forms(vararg words: String) = words.toSet()

  private val keepGoing = forms("segui", "sigue", "seguir", "sigas", "siga", "continua", "continuar", "continues", "continue")
  private val stopDoing = forms("deja", "dejar", "dejes", "deje", "para", "parar", "pares", "pare")
  private val pauseVerbs = forms("pausa", "pausar", "pauses", "pause", "para", "parar", "pares", "pare",
    "detene", "deten", "detener", "detengas", "detenga", "frena", "frenar", "frenes", "frene")
  private val prepareVerbs = forms("prepara", "preparar", "prepares", "prepare", "preparame", "prepararme")

  private val whatIsPlaying = listOf("lo que estoy escuchando", "lo que estaba escuchando", "lo que esta sonando",
    "lo que suena", "lo que estoy oyendo")

  /** The registry. Every rule of this change is on trial. */
  val registry: List<Rule> = listOf(
    Rule("stopwatch.keep_counting", State.SHADOW, keepGoing,
      setOf("contando el tiempo", "contando el tiempo transcurrido", "con el conteo del tiempo"),
      PhoneCommand.Stopwatch(StopwatchOp.RESUME)),
    Rule("stopwatch.stop_counting", State.SHADOW, stopDoing,
      setOf("de contar el tiempo", "de contar el tiempo transcurrido"),
      PhoneCommand.Stopwatch(StopwatchOp.PAUSE)),
    Rule("media.pause_what_plays", State.SHADOW, pauseVerbs,
      whatIsPlaying.toSet() + whatIsPlaying.map { "$it ahora" },
      PhoneCommand.Media(MediaOp.PAUSE)),
    Rule("camera.prepare_photo", State.SHADOW, prepareVerbs,
      setOf("una foto con la camara", "la camara para una foto", "la camara para sacar una foto",
        "la camara para tomar una foto", "una foto con la camara del telefono"),
      PhoneCommand.Camera(video = false)),
  )

  /** Leading fillers that [PhraseCanonicalizer] also drops; any other word before the verb leaves the rule out. */
  private val leadingFillers = listOf("a ver ", "che ", "dale ", "bueno ", "eh ")
  private val trailingFillers = listOf(" por favor", " porfa", " porfis", " plis", " ahora mismo", " ya")

  /** The words a rule compares: the request without courtesy, wrapper and fillers, accents and punctuation removed. */
  internal fun core(text: String): String {
    var request = PhoneCommandParser.normalize(text)
    var changed = true
    while (changed) {
      changed = false
      for (filler in leadingFillers) if (request.startsWith(filler)) { request = request.removePrefix(filler); changed = true }
      val head = PhoneCommandParser.requestHeadStart(request)
      if (head > 0) { request = request.substring(head).trim(); changed = true }
    }
    request = request.replace(PhoneCommandParser.courtesySuffix, "").trim()
    changed = true
    while (changed) {
      changed = false
      for (filler in trailingFillers) if (request.endsWith(filler)) { request = request.removeSuffix(filler).trim(); changed = true }
    }
    return request
  }

  /** Rules whose verb and tail match [core] exactly. */
  internal fun matching(core: String, rules: List<Rule> = registry): List<Rule> {
    val space = core.indexOf(' ')
    if (space <= 0) return emptyList()
    val verb = core.substring(0, space)
    val tail = core.substring(space + 1)
    return rules.filter { verb in it.verbs && tail in it.tails }
  }

  /**
   * What a rule would run for [request], or null: a continuation, shared text, a refused request (condition, hypothesis,
   * quote, prohibition), two rules with different actions, or a proposal the final guard would not accept.
   */
  fun propose(request: InterpretationRequest, rules: List<Rule> = registry): Proposal? {
    if (request.draft != null || request.sourceContext != null) return null
    if (RequestSafetyPolicy.refusal(request.text) != null) return null
    val found = matching(core(request.text), rules)
    val rule = found.firstOrNull() ?: return null
    // A form in two families with different actions is not deterministic.
    if (found.any { it.command != rule.command }) return null
    val proposal = InterpretationResult.Direct(rule.command)
    if (SemanticCommandGuard.review(request, proposal) != proposal) return null
    return Proposal(rule, rule.command)
  }

  /** An [State.ACTIVE] rule's result: it runs like any local rule. A SHADOW rule never returns here. */
  fun active(request: InterpretationRequest, rules: List<Rule> = registry): InterpretationResult.Direct? =
    propose(request, rules)?.takeIf { it.rule.state == State.ACTIVE }?.let { InterpretationResult.Direct(it.command) }

  fun byId(id: String): Rule? = registry.firstOrNull { it.id == id }
}

/**
 * Compares a SHADOW rule's proposal with the model's final result, over normalized commands: app aliases and packages
 * resolved away, percentages and durations (seconds) as the codec writes them.
 */
object ShadowComparison {
  enum class Verdict { MATCH, DIFFER, NO_VERDICT }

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

  /**
   * The verdict the model's interpretation already gives, or null while it depends on the execution: the model proposed
   * the same single command. Another command, a clarification, Instinct or a rejection differ; a technical failure has
   * no verdict.
   */
  fun interpretation(proposal: PhoneCommand, result: InterpretationResult): Verdict? = when (result) {
    is InterpretationResult.Direct -> if (same(proposal, result.command)) null else Verdict.DIFFER
    is InterpretationResult.Plan -> if (result.commands.size == 1 && same(proposal, result.commands[0])) null else Verdict.DIFFER
    is InterpretationResult.Clarification, is InterpretationResult.External, is InterpretationResult.Rejected,
    is InterpretationResult.Incomplete -> Verdict.DIFFER
    is InterpretationResult.Failure -> Verdict.NO_VERDICT
  }

  /** The execution of the model's command, the same as the proposal: a success matches, anything else has no verdict. */
  fun execution(proposal: PhoneCommand, command: PhoneCommand, result: PhoneActionResult): Verdict = when {
    !same(proposal, command) -> Verdict.DIFFER
    AiResolved.succeeded(command, result) -> Verdict.MATCH
    else -> Verdict.NO_VERDICT
  }
}
