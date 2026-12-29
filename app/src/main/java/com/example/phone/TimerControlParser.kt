package com.example.phone

import com.example.clock.ClockSpeech

/**
 * 1.51.0: requests about Insto's own timers and stopwatch, read on the canonical text ([PhoneCommandParser.normalize]
 * and [PhoneCommandParser.canonicalRequest]): «pausá el timer de la pasta», «reanudá el temporizador», «sumale dos
 * minutos al timer», «cancelá el timer de los huevos», «¿cuánto le falta al temporizador?», «¿cuánto lleva el
 * cronómetro?». A tail that carries a condition or another action is not a timer's name: those go on to the rest of the
 * grammar.
 */
internal object TimerControlParser {
  private const val NOUN = "(?:timer|temporizador|cuenta regresiva|cuenta atras)"
  private const val ARTICLE = "(?:(?:el|la|mi|ese|esa|este|esta) )?"
  private const val TAIL = "(?: (?:(?:de|del|para|llamado|que dice) )?(.+))?"
  private const val DURATION = "(${CommandDuration.PATTERN})"

  private val pause = Regex("^(?:pausa|pausar|pausame|pone en pausa) $ARTICLE$NOUN$TAIL$")
  private val resume = Regex("^(?:reanuda|reanudar|continua|continuar|segui|seguir|retoma|retomar|despausa|despausar|saca de pausa)" +
    " (?:con )?$ARTICLE$NOUN$TAIL$")
  private val cancel = Regex("^(?:cancela|cancelar|cancelame|para|parar|parame|detene|detener|frena|frenar|apaga|apagar|" +
    "borra|borrar|saca|sacar|elimina|eliminar|quita|quitar|descarta|descartar|anula|anular|calla|silencia) $ARTICLE$NOUN$TAIL$")
  /** «sumale dos minutos»: the clitic names the timer, so the noun may be left out. */
  private val addClitic = Regex("^(?:agregale|sumale|anadile|ponele) $DURATION(?: mas)?(?: (?:al|a la|a mi|a) $ARTICLE$NOUN$TAIL)?$")
  private val addPlain = Regex("^(?:agrega|agregar|suma|sumar|anadi|anadir|pone|dale) $DURATION(?: mas)? (?:al|a la|a mi|a) $ARTICLE$NOUN$TAIL$")
  private val addAfter = Regex("^(?:agregale|sumale|anadile|ponele) (?:al|a la|a mi|a) $ARTICLE$NOUN(?: (?:de|del|para) (.+?))? $DURATION(?: mas)?$")
  private val update = Regex("^(?:edita|editar|cambia|cambiar|modifica|modificar|extende|extender|alarga|alargar) $ARTICLE$NOUN$TAIL$")
  private val status = Regex("^(?:cuanto (?:tiempo )?(?:le )?(?:falta|queda)n?|cuanto falta|como va|ver|mira|consulta) " +
    "(?:al?|a la|del?|de la|en el|en la|el|la|para el|para la|para) $ARTICLE$NOUN$TAIL$")
  private val statusBare = Regex("^cuanto (?:tiempo )?le (?:falta|queda)n?(?: (?:a|al|a la|a los|a las) (.+))?$")
  /** 1.90.0: «cuánto falta para que suene el timer», «…para que termine el temporizador de la pasta». */
  private val statusUntil = Regex("^cuanto (?:tiempo )?(?:(?:le|me) )?(?:falta|queda) para que (?:suene|se termine|termine|acabe|finalice) " +
    "$ARTICLE$NOUN$TAIL$")
  private val stopwatch = Regex("^(?:cuanto (?:tiempo )?(?:lleva|va|marca|tiene)|que marca|como va|por donde va) (?:el )?cronometro$|" +
    "^(?:ver|mira|mirar|mostra|mostrar|mostrame|muestra|muestrame|consulta|consultar|decime) (?:(?:cuanto (?:tiempo )?)?(?:lleva|va|marca) )?(?:el |mi )?cronometro$|" +
    "^(?:en )?cuanto (?:esta|anda) (?:el )?cronometro$|^cuanto (?:tiempo )?(?:lleva|va|marca) (?:contado|corriendo) (?:el )?cronometro$")
  /** A tail with these words is not a name: a condition, a time or another action. */
  private val notAName = Regex("\\b(?:cuando|si|hasta|despues|antes|luego|mientras|apenas|y (?:despues|luego|tambien|pone|manda|abri|llama))\\b")

  fun parse(s: String): PhoneRoute? {
    // 1.106.0: asking about the stopwatch answers and never starts it (1.60.5 had no queries).
    stopwatch.matchEntire(s)?.let { return PhoneRoute.Local(PhoneCommand.Stopwatch(StopwatchOp.STATUS)) }
    pause.matchEntire(s)?.let { m -> return control(TimerOp.PAUSE, m.groupValues[1]) }
    resume.matchEntire(s)?.let { m -> return control(TimerOp.RESUME, m.groupValues[1]) }
    cancel.matchEntire(s)?.let { m -> return control(TimerOp.CANCEL, m.groupValues[1]) }
    (addClitic.matchEntire(s) ?: addPlain.matchEntire(s))?.let { m -> return add(m.groupValues[1], m.groupValues[2]) }
    addAfter.matchEntire(s)?.let { m -> return add(m.groupValues[2], m.groupValues[1]) }
    update.matchEntire(s)?.let { m ->
      if (name(m.groupValues[1]) == null) return null
      return PhoneRoute.Clarify("¿Cuánto tiempo le sumo? Por ejemplo, sumale dos minutos al timer.", "timer_add")
    }
    status.matchEntire(s)?.let { m -> return control(TimerOp.STATUS, m.groupValues[1]) }
    statusUntil.matchEntire(s)?.let { m -> return control(TimerOp.STATUS, m.groupValues[1]) }
    statusBare.matchEntire(s)?.let { m -> return control(TimerOp.STATUS, m.groupValues[1]) }
    return null
  }

  private fun control(operation: TimerOp, tail: String): PhoneRoute? {
    val label = name(tail) ?: return null
    return PhoneRoute.Local(PhoneCommand.TimerControl(operation, label))
  }

  private fun add(duration: String, tail: String): PhoneRoute? {
    val seconds = CommandDuration.seconds(duration) ?: return null
    val label = name(tail) ?: return null
    return PhoneRoute.Local(PhoneCommand.TimerControl(TimerOp.ADD, label, seconds))
  }

  /** The timer's name in [tail]: «» for none, a duration as Insto says it («10 minutos»), null when it is no name. */
  private fun name(tail: String): String? {
    val text = tail.trim()
    if (text.isEmpty()) return ""
    if (notAName.containsMatchIn(text)) return null
    CommandDuration.seconds(text.removePrefix("de "))?.let { return ClockSpeech.duration(it * 1000L) }
    return text
  }
}
