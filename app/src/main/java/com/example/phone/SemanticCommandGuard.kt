package com.example.phone

import java.util.Calendar

/**
 * Final deterministic check between an interpretation and its execution.
 *
 * It compares the text the user wrote with the proposed commands, whatever produced them: the local grammar,
 * a learned phrase or structure, Gemini Decisions or Groq. No model or network call. Codecs already validate
 * formats and ranges; this checks meaning: every explicit duration, percentage, time, day, repetition, quoted
 * text, step and direction must be represented by the commands, and a device action may not come from a
 * mention inside a search or a message, and no command may be an action the text explicitly prohibits («no abras
 * Spotify»). Conditions and hypotheses are rejected earlier by [RequestSafetyPolicy] at the same entry point.
 * A negation alone is never a reason to reject: only the prohibited action itself is.
 *
 * Only explicit data is enforced. Courtesy, interjections, diminutives and labels are not essential: a command
 * without them still represents the request.
 */
object SemanticCommandGuard {
  sealed interface Verdict {
    data object Accepted : Verdict
    /** The request is understood but a datum is ambiguous; [context] continues the existing clarification. */
    data class NeedsClarification(val prompt: String, val context: String) : Verdict
    data class Rejected(val reason: String, val kind: RejectionReason = RejectionReason.NOT_UNDERSTOOD) : Verdict
  }

  /**
   * Applies the check to a new turn. Continuations of a draft reply to a question and are validated by the
   * draft itself; [InterpretationResult.Direct.learned] and contextual results come from the user's own
   * phrases or the brief operational context, so their payload need not appear in the text, but every
   * explicit datum still must.
   */
  fun review(request: InterpretationRequest, result: InterpretationResult): InterpretationResult {
    if (request.draft != null) return result
    val (commands, grounded) = when (result) {
      is InterpretationResult.Direct -> listOf(result.command) to !(result.learned || result.contextual)
      is InterpretationResult.Plan -> result.commands to true
      else -> return result
    }
    // A plan Decisions reviewed against a condition word is the order without that clause: its steps and data are the
    // order's ([SemanticRefusalReview]); the clause it dropped holds no order by construction.
    val text = (result as? InterpretationResult.Plan)?.takeIf { it.reviewed }
      ?.let { RequestSafetyPolicy.orderWithoutCondition(request.text) } ?: request.text
    val verdict = check(text, commands, request.now, grounded && request.sourceContext == null)
    return when (verdict) {
      Verdict.Accepted -> result
      is Verdict.NeedsClarification -> InterpretationResult.Clarification(verdict.prompt, verdict.context)
      is Verdict.Rejected -> InterpretationResult.Rejected(verdict.reason, verdict.kind)
    }
  }

  fun check(text: String, commands: List<PhoneCommand>, now: Calendar, grounded: Boolean = true): Verdict =
    checkOrder(CourtesyFormulas.strip(text) ?: text, commands, now, grounded)

  /**
   * The part of the check that does not compare data word by word, for a reading of the whole request by a model:
   * [ModelProposalCheck] already compared its data by value (a date or an hour may be written another way) and knows which
   * steps are inside a free text. Quotes, prohibitions, direction, device and repetition are judged here as always.
   */
  internal fun checkReading(text: String, commands: List<PhoneCommand>, now: Calendar): Verdict =
    checkOrder(CourtesyFormulas.strip(text) ?: text, commands, now, grounded = true, byValue = true)

  private fun checkOrder(text: String, commands: List<PhoneCommand>, now: Calendar, grounded: Boolean, byValue: Boolean = false): Verdict {
    if (commands.isEmpty()) return Verdict.Accepted
    val payloads = commands.flatMap(::payloads).map(PhoneCommandParser::normalize)
    fun literal(fact: String) = payloads.any { fact in it }
    val syntax = PhoneCommandParser.normalize(RequestSafetyPolicy.withoutQuotedText(text))

    // The shortcut resolver verifies a quoted name against the catalogue before creating an opaque command.
    // Quoted parameters for every other action still have to survive in the command payload.
    val steps = OperationalContext.withoutDiscourseLead(ConversationSession.splitSteps(text))
    val quotedSteps = if (steps.size == commands.size) steps.zip(commands).filterNot { (step, command) ->
      command is PhoneCommand.Platform && command.action == PlatformAction.EXECUTE_APP_SHORTCUT &&
        ShortcutResolver.explicitTarget(step) != null
    }.map { it.first } else listOf(text)
    for (quote in quotedSteps.flatMap(RequestSafetyPolicy::quotedTexts)) {
      val wanted = PhoneCommandParser.normalize(quote)
      if (wanted.isNotEmpty() && payloads.none { it == wanted || wanted in it })
        return Verdict.Rejected("La interpretación cambió o perdió el texto citado «$quote». No se ejecutó ni se envió.")
    }

    // «No abras Spotify, abrí YouTube»: whoever proposed them, no command may be the action the text forbids.
    val forbidden = RequestSafetyPolicy.prohibitedOrders(text).mapNotNull { order ->
      (PhoneCommandParser { now }.parse(order) as? PhoneRoute.Local)?.command
    }
    if (commands.any { command -> forbidden.any { sameAction(it, command) } } ||
      RequestSafetyPolicy.forbidsStopping(text) && commands.any(::stopsSomething))
      return Verdict.Rejected("Pediste que no se hiciera esa acción. No se ejecutó.", RejectionReason.PROHIBITED)

    // A prohibited clause («No abras Spotify, abrí YouTube») is not a step: nothing has to represent it.
    val orderedSteps = steps.filterNot(RequestSafetyPolicy::isProhibition)
    if (!byValue && commands.size < orderedSteps.size)
      return Verdict.Rejected("La interpretación omitió pasos del pedido. No se ejecutó ninguno; indicá cada acción.")
    val pairs = if (commands.size == orderedSteps.size) orderedSteps.zip(commands) else if (byValue && orderedSteps.size > 1) emptyList()
      else orderedSteps.map { step -> step to null }
    for ((step, paired) in pairs) {
      val stepSyntax = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalize(RequestSafetyPolicy.withoutQuotedText(step)))
      val candidates = paired?.let(::listOf) ?: commands
      if (subjectHead.containsMatchIn(stepSyntax) && TimedNoticeParser.countdown(stepSyntax) == null && candidates.any(::isDeviceEffect))
        return Verdict.Rejected("La acción del teléfono aparece como tema de una búsqueda o un mensaje, no como orden. No se ejecutó.",
          RejectionReason.OUT_OF_SCOPE)
      direction(stepSyntax, candidates)?.let { return Verdict.Rejected(it) }
      foreignTarget(stepSyntax, candidates)?.let { return Verdict.Rejected(it) }
    }

    if (!byValue) for (duration in durations(syntax)) {
      if (literal(duration.phrase) || commands.any { duration.seconds in durationsOf(it) || opaqueTemporal(it) || startsAfter(it, duration.seconds, now) }) continue
      return Verdict.Rejected("La interpretación no conserva la duración o el plazo «${duration.phrase}». " +
        "No se ejecutó; indicá la acción con su duración.")
    }

    if (!byValue) for (percent in percents(syntax)) {
      if (literal(percent.phrase) || commands.any { percentOf(it) == percent.value }) continue
      return Verdict.Rejected("La interpretación cambió o perdió el porcentaje «${percent.phrase}». No se ejecutó.")
    }

    if (!byValue) times(syntax).forEachIndexed { index, time ->
      if (literal(time.phrase) || commands.any(::opaqueTemporal)) return@forEachIndexed
      // The end of an event counts only for a second time or one said as the end («hasta las 17»).
      val fixed = commands.mapNotNull { clockOf(it, now) } +
        if (index > 0 || time.until) commands.mapNotNull { endClockOf(it, now) } else emptyList()
      if (time.named && fixed.isEmpty()) return@forEachIndexed
      when (val parsed = time.clock) {
        is ClockTime.Exact -> if (fixed.none { it.first == parsed.hour && it.second == parsed.minute })
          return Verdict.Rejected("La interpretación cambió o perdió la hora «${time.phrase}». No se ejecutó.")
        ClockTime.Ambiguous -> {
          val hour = time.hour ?: return@forEachIndexed
          if (fixed.none { it.first % 12 == hour % 12 })
            return Verdict.Rejected("La interpretación cambió o perdió la hora «${time.phrase}». No se ejecutó.")
          // A model or phrase chose the period the user did not say. Ask, as the local grammar does.
          // Only «despertame» with an hour from 4 to 11 says it: the grammar's own reading of that step.
          if (commands.any { it is PhoneCommand.Alarm && !isMorningCall(it, orderedSteps, now) ||
              it is PhoneCommand.TemporaryMode && it.deadlineMillis != null })
            return clarifyPeriod(text, now)
        }
        ClockTime.Invalid -> Unit
      }
    }

    if (!byValue) for (day in days(syntax)) {
      val date = (now.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, day.offset) }
      val iso = CalendarSelection.iso(date)
      if (literal(day.phrase) || commands.any(::opaqueTemporal)) continue
      val dated = commands.mapNotNull { dateOf(it, now) }
      val matches = iso in dated || commands.any { it is PhoneCommand.CalendarEvent && it.allDay && iso in AllDay.first(it).toString()..AllDay.last(it).toString() } || day.offset == 0 && commands.any { it is PhoneCommand.Alarm && it.date == null && it.days.isEmpty() }
      if (!matches) return Verdict.Rejected("La interpretación no conserva el día pedido («${day.phrase}»). No se ejecutó.")
    }

    // 1.106.0: the forecast is of the day that was said, whoever read it.
    for (command in commands) {
      if (command !is PhoneCommand.Platform || command.action != PlatformAction.WEATHER_FORECAST) continue
      val said = WeatherDays.named(PhoneCommandParser.normalize(pairs.firstOrNull { it.second === command }?.first ?: text).let { step ->
        // «25 de Mayo» is the town asked for, not a day.
        command.content?.let { step.replace(PhoneCommandParser.normalize(it), " ") } ?: step
      }, now).ifEmpty { continue }
      val days = said.filterIsInstance<WeatherDays.Day.At>().map { it.argument }
      if (days.isEmpty()) return Verdict.Rejected((said.first() as WeatherDays.Day.Not).message, RejectionReason.OUT_OF_SCOPE)
      if (command.argument !in days) return Verdict.Rejected("La interpretación no conserva el día pedido. No se ejecutó.")
    }

    // A repetition inside the alarm's own name («llamada gimnasio los lunes») is not its schedule.
    repetition(syntax)?.takeUnless { literal(checkNotNull(repetitionPhrase.find(syntax)).value) }?.let { wanted ->
      val alarms = commands.filterIsInstance<PhoneCommand.Alarm>()
      if (alarms.isNotEmpty() && alarms.none { it.days.toSet() == wanted } &&
        commands.none { it is PhoneCommand.CalendarEvent && it.days.toSet() == wanted })
        return Verdict.Rejected("La interpretación cambió los días de repetición. No se ejecutó.")
    }

    // An event never loses, gains or changes its repetition (1.97.0), and one Insto cannot keep is never a single event.
    val events = commands.filterIsInstance<PhoneCommand.CalendarEvent>()
    val eventSteps = when {
      events.size == commands.size -> listOf(text to events)
      else -> pairs.mapNotNull { (step, command) -> (command as? PhoneCommand.CalendarEvent)?.let { step to listOf(it) } }
    }
    for ((step, own) in eventSteps) {
      // With its commas: «lunes, miércoles y viernes» are three days.
      val said = FoldedRequest.of(RequestSafetyPolicy.withoutQuotedText(step)).text
      if (own.isEmpty()) continue
      val grammar = CalendarRequestParser { now }
      if (grammar.unsupported(said)) return Verdict.Rejected(EventRepetition.UNSUPPORTED, RejectionReason.UNAVAILABLE)
      // «Reunión de los lunes, mañana a las 18»: the days name the event, as the local grammar reads them.
      val wanted = grammar.repetition(said)?.let { WeekdayRepetition.days(it.value) }
      if (wanted != null && own.none { it.days.toSet() == wanted })
        return Verdict.Rejected("La interpretación perdió o cambió los días en que se repite el evento. No se ejecutó.")
      if (grounded && wanted == null && own.any { it.days.isNotEmpty() })
        return Verdict.Rejected("Pediste un solo evento y la interpretación lo repetía. No se ejecutó.")
      wholeDays(said, own, now, grounded, ::literal)?.let { return it }
    }

    // «El sábado a las 9» is one day, never every Saturday.
    if (grounded && repetition(syntax) == null && oneWeekday.containsMatchIn(syntax) &&
      commands.any { it is PhoneCommand.Alarm && it.days.isNotEmpty() })
      return Verdict.Rejected("Pediste la alarma para un solo día y la interpretación la repetía. No se ejecutó.")

    if (grounded && !byValue) {
      val words = PhoneCommandParser.normalize(text.replace(guillemets, " ")).split(' ').filter(String::isNotEmpty)
      for (command in commands) for (value in groundedPayloads(command)) {
        val missing = significant(value).firstOrNull { token -> token !in fillers && words.none { sameWord(it, token) } }
        if (missing != null)
          return Verdict.Rejected("La propuesta cambió un dato del pedido: «$value» no figura en lo que pediste. No se ejecutó.")
      }
    }
    return Verdict.Accepted
  }

  /**
   * 1.114.0: several days or a whole one are never turned into an hour of one of them, whoever read the event, and no
   * event takes whole days that nobody said.
   */
  private fun wholeDays(said: String, events: List<PhoneCommand.CalendarEvent>, now: Calendar, grounded: Boolean, literal: (String) -> Boolean): Verdict? {
    val range = EventDays { now.clone() as Calendar }.range(said)?.takeUnless { literal(said.substring(it.range)) }
    val whole = EventDays.wholeDay(said)?.takeUnless { literal(it.value) }
    range?.problem?.let { return Verdict.NeedsClarification(it, "calendar") }
    if (range != null && events.none { it.allDay && AllDay.first(it) == range.first && AllDay.last(it) == range.last })
      return Verdict.Rejected("La interpretación cambió o perdió los días del evento («${said.substring(range.range)}»). No se ejecutó.")
    if (whole != null && events.none { it.allDay }) return Verdict.Rejected("La interpretación perdió que el evento es de todo el día. No se ejecutó.")
    if (grounded && range == null && events.any { it.allDay && AllDay.first(it) != AllDay.last(it) })
      return Verdict.Rejected("No pude comprobar los días del evento. Decilos así: del 10 al 14 de enero. No se ejecutó.")
    if (grounded && range == null && whole == null && events.any { it.allDay && !EventDays.listed(it.title) })
      return Verdict.Rejected("Falta la hora del evento, o decir que es de todo el día. No se ejecutó.")
    return null
  }

  private fun isMorningCall(alarm: PhoneCommand.Alarm, steps: List<String>, now: Calendar): Boolean = steps.any { step ->
    val parser = PhoneCommandParser { now.clone() as Calendar }
    val own = (step.takeIf(parser::isWakeUp)?.let(parser::parse) as? PhoneRoute.Local)?.command as? PhoneCommand.Alarm
    own != null && own.hour == alarm.hour && own.minute == alarm.minute
  }

  private fun clarifyPeriod(text: String, now: Calendar): Verdict {
    val local = PhoneCommandParser { now.clone() as Calendar }.parse(text)
    if (local is PhoneRoute.Clarify) {
      val dated = local.context == "alarm" && SemanticCommandGuardPatterns.r1
        .containsMatchIn(PhoneCommandParser.normalize(text).replace("de la manana", ""))
      return Verdict.NeedsClarification(local.prompt, if (dated) "intent:alarm" else local.context)
    }
    return Verdict.Rejected("¿De la mañana o de la tarde? Repetí el pedido con el período o una hora como 17:30. No se ejecutó.")
  }

  // ---- Explicit facts in the text -------------------------------------------------------------------------

  internal data class Duration(val phrase: String, val seconds: Int)
  internal data class Percent(val phrase: String, val value: Int)
  /** [until]: said as an end («hasta las 17»). [named]: «mediodía» or «medianoche», which may also be mere text. */
  internal data class Time(val phrase: String, val clock: ClockTime, val hour: Int?, val until: Boolean = false, val named: Boolean = false)
  internal data class Day(val phrase: String, val offset: Int)

  private const val NUMBER = "(?:[0-9]+|[a-z]+(?: y [a-z]+)?)"
  private val durationPhrase = Regex("\\b(${CommandDuration.PATTERN})(?![a-z0-9])")
  private val explicitPercent = Regex("\\b($NUMBER) ?(?:%|por ciento)")
  private val contextualPercent = Regex("\\b(?:al?|en) ($NUMBER)\\b(?! ?(?:%|por ciento|horas?|minutos?|segundos?|de la|y media|y cuarto|:))")
  private val levelTopic = Regex("\\b(?:volumen|sonido|brillo)\\b")
  private val clockPhrase = Regex("\\b(?:a|para|hasta|desde|de) (?:las?) (${ClockTime.PATTERN})|\\b(?:al|el|a|para|hasta|a la|hasta la|para la) (?=mediodia\\b|medianoche\\b)([a-z]+)")
  private val dayPhrase = Regex("\\b(pasado manana|manana|hoy)\\b")

  internal fun durations(syntax: String): List<Duration> = durationPhrase.findAll(syntax).mapNotNull { match ->
    val phrase = match.groupValues[1].trim().removeSuffix(" y").trim()
    CommandDuration.seconds(phrase)?.let { Duration(phrase, it) }
  }.toList()

  internal fun percents(syntax: String): List<Percent> {
    val explicit = explicitPercent.findAll(syntax).mapNotNull { match ->
      PhoneCommandParser.number(match.groupValues[1])?.takeIf { it in 0..100 }?.let { Percent(match.value.trim(), it) }
    }.toList()
    if (explicit.isNotEmpty() || !levelTopic.containsMatchIn(syntax)) return explicit
    return contextualPercent.findAll(syntax).mapNotNull { match ->
      PhoneCommandParser.number(match.groupValues[1])?.takeIf { it in 0..100 }?.let { Percent(match.groupValues[1], it) }
    }.toList()
  }

  internal fun times(syntax: String): List<Time> = clockPhrase.findAll(syntax).mapNotNull { match ->
    match.groupValues[2].takeIf(String::isNotEmpty)?.let { name ->
      return@mapNotNull Time(name, ClockTime.parse(name), ClockTime.shown(name)?.first, match.value.startsWith("hasta "), named = true)
    }
    // «hasta las 23 y un temporizador…», «a las 8 y apagá…»: the conjunction starts another clause, not minutes.
    val full = match.groupValues[1].trim().replace(SemanticCommandGuardPatterns.r2, "")
    listOf(full, full.substringBefore(" y "), full.substringBefore(" menos ")).distinct().firstNotNullOfOrNull { phrase ->
      val clock = ClockTime.parse(phrase)
      if (clock == ClockTime.Invalid) null
      else Time(phrase, clock, ClockTime.shown(phrase)?.first, match.value.startsWith("hasta "))
    }
  }.toList()

  internal fun days(syntax: String): List<Day> {
    // «de la mañana» is a period, not a day.
    val masked = syntax.replace(SemanticCommandGuardPatterns.r3, " ")
    return dayPhrase.findAll(masked).map { match ->
      Day(match.value, when (match.value) { "pasado manana" -> 2; "manana" -> 1; else -> 0 })
    }.toList()
  }

  private val repetitionPhrase = Regex("(?<![a-z0-9])(?<!\\b(?:menos|salvo|excepto) )${WeekdayRepetition.PATTERN}")
  private val oneWeekday = Regex("\\b(?:el|este|proximo) (?:domingo|lunes|martes|miercoles|jueves|viernes|sabado)\\b")

  internal fun repetition(syntax: String): Set<Int>? = repetitionPhrase.find(syntax)?.let { WeekdayRepetition.days(it.value) }

  // ---- What the commands represent ------------------------------------------------------------------------

  private fun payloads(command: PhoneCommand): List<String> = when (command) {
    is PhoneCommand.Platform -> if (InstinctCapabilities.isOmniremote(command)) emptyList()
      else listOfNotNull(command.argument, command.content)
    is PhoneCommand.Timer -> listOf(command.label)
    is PhoneCommand.Alarm -> listOf(command.label)
    is PhoneCommand.CalendarEvent -> listOfNotNull(command.title, command.description)
    is PhoneCommand.YouTubeSearch -> listOf(command.query)
    is PhoneCommand.SpotifySearch -> listOf(command.query)
    is PhoneCommand.MusicSearch -> listOfNotNull(command.query, command.artist, command.title, command.album)
    is PhoneCommand.MapSearch -> listOf(command.query)
    is PhoneCommand.Navigate -> listOf(command.destination)
    is PhoneCommand.Dial -> listOf(command.target)
    is PhoneCommand.OpenApp -> listOf(command.name)
    is PhoneCommand.SavePlace -> listOf(command.address)
    is PhoneCommand.Notes, is PhoneCommand.Reminder -> StoreCommands.texts(command)
    else -> emptyList()
  }.filter(String::isNotBlank)

  /** Free text a provider copies from the request: it may not introduce words the user did not say. */
  private fun groundedPayloads(command: PhoneCommand): List<String> = when (command) {
    is PhoneCommand.YouTubeSearch -> listOf(command.query)
    is PhoneCommand.SpotifySearch -> listOf(command.query)
    is PhoneCommand.MusicSearch -> listOfNotNull(command.query, command.artist, command.title, command.album)
    is PhoneCommand.MapSearch -> listOf(command.query)
    is PhoneCommand.Navigate -> listOf(command.destination)
    is PhoneCommand.OpenApp -> listOf(command.name)
    is PhoneCommand.Platform -> when {
      command.action !in messageActions -> emptyList()
      // A recipient by name must be the one the user said, never one the provider proposed.
      (command.action == PlatformAction.MESSAGE_SEND || command.action == PlatformAction.MESSAGE_REPLY) &&
        command.argument?.let(PhoneNumbers::canonical) == null ->
        listOfNotNull(command.argument, command.content)
      else -> listOfNotNull(command.content)
    }
    else -> emptyList()
  }

  private val messageActions = setOf(PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.TEXT_SHARE)

  /** Calendar and weather queries carry their own validated time structure; the forecast's day is checked apart. */
  private fun opaqueTemporal(command: PhoneCommand): Boolean = command is PhoneCommand.Platform &&
    (command.action in CalendarSelection.actions || command.action == PlatformAction.WEATHER_RAIN || command.action == PlatformAction.WEATHER_FORECAST ||
      command.action == PlatformAction.WEATHER_TEMPERATURE || command.action == PlatformAction.WEATHER_LOCATION || command.action == PlatformAction.CALENDAR_AGENDA)

  private fun durationsOf(command: PhoneCommand): List<Int> = when (command) {
    is PhoneCommand.Timer -> listOf(command.seconds)
    // What is added, and the length that names the timer («sumale 5 minutos al timer de 10 minutos»).
    is PhoneCommand.TimerControl -> listOfNotNull(command.seconds.takeIf { it > 0 },
      CommandDuration.seconds(PhoneCommandParser.normalize(command.label)))
    is PhoneCommand.Media -> listOfNotNull(command.seconds.takeIf { it > 0 })
    is PhoneCommand.Scene -> listOfNotNull(command.seconds.takeIf { it > 0 && command.until == null })
    // 1.48.0: «hasta que…» carries its cap, not a duration the person said.
    is PhoneCommand.TemporaryMode -> listOfNotNull(command.seconds.takeIf { command.deadlineMillis == null && command.until == null })
    is PhoneCommand.CalendarEvent -> if (command.allDay) emptyList() else listOf(((command.endMillis - command.beginMillis) / 1000).toInt())
    else -> emptyList()
  }

  /** «Despertame en 20 minutos»: the alarm that rings then, give or take the minute between reading and checking. */
  private fun startsAfter(command: PhoneCommand, seconds: Int, now: Calendar): Boolean =
    command is PhoneCommand.Alarm && command.days.isEmpty() && listOf(0, -60, 60).any { slack ->
      RelativeAlarm.at(now, seconds + slack)?.let { it.hour == command.hour && it.minute == command.minute } == true
    }

  private fun percentOf(command: PhoneCommand): Int? = when (command) {
    is PhoneCommand.Volume -> if (command.operation == VolumeOp.SET) command.percent else command.points.takeIf { it > 0 }
    is PhoneCommand.TemporaryMode -> command.percent.takeIf { command.kind == ModeKind.MEDIA_VOLUME }
    is PhoneCommand.Platform -> if (command.action == PlatformAction.INSTINCT_CAPABILITY && command.argument == "omniremote_volume")
      runCatching { InstinctCapabilities.platform(command).second.getInt("percent") }.getOrNull() else command.percent
    else -> null
  }

  private fun local(millis: Long, now: Calendar) = (now.clone() as Calendar).apply { timeInMillis = millis }

  private fun clockOf(command: PhoneCommand, now: Calendar): Pair<Int, Int>? = when (command) {
    is PhoneCommand.Alarm -> command.hour to command.minute
    is PhoneCommand.TemporaryMode -> command.deadlineMillis?.takeIf { command.until == null }?.let { local(it, now) }
      ?.let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) }
    is PhoneCommand.CalendarEvent -> command.takeUnless { it.allDay }?.let { local(it.beginMillis, now) }?.let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) }
    else -> null
  }

  private fun endClockOf(command: PhoneCommand, now: Calendar): Pair<Int, Int>? = (command as? PhoneCommand.CalendarEvent)
    ?.takeUnless { it.allDay }?.let { local(it.endMillis, now) }?.let { it.get(Calendar.HOUR_OF_DAY) to it.get(Calendar.MINUTE) }

  private fun dateOf(command: PhoneCommand, now: Calendar): String? = when (command) {
    is PhoneCommand.Alarm -> command.date
    is PhoneCommand.TemporaryMode -> command.deadlineMillis?.takeIf { command.until == null }?.let { CalendarSelection.iso(local(it, now)) }
    is PhoneCommand.CalendarEvent -> if (command.allDay) AllDay.first(command).toString() else CalendarSelection.iso(local(command.beginMillis, now))
    else -> null
  }

  private fun stopsSomething(command: PhoneCommand): Boolean =
    command is PhoneCommand.Stopwatch && command.operation in setOf(StopwatchOp.PAUSE, StopwatchOp.RESET) ||
      command is PhoneCommand.Media && command.operation in setOf(MediaOp.PAUSE, MediaOp.STOP)

  private fun sameAction(forbidden: PhoneCommand, proposed: PhoneCommand): Boolean = forbidden == proposed ||
    forbidden is PhoneCommand.OpenApp && proposed is PhoneCommand.OpenApp &&
    PhoneCommandParser.normalize(forbidden.name) == PhoneCommandParser.normalize(proposed.name)

  private fun isDeviceEffect(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Torch, is PhoneCommand.Volume, is PhoneCommand.TemporaryMode, PhoneCommand.EndMode,
    is PhoneCommand.Timer, is PhoneCommand.Alarm -> true
    // 1.106.0: «mostrame el cronómetro» is a query: it does not start it.
    is PhoneCommand.Stopwatch -> command.operation != StopwatchOp.STATUS
    is PhoneCommand.Media -> command.operation != MediaOp.STATUS
    is PhoneCommand.Platform -> InstinctCapabilities.isOmniremote(command) || command.action in setOf(PlatformAction.DND_ON, PlatformAction.DND_OFF,
      PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON, PlatformAction.BRIGHTNESS)
    else -> false
  }

  /** Lead verbs whose object is a topic or a text, never an order for the device. Matched after [PhoneCommandParser.canonicalRequest]. */
  private val subjectHead = Regex("^(?:me )?(?:busca|encontra|mostra|lee|manda(?:le|les)?|envia(?:le|les)?|escrib[ie](?:le|les|me)?|" +
    "redacta|comparti|decime|deci(?:le|les)?|conta(?:le|les|me)?|pregunta(?:le|les)?|explica(?:le|me)?)\\b")

  /** The direction the user said must survive: «apagá» is never Torch(true), «bajá» is never Volume(UP). */
  private fun direction(step: String, commands: List<PhoneCommand>): String? {
    val off = SemanticCommandGuardPatterns.r5.containsMatchIn(step)
    val on = SemanticCommandGuardPatterns.r6.containsMatchIn(step)
    // «Dejá de iluminar» stops the light even without «apagá».
    val stop = SemanticCommandGuardPatterns.r7.containsMatchIn(step)
    for (command in commands) when (command) {
      is PhoneCommand.Torch -> if (stop && !on && command.enabled && torchTarget.containsMatchIn(step))
        return "La interpretación invirtió la acción sobre la linterna. No se ejecutó."
      else if ("linterna" in step && (off && !on && command.enabled || on && !off && !command.enabled))
        return "La interpretación invirtió la acción sobre la linterna. No se ejecutó."
      is PhoneCommand.Volume -> if (SemanticCommandGuardPatterns.r8.containsMatchIn(step)) {
        val down = SemanticCommandGuardPatterns.r9.containsMatchIn(step)
        val up = SemanticCommandGuardPatterns.r10.containsMatchIn(step)
        if (command.operation == VolumeOp.UP && down && !up || command.operation == VolumeOp.DOWN && up && !down)
          return "La interpretación invirtió el cambio de volumen. No se ejecutó."
      }
      is PhoneCommand.Platform -> if ("no molestar" in step && (
          command.action == PlatformAction.DND_ON && off && !on || command.action == PlatformAction.DND_OFF && on && !off))
        return "La interpretación invirtió el modo No molestar. No se ejecutó."
      else -> Unit
    }
    return null
  }

  private val torchTarget = Regex("\\b(?:linterna|luz|luces|ilumin[a-z]*|flash|oscur[a-z]*)\\b")
  private val volumeTarget = Regex("\\b(?:volumen|sonido|musica|audio|parlante|fuerte|bajito|baj[a-z]*|sub[a-z]*)\\b")
  private val otherDevice = Regex("\\b(?:wifi|wi fi|bluetooth|datos moviles|modo avion|brillo|alarmas?|timers?|temporizador(?:es)?|cronometro|no molestar|camara|linterna|volumen|sonido)\\b")

  /**
   * A torch or volume proposal from a step that explicitly names another device, and not its own, is a different
   * action: «apagá el wifi» is never the torch. Paraphrases that name no device («necesito luz») are unaffected.
   */
  private fun foreignTarget(step: String, commands: List<PhoneCommand>): String? {
    val named = otherDevice.findAll(step).map { it.value }.toSet()
    if (named.isEmpty()) return null
    for (command in commands) when (command) {
      is PhoneCommand.Torch -> if (!torchTarget.containsMatchIn(step) && named.any { it != "linterna" })
        return "La interpretación eligió la linterna, pero el pedido nombra otro dispositivo. No se ejecutó."
      is PhoneCommand.Volume -> if (!volumeTarget.containsMatchIn(step) && named.none { it == "volumen" || it == "sonido" })
        return "La interpretación eligió el volumen, pero el pedido nombra otro dispositivo. No se ejecutó."
      else -> Unit
    }
    return null
  }

  /**
   * Generic words a provider may add to a query without changing its object: «farmacias por acá» → «farmacias
   * cerca». A new name, place or topic is not in this list and is rejected.
   */
  internal val fillers = setOf("cerca", "cercana", "cercanas", "cercano", "cercanos", "abierta", "abiertas", "abierto",
    "abiertos", "zona", "ahora", "musica", "cancion", "canciones", "temas", "album", "videos", "video", "playlist",
    "aplicacion", "app")

  private val stopwords = setOf("para", "como", "sobre", "desde", "hasta", "este", "esta", "esto", "algo", "unos", "unas",
    "with", "that", "this", "the")

  /** «Otra vez» between guillemets is the same words as without them. */
  private val guillemets = Regex("[«»“”]")

  internal fun significant(value: String) = PhoneCommandParser.normalize(value).split(' ')
    .filter { it.length >= 4 && it !in stopwords }

  /** Tolerates inflection and transcription variants (gender, number, a dropped accent) but not another word. */
  private fun sameWord(a: String, b: String): Boolean {
    if (a == b) return true
    val common = a.zip(b).takeWhile { (x, y) -> x == y }.size
    return common >= 5 || common >= minOf(a.length, b.length) && minOf(a.length, b.length) >= 4
  }
}

/** Patterns used inside functions, compiled once instead of on every call. */
private object SemanticCommandGuardPatterns {
  val r1 = Regex("\\b(?:hoy|manana|(?:el|este|proximo) (?:domingo|lunes|martes|miercoles|jueves|viernes|sabado))\\b")
  val r2 = Regex(" y (?:un|una|uno)\\b.*$")
  val r3 = Regex("\\b(?:de|por|a) la manana\\b")
  val r5 = Regex("\\b(?:apag|desactiv)[a-z]*\\b")
  val r6 = Regex("\\b(?:prend|encend|enciend|activ)[a-z]*\\b")
  val r7 = Regex("\\bdeja(?:me)? de\\b")
  val r8 = Regex("\\b(?:volumen|sonido)\\b")
  val r9 = Regex("\\b(?:baj|reduc)[a-z]*\\b")
  val r10 = Regex("\\b(?:sub|aument)[a-z]*\\b")
}
