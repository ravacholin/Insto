package com.example.phone

import java.util.Calendar

sealed interface ConversationResult {
  data object Pass : ConversationResult
  data class Prompt(val message: String, val reason: RejectionReason = RejectionReason.NOT_UNDERSTOOD) : ConversationResult
  data class Plan(val commands: List<PhoneCommand>) : ConversationResult
  data class Semantic(val draft: DraftPlan? = null) : ConversationResult
}

/** Session-only drafts. Nothing here performs Android side effects. */
class ConversationSession(private val now: () -> Calendar = { Calendar.getInstance() }) {
  private val parser = PhoneCommandParser(now)
  private var calendarDraft: CalendarDraft? = null
  private var pending: String? = null
  private var lastPlan: List<PhoneCommand>? = null
  private var pendingDraft: DraftPlan? = null
  private var pendingClockRequest: Pair<String, Calendar>? = null
  fun clear() { calendarDraft = null; pending = null; lastPlan = null; pendingDraft = null; pendingClockRequest = null }

  fun accept(text: String, allowSemantic: Boolean = false): ConversationResult {
    val normalized = PhoneCommandParser.normalize(text)
    if (normalized in listOf("cancelar", "cancela", "no", "dejalo", "olvidalo")) {
      val active = calendarDraft != null || pending != null || lastPlan != null || pendingDraft != null
      clear()
      return if (active) ConversationResult.Prompt("Pedido cancelado.", RejectionReason.CANCELLED) else ConversationResult.Pass
    }
    if (normalized in listOf("si", "dale", "ok", "confirmo", "confirmar") && (calendarDraft != null || pending != null))
      return ConversationResult.Prompt("Todavía hay datos pendientes. Completá o corregí el pedido antes de confirmarlo.")
    val unquoted = PhoneCommandParser.normalize(maskQuotes(text))
    val conditionText = RequestSafetyPolicy.withoutArrivalWhen(PhoneCommandParser.canonicalRequest(unquoted), unquoted)
    if (Regex("\\b(?:si|cuando|hasta que|a menos que)\\b").containsMatchIn(conditionText) && looksLikeRequest(normalized) &&
      !UntilParser.accepts(conditionText)) {
      return ConversationResult.Prompt("Todavía no ejecuto condiciones. Pedime los pasos para hacer ahora.", RejectionReason.BLOCKING_CONDITION)
    }
    val parts = splitSteps(text)
    if (parts.size > 1) {
      clear()
      if (parts.size > 10) return ConversationResult.Prompt("Podés pedir hasta diez pasos por vez.", RejectionReason.UNAVAILABLE)
      val commands = parts.map { part -> (parser.parse(part) as? PhoneRoute.Local)?.command }
      if (commands.any { it == null }) {
        val routes = parts.map(parser::parse)
        if (allowSemantic && routes.none { it is PhoneRoute.Unsupported && !it.recoverable }) return ConversationResult.Semantic()
        return ConversationResult.Prompt("No entendí todos los pasos. Completá cada acción; todavía no ejecuté ninguna.")
      }
      val plan = commands.filterNotNull()
      lastPlan = plan
      return ConversationResult.Plan(plan)
    }
    val isCalendar = Regex("^(?:agenda|agendar|agendame|programa(?! (?:un |una |el |la )?(?:alarma|despertador|timer|temporizador)\\b)|crea (?:un |una )?(?:evento|clase|reunion|turno|cita)|agrega (?:un |una )?(?:evento|clase|reunion|turno|cita))\\b").containsMatchIn(normalized)
    val correcting = Regex("^(?:mejor|cambia|cambialo|que dure|durante|a las?|de la|en vez|para |el |hoy|manana|pasado manana)").containsMatchIn(normalized)
    val calendarOrder = isCalendar && !CalendarRequestParser(now).repeatsSomethingElse(FoldedRequest.of(text).withCommandHead()) ||
      CalendarRequestParser(now).days(FoldedRequest.of(text).withCommandHead()) != null
    if (calendarOrder || calendarDraft != null && (correcting || answersDays(normalized) || ClockTime.isClockReply(ClockTime.reply(text)) || ClockRange.find(normalized)?.range?.first == 0)) {
      return calendar(text, calendarOrder)
    }
    if (calendarDraft != null && allowSemantic && parser.parse(text) == PhoneRoute.Instinct) {
      val known = calendarDraft!!
      val fields = org.json.JSONObject().put("type", "calendar")
      if (known.title.isNotBlank()) fields.put("title", known.title)
      if (known.date.isNotBlank()) fields.put("date", known.date)
      if (known.time.isNotBlank()) fields.put("time", known.time)
      CommandDuration.seconds(known.duration)?.let { fields.put("durationSeconds", it) }
      known.description?.let { fields.put("description", it) }
      known.last?.let { fields.put("lastDate", ContractDates.forCalendar(it.toString())) }
      if (known.whole || known.last != null) fields.put("allDay", true)
      return ConversationResult.Semantic(DraftPlan(listOf(CommandDraft("s1", fields))))
    }
    if (normalized.startsWith("mejor ") && lastPlan?.size == 1) {
      val command = lastPlan!!.single()
      val reply = normalized.removePrefix("mejor ")
      val context = when (command) {
        is PhoneCommand.Navigate -> "navigate"
        is PhoneCommand.Volume -> "volume"
        is PhoneCommand.Timer -> "timer"
        else -> null
      }
      if (context != null) {
        val route = if (command is PhoneCommand.Navigate && reply in listOf("a pie", "en auto", "en bici", "en transporte publico"))
          parser.parse("llevame a ${command.destination} $reply") else parser.parseReply(context, reply)
        if (route is PhoneRoute.Local) return ConversationResult.Plan(listOf(route.command)).also { lastPlan = it.commands }
        return ConversationResult.Prompt("Indicá la corrección completa de ese paso.")
      }
    }
    pending?.let { context ->
      pendingClockRequest?.let { (source, sourceDate) ->
        val reply = if (context == "alarm") parser.replyToAlarm(source, text) else parser.replyToDeadline(source, text)
        val current = now()
        if (reply != null && (sourceDate.timeZone.id != current.timeZone.id ||
            CalendarSelection.iso(sourceDate) != CalendarSelection.iso(current))) {
          return ConversationResult.Prompt("Cambió el día o la zona horaria. Repetí el pedido con el día y la hora deseados.")
        }
        when (reply) {
          is PhoneRoute.Local -> {
            clear()
            return ConversationResult.Plan(listOf(reply.command)).also { lastPlan = it.commands }
          }
          is PhoneRoute.Clarify -> return ConversationResult.Prompt(reply.prompt)
          is PhoneRoute.Unsupported -> return ConversationResult.Prompt(reply.message, reply.reason)
          else -> Unit
        }
      }
      pendingDraft?.let { draft ->
        if (parser.parse(text) == PhoneRoute.Instinct) {
          val result = try { draft.reply(text, now()) } catch (_: Exception) {
            return ConversationResult.Prompt("Ese dato no es válido. Conservé el pedido; corregilo antes de confirmar.")
          }
          when (result) {
            is InterpretationResult.Plan -> { clear(); return ConversationResult.Plan(result.commands).also { lastPlan = it.commands } }
            is InterpretationResult.Incomplete -> { pendingDraft = result.draft; return ConversationResult.Prompt(result.prompt) }
            is InterpretationResult.Rejected -> return ConversationResult.Prompt(result.message)
            null -> if (allowSemantic) return ConversationResult.Semantic(draft)
            else -> Unit
          }
        }
      }
      when (val route = parser.parseReply(context, text)) {
        is PhoneRoute.Local -> { clear(); return ConversationResult.Plan(listOf(route.command)).also { lastPlan = it.commands } }
        is PhoneRoute.Clarify -> return ConversationResult.Prompt(route.prompt)
        is PhoneRoute.Unsupported -> return ConversationResult.Prompt(route.message)
        else -> Unit
      }
    }
    when (val route = parser.parse(text)) {
      is PhoneRoute.Clarify -> {
        pending = route.context
        pendingDraft = seedDraft(text, route.context)
        pendingClockRequest = if (route.context in setOf("alarm", "temporary_deadline")) text to (now().clone() as Calendar) else null
        return ConversationResult.Prompt(route.prompt)
      }
      is PhoneRoute.Local -> {
        clear()
        val event=route.command as? PhoneCommand.CalendarEvent
        if(event!=null && event.allDay) {
          calendarDraft=CalendarDraft(event.title,ContractDates.forCalendar(AllDay.first(event).toString()),description=event.description,
            last=AllDay.last(event).takeIf {it!=AllDay.first(event)},whole=true)
          return ConversationResult.Plan(listOf(event)).also {lastPlan=it.commands}
        }
        if(event!=null) {
          // The days it repeats on stay in the draft, so «mejor a las 19» keeps them.
          val repeats=event.days.takeIf {it.isNotEmpty()}?.let {FoldedRequest.of(TimeReminderText.repetition(it.toSet())).text}
          val begin=(now().clone() as Calendar).apply {timeInMillis=event.beginMillis}
          calendarDraft=CalendarDraft(event.title,repeats ?: "%02d/%02d/%04d".format(begin.get(Calendar.DAY_OF_MONTH),begin.get(Calendar.MONTH)+1,begin.get(Calendar.YEAR)),"%02d:%02d".format(begin.get(Calendar.HOUR_OF_DAY),begin.get(Calendar.MINUTE)),"${(event.endMillis-event.beginMillis)/1000} segundos", event.description)
          return ConversationResult.Plan(listOf(event)).also {lastPlan=it.commands}
        }
        return ConversationResult.Pass
      }
      else -> Unit
    }
    return ConversationResult.Pass
  }

  private data class CalendarDraft(var title: String = "", var date: String = "", var time: String = "", var duration: String = "una hora", var description: String? = null,
    /** The end of «de 15 a 17», null without a range; empty while it is still to be said. */
    var end: String? = null,
    /** 1.114.0: the last day of a range, and whether «todo el día» was said. Either together with an hour is asked. */
    var last: java.time.LocalDate? = null, var whole: Boolean = false,
    /** «Del 10 al 14», still without its month. */
    var openRange: String? = null) {
    val hasHour: Boolean get() = time.isNotBlank() || end != null
    val undecided: Boolean get() = hasHour && (whole || last != null)
  }
  private fun calendar(input: String, fresh: Boolean): ConversationResult {
    val raw = input.trim().trimStart('¿', '¡').trim()
    val folded = FoldedRequest.of(raw)
    if (fresh) { clear(); calendarDraft = CalendarDraft() }
    val draft = calendarDraft ?: return ConversationResult.Pass
    val events = CalendarRequestParser(now)
    events.refusedRepetition(folded.text)?.let { refusal ->
      if (fresh) clear()
      return ConversationResult.Prompt(refusal, RejectionReason.UNAVAILABLE)
    }
    if (events.wholeDayRepeated(folded.text) || !fresh && EventDays.wholeDay(folded.text) != null && WeekdayRepetition.days(draft.date) != null) {
      if (fresh) clear()
      return ConversationResult.Prompt(CalendarRequestParser.ALL_DAY_REPEATS, RejectionReason.UNAVAILABLE)
    }
    if (fresh) events.days(folded.withCommandHead())?.let { said ->
      draft.title = said.title; draft.description = said.description
      draft.date = said.first?.let { ContractDates.forCalendar(it.toString()) }.orEmpty()
      draft.last = said.last; draft.whole = said.whole
      draft.time = said.clock?.begin.orEmpty(); draft.end = said.clock?.end
      draft.duration = "${said.durationSeconds} segundos"
      if (said.problem != null) {
        draft.openRange = folded.text.takeIf { said.problem == EventDays.ASK_MONTH }
        return ConversationResult.Prompt(said.problem)
      }
      return finish(draft)
    }
    if (fresh && events.saysDays(folded.text)) {
      clear()
      return ConversationResult.Prompt(CalendarRequestParser.DAYS_UNCLEAR)
    }
    if (!fresh) daysReply(draft, folded.text.trimEnd('.', '!', '?', ' '))?.let { return it }
    val undecided = draft.undecided
    if (fresh) events.takeUnless { it.readsInOrder(folded.withCommandHead()) }?.read(folded.withCommandHead())?.let { said ->
      draft.title = said.title; draft.date = said.date; draft.time = said.begin; draft.end = said.end
      draft.duration = "${said.durationSeconds} segundos"; draft.description = said.description
      return finish(draft)
    }
    if (!fresh && draft.title.isNotBlank() && draft.date.isNotBlank()) rangeReply(draft, folded.text.trimEnd('.', '!', '?', ' '))?.let { return it }
    val fullSyntax = if (fresh) FoldedRequest.of(maskQuotes(raw)).text else folded.text
    val description = Regex(" (?:con descripcion|descripcion)[: ]+(.+)$").find(fullSyntax)
    if (description != null) draft.description = folded.capture(description, 1)
    val syntax = (description?.let { fullSyntax.substring(0, it.range.first) } ?: fullSyntax)
      .trimEnd(',', '.', '!', '?', ' ')
    val dates = CalendarSelectionParser(now)
    val repeats = events.repetition(syntax)
    val date = repeats ?: Regex("(?<!\\blos |\\bcada )\\b${dates.datePattern}\\b").findAll(syntax)
      .firstOrNull { !syntax.substring(0, it.range.first).endsWith("de la ") }
    val repeated = WeekdayRepetition.days(draft.date)
    if (repeats != null) draft.date = repeats.value
    else if (date != null && repeated != null) return ConversationResult.Prompt(EventRepetition.otherDay(repeated.toList()))
    else if (date != null) {
      dates.mismatch(date.value)?.let { return ConversationResult.Prompt(it) }
      val resolved = dates.date(date.value)
        ?: return ConversationResult.Prompt("Indicá una fecha válida para el evento.")
      // Another first day moves the whole range; answering which one it is, it is that day alone.
      val moved = java.time.LocalDate.parse(CalendarSelection.iso(resolved))
      draft.last = if (undecided) null else draft.last?.let { last ->
        EventDays(now).day(draft.date)?.let { last.plusDays(java.time.temporal.ChronoUnit.DAYS.between(it, moved)) } }
      if (undecided) draft.whole = false
      // «El martes» on a Tuesday stays as said: whether it is today depends on the time.
      draft.date = if (dates.isTodayByName(date.value, now())) date.value else "%02d/%02d/%04d".format(java.util.Locale.ROOT,
        resolved.get(Calendar.DAY_OF_MONTH), resolved.get(Calendar.MONTH) + 1, resolved.get(Calendar.YEAR))
    }
    if (fresh) {
      val head = Regex("^(?:agenda|agendar|agendame|programa|crea|agrega)\\s+").find(folded.text)
      if (head != null) {
        val timeStart=Regex("\\ba las?\\b").find(syntax)?.range?.first
        val end = listOfNotNull(date?.range?.first,timeStart).minOrNull() ?: syntax.length
        draft.title = folded.capture(head.range.last + 1 until end)
          .replace(Regex("\\s+${if (repeats != null) "de" else "(?:para|del?)"}$", RegexOption.IGNORE_CASE), "")
          .removeSurrounding("\"").removeSurrounding("“", "”").removeSurrounding("«", "»")
      }
    }
    val duration = Regex("(?:que dure |durante |y (?:que dure )?)(${CommandDuration.PATTERN})$").find(syntax)
    if (duration != null && !draft.hasHour && (draft.whole || draft.last != null || draft.date.isNotBlank() && EventDays.listed(draft.title)))
      return ConversationResult.Prompt("Un evento de todo el día no lleva duración. Decime a qué hora empieza, o dejalo como está.")
    if (duration != null) { draft.duration = duration.groupValues[1]; draft.end = null }
    val timeSyntax = syntax.substring(0, duration?.range?.first ?: syntax.length).trimEnd()
    val explicitTime = Regex("(?:\\ba las? |^mejor (?:a las? )?)(${ClockTime.PATTERN})(?=$|[ ,.!?])").findAll(timeSyntax)
      // In «mejor los jueves» what follows «mejor» is the day, not an hour.
      .firstOrNull { date == null || it.groups[1]!!.range.first < date.range.first || it.groups[1]!!.range.first > date.range.last }
    val time = explicitTime ?: if (!fresh) {
      Regex("^(?:(?:a |para )?las? )?(${ClockTime.PATTERN})$").matchEntire(timeSyntax)
        ?.takeUnless { ClockTime.isPeriod(it.groupValues[1]) || date != null }
    } else null
    if (time != null) {
      val replacement = time.groupValues[1]
      val oldPeriod = ClockTime.periodOf(draft.time)
      draft.time = if (!fresh && oldPeriod != null && ClockTime.parse(replacement) == ClockTime.Ambiguous) {
        "$replacement $oldPeriod"
      } else replacement
      // «A las 9» answers that it is not of whole days, or gives one day its hour. Several days with an hour are asked.
      if (undecided) draft.last = null
      if (!fresh && (undecided || draft.last == null)) draft.whole = false
    }
    val periodAnswer = ClockTime.reply(input)
    val periodOnly = time == null && ClockTime.isPeriod(periodAnswer)
    if (periodOnly && draft.time.isNotBlank()) {
      draft.time = ClockTime.replacePeriod(draft.time, periodAnswer)
    }
    val consumed=BooleanArray(folded.text.length)
    fun consume(range:IntRange) {range.forEach {if(it in consumed.indices)consumed[it]=true}}
    if(fresh && date!=null)consume(0 until date.range.first)
    date?.let {consume(it.range)}
    time?.let {consume(it.range)}
    duration?.let {consume(it.range)}
    description?.let { consume(it.range) }
    val residue=folded.text.filterIndexed {index,_ -> !consumed[index]}
      .replace(Regex("^(?:mejor|cambia|cambialo)\\s+"), "")
      .replace(Regex("^[,\\s]*(?:y\\s+)?(?:que dure|durante)\\s*$"), "")
      .trim(' ', ',', '.', '!', '?')
    if(residue.isNotBlank() && !periodOnly && !(fresh && date==null))
      return ConversationResult.Prompt("Hay detalles del evento que todavía no puedo representar. Conservé el borrador; indicá fecha, hora y duración sin condiciones adicionales.")
    return finish(draft)
  }

  private val onlyDay = Regex("^(?:(?:no,? )?(?:es )?(?:solo|solamente|nada mas) )(?:(?:el|ese) )?(?:primer dia|dia|primero|([0-9]{1,2}))(?: a las? (${ClockTime.EMBEDDED}))?$|" +
    "^(?:mejor )?el ([0-9]{1,2})(?: a las? (${ClockTime.EMBEDDED}))?$")
  private val wholeAnswer = Regex("^(?:(?:mejor|si,?|no,?|que sea|es|son|de|durante) )*(.+)$")
  private fun answersDays(reply: String): Boolean = EventDays.wholeDay(reply) != null || onlyDay.matches(reply.trimEnd('.', '!', ' ')) ||
    reply.startsWith("solo ") || EventDays(now).range(reply)?.range?.first?.let { it <= "mejor ".length } == true ||
    calendarDraft?.openRange != null && EventDays(now).month(reply)

  /** «Todo el día», «solo el 10», «del 10 al 15 de enero», «enero»: what an answer says of the days; null for any other. */
  private fun daysReply(draft: CalendarDraft, reply: String): ConversationResult? {
    val days = EventDays(now)
    val open = draft.openRange
    val text = if (open != null && days.month(reply)) days.range(open)?.let { open.substring(it.range) + " de " + reply.removePrefix("de ").removePrefix("en ") } ?: return null
      else reply
    val undecided = draft.undecided
    val body = wholeAnswer.matchEntire(text)?.groupValues?.get(1) ?: text
    days.range(text)?.let { range ->
      val rest = text.removeRange(range.range).let { EventDays.wholeDay(it)?.let { whole -> it.removeRange(whole.range) } ?: it }
      if (rest.trim(' ', ',').let { it.isNotEmpty() && it !in setOf("mejor", "es", "si", "no") }) return null
      if (WeekdayRepetition.days(draft.date) != null) return null
      range.problem?.let { problem ->
        draft.openRange = text.takeIf { problem == EventDays.ASK_MONTH }
        return ConversationResult.Prompt(problem)
      }
      draft.openRange = null
      draft.date = ContractDates.forCalendar(range.first.toString()); draft.last = range.last
      // It answers «¿todo el día del 10 al 14, o solo el 10…?»; otherwise the hour already said is asked.
      if (undecided) { draft.time = ""; draft.end = null }
      return finish(draft)
    }
    EventDays.wholeDay(body)?.takeIf { it.range.first == 0 && it.range.last == body.lastIndex }?.let {
      draft.whole = true; draft.time = ""; draft.end = null
      return finish(draft)
    }
    val only = onlyDay.matchEntire(reply) ?: return null
    val first = draft.date.takeIf(String::isNotEmpty)?.let(days::day) ?: return null
    val last = draft.last ?: first
    val number = only.groupValues[1].ifEmpty { only.groupValues[3] }.toIntOrNull()
    // «Solo el 12», of the range that was asked about.
    val chosen = if (number == null) first else generateSequence(first) { it.plusDays(1) }.takeWhile { !it.isAfter(last) }.firstOrNull { it.dayOfMonth == number }
      ?: return null
    draft.date = ContractDates.forCalendar(chosen.toString()); draft.last = null
    only.groupValues[2].ifEmpty { only.groupValues[4] }.takeIf(String::isNotEmpty)?.let { draft.time = it; draft.end = null }
    if (undecided || draft.hasHour) draft.whole = false
    return finish(draft)
  }

  /** «De 15 a 17», «hasta las 17» or «de la tarde» for an event with a range; null for any other reply. */
  private fun rangeReply(draft: CalendarDraft, reply: String): ConversationResult? {
    val said = ClockRange.find(reply)?.takeIf { it.range.first == 0 && it.range.last == reply.lastIndex }
    if (said != null) {
      if (draft.undecided) draft.last = null
      if (draft.last == null) draft.whole = false
      if (said.begin.isNotEmpty()) draft.time = said.begin
      draft.end = said.end.ifEmpty { draft.end.orEmpty() }
      return finish(draft)
    }
    val end = draft.end ?: return null
    val answer = ClockTime.reply(reply)
    if (ClockTime.isPeriod(answer)) {
      val (begin, until) = ClockRange.withPeriod(draft.time, end, answer)
      draft.time = begin
      draft.end = until
      return finish(draft)
    }
    if (end.isEmpty() && draft.time.isNotEmpty() && ClockTime.parse(answer) != ClockTime.Invalid) {
      draft.end = answer
      return finish(draft)
    }
    return null
  }

  private fun finish(draft: CalendarDraft): ConversationResult {
    if (draft.title.isBlank()) return ConversationResult.Prompt("¿Qué título le pongo al evento?")
    if (draft.date.isBlank()) return ConversationResult.Prompt("¿Qué día? Podés decir mañana o una fecha completa.")
    val first = if (draft.last != null || draft.whole || !draft.hasHour && EventDays.listed(draft.title) && WeekdayRepetition.days(draft.date) == null)
      EventDays(now).day(draft.date) ?: return ConversationResult.Prompt(CalendarRequestParser.NO_SUCH_DATE) else null
    if (draft.undecided) return ConversationResult.Prompt(CalendarRequestParser.whichPrompt(first!!, draft.last, draft.time, draft.end))
    if (!draft.hasHour && first == null) return ConversationResult.Prompt(
      if (WeekdayRepetition.days(draft.date) != null) "¿A qué hora? Conservé el título y la fecha." else CalendarRequestParser.HOUR_PROMPT)
    // CalendarRequestParser validates the full date/time, DST and duration before a plan is offered.
    val seconds = CommandDuration.seconds(draft.duration)
      ?: return ConversationResult.Prompt("Indicá una duración válida para el evento.")
    val route = if (first != null) CalendarRequestParser(now).createAllDay(draft.title, first, draft.last ?: first, draft.description)
      else CalendarRequestParser(now).create(draft.title, draft.date, draft.time, seconds, draft.description, draft.end)
    return when (route) {
      is PhoneRoute.Local -> ConversationResult.Plan(listOf(route.command)).also { lastPlan = it.commands }
      is PhoneRoute.Clarify -> ConversationResult.Prompt(
        if (route.prompt == CalendarRequestParser.PERIOD_PROMPT) "¿De la mañana o de la tarde? Conservé los demás datos." else route.prompt)
      is PhoneRoute.Unsupported -> ConversationResult.Prompt(route.message)
      else -> ConversationResult.Prompt("Completá la fecha y hora del evento.")
    }
  }

  companion object {
    internal fun seedDraft(text: String, context: String): DraftPlan? {
      val type = if (context == "volume") "volume" else context
      if (type !in CapabilityCatalog.specs || type == "calendar") return null
      val fields = org.json.JSONObject().put("type", type)
      val normalized = PhoneCommandParser.normalize(text)
      if (type == "volume") fields.put("operation", "SET")
      if (type == "temporary_mode") {
        when {
          "no molestar" in normalized -> fields.put("kind", "DND")
          "volumen" in normalized -> {
            fields.put("kind", "MEDIA_VOLUME")
            Regex("volumen al? (.+?)(?: por ciento|%| durante|$)").find(normalized)?.let {
              PhoneCommandParser.number(it.groupValues[1])?.takeIf { value -> value in 0..100 }?.let { value -> fields.put("percent", value) }
            }
          }
          normalized.startsWith("silencia") -> fields.put("kind", "SILENT")
        }
      }
      if (type == "timer") Regex(" (?:para|llamado) (.+)$", RegexOption.IGNORE_CASE).find(text)?.let { fields.put("label", it.groupValues[1]) }
      if (type == "alarm") {
        val alarmBody = normalized.substringAfter("alarma", normalized.removePrefix("despertame")).trim()
        Regex("^(?:a las? )?([a-z0-9]+)(?::([0-9]{2}))?").find(alarmBody)?.let {
          PhoneCommandParser.number(it.groupValues[1])?.takeIf { hour -> hour in 0..23 }?.let { hour ->
            // Parse the whole source with a provisional period, then remove that period.
            // This obtains minutes/days/label without inventing the missing AM/PM answer.
            val suffix = Regex(" (?:todos los|cada |llamad[ao] |con nombre )").find(normalized)?.range?.first ?: normalized.length
            val completed = normalized.substring(0,suffix) + " de la manana" + normalized.substring(suffix)
            val candidate = (PhoneCommandParser().parse(completed) as? PhoneRoute.Local)?.command as? PhoneCommand.Alarm
            if (candidate != null) {
              val known = PhoneCommandCodec.encode(candidate)
              known.keys().forEach { key -> fields.put(key, known.get(key)) }
            }
            fields.put("hour", hour)
            if (!fields.has("minute") && it.groupValues[2].isNotEmpty()) fields.put("minute", it.groupValues[2].toInt())
            if (it.groupValues[2].isNotEmpty() && Regex("^(?:a las? )?0[0-9]:").containsMatchIn(alarmBody)) fields.put("period", "24H")
          }
        }
      }
      return runCatching { DraftPlan(listOf(CommandDraft("s1", fields))) }.getOrNull()
    }
    private fun maskQuotes(input: String): String {
      var closing: Char? = null
      return input.map { character ->
        val opening = when (character) {
          '"' -> '"'
          '“' -> '”'
          '«' -> '»'
          else -> null
        }
        val masked = closing != null || opening != null
        if (closing == character) closing = null
        else if (closing == null) closing = opening
        if (masked) '_' else character
      }.joinToString("")
    }
    private val requestVerb = Regex("\\b(?:prende|apaga|pone|baja|subi|abri|agenda|llama|lleva|inicia)")
    private fun looksLikeRequest(s: String) = requestVerb.containsMatchIn(s)
    // Compiled once: [splitSteps] runs several times per request (routing, interpretation, the mixed-request check).
    private val stepSeparators = Regex("\\s*[,;]\\s*|\\s+(?:y después|y despues|y luego|después|despues|luego|y)\\s+", RegexOption.IGNORE_CASE)
    // 'y' within quantities, titles and a time is not a separator unless followed by a command-like verb.
    private val stepVerbs = Regex("^(?:pone|poneme|pon|baja|subi|abri|prende|enciende|encende|apaga|inicia|pausa|continua|reinicia|lleva|llevame|llama|agenda|busca|reproduci|compra|envia|borra|activa|desactiva|silencia|mostra|cancela|ejecuta|lanza|usa|abre)(?:le|les|me|lo|la|los|las)?\\b")
    // «Por favor, prendé…» and «Che, bajá…»: a leading courtesy or interjection is not a step of its own.
    private val stepCourtesy = Regex("^(?:(?:por favor|porfa|por fa|che|dale|bueno|a ver|ok|okey|eh)(?: |$))+$")
    /** Split only structural separators outside quotes. An unknown second step remains visible and rejects the plan. */
    fun splitSteps(input: String): List<String> {
      // «Apagá la linterna, digo, prendela»: a correction is one request, never two steps that contradict each other.
      val syntax = maskQuotes(input)
      if (PhoneCommandParser.hasMidCorrection(syntax)) return listOf(input)
      val boundaries = stepSeparators.findAll(input).filter { m ->
        ';' in m.value || stepVerbs.containsMatchIn(PhoneCommandParser.normalize(input.substring(m.range.last + 1)))
      }.filter { m -> syntax.getOrNull(m.range.first) != '_' }
        .filterNot { m -> stepCourtesy.matches(PhoneCommandParser.normalize(input.substring(0, m.range.first))) }.toList()
        // «No encuentro WhatsApp, abrilo», «No hay luz, prendé la linterna»: a first clause that states a negation
        // (not an order, not a prohibition) is the context of the order after it, not a step of its own.
        .let { found ->
          val lead = found.firstOrNull()?.let { input.substring(0, it.range.first) }
          if (lead != null && RequestSafetyPolicy.isNegatedStatement(lead)) found.drop(1) else found
        }
      if (boundaries.isEmpty()) return listOf(input)
      val result = mutableListOf<String>()
      var start = 0
      for (m in boundaries) { result += input.substring(start, m.range.first).trim(); start = m.range.last + 1 }
      result += input.substring(start).trim()
      return result
    }
  }
}
