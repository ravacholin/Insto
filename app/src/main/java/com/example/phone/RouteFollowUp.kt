package com.example.phone

/**
 * A turn that refers to the latest request sent outside the phone (docs/ENRUTAMIENTO-SEMANTICO.md, «Continuidad» and
 * «Correcciones»), read on the phone without any provider. Deliberately narrow: each form needs its own lead, so a new
 * request («Poné una alarma a las siete», «Decile a Juan que llego tarde») is never read as one.
 */
sealed interface RouteFollowUp {
  /** «Decile también que revise las pruebas», «Preguntale cómo va»: more for the same request. [body] is what to add. */
  data class Continue(val body: String) : RouteFollowUp
  /** «¿Ya respondió?», «¿Qué pasó con el pedido anterior?», «¿Cómo va?». */
  data object Status : RouteFollowUp
  /** «Mostrame qué contestó». */
  data object ShowReply : RouteFollowUp
  /** «Mostrame el último pedido». */
  data object ShowLast : RouteFollowUp
  /** «¿Por qué lo mandaste ahí?». */
  data object Explain : RouteFollowUp
  /**
   * «Eso era para ChatGPT», «Mandáselo a ChatGPT mejor» ([repeat] false: a correction), «Repetí el último pedido en
   * ChatGPT» ([repeat] true: the person asks for a second delivery, knowing the first one).
   */
  data class Redirect(val destination: Destination, val repeat: Boolean) : RouteFollowUp
  /** «No al Dot» after a delivery: the person forbids where it went. */
  data class Forbid(val destination: Destination) : RouteFollowUp
  /** «La próxima vez mandalo al Dot» ([pattern] false), «Siempre mandá este tipo de pedidos al Dot» ([pattern] true). */
  data class Teach(val destination: Destination, val pattern: Boolean) : RouteFollowUp
  /**
   * 1.85.0 (docs/APRENDIZAJE.md): «Corregí la interpretación anterior», «Eso era para Insto», «La próxima vez resolvelo
   * vos». Choosing a phone action needs the learning editor: it opens with the latest request; nothing is guessed.
   */
  data object Reinterpret : RouteFollowUp

  companion object {
    private fun fold(text: String) = PhoneCommandParser.normalize(text)

    fun parse(text: String, agent: String = AgentIdentity.current): RouteFollowUp? {
      val folded = fold(text)
      if (folded.isBlank()) return null
      if (reinterpret.matches(folded)) return Reinterpret
      teach(folded, agent)?.let { return it }
      repeated(folded, agent)?.let { return it }
      if (status.matches(folded)) return Status
      if (showReply.matches(folded)) return ShowReply
      if (showLast.matches(folded)) return ShowLast
      if (explain.matches(folded)) return Explain
      continuation(text, folded)?.let { return it }
      return when (DestinationCues.reply(text, agent)) {
        DestinationCues.Reply.CHATGPT -> Redirect(Destination.CHATGPT, repeat = false)
        DestinationCues.Reply.DOT -> Redirect(Destination.DOT, repeat = false)
        DestinationCues.Reply.NOT_CHATGPT -> Forbid(Destination.CHATGPT)
        DestinationCues.Reply.NOT_DOT -> Forbid(Destination.DOT)
        else -> null
      }
    }

    /** The destination named in [folded] after [from], by the same names as an explicit address. */
    private fun destinationIn(folded: String, agent: String): Destination? =
      DestinationCues.mentions(folded, agent, strict = false).orEmpty().filterNot { it.negated }
        .map { it.destination }.distinct().singleOrNull()

    private fun teach(folded: String, agent: String): RouteFollowUp? {
      val pattern = teachPattern.containsMatchIn(folded)
      if (!pattern && !teachExact.containsMatchIn(folded)) return null
      val destination = destinationIn(folded, agent) ?: return null
      return Teach(destination, pattern)
    }

    private fun repeated(folded: String, agent: String): RouteFollowUp? {
      if (!repeatLead.containsMatchIn(folded)) return null
      return Redirect(destinationIn(folded, agent) ?: return null, repeat = true)
    }

    private fun continuation(text: String, folded: String): RouteFollowUp? {
      if (continueWhole.matches(folded)) return Continue(text.trim().trimEnd('.', '!') + ".")
      val match = continueLead.find(folded) ?: return null
      val verb = match.groupValues[1]
      // The body as written (accents and case kept): what follows the verb and «también».
      val words = Regex("\\S+").findAll(text).toList()
      val skip = match.value.trim().split(' ').size - 1
      val rest = words.drop(skip + 1).joinToString(" ") { it.value }.trim().trimEnd('.', '!', '?')
      if (rest.isBlank()) return null
      val body = rest.replaceFirstChar { it.uppercase() }
      return Continue(if (verb.startsWith("pregunta")) "¿$body?" else "$body.")
    }

    // «Decile también que…», «agregale que…», «pedile que revise…», «preguntale cómo va». Never «decile a Juan que…»:
    // the next word is the message's start, not a recipient.
    private val continueLead = Regex("^(?:y )?(decile|deci|agregale|agrega|sumale|pedile|preguntale|contale|aclarale|recordale)" +
      "(?: (?:tambien|ademas))? (?=(?:que|si|como|cuando|cuanto|por que|sobre|lo de)\\b)")
    private val continueWhole = Regex("^(?:segui|continua|continuemos|segui adelante) con (?:lo anterior|eso|el pedido anterior|lo de recien)$")
    private val status = Regex("^(?:y )?(?:ya )?(?:te |me |nos )?(?:respondio|contesto|hay respuesta)(?: (?:algo|el \\w+|chatgpt))?$|" +
      "^(?:y )?(?:que paso con|como va|como viene|en que quedo|que onda con)(?: (?:el|lo|mi))?(?: (?:pedido|tarea|encargo|consulta))?" +
      "(?: (?:anterior|ultimo|de recien|de antes))?$")
    private val showReply = Regex("^(?:mostrame|leeme|decime|contame) (?:que|lo que) (?:te |me )?(?:contesto|respondio|dijo)(?: \\w+)?$")
    private val showLast = Regex("^(?:mostrame|decime|cual fue|cual era|que fue) (?:el |mi )?(?:ultimo pedido|pedido anterior|ultimo encargo)$")
    private val explain = Regex("^por que (?:lo |la )?(?:mandaste|enviaste|derivaste|pasaste|fue|se fue|lo llevaste)" +
      "(?: (?:ahi|alli|alla|eso|el pedido|a \\w+|al \\w+))?$")
    private val reinterpret = Regex("^(?:corregi|corrige|corregir|cambia|arregla)(?: la)? interpretacion" +
      "(?: (?:anterior|de recien|del ultimo pedido|de eso))?$|" +
      "^(?:no,? )?eso (?:era|es) (?:para insto|una orden del telefono|para el telefono)$|" +
      "^(?:la proxima(?: vez)?|de ahora en mas|a partir de ahora|desde ahora),? (?:resolvelo|hacelo|resolve eso|hace eso)" +
      "(?: vos| en el telefono| en insto)?$|^eso lo (?:tenias|tenes) que (?:resolver|hacer) vos$")
    private val teachExact = Regex("^(?:la proxima(?: vez)?|de ahora en mas|a partir de ahora|desde ahora)\\b")
    private val teachPattern = Regex("^siempre (?:manda|envia|pasa|deriva)(?:le|lo|la|me)? (?:este|esta|estos|estas|ese|esa|esos|esas) " +
      "(?:tipos? de|clase de|clases de)? ?(?:pedidos?|consultas?|tareas?|cosas)\\b")
    private val repeatLead = Regex("^(?:repeti|reenvia|volve a mandar|volve a enviar|manda tambien|mandalo tambien) " +
      "(?:el |mi )?(?:ultimo pedido|pedido anterior|lo mismo|eso|lo|el pedido)\\b|^repetilo\\b")
  }
}

/**
 * What a [RouteFollowUp] does with the latest routed request: pure, so every case is tested without Android. It never
 * resends silently: a request that may have arrived is only moved with the person's confirmation, a continuation goes
 * to the agent's thread only with a verified thread, and ChatGPT never gets text in a conversation Insto cannot verify.
 */
object RouteFollowUpPolicy {
  sealed interface Action {
    /**
     * Answer on the panel; nothing leaves the phone. [quotes]: it says what the earlier request was, so a locked phone
     * does not show nor read it (1.102.0).
     */
    data class Answer(val message: String, val display: InfoAnswer? = null, val quotes: Boolean = false) : Action
    /** Send [text] to the agent in [threadTs] (its request's own thread), as a continuation of [parentId]. */
    data class ContinueInThread(val parentId: String, val text: String, val threadTs: String) : Action
    /** Deliver [text] to [destination] as a new request that names the previous one ([parentId]). [note]: what to say. */
    data class Deliver(val destination: Destination, val text: String, val parentId: String?, val note: String?) : Action
    /** The previous request may have arrived: show the destination card for [text], suggesting [destination]. */
    data class Confirm(val destination: Destination, val text: String, val reason: String) : Action
    /** Save [text] → [destination] in [DestinationPreferences] ([pattern]: its structure, not the exact words). */
    data class Learn(val destination: Destination, val text: String, val pattern: Boolean) : Action
    /** Not about a routed request after all: the turn goes on as a new request. */
    data object Pass : Action
    /** 1.85.0: open the learning editor with the latest interpreted request (routed or local); nothing runs. */
    data object Reinterpret : Action
    /**
     * 1.85.0: the whole request is no longer on the phone, only its start ([preview]). Nothing is sent: the editor opens
     * with that start and [message] says it is incomplete, so a preview is never resent as the request.
     */
    data class Rewrite(val preview: String, val destination: Destination, val message: String) : Action
  }

  /** A quote of [entry] at most [max] characters, with «…» whenever it is not the whole request. */
  private fun quote(entry: RoutedRequest, max: Int): String {
    val whole = entry.original ?: entry.preview
    return if (whole.length <= max && !(entry.truncated && entry.original == null)) whole else whole.take(max).trimEnd() + "…"
  }

  /** The note a resend of [entry] needs: a shared text was not kept, so only the request goes. */
  private fun contextNote(entry: RoutedRequest, note: String?): String? =
    if (!entry.sharedContext) note else listOfNotNull(note, SHARED_NOT_KEPT).joinToString(" ")

  private fun rewrite(entry: RoutedRequest, destination: Destination) = Action.Rewrite(entry.preview, destination, INCOMPLETE)

  /**
   * [context]: the latest request within [RoutedRequests.CONTEXT_MILLIS]; [latest]: the latest at all; [thread]: its
   * verified Slack thread, when the agent has it; [replied]: whether its answer was detected.
   */
  fun decide(followUp: RouteFollowUp, context: RoutedRequest?, latest: RoutedRequest?, thread: String?, agent: String,
    time: (Long) -> String): Action {
    fun name(destination: Destination?) = when (destination) { Destination.CHATGPT -> "ChatGPT"; Destination.DOT -> agent; null -> "ningún destino" }
    fun chatGptSummary(entry: RoutedRequest): Action.Answer {
      val caption = "${time(entry.createdAt)} · ${entry.stateLabel}"
      val query = entry.original ?: entry.shown
      val message = "ChatGPT · $caption\n$query"
      val display = InfoAnswer(InfoAnswer.Kind.TEXT, "ChatGPT", caption = caption,
        rows = listOf(InfoAnswer.Row(null, query)), spoken = message)
      return Action.Answer(message, display, quotes = true)
    }
    return when (followUp) {
      is RouteFollowUp.ShowLast -> if (latest?.destination == Destination.CHATGPT) chatGptSummary(latest)
      else latest?.let { Action.Answer("Último pedido (${time(it.createdAt)}): «${it.shown}» → " +
        "${name(it.destination)}. Estado: ${it.state.label}.", quotes = true) } ?: Action.Answer(NOTHING)
      is RouteFollowUp.Explain -> if (latest?.destination == Destination.CHATGPT) chatGptSummary(latest)
      else latest?.let { Action.Answer("«${it.shown}» fue a ${name(it.destination)}. ${it.why ?: ""}".trim() +
        " Si no era ahí, decí «eso era para ChatGPT» o «eso era para $agent».", quotes = true) } ?: Action.Answer(NOTHING)
      is RouteFollowUp.Status, is RouteFollowUp.ShowReply -> {
        val entry = context ?: latest ?: return Action.Answer(NOTHING)
        if (entry.destination == Destination.CHATGPT) chatGptSummary(entry)
        else Action.Answer(status(entry, agent, followUp is RouteFollowUp.ShowReply))
      }
      is RouteFollowUp.Continue -> {
        val entry = context ?: return Action.Pass
        when {
          entry.destination == Destination.DOT && thread != null && entry.state.mayHaveArrived ->
            Action.ContinueInThread(entry.id, followUp.body, thread)
          entry.destination == Destination.DOT -> Action.Deliver(Destination.DOT,
            "Sobre mi pedido anterior («${quote(entry, 120)}»): ${followUp.body}", entry.id,
            "El pedido anterior todavía no tiene un hilo en Slack: lo mando aparte, mencionándolo.")
          // ChatGPT exposes no way to pick a conversation: never written into one Insto cannot verify.
          entry.destination == Destination.CHATGPT -> Action.Deliver(Destination.CHATGPT,
            "Sobre mi consulta anterior («${quote(entry, 200)}»): ${followUp.body}", entry.id,
            "ChatGPT no deja elegir la conversación: va como consulta nueva, con la anterior como contexto.")
          else -> Action.Pass
        }
      }
      is RouteFollowUp.Redirect -> {
        val entry = context ?: return if (followUp.repeat && latest != null) {
          val original = latest.original ?: return rewrite(latest, followUp.destination)
          Action.Confirm(followUp.destination, original, contextNote(latest,
            if (latest.destination == Destination.CHATGPT) chatGptSummary(latest).message
            else "Pedido de las ${time(latest.createdAt)}: ${latest.state.label.lowercase()} en ${name(latest.destination)}.")!!)
        } else Action.Answer(NOTHING_RECENT)
        val original = entry.original
        when {
          entry.destination == Destination.CHATGPT && followUp.destination == Destination.CHATGPT && !followUp.repeat ->
            chatGptSummary(entry)
          entry.destination == followUp.destination && !followUp.repeat ->
            Action.Answer("Ya fue a ${name(followUp.destination)} (${entry.state.label.lowercase()}). No se mandó de nuevo.")
          // 1.85.0: only the whole request is resent; its preview never is.
          original == null -> rewrite(entry, followUp.destination)
          followUp.repeat -> Action.Deliver(followUp.destination, original, entry.id, contextNote(entry,
            when {
              entry.state == RouteState.HANDED_OFF -> CHATGPT_HANDOFF_NOTE
              entry.state.mayHaveArrived -> "También quedó en ${name(entry.destination)}: no se puede retirar desde Insto."
              else -> null
            }))
          entry.state == RouteState.HANDED_OFF -> Action.Confirm(followUp.destination, original, contextNote(entry,
            "$CHATGPT_HANDOFF_NOTE ¿Lo mando también a ${name(followUp.destination)}?")!!)
          entry.state.mayHaveArrived -> Action.Confirm(followUp.destination, original, contextNote(entry,
            "Ya está en ${name(entry.destination)} (${entry.state.label.lowercase()}) y no se puede retirar desde Insto. " +
              "¿Lo mando también a ${name(followUp.destination)}?")!!)
          else -> Action.Deliver(followUp.destination, original, entry.id, contextNote(entry, null))
        }
      }
      is RouteFollowUp.Forbid -> {
        val entry = context ?: return Action.Answer(NOTHING_RECENT)
        if (entry.destination == followUp.destination && entry.state == RouteState.HANDED_OFF)
          Action.Answer(CHATGPT_HANDOFF_NOTE)
        else if (entry.destination == followUp.destination && entry.state.mayHaveArrived)
          Action.Answer("Ya está en ${name(entry.destination)} (${entry.state.label.lowercase()}): Insto no puede retirarlo. " +
            "No se manda nada más ahí.")
        else Action.Answer("No se manda a ${name(followUp.destination)}.")
      }
      // 1.85.0: only the request still in context; an old, unrelated one is never taught by accident.
      is RouteFollowUp.Teach -> {
        val entry = context ?: return Action.Answer(if (latest == null) NOTHING else NOTHING_RECENT_TEACH)
        // A preview is never taught as the request: the person teaches it from Aprendizaje with the whole words.
        val original = entry.original ?: return Action.Answer(INCOMPLETE_TEACH)
        Action.Learn(followUp.destination, original, followUp.pattern)
      }
      RouteFollowUp.Reinterpret -> Action.Reinterpret
    }
  }

  private fun status(entry: RoutedRequest, agent: String, reply: Boolean): String {
    return when {
      entry.state == RouteState.ANSWERED -> (if (reply) "$agent respondió en el hilo. Abrilo en Slack para leerlo; " else
        "Hay respuesta de $agent en el hilo. ") + "Que haya respondido no quiere decir que la tarea esté terminada."
      else -> "Pedido a $agent: ${entry.state.label.lowercase()}. Todavía no hay una respuesta verificada."
    }
  }

  private const val CHATGPT_HANDOFF_NOTE = "La consulta se derivó a ChatGPT y no se puede retirar desde Insto."

  const val NOTHING = "No hay pedidos recientes enviados a ChatGPT ni al agente."
  const val NOTHING_RECENT_TEACH = "No hay un pedido reciente para enseñar. Enseñalo desde Aprendizaje, en Insto Main."
  const val NOTHING_RECENT = "No hay un pedido reciente para corregir. Decí el pedido de nuevo con su destino."
  const val INCOMPLETE = "Ya no tengo el pedido completo, solo su comienzo. Completalo o corregilo antes de enviarlo: no se mandó nada."
  const val INCOMPLETE_TEACH = "Ya no tengo el pedido completo para enseñarlo. Enseñalo desde Aprendizaje, en Insto Main."
  const val SHARED_NOT_KEPT = "El texto que compartiste con ese pedido no se guardó: va solo el pedido."
}
