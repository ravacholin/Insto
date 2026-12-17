package com.example.phone

/**
 * Local, deterministic recovery of a command's parameters once Decisions chose its category
 * (docs/RENDIMIENTO-DECISIONS.md): before asking a generative model, the same local parser reads each clause of the
 * request. It only ever saves an extraction call, never decides anything new:
 *
 * - one request, outside a draft and without external context (selected or shared text);
 * - exactly one clause parses, by itself, to a command the chosen category accepts, and every clause that does agrees;
 * - the remaining clauses carry no parameter (numbers, clock words, dates, percentages), negation or condition that
 *   the recovered command could be leaving out.
 *
 * The command then goes through the same validation, guard and preview as an extracted one, as a plan to confirm.
 */
internal object ParameterRecovery {
  private val clauseBreak = Regex("[,;.!?¿¡:]+")
  private val digit = Regex("\\d")
  /** Words that, outside the recovered clause, could be a parameter or change the order's meaning. */
  private val loose = Regex(
    "\\b(?:no|nunca|ni|si|cuando|salvo|excepto|menos|despues|antes|luego|manana|tarde|noche|hoy|pasado|lunes|" +
      "martes|miercoles|jueves|viernes|sabado|domingo|hora|horas|minuto|minutos|segundo|segundos|media|cuarto|" +
      "por ciento|porciento|volumen|alarma|timer|temporizador|recordatorio|y|tambien|ademas|mejor|digo)\\b"
  )

  fun recover(
    request: InterpretationRequest,
    choice: String,
    parse: (String) -> PhoneRoute = { PhoneCommandParser { request.now }.parse(it) },
  ): PhoneCommand? {
    if (request.draft != null || request.sourceContext != null) return null
    if (ExpectedChoice.narrowedType(request, choice) == null) return null
    val clauses = request.text.split(clauseBreak).map(String::trim).filter(String::isNotEmpty)
    if (clauses.size < 2) return null
    val hits = clauses.mapIndexedNotNull { index, clause ->
      val command = (parse(clause) as? PhoneRoute.Local)?.command ?: return@mapIndexedNotNull null
      if (CapabilityCatalog.accepts(choice, command)) index to command else null
    }
    val command = hits.map { it.second }.distinct().singleOrNull() ?: return null
    val rest = clauses.filterIndexed { index, _ -> hits.none { it.first == index } }
    if (rest.any { clause ->
        val normalized = PhoneCommandParser.normalize(clause)
        digit.containsMatchIn(normalized) || loose.containsMatchIn(normalized) ||
          normalized.split(' ').any { PhoneCommandParser.number(it) != null }
      }) return null
    return command
  }
}
