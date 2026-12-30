package com.example.phone

import java.time.LocalDate
import java.time.temporal.ChronoUnit
import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject

/**
 * What of a model's proposal holds (docs/INTERPRETACION-HIBRIDA.md, «Validación»). The model reads; this decides. Data
 * are compared by value, not by spelling: «el 28», «en dos semanas» or «esta noche a las 9» may come back as a date and a
 * 24-hour time. Every text and name must be in the words said; a quantity or an hour nobody said is taken out and asked,
 * never kept; an hour that could be of the morning or the afternoon is asked; and any datum or order of the request
 * that no step carries is said, and then nothing runs. Pure: no Android, network nor model.
 */
internal class ModelProposalCheck(private val request: InterpretationRequest) {
  sealed interface Verdict {
    data class Holds(val plan: DraftPlan, val commands: List<PhoneCommand>) : Verdict
    /** Data the person did not say; [plan] keeps what they did. */
    data class Asks(val plan: DraftPlan) : Verdict
    /** [parts]: what of the request nothing in [understood] does. */
    data class Partial(val understood: List<String>, val parts: List<String>) : Verdict
    data class Refused(val message: String, val reason: RejectionReason = RejectionReason.NOT_UNDERSTOOD) : Verdict
  }

  private val now = request.now
  private val zone = now.timeZone.toZoneId()
  private val today: LocalDate = java.time.Instant.ofEpochMilli(now.timeInMillis).atZone(zone).toLocalDate()

  /** The turn, and what it completes: a draft's own data were already said. */
  private val spoken = request.text
  /** The request itself for the phone's own grammar of days and rhythms, never a quoted text. */
  private val spokenDays = FoldedRequest.of(RequestSafetyPolicy.withoutQuotedText(spoken)).text
  private val source = listOfNotNull(request.text, request.sourceContext?.text, request.draft?.steps?.joinToString(" ") { values(it.json()) }).joinToString(" . ")
  private val said = PhoneCommandParser.normalizeForClock(source)
  private val words = PhoneCommandParser.normalize(source).split(' ').filter(String::isNotEmpty)
  private val numbers: Set<Int> = Regex("[0-9]+").findAll(said).mapNotNull { it.value.toIntOrNull() }.toSet() +
    words.indices.flatMap { i -> listOfNotNull(PhoneCommandParser.number(words[i]),
      words.getOrNull(i + 2)?.takeIf { words[i + 1] == "y" }?.let { PhoneCommandParser.number("${words[i]} y $it") }) }

  fun check(proposed: DraftPlan, declared: List<String>): Verdict {
    for (step in proposed.steps) invented(step)?.let {
      return Verdict.Refused("La propuesta cambió un dato del pedido: «$it» no figura en lo que pediste. No se ejecutó.")
    }
    val settled = try { paceHours(proposed.steps).let { paced -> ownHours(proposed.steps.map { paced[it.id] ?: settle(it) }) } } catch (unusable: UnusableDatum) { return Verdict.Refused(unusable.message!!) }
    val plan = proposed.copy(steps = settled)
    val texts = settled.flatMap { texts(it.json()) }
    val outside = without(spoken, texts)
    // What only an outer order may hold: a condition nobody keeps, a quote or a hypothesis taken as an order.
    RequestSafetyPolicy.executionCondition(outside)?.let { return Verdict.Refused(it.message, it.reason) }
    RequestSafetyPolicy.refusal(outside)?.takeIf { it.nature != RefusalNature.CONDITION && !(it.nature == RefusalNature.PROHIBITION && settled.isNotEmpty() && prohibitionElsewhere(outside)) }
      ?.let { return Verdict.Refused(it.message, it.reason) }
    val commands = try { settled.map { it.complete(now) } } catch (unusable: UnusableDatum) { return Verdict.Refused(unusable.message!!) }
    val lost = if (request.draft != null) emptyList() else lost(settled, texts)
    val parts = (declared.filterNot { part -> texts.any { PhoneCommandParser.normalize(part) in PhoneCommandParser.normalize(it) } } + lost).distinctBy(PhoneCommandParser::normalize)
    if (parts.isNotEmpty()) return Verdict.Partial(settled.zip(commands).map { (step, command) -> command?.let { PhoneCommandCodec.summary(it) } ?: label(step) }, parts)
    if (request.draft == null) commands.filterNotNull().takeIf { it.size == commands.size }?.let { complete ->
      when (val verdict = SemanticCommandGuard.checkReading(request.text, complete, now)) {
        is SemanticCommandGuard.Verdict.Rejected -> return Verdict.Refused(verdict.reason, verdict.kind)
        is SemanticCommandGuard.Verdict.NeedsClarification -> return Verdict.Refused(verdict.prompt)
        SemanticCommandGuard.Verdict.Accepted -> Unit
      }
    }
    if (commands.size > 1 && commands.any { (it as? PhoneCommand.Reminder)?.order is ReminderOrder.Event })
      return Verdict.Refused("${EventReminders.ALONE} No hice nada.")
    return if (commands.all { it != null }) Verdict.Holds(plan, commands.filterNotNull()) else Verdict.Asks(plan)
  }

  /** «No abras Spotify, abrí YouTube»: the clause that prohibits asks for nothing; the guard keeps it from being done. */
  private fun prohibitionElsewhere(outside: String) = ConversationSession.splitSteps(outside).any { !RequestSafetyPolicy.isProhibition(it) }

  private fun label(step: CommandDraft): String = texts(step.json()).joinToString(" · ").ifEmpty { CapabilityCatalog.parameterChoices[step.type] ?: step.type }

  // ---- Words ------------------------------------------------------------------------------------------------------

  /** The fields whose value the contract sets, never the person's words. */
  private val scalars = setOf("type", "date", "lastDate", "time", "from", "until", "at", "orAt", "newDate", "newTime", "period", "operation", "mode", "kind",
    "action", "app", "packageName", "alias", "times")

  private fun texts(o: JSONObject): List<String> = o.keys().asSequence().filter { it !in scalars && !(it == "query" && o.optString("type") == "weather") }.flatMap { name ->
    when (val value = o.get(name)) {
      is String -> sequenceOf(value)
      is JSONArray -> (0 until value.length()).asSequence().mapNotNull { value.get(it) as? String }
      else -> emptySequence()
    }
  }.filter(String::isNotBlank).toList()

  private fun values(o: JSONObject): String = o.keys().asSequence().filter { it != "type" }.joinToString(" . ") { o.get(it).toString() }

  /** The first text with a word or a number the person did not say, or null. */
  private fun invented(step: CommandDraft): String? = texts(step.json()).firstOrNull { text ->
    SemanticCommandGuard.significant(text).any { token -> token !in SemanticCommandGuard.fillers && words.none { alike(it, token) } } ||
      Regex("[0-9]+").findAll(text).any { it.value.toIntOrNull() !in numbers } ||
      // A short name has no long word to compare: it must be one of those said («Ana», «pan»).
      SemanticCommandGuard.significant(text).isEmpty() && PhoneCommandParser.normalize(text).split(' ').filter { it.length > 1 }.any { it !in words }
  }

  /** The same word in another form: gender, number, person («llegue», «llego»). */
  private fun alike(a: String, b: String) = a == b || a.zip(b).takeWhile { (x, y) -> x == y }.size.let { it >= 4 && it >= minOf(a.length, b.length) - 3 }

  /** [text] without [parts], found by their words whatever the accents or punctuation. */
  private fun without(text: String, parts: List<String>): String = parts.sortedByDescending(String::length).fold(text) { rest, part ->
    val tokens = PhoneCommandParser.normalize(part).split(' ').filter(String::isNotEmpty)
    if (tokens.isEmpty()) return@fold rest
    val found = Regex("(?<![a-z0-9])" + tokens.joinToString("[^a-z0-9]+") { Regex.escape(it) } + "(?![a-z0-9])").find(CompoundRequestParser.fold(rest)) ?: return@fold rest
    // The word that introduces a kept condition or a said text goes with it.
    val lead = Regex("(?:\\b(?:cuando|cada vez que|la proxima vez que|al)\\s+)$").find(CompoundRequestParser.fold(rest.substring(0, found.range.first)))
    rest.substring(0, lead?.range?.first ?: found.range.first) + " " + rest.substring(found.range.last + 1)
  }.trim()

  // ---- Quantities, hours and dates --------------------------------------------------------------------------------

  /** [step] without the quantities and hours nobody said, and with an ambiguous hour left as said, to ask. */
  private fun settle(step: CommandDraft): CommandDraft {
    val o = step.json()
    val previous = request.draft?.steps?.firstOrNull { it.id == step.id }?.json()
    fun mine(name: String) = o.has(name) && previous?.opt(name)?.toString() != o.get(name).toString()
    if (mine("seconds") && !(o.optString("type") == "scene" && o.optInt("seconds") == 0) && !saidSeconds(o.getInt("seconds"))) o.remove("seconds")
    if (o.optString("type") == "reminder_event" && mine("minutes") && o.getInt("minutes") > 0 && !saidSeconds(o.getInt("minutes") * 60))
      throw UnusableDatum("La interpretación cambió cuánto antes avisarte. No hice nada.")
    if (mine("durationSeconds") && !saidSeconds(o.getInt("durationSeconds"))) {
      val span = endsSaid(o)
      if (span == null) o.remove("durationSeconds")
    }
    for (name in listOf("percent", "points")) if (mine(name) && !saidLevel(o.getInt(name))) o.remove(name)
    if (mine("forDays") && o.getInt("forDays") !in numbers && !Regex("\\b(?:semana|mes)").containsMatchIn(said)) o.remove("forDays")
    if (o.optString("type") == "alarm") { if (mine("hour") || mine("minute")) settleAlarm(o) }
    else for (name in listOf("time", "at", "orAt", "newTime")) if (mine(name)) settleTime(o, name)
    if (o.optString("type") == "reminder") {
      if (mine("times")) settleTimes(o)
      if (mine("monthDay") && o.getInt("monthDay") != monthly?.day) throw UnusableDatum(
        if (monthly != null && monthly.day == null) "${TimeReminderParser.ASK_MONTH_DAY} Pedilo completo; no guardé nada." else "La interpretación cambió qué día del mes avisarte. No guardé nada.")
      // Which month comes first is the phone's to say.
      if (o.has("monthDay")) o.remove("date")
    }
    if (o.has("days") && mine("days")) {
      val wanted = repetitionSaid().takeIf(String::isNotEmpty)?.let(WeekdayRepetition::days)
      val given = List(o.getJSONArray("days").length()) { i -> o.getJSONArray("days").getInt(i) }.toSet()
      if (wanted == null || wanted != given && o.optString("type") == "reminder")
        throw UnusableDatum("La interpretación cambió los días de repetición. No se ejecutó.")
    }
    // «Próximos» narrows a query to one event: only when it was asked.
    if (mine("next") && !Regex("\\b(?:proxim|sigu|primer|despues)").containsMatchIn(said)) o.remove("next")
    // An app nobody named is the phone's choice, as always.
    if (mine("app") && MediaApp.entries.none { it.name == o.getString("app") && named(it) }) o.remove("app")
    if (mine("packageName") && MediaApp.entries.none { it.packageName == o.getString("packageName") && named(it) }) o.remove("packageName")
    if (o.optString("type") == "calendar" && request.draft == null) settleDays(o)
    settleDate(o, ::mine)
    settleMove(o, ::mine)
    return CommandDraft(step.id, o)
  }

  /** Each of the other hours must have been said; one without its half of the day is left as said, to ask. */
  private fun settleTimes(o: JSONObject) {
    val times = o.getJSONArray("times")
    o.put("times", JSONArray(List(times.length()) { times.getString(it) }.map { said ->
      val time = ClockTime.parse(ClockTime.reply(said)) as? ClockTime.Exact
      when (time?.let { saidClock(it.hour, it.minute) }) {
        true -> said
        false -> spokenTime(time)
        null -> throw UnusableDatum("La interpretación cambió las horas del recordatorio. No guardé nada.")
      }
    }))
  }

  /**
   * 1.114.0: «cada 8 horas» is only a way of saying hours, and the phone works them out from the words said: whatever
   * hours a model wrote, the reminder takes these. Only when one reminder can be the one that repeats.
   */
  private val pace: ReminderRhythm.Every? = if (request.draft != null) null else ReminderRhythm.findEvery(spokenDays)
  private val monthly: ReminderRhythm.Monthly? = ReminderRhythm.findMonthly(spokenDays)

  private fun paceHours(steps: List<CommandDraft>): Map<String, CommandDraft> {
    val said = pace ?: return emptyMap()
    val phrase = spokenDays.substring(said.range)
    val reminders = steps.filter { it.type == "reminder" }
    if (reminders.isEmpty() || reminders.any { phrase in PhoneCommandParser.normalize(it.json().optString("text")) }) return emptyMap()
    val step = reminders.singleOrNull() ?: reminders.singleOrNull { it.json().has("times") }
      ?: throw UnusableDatum("No pude saber cuál de los recordatorios se repite «$phrase». Pedilos de a uno. No guardé nada.")
    val days = repetitionSaid().let { if (it.isEmpty()) "" else "$it " }
    val away = if (said.from == null) ReminderRhythm.spanAtEnd(spokenDays.substring(said.range.last + 1).trimEnd('.', '!', ' ')) else null
    val hours = away?.let { (at, _, _) -> " " + spokenDays.substring(said.range.last + 1).substring(at) }.orEmpty()
    return when (val read = TimeReminderParser { now.clone() as java.util.Calendar }.parse("recordame $days$phrase$hours tomar agua")) {
      is TimeReminderRequest.Create -> (read.draft as TimeReminderDraft).let { draft -> mapOf(step.id to CommandDraft(step.id, step.json().apply {
        put("time", draft.time.canonical()); put("times", JSONArray(rotated(draft))); put("days", JSONArray(draft.days.sorted())); put("date", draft.date.toString())
        remove("monthDay")
      })) }
      is TimeReminderRequest.Unclear -> throw UnusableDatum(read.message)
      else -> throw UnusableDatum("¿Desde qué hora «$phrase»? Decime si es de la mañana o de la tarde. No guardé nada.")
    }
  }

  /** The hours after the first one, in the order they come. */
  private fun rotated(draft: TimeReminderDraft): List<String> = draft.times.map { it.canonical() }.let { all -> all.indexOf(draft.time.canonical()).let { all.drop(it + 1) + all.take(it) } }

  /**
   * «Agendá dentista el jueves a las 15 y recordame llevar los estudios»: the hour is the event's. A reminder whose own
   * order says none does not borrow it; it is asked.
   */
  private fun ownHours(steps: List<CommandDraft>): List<CommandDraft> {
    if (request.draft != null || steps.size < 2) return steps
    val events = steps.map { it.json() }.filter { it.optString("type") == "calendar" }.map { it.optString("time") }
    val spokenWords = PhoneCommandParser.normalizeForClock(spoken)
    return steps.map { step ->
      val o = step.json()
      if (o.optString("type") != "reminder" || !o.has("time") || o.getString("time") !in events) return@map step
      val text = spokenWords.indexOf(PhoneCommandParser.normalizeForClock(o.optString("text"))).takeIf { it > 0 } ?: return@map step
      // From the words that ask to be reminded: an hour before them was said for something else.
      val order = reminding.findAll(spokenWords.substring(0, text)).lastOrNull()?.range?.first ?: return@map step
      if (SemanticCommandGuard.times(spokenWords.substring(order)).isNotEmpty()) step else CommandDraft(step.id, o.apply { remove("time") })
    }
  }

  private val reminding = Regex("\\b(?:record|acord|avis|olvid)[a-z]*")

  private fun named(app: MediaApp) = PhoneCommandParser.normalize(app.label) in words

  private fun repetitionSaid(): String = Regex("(?<![a-z0-9])${WeekdayRepetition.PATTERN}").find(PhoneCommandParser.normalize(source))?.value.orEmpty()

  private fun saidSeconds(seconds: Int): Boolean {
    if (SemanticCommandGuard.durations(said).any { it.seconds == seconds }) return true
    // «En 10 minutos… y en 20…»: the second one shares the unit of the first.
    val units = listOfNotNull(3600.takeIf { Regex("\\b(?:horas?|hs?)\\b").containsMatchIn(said) }, 60.takeIf { Regex("\\bmin").containsMatchIn(said) },
      1.takeIf { Regex("\\bseg").containsMatchIn(said) }, 86_400.takeIf { Regex("\\bdias?\\b").containsMatchIn(said) })
    if (units.any { seconds % it == 0 && seconds / it in numbers }) return true
    // Until a said hour («por lo que queda hasta las 18»).
    val end = java.time.Instant.ofEpochMilli(now.timeInMillis + seconds * 1000L).atZone(zone)
    return listOf(-1L, 0L, 1L).any { slack -> end.plusMinutes(slack).let { saidClock(it.hour, it.minute) == true } }
  }

  /** «De 18 a 20»: a duration that ends at a said hour. */
  private fun endsSaid(o: JSONObject): Boolean? {
    val begin = runCatching { ClockTime.parse(ClockTime.reply(o.optString("time"))) as? ClockTime.Exact }.getOrNull() ?: return null
    val end = (begin.hour * 60 + begin.minute + o.getInt("durationSeconds") / 60) % 1440
    return true.takeIf { saidClock(end / 60, end % 60) != null }
  }

  private fun saidLevel(value: Int): Boolean = value in numbers || when (value) {
    50 -> Regex("\\bmitad\\b"); 25 -> Regex("\\bcuarto\\b"); 100 -> Regex("\\b(?:maximo|tope|todo|cien|full|fondo)\\b"); 0 -> Regex("\\b(?:minimo|cero|nada)\\b"); else -> null
  }?.containsMatchIn(said) == true

  private val part = Regex("\\b(?:(?:de|a|por|en) la (manana|tarde|noche|madrugada)|esta (tarde|noche|madrugada)|(?:hoy|manana|ayer|anoche|lunes|martes|miercoles|jueves|viernes|sabado|domingo) (?:a|por|de) la (manana|tarde|noche|madrugada)|del (mediodia)|(?:[0-9] ?)([ap])\\.? ?m\\b)")

  /** Whether the person said [hour]:[minute]: true with its half of the day, false without it, null when not at all. */
  private fun saidClock(hour: Int, minute: Int): Boolean? {
    val times = SemanticCommandGuard.times(said)
    if (times.any { (it.clock as? ClockTime.Exact)?.let { t -> t.hour == hour && t.minute == minute } == true }) return true
    val dial = if (hour % 12 == 0) 12 else hour % 12
    val shown = times.any { t -> t.clock == ClockTime.Ambiguous && ClockTime.shown(t.phrase)?.let { (h, m) -> h % 12 == hour % 12 && m == minute } == true }
    val minutes = minute == 0 || minute in numbers || minute == 30 && "media" in words || minute == 15 && "cuarto" in words
    val before = "menos" in words && (minute == 45 && "cuarto" in words || 60 - minute in numbers) && (hour % 12 + 1).let { it in numbers }
    if (!shown && !before && !(minutes && (hour in numbers || dial in numbers || dial == 1 && Regex("\\bla una\\b").containsMatchIn(said))))
      return if (hour == 12 && minute == 0 && "mediodia" in words || hour == 0 && minute == 0 && "medianoche" in words) true else null
    if ((hour > 12 || hour == 0) && hour in numbers) return true
    // The half of the day may be said elsewhere: «esta noche a las 9», «mañana a la tarde, tipo 5».
    val halves = part.findAll(said).map { m -> m.groupValues.drop(1).first(String::isNotEmpty) }.toSet()
    fun fits(half: String) = when (half) {
      "manana", "madrugada", "a" -> hour < 12
      "tarde", "p" -> hour in 12..20 || half == "p" && hour >= 12
      "mediodia" -> hour in 11..15
      else -> hour >= 18 || hour in 0..5
    }
    if (halves.any(::fits)) return true
    if (halves.isNotEmpty() && request.draft == null) return null
    // «Despertame a las 7» says the morning, as the phone's own grammar reads it.
    return Regex("\\bdesp(?:e|ie)rt").containsMatchIn(said) && hour in 4..11
  }

  private fun fromNow(hour: Int, minute: Int): Boolean = SemanticCommandGuard.durations(said).any { d -> listOf(-60L, 0L, 60L).any { slack ->
    java.time.Instant.ofEpochMilli(now.timeInMillis + (d.seconds + slack) * 1000L).atZone(zone).let { it.hour == hour && it.minute == minute } } }

  private fun settleTime(o: JSONObject, name: String) {
    val value = ClockTime.parse(ClockTime.reply(o.getString(name)))
    val time = value as? ClockTime.Exact ?: if (value == ClockTime.Ambiguous && ClockTime.shown(ClockTime.reply(o.getString(name)))
        ?.let { (h, m) -> saidClock(h, m) != null || saidClock((h + 12) % 24, m) != null } == true) return else { o.remove(name); return }
    when (saidClock(time.hour, time.minute)) {
      true -> Unit
      // Left as said, without its half: the draft asks «¿De la mañana o de la tarde?».
      false -> if (name == "time") o.put(name, spokenTime(time)) else o.remove(name)
      null -> if (!fromNow(time.hour, time.minute)) o.remove(name)
    }
  }

  private fun spokenTime(time: ClockTime.Exact): String = (if (time.hour % 12 == 0) 12 else time.hour % 12).toString() +
    if (time.minute == 0) "" else " y ${time.minute}"

  private fun settleAlarm(o: JSONObject) {
    if (!o.has("hour")) return
    val hour = when (o.optString("period")) { "AM" -> o.getInt("hour") % 12; "PM" -> o.getInt("hour") % 12 + 12; else -> o.getInt("hour") }
    val minute = o.optInt("minute", 0)
    when (saidClock(hour, minute)) {
      true -> o.put("hour", hour).put("minute", minute).put("period", "24H")
      false -> { o.put("hour", if (hour % 12 == 0) 12 else hour % 12).put("minute", minute); o.remove("period") }
      null -> if (fromNow(hour, minute)) o.put("hour", hour).put("minute", minute).put("period", "24H")
        else { o.remove("hour"); o.remove("minute"); o.remove("period") }
    }
  }

  private val weekdays = listOf("lunes", "martes", "miercoles", "jueves", "viernes", "sabado", "domingo")
  private val months = listOf("enero", "febrero", "marzo", "abril", "mayo", "junio", "julio", "agosto", "septiembre", "octubre", "noviembre", "diciembre")
  private val dayNumber = Regex("\\b(?:el|al|del|${weekdays.joinToString("|")}) ([0-9]{1,2}|primero|uno|dos|tres|cuatro|cinco|seis|siete|ocho|nueve|diez|quince|veinte)\\b(?![:.][0-9]| ?(?:%|por ciento|hs?\\b|horas|minutos))|" +
    "\\b([0-9]{1,2}|primero|[a-z]+) de (?:${months.joinToString("|")})\\b|\\b([0-9]{1,2})/[0-9]{1,2}\\b")
  private val ahead = Regex("\\b(?:en|dentro de) ([a-z]+|[0-9]+) (dia|semana|mes)(?:e?s)?\\b")

  /** The days the person named, one predicate per way of saying them. */
  private val dateEvidence: List<(LocalDate) -> Boolean> = buildList {
    val offsets = SemanticCommandGuard.days(said).map { it.offset.toLong() }
    if (offsets.isNotEmpty()) add { date -> offsets.any { today.plusDays(it) == date } }
    if (Regex("\\besta (?:noche|tarde)\\b").containsMatchIn(said) && offsets.isEmpty()) add { date -> date == today || date == today.plusDays(1) }
    val named = weekdays.indices.filter { Regex("\\b${weekdays[it]}\\b").containsMatchIn(said) }
    if (named.isNotEmpty()) add { date -> date.dayOfWeek.value - 1 in named }
    val days = dayNumber.findAll(said).mapNotNull { m -> m.groupValues.drop(1).first(String::isNotEmpty).let { if (it == "primero") 1 else PhoneCommandParser.number(it) } }.toSet()
    if (days.isNotEmpty()) add { date -> date.dayOfMonth in days }
    val month = months.indices.filter { Regex("\\b${months[it]}\\b").containsMatchIn(said) }
    if (month.isNotEmpty()) add { date -> date.monthValue - 1 in month }
    val later = ahead.findAll(said).mapNotNull { m -> PhoneCommandParser.number(m.groupValues[1])?.let { n -> when (m.groupValues[2]) {
      "dia" -> today.plusDays(n.toLong()); "semana" -> today.plusWeeks(n.toLong()); else -> today.plusMonths(n.toLong()) } } }.toList()
    if (later.isNotEmpty()) add { date -> later.any { ChronoUnit.DAYS.between(it, date) in -1..1 } }
  }

  /**
   * A date must agree with the day the person named. Said in a way the phone cannot read («Nochebuena»), it stands only
   * because a word of the request is about nothing else, and the person confirms it with the exact date. A date nobody
   * named at all is asked.
   */
  private fun settleDate(o: JSONObject, mine: (String) -> Boolean) {
    val type = o.optString("type")
    for (name in listOf("date", "from", "newDate")) {
      if (!mine(name)) continue
      // A query changes nothing: «la semana que viene» is an interval the panel shows with its dates.
      if (type == "calendar_query") continue
      if (type == "calendar" && ranges(o)) continue
      val value = o.getString(name)
      val date = if (type == "calendar") java.time.format.DateTimeFormatter.ofPattern("dd/MM/uuuu").let { LocalDate.parse(value, it) } else ContractDates.date(value)
      if (dateEvidence.isEmpty()) {
        if (!unexplained(o)) { if (type == "calendar" || !nextOccurrence(o, date)) o.remove(name) }
        continue
      }
      val agree = dateEvidence.count { it(date) }
      if (if (single) agree < dateEvidence.size else agree == 0) {
        val shown = "%d/%d/%d".format(java.util.Locale.ROOT, date.dayOfMonth, date.monthValue, date.year)
        throw UnusableDatum("El día que pediste no coincide con el $shown, ${name(date)}. ¿Qué día es? No hice nada.")
      }
    }
  }

  private val eventDays = EventDays { now.clone() as java.util.Calendar }
  private val range = eventDays.range(spokenDays)
  private val wholeDay = EventDays.wholeDay(spokenDays)

  /** Whether the range said is exactly the one of [o]. */
  private fun ranges(o: JSONObject) = range?.first != null && o.has("lastDate") &&
    o.optString("date") == ContractDates.forCalendar(range.first.toString()) && o.getString("lastDate") == ContractDates.forCalendar(range.last.toString())

  /**
   * Whole days (1.114.0) only when they were said: a range that is the one the phone reads, «todo el día» or, without an
   * hour, a title of the closed list. Together with an hour, it is asked which of the two it is.
   */
  private fun settleDays(o: JSONObject) {
    if (o.optString("lastDate") == o.optString("date")) o.remove("lastDate")
    if (o.has("lastDate") && !ranges(o)) throw UnusableDatum(range?.problem
      ?: "No pude comprobar los días del evento. Decilos así: del 10 al 14 de enero. No hice nada.")
    val said = ranges(o) || wholeDay != null
    if (said && o.has("time") && o.has("date")) {
      val first = eventDays.day(o.getString("date"))
      if (first != null) throw UnusableDatum(CalendarRequestParser.whichPrompt(first, range?.last, o.getString("time"), null) + " No hice nada.")
    }
    val listed = !o.has("time") && !o.has("days") && EventDays.listed(o.optString("title"))
    if (said || listed) o.put("allDay", true) else o.remove("allDay")
  }

  /**
   * «Del martes al miércoles», said on a Wednesday: the day named is the first one after the event's own, never one before
   * it. A date that cannot be moved by weeks and still be the day named is not used.
   */
  private fun settleMove(o: JSONObject, mine: (String) -> Boolean) {
    if (o.optString("type") != "calendar_update" || !o.has("from") || !o.has("newDate") || !mine("newDate")) return
    val from = ContractDates.date(o.getString("from"))
    val date = ContractDates.date(o.getString("newDate"))
    if (!date.isBefore(from)) return
    val after = generateSequence(date) { it.plusWeeks(1) }.first { !it.isBefore(from) }
    if (dateEvidence.count { it(after) } < dateEvidence.count { it(date) })
      throw UnusableDatum("La fecha nueva es anterior a la del evento. ¿A qué día lo paso? No hice nada.")
    o.put("newDate", after.toString())
  }

  private val single: Boolean get() = request.steps.size == 1 && weekdays.count { Regex("\\b$it\\b").containsMatchIn(said) } < 2

  private fun name(date: LocalDate) = listOf("lunes", "martes", "miércoles", "jueves", "viernes", "sábado", "domingo")[date.dayOfWeek.value - 1]

  /** A reminder or an alarm without a day rings at its next hour: today or tomorrow is not an invented date. */
  private fun nextOccurrence(o: JSONObject, date: LocalDate) = date == today || date == today.plusDays(1)

  private val plain = setOf("hora", "horas", "minuto", "minutos", "segundo", "segundos", "media", "cuarto", "mediodia", "medianoche", "tarde", "noche", "madrugada",
    "manana", "favor", "porfa", "podes", "podrias", "quiero", "necesito", "tengo", "evento", "agenda", "calendario", "recordatorio", "alarma", "reunion", "despues",
    "luego", "tambien", "ademas", "para", "sobre", "desde", "hasta", "durante", "dura", "dure", "nuevo", "nueva")

  /** Whether a word of the request is in no text of the step, is no order and says no hour: it may be what named the day. */
  private fun unexplained(o: JSONObject): Boolean {
    val own = texts(o).flatMap { PhoneCommandParser.normalize(it).split(' ') }
    return words.any { word -> word.length >= 4 && word !in plain && PhoneCommandParser.number(word) == null && own.none { alike(it, word) } &&
      PhoneCommandParser.canonicalVerb(word) == null && !CompoundRequestParser.startsOrder(word) && !Regex("^(?:record|acord|agend|program|cre[ao]|hace|pone)").containsMatchIn(word) }
  }

  // ---- What nothing carries ---------------------------------------------------------------------------------------

  /** The explicit data and orders of the request that no step carries. */
  private fun lost(steps: List<CommandDraft>, texts: List<String>): List<String> {
    val folded = texts.map(PhoneCommandParser::normalize)
    fun literal(phrase: String) = PhoneCommandParser.normalize(phrase).let { p -> folded.any { p in it } }
    val fields = steps.map { it.json() }
    val temporal = fields.any { it.optString("type") in setOf("weather", "calendar_query", "calendar_update", "calendar_delete") }
    val lost = ArrayList<String>()
    val clocks = fields.flatMap(::clocks)
    val reminding = fields.any { it.optString("type") == "reminder" }
    val paced = reminding && pace != null
    val pacePhrase = if (pace == null) "" else spokenDays.substring(pace.range)
    // What Insto now keeps is not lost; what it still does not is said by its name.
    val represented = if (!reminding) emptyList() else listOfNotNull(pacePhrase.takeIf(String::isNotEmpty),
      monthly?.takeIf { fields.any { o -> o.has("monthDay") } }?.let { spokenDays.substring(it.range) })
    val unkept = if (reminding) without(spokenDays, texts).let { rest -> ReminderRhythm.unkept(rest)?.let { rest.substring(it.range) } } else null
    // A step that still asks its hour or length has not lost it.
    val asks = steps.flatMap { it.missing() }.toSet()
    for (duration in SemanticCommandGuard.durations(said)) {
      if (literal(duration.phrase) || temporal || paced && duration.phrase in pacePhrase || fields.any { o -> o.optInt("seconds") == duration.seconds || o.optInt("durationSeconds") == duration.seconds || o.optInt("minutes") * 60 == duration.seconds }) continue
      val at = java.time.Instant.ofEpochMilli(now.timeInMillis + duration.seconds * 1000L).atZone(zone)
      if (clocks.any { (h, m) -> kotlin.math.abs((h * 60 + m) - (at.hour * 60 + at.minute)) <= 1 }) continue
      // «Dos horas y media» may be read in pieces; a longer said length covers it.
      if (fields.any { o -> maxOf(o.optInt("seconds"), o.optInt("durationSeconds")) > duration.seconds }) continue
      lost += duration.phrase
    }
    for (percent in SemanticCommandGuard.percents(PhoneCommandParser.normalize(spoken)))
      if (!literal(percent.phrase) && fields.none { it.optInt("percent", -1) == percent.value || it.optInt("points", -1) == percent.value }) lost += percent.phrase
    if (!temporal && "hour" !in asks && "time" !in asks) for (time in SemanticCommandGuard.times(said)) {
      if (literal(time.phrase) || paced && time.phrase in pacePhrase) continue
      val shown = ClockTime.shown(time.phrase) ?: (time.clock as? ClockTime.Exact)?.let { it.hour to it.minute } ?: continue
      val ends = fields.mapNotNull { o -> clocks(o).firstOrNull()?.let { (h, m) -> (h * 60 + m + o.optInt("durationSeconds") / 60) % 1440 } }.map { it / 60 to it % 60 }
      val until = fields.filter { it.has("seconds") }.map { o -> java.time.Instant.ofEpochMilli(now.timeInMillis + o.getInt("seconds") * 1000L).atZone(zone) }.map { it.hour to it.minute }
      if ((clocks + ends + until).none { (h, m) -> h % 12 == shown.first % 12 && kotlin.math.abs(m - shown.second) <= 1 }) lost += time.phrase
    }
    val dated = fields.any { o -> listOf("date", "from", "newDate", "days").any(o::has) || o.optString("type") in setOf("reminder", "alarm", "calendar") } || temporal
    if (!dated) {
      SemanticCommandGuard.days(said).filterNot { literal(it.phrase) }.forEach { lost += it.phrase }
      ahead.findAll(said).map { it.value }.filterNot(::literal).forEach { lost += it }
    }
    if (fields.none { it.has("days") || it.optString("type") in setOf("calendar_query", "reminder_when") })
      repetitionSaid().takeIf { it.isNotEmpty() && !literal(it) }?.let { lost += it }
    if (fields.any { it.optString("type") in setOf("reminder", "calendar", "alarm") } && fields.none { it.optString("type") == "calendar" && it.has("days") } &&
      !(reminding && unkept != null) && EventRepetition.unsupported(PhoneCommandParser.normalize(without(spoken, texts + represented)))) lost += "la repetición"
    if (reminding && unkept != null) lost += unkept
    if (reminding && monthly != null && fields.none { it.has("monthDay") } && !literal(spokenDays.substring(monthly.range))) lost += spokenDays.substring(monthly.range)
    if (fields.any { it.optString("type") == "calendar" }) {
      range?.takeIf { fields.none(::ranges) }?.let { spokenDays.substring(it.range) }?.takeUnless(::literal)?.let { lost += it }
      wholeDay?.takeIf { fields.none { o -> o.optBoolean("allDay") } }?.value?.takeUnless(::literal)?.let { lost += it }
    }
    return lost + lostOrders(folded, fields)
  }

  private fun clocks(o: JSONObject): List<Pair<Int, Int>> = listOfNotNull(o.takeIf { it.has("hour") }?.let { it.getInt("hour") to it.optInt("minute") }) +
    o.optJSONArray("times")?.let { a -> List(a.length()) { ClockTime.reply(a.getString(it)) } }.orEmpty().mapNotNull { said ->
      (ClockTime.parse(said) as? ClockTime.Exact)?.let { it.hour to it.minute } ?: ClockTime.shown(said) } +
    listOf("time", "at", "orAt", "newTime").filter(o::has).mapNotNull { name -> ClockTime.reply(o.getString(name)).let { said ->
      (ClockTime.parse(said) as? ClockTime.Exact)?.let { it.hour to it.minute } ?: ClockTime.shown(said) } }

  /** The orders of the request that are inside no text and that no step accounts for. */
  private fun lostOrders(texts: List<String>, fields: List<JSONObject>): List<String> {
    val orders = ConversationSession.splitSteps(CourtesyFormulas.strip(spoken) ?: spoken).filterNot(RequestSafetyPolicy::isProhibition)
      .filterNot { step -> PhoneCommandParser.normalize(step).let { s -> texts.any { s in it } } }
    if (orders.size <= fields.size) return emptyList()
    // Fewer steps than orders is right only when one step gathers several («agregá pan y agregá leche»).
    val unheard = orders.filter { order -> SemanticCommandGuard.significant(order).ifEmpty { PhoneCommandParser.normalize(order).split(' ') }
      .none { word -> texts.any { text -> text.split(' ').any { alike(it, word) } } } }
    val silent = fields.count { texts(it).isEmpty() }
    return unheard.drop(silent)
  }
}
