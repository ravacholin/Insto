package com.example.phone

/**
 * Destinations read on the phone, without any provider (docs/ENRUTAMIENTO-SEMANTICO.md, precedence 3 and 7):
 *
 * - [explicit]: the person named the destination («Preguntale a ChatGPT qué es RAG», «Mandale al Dot: revisá los PR»,
 *   «…, mandáselo al Dot»). The body is the original text without the address. The agent's keywords of
 *   [AssistantRouting] keep working as before; this adds ChatGPT and the agent's configured name.
 * - [reply]: a bare destination said while a destination card waits («Mandáselo al Dot», «Preguntale a ChatGPT», «Es
 *   una orden del teléfono», «No, dejalo», «Mejor te explico»). A negation scopes over the destination it precedes:
 *   «No al Dot» forbids the Dot, «No, mejor al Dot» and «No a ChatGPT, al Dot» choose it ([mentions]).
 * - [recognized]: deliberately narrow, unequivocal general questions (ChatGPT) and delegated tasks (the Dot). Anything
 *   else goes to Gemini Decisions. Never applied to a request the phone recognized, with a draft or with joined actions.
 * - [futureTask]: «Avisame cuando salga…»: a condition on an external event that the task watches, never a condition
 *   delaying a phone action ([RequestSafetyPolicy.refusal] lets it through to classification).
 */
object DestinationCues {
  data class Explicit(val destination: Destination, val body: String)

  /**
   * [NOT_CHATGPT] and [NOT_DOT]: the turn only forbids that destination («No al Dot», «Nunca se lo mandes al Dot»).
   * Nothing is sent there; the request stays for another choice.
   */
  enum class Reply { CHATGPT, DOT, PHONE, CANCEL, EDIT, NOT_CHATGPT, NOT_DOT }

  /** A destination named in a turn, and whether a negation before it forbids it. */
  data class Mention(val destination: Destination, val negated: Boolean)

  private val word = Regex("[\\p{L}\\p{N}\\p{M}]+")
  private val verbs = setOf("preguntale", "pregunta", "preguntaselo", "consultale", "consulta", "pedile", "pedi",
    "pediselo", "decile", "decirle", "mandale", "manda", "mandaselo", "mandalo", "envia", "enviale", "enviaselo",
    "envialo", "pasale", "pasaselo", "pasalo", "encargale", "delegale", "delegaselo", "dale")
  private val links = setOf("a", "al", "en", "por", "con", "para", "el", "la")
  private val separators = setOf(',', ':', ';', '.', '—', '-')

  private fun fold(value: String) = PhoneCommandParser.normalize(value)

  /** The destination names as folded word lists: ChatGPT, and the agent («dot» and its configured name). */
  private fun names(agent: String): List<Pair<Destination, List<String>>> = buildList {
    add(Destination.CHATGPT to listOf("chatgpt"))
    add(Destination.CHATGPT to listOf("chat", "gpt"))
    add(Destination.CHATGPT to listOf("chat", "g", "p", "t"))
    // What the on-device and Live recognizers write for «chat gpt» said in rioplatense Spanish.
    add(Destination.CHATGPT to listOf("chat", "jpt"))
    add(Destination.CHATGPT to listOf("chat", "yipiti"))
    add(Destination.CHATGPT to listOf("chatyipiti"))
    add(Destination.CHATGPT to listOf("chat", "gepete"))
    add(Destination.DOT to listOf("dot"))
    fold(agent).split(' ').filter { it.isNotBlank() }.takeIf { it.isNotEmpty() && it != listOf("instinct") }
      ?.let { add(Destination.DOT to it) }
  }.sortedByDescending { it.second.size }

  /** Length in tokens of an address «[verb] [link…] name» starting at [from], and its destination. */
  private fun address(tokens: List<String>, from: Int, agent: String, needsVerb: Boolean): Pair<Destination, Int>? {
    var i = from
    val hasVerb = tokens.getOrNull(i) in verbs
    if (hasVerb) i++
    if (needsVerb && !hasVerb) return null
    while (tokens.getOrNull(i) in links && i - from < 4) i++
    for ((destination, name) in names(agent)) {
      if (i + name.size <= tokens.size && tokens.subList(i, i + name.size) == name) return destination to (i + name.size - from)
    }
    return null
  }

  fun explicit(text: String, agent: String = AgentIdentity.current): Explicit? {
    val found = explicitAddress(text, agent) ?: return null
    // «Mandáselo a ChatGPT, no al Dot» is an answer about destinations, not a request with a body; «No le preguntes a
    // ChatGPT…» forbids the destination it names.
    if (reply(found.body, agent) != null) return null
    if (mentions(text, agent, strict = false).orEmpty().any { it.negated && it.destination == found.destination }) return null
    return found
  }

  private fun explicitAddress(text: String, agent: String): Explicit? {
    val matches = word.findAll(text).toList()
    if (matches.size < 2) return null
    val tokens = matches.map { fold(it.value) }
    // Head: «Preguntale a ChatGPT …», «ChatGPT: …», «Al Dot: …».
    address(tokens, 0, agent, needsVerb = false)?.let { (destination, length) ->
      if (length < tokens.size) {
        val bare = tokens.getOrNull(0) !in verbs
        val after = text.substring(matches[length - 1].range.last + 1)
        // A bare name needs a separator after it: «ChatGPT, …»; «Chat de la escuela» is not an address.
        if (!bare || after.trimStart().firstOrNull() in separators) {
          val body = after.trimStart { it.isWhitespace() || it in separators }.trim()
          if (body.isNotEmpty() && word.containsMatchIn(body)) return Explicit(destination, body)
        }
      }
    }
    // Tail: «Revisá mis correos, mandáselo al Dot», «Qué es RAG, preguntale a ChatGPT».
    for (start in (tokens.size - 1) downTo 1) {
      val found = address(tokens, start, agent, needsVerb = true) ?: continue
      if (start + found.second != tokens.size) continue
      val body = text.substring(0, matches[start].range.first).trimEnd { it.isWhitespace() || it in separators }.trim()
      if (word.containsMatchIn(body)) return Explicit(found.first, body)
    }
    return null
  }

  /**
   * A whole turn that only names a destination or answers a destination card. The negation is scoped: it forbids the
   * first destination after it, and a comma, «mejor», «sino» or «pero» ends it. Without punctuation the reading stays
   * on the safe side: «no a ChatGPT» forbids ChatGPT (it never sends it there).
   */
  fun reply(text: String, agent: String = AgentIdentity.current): Reply? {
    val folded = fold(text)
    if (folded in cancelReplies || cancelReply.matches(folded) || RequestSafetyPolicy.cancelsPending(text)) return Reply.CANCEL
    if (editReply.matches(folded)) return Reply.EDIT
    if (phoneReply.matches(folded)) return Reply.PHONE
    val mentions = mentions(text, agent, strict = true)?.takeIf { it.isNotEmpty() } ?: return null
    val forbidden = mentions.filter { it.negated }.map { it.destination }.toSet()
    val chosen = mentions.filterNot { it.negated }.map { it.destination }.toSet() - forbidden
    return when {
      chosen.size == 1 -> if (chosen.single() == Destination.CHATGPT) Reply.CHATGPT else Reply.DOT
      chosen.isNotEmpty() -> null
      forbidden.size == 1 -> if (forbidden.single() == Destination.CHATGPT) Reply.NOT_CHATGPT else Reply.NOT_DOT
      // «Ni a ChatGPT ni al Dot»: nowhere.
      forbidden.size > 1 -> Reply.CANCEL
      else -> null
    }
  }

  /**
   * The destinations named in [text], in order, each with whether a negation scopes over it. [strict]: every other
   * word must belong to a destination answer (verbs, clitics, links, interjections); otherwise null, because the turn
   * says something else. Not strict: other words are skipped (to find a forbidden destination inside a request).
   */
  fun mentions(text: String, agent: String = AgentIdentity.current, strict: Boolean = false): List<Mention>? {
    val tokens = replyToken.findAll(text).map { fold(it.value).ifEmpty { it.value } }.toList()
    val destinations = names(agent)
    val result = mutableListOf<Mention>()
    var negated = false
    var i = 0
    while (i < tokens.size) {
      val token = tokens[i]
      if (token.length == 1 && token[0] in separators + setOf('!', '?', '¡', '¿')) { negated = false; i++; continue }
      if (token in negators) { negated = true; i++; continue }
      if (token in resets) { negated = false; i++; continue }
      val name = destinations.firstOrNull { (_, words) -> i + words.size <= tokens.size && tokens.subList(i, i + words.size) == words }
      if (name != null) {
        result += Mention(name.first, negated)
        negated = false
        i += name.second.size
        continue
      }
      if (strict && token !in replyWords && token !in verbs && token !in links && token !in fillers) return null
      i++
    }
    return result
  }

  /** An unequivocal ChatGPT question or Dot task recognized on the phone; null leaves it to Decisions. */
  fun recognized(text: String): Destination? {
    val folded = PhoneCommandParser.canonicalRequest(fold(text))
    if (folded.split(' ').count { it.isNotBlank() } < 2) return null
    if (personalResource.containsMatchIn(folded) && delegationVerb.containsMatchIn(folded)) return Destination.DOT
    if (errand.containsMatchIn(folded)) return Destination.DOT
    // «Mandá este correo»: content to send on the person's behalf, not content to write.
    if (sendOnBehalf.containsMatchIn(folded)) return Destination.DOT
    // «¿Cuándo vence mi próxima factura?»: a question about the person's own records outside the phone.
    if (personalQuestion.containsMatchIn(folded) && personalRecord.containsMatchIn(folded)) return Destination.DOT
    if (futureTask(text) && externalEvent.containsMatchIn(folded)) return Destination.DOT
    // The person's own agenda, messages, notifications, alarms or contacts: Decisions reads it, never a local rule.
    if (RequestSafetyPolicy.asksOwnPhoneData(text)) return null
    // The open-question filter already tells «¿cómo se prende la linterna?» from an order about the phone.
    if (OpenQuestionFilter.matches(text)) return Destination.CHATGPT
    if (OpenQuestionFilter.phoneDomain.containsMatchIn(folded)) return null
    if (generalLead.containsMatchIn(folded)) return Destination.CHATGPT
    return null
  }

  /**
   * «Avisame cuando…», «avisame si…», «si mañana llueve, avisame»: a watch over a future event, without a time or a
   * phone action in it.
   */
  fun futureTask(text: String): Boolean {
    val folded = fold(text)
    val rest = futureLead.find(folded)?.let { folded.substring(it.range.last + 1) }
      ?: trailingNotice.matchEntire(folded)?.groupValues?.get(1) ?: return false
    if (rest.isBlank() || clockCondition.containsMatchIn(rest)) return false
    return !hasAction(rest)
  }

  /**
   * «Avisame cuando pasen diez minutos», «recordame cuando sean las 5»: a notice at a time or after a while. Its
   * «cuando» is a time the phone's timer, alarm or reminder keeps, not a condition left to happen.
   */
  fun timedNotice(text: String): Boolean {
    val folded = fold(text)
    val rest = timedLead.find(folded)?.let { folded.substring(it.range.last + 1) } ?: return false
    return rest.isNotBlank() && clockCondition.containsMatchIn(rest) && !conditionWords.containsMatchIn(rest) && !hasAction(rest)
  }

  private val timedLead = Regex("^(?:avisa(?:me|nos)|recorda(?:me|nos)|despertame|alerta(?:me|nos)) (?:cuando|apenas|en cuanto|ni bien)\\b")
  private val conditionWords = Regex("\\b(?:si|salvo|excepto|a menos que|siempre que)\\b")

  /**
   * «¿Podés averiguar si tengo facturas impagas?», «a ver si me conseguís mesa», «consultá cuándo es mi turno»: that
   * «si» or «cuándo» introduces what to find out, not a condition on an action. Only without a phone action after it.
   */
  fun indirectQuestion(text: String): Boolean {
    val folded = fold(text)
    val lead = indirectLead.find(folded) ?: return false
    val rest = folded.substring(lead.range.last + 1)
    if (rest.isBlank()) return false
    return !hasAction(rest)
  }

  /**
   * Whether [folded], what follows «cuando» or «si», governs a phone action. Its first word is the subordinate's own
   * verb («si baja el dólar», «cuando abran las entradas»), never an order; a later order is («si hay wifi y prendé la
   * linterna»). The same reading as [RequestSafetyPolicy.refusal]'s.
   */
  private fun hasAction(folded: String): Boolean = RequestSafetyPolicy.subordinateOrders(folded)

  /** «No le preguntes a ChatGPT…», «nunca se lo mandes al Dot»: a forbidden delivery, which is never made. */
  fun forbidsDelivery(text: String, agent: String = AgentIdentity.current): Boolean =
    // Any clause: «Averiguá cuándo juega Boca, no se lo mandes al Dot» forbids it as much as a leading prohibition.
    (listOf(text) + RequestSafetyPolicy.clauses(text)).any { clause ->
      val folded = fold(clause)
      val lead = negatedDelivery.find(folded) ?: return@any false
      val tokens = word.findAll(folded.substring(lead.range.last + 1)).map { it.value }.toList().take(6)
      names(agent).any { (_, name) -> tokens.windowed(name.size).any { it == name } }
    }

  private val fillers = setOf("dale", "si", "ok", "okey", "listo", "eso", "esto", "che", "bueno", "porfa", "por", "favor")
  private val negators = setOf("no", "nunca", "jamas", "ni", "tampoco")
  private val resets = setOf("mejor", "sino", "pero", "entonces", "y")
  /** Words a destination answer may hold besides verbs, links and names: clitics, negated verbs, «se te ocurra». */
  private val replyWords = setOf("se", "lo", "la", "le", "les", "me", "te", "nada", "ocurra", "mandes", "envies",
    "pases", "preguntes", "consultes", "pidas", "delegues", "encargues", "digas", "mandarlo", "mandarselo", "enviarlo",
    "enviarselo", "pasarlo", "pasarselo", "preguntarle", "mandar", "enviar", "pasar", "mandaselo", "mejor", "tambien",
    "directamente", "directo", "mismo", "va", "iba", "era", "es", "para")
  private val replyToken = Regex("[\\p{L}\\p{N}\\p{M}]+|[,;:.!?¡¿—-]")
  private val cancelReplies = setOf("no", "no dejalo", "dejalo", "cancelar", "cancela", "olvidalo", "no gracias", "nada")
  private val cancelReply = Regex("^(?:no,? )?(?:deja(?:lo)?|olvida(?:lo)?|cancela(?:lo)?)(?: nomas| asi| mejor)?$")
  private val editReply = Regex("^(?:(?:no,? )?mejor )?(?:te (?:lo )?explico|lo (?:edito|corrijo|cambio)|editar|edita(?:lo)?|corregi(?:lo)?|espera,? te explico)(?: mejor)?$")
  private val phoneReply = Regex("^(?:(?:no,? )?(?:es )?(?:una )?(?:orden|accion|comando) (?:del|de mi|para el) (?:telefono|celular)|hacelo en el (?:telefono|celular)|es para (?:el telefono|insto))$")

  private val generalLead = Regex(
    "^(?:(?:me )?explica(?:me|nos)?\\b|que (?:es|son|significa|quiere decir)\\b|como funciona\\b|contame (?:sobre|de|acerca|un cuento|una historia|un chiste)\\b|" +
      "escrib(?:i|ime|ir) (?:un|una) (?:poema|cuento|historia|haiku|ensayo|cancion|soneto|resumen|texto sobre)\\b|" +
      "(?:escribime|redactame|armame) (?:un|una) (?:correo|mail|email|carta|mensaje|texto|discurso|brindis)\\b|" +
      "recomenda(?:me|nos)\\b|dame (?:ideas|consejos|un consejo)\\b|traduc(?:i|ime)\\b|resumi(?:me)? (?:la|el) (?:historia|teoria|libro)\\b)")
  private val personalResource = Regex(
    "\\b(?:mis|mi) (?:correos?|mails?|emails?|e mails?|bandeja de entrada|inbox|facturas?|cuentas? (?:de|del) |" +
      "pagos? pendientes|suscripciones?|pedidos? (?:de|en) |repositorios?|repos?|issues?|tickets?)|" +
      "\\b(?:los|las|el) (?:ultim[oa]s? )?(?:pr|prs|pull requests?|issues?|commits?) (?:de|del)\\b|\\bfacturas? impagas?\\b")
  private val delegationVerb = Regex("^(?:revisa(?:me)?|chequea(?:me)?|fijate|mira(?:me)?|averigua(?:me)?|investiga|" +
    "resumi(?:me)?|busca(?:me)?|ordena(?:me)?|contesta(?:me)?|podes (?:averiguar|revisar|fijarte|ver|chequear)|" +
    "necesito que (?:revises|averigues|te fijes|chequees))\\b")
  private val errand = Regex("^(?:busca(?:me)?|consegui(?:me)?|saca(?:me)?|reserva(?:me)?|pedi(?:me)?) (?:un |una )?" +
    "(?:turno|cita|reserva|mesa|presupuesto)\\b")
  private val sendOnBehalf = Regex("^(?:manda(?:lo)?|envia(?:lo)?|responde|contesta)(?: (?:este|ese|el|aquel))? (?:correo|mail|email|e mail)\\b")
  private val personalQuestion = Regex("^(?:cuando|cuanto|cuanta|que|cual|cuales|donde|como (?:va|viene|esta))\\b.*\\bmis?\\b")
  private val personalRecord = Regex("\\bmis? (?:(?:proxim[oa]s?|ultim[oa]s?) )?(?:facturas?|pedidos?|envios?|paquetes?|" +
    "tramites?|vuelos?|reservas?|suscripcion(?:es)?|pagos?|vencimientos?|deudas?|saldo|resumen de (?:cuenta|tarjeta)|" +
    "repositorios?|repos?|pull requests?|prs?|issues?|tickets?|correos?|mails?|expedientes?)\\b")
  private val futureLead = Regex("^(?:avisa(?:me|nos)|notifica(?:me|nos)|alerta(?:me|nos)|manda(?:me)? un aviso|" +
    "decime|segui|monitorea) (?:cuando|si|apenas|en cuanto|ni bien|el dia que)\\b")
  private val trailingNotice = Regex("^(?:si|cuando|apenas|en cuanto|ni bien) (.+?) (?:avisa(?:me|nos)|" +
    "notifica(?:me|nos)|alerta(?:me|nos)|decime)$")
  private val indirectLead = Regex("^(?:(?:che|bueno|dale) )*(?:(?:me )?(?:podes|podrias|puedes) )?" +
    "(?:averigua(?:r|me|rme)?|fija(?:te|rte)|ver|cheque(?:a|ar|ame)|revisa(?:r|me)?|consulta(?:r|me)?|a ver|" +
    "quiero saber|necesito saber) (?:si|cuando)\\b")
  private val negatedDelivery = Regex("^(?:(?:che|bueno|pero|y) )*(?:no|nunca|jamas|ni se te ocurra)" +
    "(?: (?:le|les|se|lo|la|me))* (?:preguntes|consultes|pidas|mandes|envies|pases|delegues|encargues|digas|" +
    "preguntar|consultar|pedir|mandar|enviar|pasar)\\b")
  private val externalEvent = Regex("\\b(?:salga|salgan|anuncien|anuncie|publiquen|publique|lancen|lance|abran|" +
    "haya|baje|bajen|suba|suban|cambie|responda|conteste|aparezca|este disponible|esten disponibles|llegue (?:un|una|el|la) " +
    "(?:mail|correo|mensaje|respuesta|factura|paquete))\\b")
  private val clockCondition = Regex("\\b(?:sean las|son las|las \\d|la una|en \\d+|dentro de|minutos?|horas?|" +
    "suene|termine el (?:temporizador|timer)|llegue a (?:casa|el trabajo|la oficina))\\b")
}
