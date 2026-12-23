package com.example.phone

/** Conservative checks on command syntax outside quoted payloads, independent of model output. */
object RequestSafetyPolicy {
  private val quotes = Regex("\"[^\"]*\"|“[^”]*”|«[^»]*»")
  private val separators = Regex("\\s+(?:y(?: despues| luego)?|despues|luego)\\s+|[,;\\n]\\s*|\\.\\s+")
  private val parameterizedHead = Regex(
    "^(?:(?:un |una |el |la )?(?:timer|temporizador|cuenta regresiva|cuenta atras|alarma|despertador|brillo)|" +
      "mi (?:casa|trabajo) es|modo (?:de )?(?:silencio|silenciar|silencioso|vibrar|vibracion|vibrador|no molestar))\\b"
  )
  private val stopTarget = Regex("^para (?:el |la )?(?:musica|audio|reproduccion|temporizador|timer|cronometro|(?:en )?(?:spotify|youtube))\\b")
  private val restoreClause = Regex("restaura(?:lo)?[.!?]*")
  private val durationUnits = Regex("\\b(?:segundos?|minutos?|horas?)\\b")
  private val fixedModifiers = Regex("\\b(?:durante|dentro de|a partir de|hasta|por ciento|por (?:un|una|[0-9]+))\\b|%")
  private val duration = Regex("\\b(?:por|en) [a-z0-9 ]{1,40} (?:segundos?|minutos?|horas?)\\b")
  private val scheduledTime = Regex("\\ba las? ([a-z0-9]+)")

  private val explicitQuery = Regex("^(?:instinct\\b|(?:me )?explica(?:me)?\\b|contame\\b|que es\\b|como funciona\\b)")
  private val questionHead = Regex("^(?:que|como|donde|quien(?:es)?|cual(?:es)?|cuant[oa]s?|por que|para que)\\b")
  private val interrogativeWhen = Regex("\\bcuándo\\b", RegexOption.IGNORE_CASE)
  private val accentedWhen = Regex("^cuándo\\b", RegexOption.IGNORE_CASE)
  private val whenQuestion = Regex("^cuando (?:es|son|sera|seran|fue|fueron|juega|juegan|empieza|empiezan|comienza|comienzan|termina|terminan|hay|puedo|podemos|se juega|va a ser)\\b")
  private val hypotheticalHead = Regex("^(?:supone(?:te)?|supongamos|imagina(?:te)?|imaginemos|dijo|dice|escribio|cito)\\b")
  private val conditionClause = Regex("\\b(?:cuando|hasta que|a menos que|siempre que|en caso de que|con tal de que|salvo que|salvo si|excepto que|excepto si|a no ser que|sin que)\\b|(?:^|\\s)si\\s+(?!confirmo\\b)")
  private val routeRestriction = Regex("\\b(?:sin peajes|evitando peajes|sin autopistas|evitando autopistas|pasando por|con una parada)\\b")

  internal fun isDoNotDisturbRequest(syntax: String): Boolean =
    syntax == "no molestar" || syntax.startsWith("no molestar durante ") ||
      syntax.startsWith("no molestar por ") || syntax == "no molestar hasta" || syntax.startsWith("no molestar hasta ")

  internal fun withoutQuotedText(text: String): String = text.replace(quotes, " ")

  /** Whether [order], a part already known to belong to a phone order, holds a condition word outside quotes. */
  internal fun hasCondition(order: String): Boolean =
    conditionClause.containsMatchIn(PhoneCommandParser.normalize(withoutQuotedText(order)))

  /** Literal payloads written between quotes, without the quotes. */
  internal fun quotedTexts(text: String): List<String> = quotes.findAll(text).map { it.value.substring(1, it.value.length - 1) }.toList()

  internal fun hasJoinedActions(folded: String): Boolean {
    val syntax = withoutQuotedText(folded)
    return separators.findAll(syntax).any { separator ->
      val first = syntax.substring(0, separator.range.first)
      val next = syntax.substring(separator.range.last + 1)
      val restoresTimedMode = separator.value.trim().startsWith("y") && restoreClause.matches(next) &&
        durationUnits.containsMatchIn(first)
      !restoresTimedMode && startsAction(first) && (startsAction(next) || restoreClause.matches(next))
    }
  }

  internal fun startsAction(text: String): Boolean {
    val syntax = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text))
    if (LocalIntentRegistry.default.matchPhrase(syntax) != null) return true
    val head = PhoneCommandParser.leadingWord.find(syntax)?.groupValues?.get(1)
    return when (head) {
      "para" -> stopTarget.containsMatchIn(syntax)
      else -> head?.let(PhoneCommandParser::canonicalVerb) != null || parameterizedHead.containsMatchIn(syntax)
    }
  }

  fun isExplicitQuery(text: String): Boolean = explicitQuery.containsMatchIn(PhoneCommandParser.normalize(text))

  private const val OWN_DATA = "(?:agenda|calendario|eventos?|recordatorios?|mensajes?|mensajitos?|whatsapps?|sms|chats?|" +
    "notificacion(?:es)?|avisos?|alarmas?|despertador(?:es)?|timers?|temporizador(?:es)?|contactos?|llamadas?)"
  private const val MINE = "(?:mis?|nuestr[oa]s?|est[aeo]s?|es[aeo]s?|tengo|tenemos|tuve|recibi|recibimos|perdi)"
  private val ownDataNoun = Regex("\\b$OWN_DATA\\b")
  private val mine = Regex("\\b$MINE\\b")
  private val inMyAgenda = Regex("\\ben (?:la|el) (?:agenda|calendario)(?=$| (?:de |para )?(?:hoy|manana|esta|este|la semana|el (?:lunes|martes|miercoles|jueves|viernes|sabado|domingo))\\b)")
  /** What someone or something sent to this phone: «lo último que me escribió Ana», «el mensaje que me llegó». */
  private val receivedHere = Regex("\\bme (?:llego|llegaron|escribio|escribieron|mando|mandaron|envio|enviaron|llamo|llamaron|contesto|contestaron|respondio|respondieron)\\b")
  private val nextOfMine = Regex("\\blo (?:proximo|siguiente|que sigue) que tengo\\b|\\blo que tengo (?:hoy|manana|pasado manana|esta semana)\\b")
  private val tellOwn = Regex("^contame (?:que |cuales |cuantas |cuantos )?(?:son |hay )?(?:las |los |la |el )?$OWN_DATA(?: (?:hay|nuev[oa]s?|pendientes?|de hoy|de manana|sin leer))*$")

  /**
   * 1.90.0: whether [text] asks about what this phone holds of the person: their agenda, messages, notifications, alarms
   * or contacts. Such a question is never handed to ChatGPT by a local rule («qué es» is not enough); Decisions reads
   * it. Naming the thing in general («qué es una alarma», «qué es la agenda 2030») is not asking for one's own.
   */
  fun asksOwnPhoneData(text: String): Boolean {
    val s = PhoneCommandParser.normalize(withoutQuotedText(text))
    return ownDataNoun.containsMatchIn(s) && mine.containsMatchIn(s) || inMyAgenda.containsMatchIn(s) ||
      receivedHere.containsMatchIn(s) || nextOfMine.containsMatchIn(s) || tellOwn.matches(s)
  }

  // A question may contain «cuando» or «si». It still goes through intent selection:
  // for example «cuánta batería queda» has a native answer.
  fun isQuestion(text: String): Boolean {
    val normalized = PhoneCommandParser.normalize(text)
    if (questionHead.containsMatchIn(normalized)) return true
    if (!normalized.startsWith("cuando ")) return false
    // Preserve the written interrogative before normalization removes its accent/punctuation.
    if (text.trimStart().startsWith("¿") || accentedWhen.containsMatchIn(text.trimStart())) return true
    // Without an interrogative marker, a second clause can be a conditional action:
    // «Cuando termina el partido, apagá la música». Keep it subject to the command guard.
    if (text.contains(',')) return false
    return whenQuestion.containsMatchIn(normalized)
  }
  private val generalRequest = Regex(
    "^(?:hola(?:[, ]+buen(?:os dias|as tardes|as noches| dia))?|buen(?:os dias|as tardes|as noches| dia)|" +
      "ayudame (?:con esto|a (?:estudiar|aprender)(?: .*)?)|necesito ayuda con esto)[.!?]*$"
  )
  fun isGeneralRequest(text: String): Boolean =
    isExplicitQuery(text) || isQuestion(text) || generalRequest.matches(PhoneCommandParser.normalize(text))

  private val indirectPhoneRequest = Regex(
    "^(?:(?:avisame|recordame) (?:en|dentro de|a las|manana)|ilumina)\\b"
  )
  fun isIndirectPhoneRequest(text: String): Boolean =
    indirectPhoneRequest.containsMatchIn(PhoneCommandParser.normalize(text))

  fun fixedActionHasExtraParameters(text: String): Boolean {
    val s = PhoneCommandParser.normalize(withoutQuotedText(text))
    return ConversationSession.splitSteps(text).size > 1 ||
      fixedModifiers.containsMatchIn(s) || duration.containsMatchIn(s) ||
      scheduledTime.findAll(s).any { PhoneCommandParser.number(it.groupValues[1]) != null }
  }
  /**
   * «No, prendé la linterna»: a standalone «no», delimited by punctuation, answering what came before, followed
   * by a complete affirmative order. [order] is that order, without the «no» or a correction marker such as
   * «mejor». [anaphoric] orders («ponelo al 30») name no target and need an unambiguous context.
   */
  data class Rectification(val order: String, val anaphoric: Boolean)

  private val rectificationLead = Regex(
    "^\\s*(?:(?:che|bueno|dale|ah|uy|eh|perd[oó]n)[\\s,]+)*no\\s*(?:[,.;:!¡…]+|\\s+[-—–]+)\\s*", RegexOption.IGNORE_CASE)
  private val correctionMarker = Regex("^(?:mejor|en realidad|quise decir|digo|perd[oó]n)\\b[\\s,]*", RegexOption.IGNORE_CASE)
  private val anaphoricOrder = Regex("^(?:pone(?:lo|la)|ponlo|ponla|deja(?:lo|la)|subi(?:lo|la)|baja(?:lo|la)) (?:al?|en) ")

  /**
   * Requires syntactic evidence: the marker is followed by punctuation and the next clause starts with an
   * affirmative command verb (never «prendas», «apagues»: those continue a prohibition) and passes [rejection]
   * itself. «No prendas…», «No quiero que…», «No, no prendas…» and «No molestes» are not rectifications.
   */
  fun rectification(text: String): Rectification? {
    if (text.trimStart().firstOrNull() in listOf('"', '“', '«')) return null
    val lead = rectificationLead.find(text) ?: return null
    val rest = text.substring(lead.range.last + 1).trim().replaceFirst(correctionMarker, "").trim()
    if (rest.isEmpty() || isQuestion(rest) || '?' in rest || rejection(rest) != null) return null
    val normalized = PhoneCommandParser.normalize(rest)
    val body = normalized.substring(PhoneCommandParser.requestHeadStart(normalized))
    if (anaphoricOrder.containsMatchIn(body)) return Rectification(rest, anaphoric = true)
    val head = PhoneCommandParser.leadingWord.find(body)?.groupValues?.get(1) ?: return null
    if (PhoneCommandParser.canonicalVerb(head) == null || head.endsWith("s")) return null
    return Rectification(rest, anaphoric = false)
  }

  private val cancelPending = Regex(
    "^(?:mejor no|no gracias|no hagas nada|no (?:cancela(?:lo)?|deja(?:lo)?|olvida(?:lo)?)|" +
      "no (?:lo |la |los |las )?(?:hagas|envies|mandes|ejecutes|confirmes|sigas|continues)(?: (?:eso|nada|(?:ese|el|este) mensaje))?)$")

  /** «No lo hagas», «No envíes ese mensaje», «Mejor no»: a prohibition aimed at what is pending, never an order. */
  fun cancelsPending(text: String): Boolean = cancelPending.matches(PhoneCommandParser.normalize(text))

  private val anaphoricLevel = Regex("^(?:pone(?:lo|la)|ponlo|ponla|deja(?:lo|la)|subi(?:lo|la)|baja(?:lo|la)) (?:al?|en) ([a-z0-9]+(?: y [a-z]+)?)(?: ?%| por ciento)?$")

  /**
   * Rewrites «ponelo al 30» as an explicit order when [context] has exactly one adjustable level: the volume or the
   * brightness of a pending command. Returns null when there is none, several, or the value is not a percentage.
   */
  fun resolveAnaphora(order: String, context: List<PhoneCommand>): String? {
    val match = anaphoricLevel.matchEntire(PhoneCommandParser.normalize(order)) ?: return null
    val value = PhoneCommandParser.number(match.groupValues[1])?.takeIf { it in 0..100 } ?: return null
    val levels = context.mapNotNull { command ->
      when {
        command is PhoneCommand.Volume -> "volume"
        command is PhoneCommand.TemporaryMode && command.kind == ModeKind.MEDIA_VOLUME && command.deadlineMillis == null -> "temporary:${command.seconds}"
        command is PhoneCommand.Platform && command.action == PlatformAction.BRIGHTNESS -> "brightness"
        else -> null
      }
    }.distinct()
    val level = levels.singleOrNull() ?: return null
    return when {
      level == "volume" -> "poné el volumen al $value %"
      level == "brightness" -> "poné el brillo al $value %"
      else -> "poné el volumen al $value % durante ${level.substringAfter(':')} segundos"
    }
  }

  /**
   * A refusal of the request as written, with its typed reason. The message is what the user sees. [nature] says what
   * the phone's own reading found (docs/INTERPRETACION-HIBRIDA.md, «Rechazos»): only a [RefusalNature.reviewable] one
   * is a reading of the wording that a semantic interpretation may still revise ([SemanticRefusalReview]).
   */
  data class Refusal(val message: String, val reason: RejectionReason, val nature: RefusalNature = RefusalNature.OTHER) {
    fun asResult(): InterpretationResult.Rejected = InterpretationResult.Rejected(message, reason)
    val reviewable: Boolean get() = nature.reviewable
  }

  internal fun withoutArrivalWhen(canonical: String, text: String): String =
    RouteParser.withoutWhen(canonical, ArrivalMessageParser.withoutWhen(canonical, text))

  fun rejection(text: String): String? = refusal(text)?.message

  fun refusal(text: String): Refusal? = refusalOf(CourtesyFormulas.strip(text) ?: text)

  private fun refusalOf(text: String): Refusal? {
    // A forbidden delivery holds even when what follows is a question: «no le preguntes a ChatGPT qué es RAG».
    if (DestinationCues.forbidsDelivery(text)) return Refusal(PROHIBITED, RejectionReason.PROHIBITED, RefusalNature.DELIVERY_PROHIBITION)
    if (isExplicitQuery(text) || isQuestion(text)) return null
    // «Decime si va a llover» is an indirect question, not a condition on an action.
    if (WeatherIntentParser.isQuery(text)) return null
    // «Avisame cuando salga una versión nueva» (1.83.0): the condition is the event a delegated task watches, not a
    // condition on a phone action. Prohibitions still apply; the classification decides the destination.
    if (DestinationCues.futureTask(text) || DestinationCues.indirectQuestion(text)) return commandProhibition(text)
    val s = PhoneCommandParser.normalize(withoutQuotedText(text))
    // A quotation or a hypothesis only matters when it holds a phone order («suponete que apagás el wifi», «"apagá la
    // luz", dijo»): that order must never run as if it had been asked. Without one it is content for a question
    // («imaginate un mundo sin internet», «"Cuando llegue el invierno" de quién es»), and the classification decides.
    if ((text.trimStart().firstOrNull() in listOf('"', '“', '«') ||
        // Rioplatense forms too: «suponete que…», «imaginate…», «supongamos…».
        hypotheticalHead.containsMatchIn(s)) && mentionsPhoneOrder(text))
      return Refusal("El pedido parece una cita o una hipótesis. Indicá qué querés hacer ahora.", RejectionReason.UNSAFE_OR_HYPOTHETICAL,
        RefusalNature.HYPOTHESIS_OR_QUOTE)
    commandProhibition(text)?.let { return it }
    // «Avisale a Laura cuándo llego» (1.46.0) asks for the time of arrival: that «cuando» is not a condition.
    // «No molestar hasta que llegue a casa» (1.48.0): only that exact form, with a known condition, is not refused.
    // A written «cuándo», with its accent, asks a question («consultar cuándo es mi turno»): it is never the
    // conjunction of a condition. Any other condition word still blocks.
    // Generated content («escribí un cuento que empiece con cuando llegó») and a request relayed to someone («decile a
    // Ana que me avise cuando llegue») carry their own «cuando»: it belongs to the text, not to the order.
    // A condition word is grammar, not intent: it only holds something back when it governs a phone order
    // ([holdsPhoneOrder]). «Cuando abre el museo», «cuando vence mi próxima factura», «si llueve, ¿conviene salir en
    // bici?» or «cuando llegue a casa revisá mis correos» order nothing on the phone: the classification decides where
    // they go. «Apagá el wifi cuando llegue a casa» would run a phone action now that was asked for later: it is held
    // here, before any provider. Whatever reading proposes a phone action later is held by [executionCondition].
    conditionedSyntax(text)?.let { (conditionText, conditioned) ->
      // «Cuándo llego a casa si llueve»: the arrival question taken out of [conditioned] is itself the phone order.
      if (conditioned != conditionText || holdsPhoneOrder(conditioned)) return conditionRefusal
    }
    if (routeRestriction.containsMatchIn(s))
      return Refusal("Esa restricción de ruta no está disponible. No se omitió ni se ejecutó el pedido.", RejectionReason.UNAVAILABLE,
        RefusalNature.UNSUPPORTED_RESTRICTION)
    return null
  }

  /**
   * The syntax of [text] (outside quotes and payloads, interrogative «cuándo» removed) and the same without an arrival
   * question, when it holds a condition word that no accepted form explains («no molestar hasta que llegue a casa»).
   */
  private fun conditionedSyntax(text: String): Pair<String, String>? {
    val syntax = withoutQuotedText(withoutDictated(text).replace(interrogativeWhen, " "))
    val conditionText = withoutPayload(withoutMessageText(text, PhoneCommandParser.normalize(syntax)))
    val conditioned = withoutArrivalWhen(PhoneCommandParser.canonicalRequest(conditionText), conditionText)
    if (!conditionClause.containsMatchIn(conditioned)) return null
    if (UntilParser.accepts(PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(withoutQuotedText(text))))) return null
    return conditionText to conditioned
  }

  /**
   * Execution conditions, apart from interpretation (docs/ENRUTAMIENTO-SEMANTICO.md, «Intención y lenguaje»): whether
   * what [text] asks depends on something that has not happened yet («si fuera de noche, prendería la linterna»,
   * «seguí contando el tiempo si no llegué»). It never decides the destination: a question or a task for ChatGPT or
   * the agent may still go. It only keeps a phone action from running now: [GeminiCoordinator] applies it to any local
   * action a reading proposes (the grammar, a rule, a learned phrase or a model), and the request is held with this
   * refusal. Questions, indirect questions and watches over an external event hold no phone action by themselves.
   */
  fun executionCondition(text: String): Refusal? = executionConditionOf(CourtesyFormulas.strip(text) ?: text)

  private fun executionConditionOf(text: String): Refusal? {
    if (isExplicitQuery(text) || isQuestion(text) || WeatherIntentParser.isQuery(text) ||
      DestinationCues.futureTask(text) || DestinationCues.indirectQuestion(text) || DestinationCues.timedNotice(text)) return null
    return conditionedSyntax(text)?.let { conditionRefusal }
  }

  /** What the person reads: the concrete limitation, and that nothing ran. */
  private val conditionRefusal = Refusal("Todavía no puedo esperar a que se cumpla una condición para hacer una acción del teléfono. No se ejecutó nada; pedímela cuando quieras que la haga.",
    RejectionReason.BLOCKING_CONDITION, RefusalNature.CONDITION)

  /**
   * The order a conditioned request would give without its condition clause, in the person's own words: «si podés,
   * prendé la linterna» → «prendé la linterna», «prendé la linterna si podés» → «prendé la linterna». Structure only: it
   * never says whether the condition is real (a semantic reading decides that, [SemanticRefusalReview]), and null when
   * the clauses cannot be told apart or more than one order would remain. The caller parses what it returns again.
   */
  fun orderWithoutCondition(text: String): String? {
    if (conditionedSyntax(text) == null) return null
    val raw = text.trim().split(Regex("\\s+")).filter(String::isNotBlank)
    // One normalized form per written word, so a cut found in the syntax maps back to the words as written.
    val folded = raw.map { PhoneCommandParser.normalize(it) }
    val index = folded.indices.filter { folded[it].isNotBlank() }
    val words = index.map { folded[it] }
    fun written(from: Int, until: Int): String? =
      raw.subList(index[from], if (until >= index.size) raw.size else index[until]).joinToString(" ")
        .trim().trim(',', ';', '.', ' ').trim().takeIf(String::isNotBlank)
    val leads = subordinateLeadWords.flatMap { lead ->
      words.indices.filter { i -> i + lead.size <= words.size && words.subList(i, i + lead.size) == lead }.map { it to lead.size }
    }.sortedBy { it.first }
    val (at, size) = leads.singleOrNull() ?: return null
    val before = words.subList(0, at)
    // «Prendé la linterna si podés»: the order comes first and the condition closes it.
    if (before.isNotEmpty() && ordersFrom(before, 0)) return written(0, at)?.takeIf { at > 0 }
    // «(Che,) si podés(,) prendé la linterna»: the condition's own verb, then the order it governs.
    val after = words.subList(at + size, words.size)
    val start = (ownVerb(after) + 1 until after.size).firstOrNull { i ->
      (i == 0 || after[i - 1] !in nounContext) && startsOrder(after.drop(i).joinToString(" ")) && isPhoneOrder(after.drop(i).joinToString(" "))
    } ?: return null
    if (before.any { it !in courtesyFillers }) return null
    return written(at + size + start, words.size)
  }

  private val subordinateLeadWords = listOf("cuando", "si", "hasta que", "a menos que", "siempre que", "en caso de que",
    "con tal de que", "salvo que", "salvo si", "excepto que", "excepto si", "a no ser que", "sin que", "apenas",
    "en cuanto", "ni bien").map { it.split(' ') }
  private val courtesyFillers = setOf("che", "dale", "bueno", "por", "favor", "eh", "y", "ah", "ok", "okey", "insto")

  // Intent versus language. Which words a request uses (a «cuando», a «si», a quote, a hypothesis) never decides by
  // itself: what is checked is whether a phone order is governed by them. A subordinate clause's own verb is part of
  // the condition («cuando abre el museo», «si baja el dólar»), never an order.
  private val subordinateLead = Regex("(?:^|\\s)(?:cuando|si|hasta que|a menos que|siempre que|en caso de que|" +
    "con tal de que|salvo que|salvo si|excepto que|excepto si|a no ser que|sin que|apenas|en cuanto|ni bien)\\s+")

  /**
   * Whether [syntax] (normalized, outside quotes and payloads) orders a phone action besides its conditions: a clause
   * that starts with an order, the part before a subordinate conjunction, or an order that follows a subordinate
   * clause's own verb («cuando llegue a casa apagá el wifi»). An order the phone reads as a task for ChatGPT or the
   * agent («revisá mis correos») is not a phone order.
   */
  internal fun holdsPhoneOrder(syntax: String): Boolean = clauses(syntax).any { clause ->
    val lead = subordinateLead.find(clause)
    if (lead == null) return@any ordersFrom(words(clause), 0)
    ordersFrom(words(clause.substring(0, lead.range.first)), 0) || subordinateOrders(clause.substring(lead.range.last + 1))
  }

  /**
   * [rest] is what follows a subordinate conjunction («llegue a casa apagá el wifi»): its first word is the
   * subordinate's own verb; any later word that starts a phone order («apagá el wifi») is an order it governs. A later
   * conjunction starts another subordinate, read the same way.
   */
  internal fun subordinateOrders(rest: String): Boolean {
    val parts = clauses(rest)
    val first = parts.firstOrNull() ?: return false
    if (parts.drop(1).any(::holdsPhoneOrder)) return true
    val nested = subordinateLead.find(first)
    val own = words(if (nested == null) first else first.substring(0, nested.range.first))
    return ordersFrom(own, ownVerb(own) + 1) || nested != null && subordinateOrders(first.substring(nested.range.last + 1))
  }

  // Before the subordinate's own verb: a time («si mañana hace frío») or a subject with its article («si el dólar baja»).
  private val leadingAdverbs = setOf("manana", "hoy", "ahora", "ya", "despues", "luego", "pronto", "temprano", "tarde",
    "nunca", "otra", "vez", "esta", "noche", "todavia", "de", "nuevo", "no")
  private val articles = setOf("el", "la", "los", "las", "mi", "mis", "tu", "tus", "su", "sus", "un", "una", "este", "esta", "ese", "esa")

  /** The index of the subordinate's own verb in [own], the words after its conjunction. */
  private fun ownVerb(own: List<String>): Int {
    var index = 0
    while (index < own.size - 1 && own[index] in leadingAdverbs) index++
    if (index < own.size - 2 && own[index] in articles) index += 2
    return index
  }

  private fun words(text: String) = PhoneCommandParser.normalize(text).split(' ').filter(String::isNotBlank)

  // After an article, a possessive, a preposition or «que» a verb form is a noun or belongs to another clause: «una
  // muestra», «la lista», «el programa», «qué hacer».
  private val nounContext = setOf("un", "una", "unos", "unas", "el", "la", "los", "las", "lo", "mi", "mis", "tu", "tus",
    "su", "sus", "de", "del", "al", "a", "en", "con", "por", "para", "sin", "sobre", "este", "esta", "ese", "esa", "esos",
    "esas", "nuevo", "nueva", "nuevos", "nuevas", "otro", "otra", "que", "cual", "proximo", "proxima", "ultimo", "ultima",
    "primer", "primera", "muy", "mas", "se")

  /** Whether an order of the phone starts at a word of [words] from index [from] on. */
  private fun ordersFrom(words: List<String>, from: Int): Boolean = (from until words.size).any { i ->
    if (i > 0 && words[i - 1] in nounContext) return@any false
    val rest = words.drop(i).joinToString(" ")
    (startsOrder(rest) || messageOrder.containsMatchIn(rest) || words.size - i >= 2 && startsAction(rest)) && isPhoneOrder(rest)
  }

  // A message for someone, a note or a reminder, made on the phone: «escribí un mail a Juan», «mandale un audio a
  // Ana», «anotá comprar pan», «recordame llamar a mamá».
  private val messageOrder = Regex("^(?:escrib(?:i|ile)|manda(?:le)?|envia(?:le)?|decile|avisale|contestale|respondele|" +
    "responde|anota(?:me)?|apunta(?:me)?|recordame|agendame)\\b")

  /** Whether [text] starts with a command verb or a message's, never with a bare noun («un timer», «la linterna»). */
  internal fun startsWithOrderVerb(text: String): Boolean {
    val syntax = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text))
    val head = PhoneCommandParser.leadingWord.find(syntax)?.groupValues?.get(1) ?: return false
    return PhoneCommandParser.canonicalVerb(head) != null || head == "para" && stopTarget.containsMatchIn(syntax) || messageOrder.containsMatchIn(syntax)
  }

  internal fun isPhoneOrder(text: String): Boolean {
    val folded = PhoneCommandParser.normalize(text)
    val head = PhoneCommandParser.leadingWord.find(PhoneCommandParser.canonicalRequest(folded))?.groupValues?.get(1)
    return folded.isNotBlank() && head !in askingVerbs && (startsAction(folded) || messageOrder.containsMatchIn(folded)) &&
      DestinationCues.recognized(folded) == null
  }

  // «Decime», «mostrame», «buscá»: they ask for an answer, which a condition cannot leave half done.
  private val askingVerbs = setOf("decime", "mostra", "ver", "consulta", "lee", "busca", "encontra", "lista")

  /**
   * Whether a quotation or hypothesis mentions a phone order anywhere, quoted text included: «"apagá la luz"»,
   * «suponete que apagás el wifi» (the indicative «apagás» names the order the hypothesis is about).
   */
  /**
   * An order headed by a command verb (never a bare noun the phrase registry knows, such as «luz»), also in the
   * conditional mood of a hypothesis about it («prendería la linterna», «pararías la música»).
   */
  private fun startsOrder(text: String): Boolean {
    val syntax = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(text))
    val head = PhoneCommandParser.leadingWord.find(syntax)?.groupValues?.get(1)
    return when (head) {
      "para" -> stopTarget.containsMatchIn(syntax)
      else -> head?.let(PhoneCommandParser::canonicalVerb) != null || parameterizedHead.containsMatchIn(syntax) ||
        head != null && conditionalMood.find(head)?.let { PhoneCommandParser.canonicalVerb(it.groupValues[1]) } != null
    }
  }

  private val conditionalMood = Regex("^([a-z]{3,}r)(?:ia|ias|iamos|ian)$")

  // First-person forms too common outside an order: «paso a buscarte», «tomo un café», «termino el trabajo».
  private val everydayVerbs = setOf("pasa", "para", "toma", "deja", "lista", "ver", "volve", "hace", "lee", "termina", "lleva")

  internal fun mentionsPhoneOrder(text: String): Boolean {
    if (quotedTexts(text).any { startsAction(PhoneCommandParser.normalize(it)) }) return true
    val words = PhoneCommandParser.normalize(text).split(' ').filter(String::isNotBlank)
    return words.indices.any { i ->
      val word = words[i]
      // «apagás», «prendés», «apago», «pongo»: the hypothesis names the order in the first or second person.
      val stem = word.dropLast(1)
      val indicative = word.length > 3 && when {
        word.endsWith("as") || word.endsWith("es") -> PhoneCommandParser.canonicalVerb(stem) != null
        word.endsWith("o") -> listOf("a", "e", "i").any { (PhoneCommandParser.canonicalVerb(stem + it) ?: "pasa") !in everydayVerbs }
        else -> false
      }
      indicative || i > 0 && startsOrder(words.drop(i).joinToString(" "))
    }
  }

  // «Escribí un cuento que…», «redactame un mail sobre…»: everything after the generated piece's content marker is
  // its content. Without a marker («escribí un mail a Juan cuando llegue») the clause is still read as a condition.
  private val generatedContent = Regex("^((?:(?:che|dale|bueno|por favor) )*(?:escrib(?:i|ime|inos|ir)|redacta(?:me)?|" +
    "inventa(?:me)?|crea(?:me)?|arma(?:me)?|hace(?:me)?) (?:un|una) (?:cuento|poema|historia|texto|cancion|haiku|soneto|" +
    "relato|guion|chiste|ensayo|resumen|parrafo|frase|correo|mail|email|mensaje|carta|post|tuit|discurso|brindis))" +
    " (?:que|sobre|acerca|con|donde|en el que|en la que|de|para)\\b.*$")
  // «Decile a Ana que me avise cuando llegue»: a request relayed to the recipient («que me avise», «que nos llame»)
  // holds the recipient's condition. «Mandale a Ana que llegué cuando salga» has no such request and still blocks.
  private val relayedRequest = Regex("^((?:(?:che|dale|bueno|por favor) )*(?:decile|deci|mandale|escribile|pedile|" +
    "contale|avisale|preguntale) (?:a|al|a la) (?:[a-z]+ ){1,3}?que (?:me|nos) [a-z]+)\\b.*$")

  // «Mandale a Ana: si podés, traé pan», «anotá: cuando llegue, regar»: after the colon come the words to send or note.
  private val dictated = Regex("^((?:(?:che|dale|bueno|por favor)[\\s,]+)*(?:mand[aá](?:le)?|envi[aá](?:le)?|escrib[ií](?:le)?|dec[ií]le|avis[aá]le|" +
    "contest[aá]le|respond[eé](?:le)?|anot[aá](?:me)?|apunt[aá](?:me)?)(?![\\p{L}])[^:]*):\\s.*$", setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL))

  private fun withoutDictated(text: String): String = dictated.matchEntire(text.trim())?.groupValues?.get(1) ?: text

  private val messageInterjections = Regex("^(?:(?:che|dale|bueno|ok|okey|eh|ey|hola|mira|escucha) )+")
  /** «…que diga “hola” cuando llegue»: the quotes delimit the words, so what follows them is the order's again. */
  private val quotedMessage = Regex("\\b(?:que diga|que dice|con el texto|diciendo)\\s*:?\\s*[\"“«]", RegexOption.IGNORE_CASE)

  /**
   * «Mandale un mensaje a Juan que diga si puede mañana» → «manda un mensaje a juan»: after the connector come the words
   * to send, and a «si» or a «cuando» in them is not a condition. Only an order the message grammar reads as one, with
   * its recipient; whatever comes before the connector is still checked. [normalized] is [text]'s own syntax.
   */
  private fun withoutMessageText(text: String, normalized: String): String {
    if (quotedMessage.containsMatchIn(text)) return normalized
    // «Quiero que le mandes un mensaje a Juan que diga…»: the clitic stands before the verb.
    val order = PhoneCommandParser.canonicalRequest(PhoneCommandParser.canonicalRequest(normalized.replace(messageInterjections, "")).removePrefix("le "))
    return ExtendedLocalIntents.messageHead(order) ?: normalized
  }

  /** [normalized] without the content of generated text or of a relayed request: only the order's own syntax. */
  internal fun withoutPayload(normalized: String): String =
    generatedContent.matchEntire(normalized)?.groupValues?.get(1)
      ?: relayedRequest.matchEntire(normalized)?.groupValues?.get(1) ?: normalized

  /** Commands explicitly withdrawn or forbidden. Apply before a local action or an automatic delegation. */
  internal fun prohibitionRefusal(text: String): Refusal? =
    if (DestinationCues.forbidsDelivery(text)) Refusal(PROHIBITED, RejectionReason.PROHIBITED, RefusalNature.DELIVERY_PROHIBITION)
    else if (isExplicitQuery(text) || isQuestion(text)) null else commandProhibition(text)

  private fun commandProhibition(text: String): Refusal? {
    if (retracts(text)) return Refusal(RETRACTED, RejectionReason.CANCELLED, RefusalNature.RETRACTION)
    if (onlyProhibits(text) || forbidsTheOrder(text)) return Refusal(PROHIBITED, RejectionReason.PROHIBITED, RefusalNature.PROHIBITION)
    return null
  }

  const val RETRACTED = "Listo, no hago nada: retiraste el pedido."
  const val PROHIBITED = "Listo, no lo hago. No se ejecutó nada."

  // Prohibitions. A negation is grammar, not intent: it is never a reason to refuse a request. The one guarantee kept
  // here is that an explicit prohibition («no abras WhatsApp») never becomes the action it forbids. A prohibition is
  // a negative imperative of a command verb the grammar already knows (PhoneCommandParser's verb table, which holds
  // the subjunctive forms): «no abras», «nunca apagues», «no me pongas», «ni se te ocurra prender», «no quiero que
  // prendas». «No encuentro WhatsApp» states a problem. «No me molestes por una hora» names a timed mode.

  private val clauseBreak = Regex("\\s*(?:[,;]|[.!…:]+(?=\\s|$))\\s*|\\s+(?:y|e|pero|sino)\\s+(?=(?:no|nunca|jam[aá]s|tampoco|ni)\\b)",
    RegexOption.IGNORE_CASE)
  private val prohibitionLead = Regex("^(?:(?:che|dale|bueno|eh|ah|uy|ok|okey|a ver|pero|y|e|sino)\\s+)*" +
    "(?:quiero que )?(?:no|nunca|jamas|tampoco|ni)(?: mas)?(?: se te ocurra| quiero que| hace falta que)?((?: (?:me|te|se|le|les|lo|la|los|las|nos))*) ([a-z]+)\\b")
  private val negatedLead = Regex("^(?:no|nunca|jamas|tampoco|ni)\\b")
  private val filler = Regex("^(?:(?:no|che|dale|bueno|eh|ah|uy|ok|okey|a ver|mejor|pero|por favor)\\s*)*$")
  private val retraction = Regex("^(?:(?:mejor|che|bueno|eh|ah|uy)\\s+)*no(?:\\s+no)*$")

  /** The clauses of [text] as written (outside quotes), split at punctuation and before a coordinated negation. */
  internal fun clauses(text: String): List<String> {
    val masked = text.replace(quotes) { "_".repeat(it.value.length) }
    val result = mutableListOf<String>()
    var start = 0
    for (m in clauseBreak.findAll(masked)) {
      result += text.substring(start, m.range.first).trim()
      start = m.range.last + 1
    }
    result += text.substring(start).trim()
    return result.filter { it.isNotEmpty() }
  }

  private fun syntax(clause: String) = PhoneCommandParser.normalize(withoutQuotedText(clause))

  // Subjunctives the command grammar has no verb for, but that forbid an action it can take: «no sigas contando el
  // tiempo» (the stopwatch), «no tires una alarma» (a learned phrase).
  private val prohibitionOnlyVerbs = mapOf("sigas" to "segui", "siga" to "segui", "tires" to "tira", "tire" to "tira")

  private val timedDisturbance = Regex("^(?:(?:durante|por) .+ (?:segundos?|minutos?|horas?)\\b|hasta )")

  private val keepInMind = Regex("\\bno me (?:dej(?:es|e) olvidar|olvide|(?:vaya|voy) a olvidar)\\b")

  private fun prohibitedVerb(word: String): String? = PhoneCommandParser.canonicalVerb(word) ?: prohibitionOnlyVerbs[word]

  /** «No abras WhatsApp», «Ni se te ocurra prender la linterna»: an explicit prohibition of a command verb. */
  internal fun isProhibition(clause: String): Boolean {
    if ('?' in clause || '¿' in clause) return false
    val s = syntax(clause)
    val match = prohibitionLead.find(s) ?: return false
    val verb = match.groupValues[2]
    // The bare imperative forbids interruption. A duration or condition can specify a Do Not Disturb request.
    if (verb == "molestes" || verb == "moleste") {
      val rest = s.substring(match.range.last + 1).trimStart()
      return !timedDisturbance.containsMatchIn(rest)
    }
    // «No dejes de avisarme» asks to do it.
    if (verb.startsWith("dej") && s.substring(match.range.last + 1).trimStart().startsWith("de ")) return false
    // «No me dejes olvidar de X», «que no me olvide de X» ask to be reminded.
    if (keepInMind.containsMatchIn(s)) return false
    return prohibitedVerb(verb) != null
  }

  /** «No encuentro WhatsApp», «No hay luz»: a negated clause that is neither an order nor a prohibition. */
  internal fun isNegatedStatement(clause: String): Boolean {
    val s = syntax(clause)
    return negatedLead.containsMatchIn(s) && !retraction.matches(s) && !isProhibition(clause) && !startsAction(s)
  }

  private val genericVerbs = setOf("hace", "ejecuta", "deja")

  /**
   * «Abrí el acceso directo X pero nunca lo ejecutes», «Abrí WhatsApp, no lo abras»: a prohibition that points back
   * at the order with «lo/la» and forbids that same action (or any: «no lo hagas»). The prohibition wins.
   */
  private fun forbidsTheOrder(text: String): Boolean {
    val parts = clauses(text)
    val order = parts.firstOrNull { !isProhibition(it) && !filler.matches(syntax(it)) } ?: return false
    val orderVerb = PhoneCommandParser.leadingWord.find(PhoneCommandParser.canonicalRequest(syntax(order)))?.groupValues?.get(1)
    return parts.any { part ->
      if (!isProhibition(part)) return@any false
      val match = prohibitionLead.find(syntax(part))!!
      val verb = prohibitedVerb(match.groupValues[2])
      Regex("\\b(?:lo|la|los|las)\\b").containsMatchIn(match.groupValues[1]) && (verb in genericVerbs || verb == orderVerb)
    }
  }

  /** «Prendé la linterna, no», «No, no, no»: a final «no» takes back what came before. */
  private fun retracts(text: String): Boolean {
    if ('?' in text || '¿' in text) return false
    val parts = clauses(text)
    val last = parts.lastOrNull()?.let(::syntax) ?: return false
    if (retraction.matches(last)) return true
    if (!last.endsWith(" no") || negatedLead.containsMatchIn(last)) return false
    // «Dale, no, luz del pasillo no»: before it only interjections and a bare «no», which already takes it back.
    val before = parts.dropLast(1).map(::syntax)
    return before.all(filler::matches) &&
      (startsAction(last.removeSuffix(" no")) || before.any { retraction.matches(it) })
  }

  /** Every clause prohibits an action or is a bare «no» or interjection: nothing is asked to be done. */
  private fun onlyProhibits(text: String): Boolean {
    val parts = clauses(text)
    return parts.any(::isProhibition) && parts.all { isProhibition(it) || filler.matches(syntax(it)) }
  }

  // «No a Pedro», «no tanto», «no en Spotify»: an elliptic contrast after the order, never a clause of its own.
  private val contrast = Regex("^no (?:(?:a|al|a la|a las|en|el|la|los|las|de|del|con|tan|tanto|muy|mas)\\b.*|[a-z0-9]+)$")
  private val clitic = Regex("^no (?:me|te|se|lo|le|nos|les)\\b")
  // «Mandale a Juan: no me esperes», «Anotá: no comprar pan»: what follows is the text to send or note, not a restriction.
  private val payloadHead = Regex("^(?:(?:che|dale|bueno|por favor)\\s+)*(?:manda|mandale|envia|enviale|escribi|escribile|decile|deci|" +
    "avisale|contestale|responde|respondele|anota|anotame|recordame|recorda|agenda|agendame|redacta|busca|buscame|googlea)\\b")
  // «Poné música sin cambiar el volumen»: «sin» and an infinitive of a command verb restrict that action.
  private val withoutAction = Regex("\\s+sin\\s+([a-záéíóúñ]+r)\\b.*$", RegexOption.IGNORE_CASE)

  /**
   * «No abras Spotify, abrí YouTube», «Prendé la linterna, no la apagues», «Llamá a Juan, no a Pedro», «Poné música
   * sin cambiar el volumen»: the order left once the prohibited clauses, the contrasts after it and a «sin» restriction
   * are set apart; null when [text] has none, or nothing but them. The prohibited action is not in the order, so no
   * later stage can run it. A first clause that only states something («No encuentro WhatsApp, abrilo») is kept: it
   * is context, not a restriction. A message, a note or a search keeps its words: they are its content.
   */
  fun withoutProhibitions(text: String): String? {
    val parts = clauses(text)
    if (parts.isEmpty() || retracts(text) || forbidsTheOrder(text) || payloadHead.containsMatchIn(syntax(parts.first()))) return null
    var restricted = false
    val kept = parts.mapIndexedNotNull { index, part ->
      val s = syntax(part)
      val drop = isProhibition(part) ||
        index > 0 && '?' !in part && contrast.matches(s) && !clitic.containsMatchIn(s)
      if (drop) restricted = true
      val restriction = withoutAction.find(part)?.takeIf { PhoneCommandParser.canonicalVerb(syntax(it.groupValues[1])) != null }
      if (restriction != null) restricted = true
      (restriction?.let { part.substring(0, it.range.first) } ?: part).takeUnless { drop || filler.matches(s) }
    }
    if (!restricted || kept.isEmpty()) return null
    val order = kept.joinToString(", ")
    val body = syntax(order).replaceFirst(Regex("^(?:mejor|en realidad|quise decir|digo)\\s+"), "")
    return order.takeIf { startsAction(body) || anaphoricOrder.containsMatchIn(body) || encliticOrder(body) }
  }

  private val enclitic = Regex("^([a-z]+?)(?:me|te|se|lo|la|los|las|le|les|nos)+$")

  /** «bajalo», «abrilo»: a command verb with its object attached, which points back at the clause it follows. */
  private fun encliticOrder(body: String): Boolean {
    val head = PhoneCommandParser.leadingWord.find(body)?.groupValues?.get(1) ?: return false
    val stem = enclitic.matchEntire(head)?.groupValues?.get(1) ?: return false
    return PhoneCommandParser.canonicalVerb(stem) != null
  }

  private val keepGoing = Regex("^(?:(?:che|dale|bueno|eh|ah|uy|ok|okey|a ver|pero|y)\\s+)*(?:quiero que )?no dejes de ")

  /** «No dejes de contar el tiempo»: it asks to keep going, so no command may stop or pause what it names. */
  internal fun forbidsStopping(text: String): Boolean = clauses(text).any { keepGoing.containsMatchIn(syntax(it)) }

  /**
   * «Quiero escuchar música sin abrir YouTube» → «abrir youtube»: the actions a «sin» + infinitive of a command verb
   * excludes, as written. Only informative for explicit associations (docs/APRENDIZAJE.md): never a refusal.
   */
  internal fun excludedActions(text: String): List<String> = clauses(text).mapNotNull { part ->
    val match = withoutAction.find(part) ?: return@mapNotNull null
    syntax(match.value).removePrefix("sin ").takeIf { PhoneCommandParser.canonicalVerb(syntax(match.groupValues[1])) != null }
  }

  /** The orders [text] forbids, written as affirmative orders («no abras Spotify» → «abras Spotify»). */
  internal fun prohibitedOrders(text: String): List<String> = clauses(text).filter(::isProhibition).map { clause ->
    val s = syntax(clause)
    val match = prohibitionLead.find(s)!!
    match.groupValues[2] + s.substring(match.range.last + 1)
  }
}
