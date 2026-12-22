package com.example.phone

/**
 * The closed list of courtesy formulas that only look like a condition: «si podés, prendé la linterna», «apagá el wifi
 * cuando puedas». The request is the order without them, read on the phone: it runs unasked if that order did and is
 * confirmed if that order was. Nothing else changes, permissions and confirmations included.
 *
 * Structure only, and strict: a formula counts as a whole clause at the start or the end of a phone order. Whatever is
 * not here, or does not fit, keeps the usual reading of a condition ([RequestSafetyPolicy], [SemanticRefusalReview]).
 */
internal object CourtesyFormulas {
  // Voseo, tú and usted; speech and typing often leave the accents out.
  private const val FORMULA = "(?:si (?:puede ser|es posible|no es (?:una )?molestia|no (?:te|le) molesta|(?:te|le) parece|" +
    "pod[eé]s|puedes?|quer[eé]s|quieres?)|cuando (?:puedas?|quieras?|teng(?:as?) un minuto))"
  private const val POLITE = "(?:che|dale|bueno|por favor|porfa)"
  private val opening = Regex("^[\\s¡]*(?:$POLITE[\\s,.]+)*$FORMULA(?![\\p{L}\\p{N}])(\\s*[,;.…]+)?\\s*(?:$POLITE[\\s,.]+)*".replace(" ", "\\s+"),
    RegexOption.IGNORE_CASE)
  private val closing = Regex("(?<![\\p{L}\\p{N}])$FORMULA(?:[\\s,]+(?:$POLITE|gracias))*[\\s.!…]*$".replace(" ", "\\s+"), RegexOption.IGNORE_CASE)

  // «Cuando puedas llegar a casa», «si querés poner…»: the formula's verb goes on, it is not a clause of its own.
  private val infinitive = Regex("^[a-z]+[aei]r(?:me|te|le|lo|la|les|los|las|nos|se)*$")
  // «La canción cuando quieras», «hasta cuando puedas», «avisame si podés»: the words belong to what comes before.
  private val attached = setOf("la", "el", "las", "los", "un", "una", "de", "del", "a", "al", "en", "con", "por", "para", "sin", "y", "o", "e", "que",
    "no", "hasta", "desde", "como", "solo", "cancion", "tema", "disco", "album", "llamada", "llamado")
  private val literalActions = setOf(PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.TEXT_SHARE,
    PlatformAction.FILE_SEARCH, PlatformAction.FILE_RENAME, PlatformAction.CONTACT_SEARCH)

  /** The order of [text] without its courtesy, in the person's own words; null when it has none to drop. */
  fun strip(text: String): String? {
    var order = text
    while (true) order = withoutOpening(order) ?: withoutClosing(order) ?: break
    return order.takeIf { it != text }
  }

  private fun withoutOpening(text: String): String? {
    val match = opening.find(text) ?: return null
    val rest = text.substring(match.range.last + 1).trim()
    val words = PhoneCommandParser.normalize(rest).split(' ')
    val head = words.first()
    val delimited = match.groupValues[1].isNotBlank()
    // Without a comma only a verb in the imperative starts the order: «si podés prendé…», never «si querés música…».
    if (!delimited && (infinitive.matches(head) || !RequestSafetyPolicy.startsWithOrderVerb(rest))) return null
    // «Cuando puedas prendas…», «si podés apagás…»: not an order.
    if (head.length > 3 && head.endsWith("s") && PhoneCommandParser.canonicalVerb(head) != null) return null
    if (DestinationCues.forbidsDelivery(rest) || DestinationCues.explicit(rest) != null) return null
    return rest.takeIf { RequestSafetyPolicy.isPhoneOrder(it) || command(it) != null }
  }

  private fun withoutClosing(text: String): String? {
    val match = closing.find(text) ?: return null
    val order = text.substring(0, match.range.first).trim().trimEnd(',', ';', '.', '…', ' ')
    if (order.isEmpty() || PhoneCommandParser.normalize(order).substringAfterLast(' ') in attached) return null
    // A message, a note, a reminder or a search keeps its last words: they may be what it says. So does a quotation.
    val steps = ConversationSession.splitSteps(order)
    return order.takeIf { ':' !in it.replace(clock, "") && RequestSafetyPolicy.quotedTexts(it).isEmpty() &&
      steps.all { step -> RequestSafetyPolicy.startsAction(step) && command(step)?.let(::literal) == false } }
  }

  private val clock = Regex("\\d:\\d")

  private fun command(order: String): PhoneCommand? = (PhoneCommandParser().parse(order) as? PhoneRoute.Local)?.command

  /** Whether [command] carries words of the person's that the closing formula could be part of. */
  private fun literal(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Platform -> command.content != null || command.action in literalActions
    is PhoneCommand.Timer -> command.label.isNotBlank()
    is PhoneCommand.Alarm -> command.label.isNotBlank()
    is PhoneCommand.Torch, is PhoneCommand.Volume, is PhoneCommand.Settings, is PhoneCommand.Stopwatch, is PhoneCommand.ClockList,
    is PhoneCommand.OpenApp, is PhoneCommand.Camera, is PhoneCommand.TemporaryMode, PhoneCommand.EndMode, is PhoneCommand.TimerControl,
    is PhoneCommand.Media, is PhoneCommand.Scene, is PhoneCommand.Dial, is PhoneCommand.Navigate, is PhoneCommand.Route -> false
    else -> true
  }
}
