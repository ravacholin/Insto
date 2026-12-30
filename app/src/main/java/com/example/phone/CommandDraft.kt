package com.example.phone

import java.util.Calendar
import org.json.JSONArray
import org.json.JSONObject

/** Immutable, validated partial command. Missing data never becomes an invented executable value. */
class CommandDraft internal constructor(
  val id: String,
  fields: JSONObject,
  private val localDeadlineMillis: Long?,
) {
  constructor(id: String, fields: JSONObject) : this(id, fields, null)

  private val payload: String
  val type: String
  init {
    require(Regex("s(?:[1-9]|10)").matches(id))
    require(fields.get("type") is String)
    type = fields.getString("type")
    val spec = requireNotNull(CapabilityCatalog.contractSpecs[type])
    fields.keys().forEach { name ->
      if (name != "type") {
        val field = requireNotNull(spec.fields[name]) { "Campo no admitido" }
        val value = fields.get(name)
        when (field.kind) {
          "string" -> require(value is String && value.length <= 2000 && (value.isNotBlank() || name == "label") && (field.values.isEmpty() || value in field.values))
          "boolean" -> require(value is Boolean)
          "integer" -> require(value is Number && value.toDouble().isFinite() && value.toDouble() == value.toLong().toDouble() &&
            value.toLong() >= (field.min ?: Long.MIN_VALUE) && value.toLong() <= (field.max ?: Long.MAX_VALUE))
          "strings" -> {
            require(value is JSONArray && value.length() in 1..20)
            for (index in 0 until value.length()) require((value.get(index) as? String)?.isNotBlank() == true)
          }
          "array" -> {
            require(value is JSONArray && value.length() <= 7)
            for (index in 0 until value.length()) {
              val item = value.get(index)
              require(item is Number && item.toDouble() == item.toInt().toDouble() && item.toInt() in 1..7)
            }
          }
        }
      }
    }
    if (type == "alarm" && fields.has("hour") && fields.optString("period") in listOf("AM", "PM")) require(fields.getInt("hour") in 1..12)
    payload = fields.toString()
  }
  fun json(): JSONObject = JSONObject(payload)
  fun jsonWithId(): JSONObject = JSONObject().put("id", id).put("command", json())
  fun missing(): Set<String> {
    val o = json()
    val required = CapabilityCatalog.contractSpecs.getValue(type).required.toMutableSet()
    if (type == "volume" && o.optString("operation") == "SET" || type == "temporary_mode" && o.optString("kind") == "MEDIA_VOLUME") required += "percent"
    if (type == "alarm" && o.has("hour") && o.getInt("hour") in 1..12) required += "period"
    // The days it repeats on say when it begins.
    if (type == "calendar" && (o.optJSONArray("days")?.length() ?: 0) > 0) required -= "date"
    if (type == "calendar" && wholeDays(o)) required -= "time"
    if (type == "calendar" && o.has("time") && ClockTime.parse(ClockTime.reply(o.getString("time"))) == ClockTime.Ambiguous) required += "period"
    if (type == "reminder" && o.has("time") && ClockTime.Ambiguous in ReminderRhythm.clocks(ContractCommands.spokenHours(o))) required += "period"
    if (type == "brightness" && o.optString("operation") == "SET") required += "percent"
    if (type == "weather" && o.optString("query") == "DAY") required += "date"
    if (type == "timer_control" && o.optString("operation") == "ADD") required += "seconds"
    if (type == "media" && o.optString("operation").startsWith("SEEK_")) required += "seconds"
    if (type in CalendarSelection.types) {
      if (type != "calendar_query" && !o.has("title") && (!o.has("from") || !o.has("at") || o.has("until"))) required += "title"
      if (type == "calendar_query" && listOf("title", "from", "next").none(o::has)) required += "from"
      if (type == "calendar_update" && listOf("newDate", "newTime", "durationSeconds").none(o::has)) required += "newTime"
    }
    return required.filterNot(o::has).toSet()
  }
  private fun wholeDays(o: JSONObject) = o.optBoolean("allDay") || o.has("lastDate")

  /** 1.114.0: whole days have no hour, length nor repetition; one said together with them is asked, never dropped. */
  private fun wholeDays(o: JSONObject, now: Calendar): PhoneCommand {
    if ((o.optJSONArray("days")?.length() ?: 0) > 0) throw UnusableDatum(CalendarRequestParser.ALL_DAY_REPEATS)
    val days = EventDays { now.clone() as Calendar }
    val first = days.day(o.getString("date")) ?: throw UnusableDatum(CalendarRequestParser.NO_SUCH_DATE)
    val last = if (o.has("lastDate")) days.day(o.getString("lastDate")) ?: throw UnusableDatum(EventDays.NO_SUCH_DAY) else first
    if (o.has("time")) throw UnusableDatum(CalendarRequestParser.whichPrompt(first, last, ClockTime.reply(o.getString("time")), null))
    if (o.has("durationSeconds")) throw UnusableDatum("Un evento de todo el día no lleva duración. No preparé nada.")
    return when (val route = CalendarRequestParser { now }.createAllDay(o.getString("title"), first, last, o.optString("description").takeIf(String::isNotEmpty))) {
      is PhoneRoute.Local -> route.command
      is PhoneRoute.Clarify -> throw UnusableDatum(route.prompt)
      is PhoneRoute.Unsupported -> throw UnusableDatum(route.message)
      else -> error("Ruta inesperada para un evento")
    }
  }

  fun complete(now: Calendar): PhoneCommand? {
    if (missing().isNotEmpty()) return null
    val o = json()
    if (type in CalendarSelection.types) {
      val action = PlatformAction.valueOf(type.uppercase(java.util.Locale.ROOT))
      o.remove("type")
      val title = o.remove("title") as String?
      val selection = CalendarSelection.fromFields(o, title)
      return PhoneCommandCodec.decode(PhoneCommandCodec.encode(selection.command(action)))
    }
    if (type in ContractCommands.types) return ContractCommands.build(type, o, now)?.let { PhoneCommandCodec.decode(PhoneCommandCodec.encode(it)) }
    if (type == "calendar" && wholeDays(o)) return wholeDays(o, now)
    if (type == "calendar") {
      val repeats = o.optJSONArray("days")?.let { days -> List(days.length()) { days.getInt(it) } }.orEmpty()
      val route = CalendarRequestParser { now }.create(o.getString("title"), o.optString("date"),
        o.getString("time"), o.optInt("durationSeconds", 3600), o.optString("description").takeIf(String::isNotEmpty), repeats = repeats)
      return when (route) {
        is PhoneRoute.Local -> route.command
        is PhoneRoute.Clarify -> null
        is PhoneRoute.Unsupported -> throw UnusableDatum(route.message)
        else -> error("Ruta inesperada para un evento")
      }
    }
    if (type == "alarm") {
      val hour = o.getInt("hour")
      when (o.optString("period")) { "AM" -> o.put("hour", hour % 12); "PM" -> o.put("hour", hour % 12 + 12) }
      o.remove("period")
    }
    localDeadlineMillis?.let {
      require(it > now.timeInMillis)
      o.put("deadlineMillis", it)
    }
    return PhoneCommandCodec.decode(o).also {
      if (it is PhoneCommand.Alarm && it.date != null) {
        val date = ContractDates.date(it.date)
        val rings = ClockTime.Exact(it.hour, it.minute).onDate((now.clone() as Calendar).apply { set(date.year, date.monthValue - 1, date.dayOfMonth) })
        if (rings == null || rings <= now.timeInMillis) throw UnusableDatum("Ese horario ya pasó. Indicá una fecha y hora futuras para la alarma.")
      }
      require(it !is PhoneCommand.CalendarEvent || !AllDay.passed(it, now.timeInMillis, now.timeZone))
    }
  }
  fun patch(fields: JSONObject): CommandDraft {
    val o = json()
    fields.keys().forEach { name -> require(name != "type" || fields.getString(name) == type); o.put(name, fields.get(name)) }
    val deadline = localDeadlineMillis.takeUnless { fields.has("seconds") && fields.optInt("seconds") != json().optInt("seconds") }
    return CommandDraft(id, o, deadline)
  }
}

data class DraftPlan(
  val steps: List<CommandDraft>,
  val revision: Long = 0,
  val pendingEdit: String? = null,
  val selectedStepId: String? = null,
) {
  init {
    require(steps.size in 1..10 && steps.map { it.id }.distinct().size == steps.size)
    require(selectedStepId == null || steps.any { it.id == selectedStepId })
  }
  fun prompt(): String {
    if (pendingEdit != null) return "¿Qué paso querés corregir? Indicá su número."
    val index = steps.indexOfFirst { it.missing().isNotEmpty() }.coerceAtLeast(0)
    val field = steps[index].missing().firstOrNull()
    val question = if (field == "time" && steps[index].type == "calendar" && !steps[index].json().has("days")) CalendarRequestParser.HOUR_PROMPT else when (field) {
      "seconds" -> "¿Durante cuánto tiempo?"
      "hour", "time" -> "¿A qué hora? Indicá mañana/tarde o una hora de 24 horas."
      "period" -> "¿De la mañana o de la tarde?"
      "minute" -> "¿A qué minuto?"
      "date", "from" -> "¿Qué día o intervalo?"
      "newTime" -> "¿Cuál debe ser la nueva fecha, hora o duración?"
      "title" -> "¿Qué título le pongo?"
      "percent" -> "¿Qué porcentaje, entre cero y cien?"
      "destination" -> "¿A dónde querés ir?"
      "target" -> "¿A quién querés llamar?"
      "query" -> "¿Qué querés buscar?"
      "name" -> "¿Qué aplicación querés abrir?"
      "kind" -> "¿Qué modo o ajuste querés usar?"
      "contact" -> "¿A quién?"
      "content" -> "¿Qué querés que diga?"
      "text" -> if (steps[index].type.startsWith("reminder")) "¿Qué querés que te recuerde?" else "¿Qué anoto?"
      "items" -> "¿Qué ítems?"
      "condition" -> "¿Cuándo querés que te lo recuerde?"
      "address" -> "¿Cuál es la dirección?"
      else -> "Completá o corregí el dato pendiente."
    }
    return if (steps.size == 1) question else "Paso ${index + 1}: $question"
  }
  fun result(now: Calendar, fallback: Boolean = false): InterpretationResult {
    val complete = steps.map { it.complete(now) }
    return if (complete.all { it != null }) InterpretationResult.Plan(complete.filterNotNull(), fallback, this)
      else InterpretationResult.Incomplete(this, prompt(), fallback)
  }
  fun reply(text: String, now: Calendar): InterpretationResult? {
    val s = PhoneCommandParser.normalize(text)
    if (s in listOf("si", "dale", "ok", "confirmo", "ejecutar")) return InterpretationResult.Incomplete(this)
    RequestSafetyPolicy.refusal(text)?.let { return it.asResult() }
    val selected = PhoneCommandParser.choiceIndex(s)
    if (pendingEdit != null) {
      if (selectedStepId != null) return null
      if (selected == null || selected !in steps.indices) return InterpretationResult.Incomplete(this)
      return update(selected, pendingEdit, now) ?: InterpretationResult.Incomplete(copy(selectedStepId = steps[selected].id))
    }
    val incomplete = steps.indices.filter { steps[it].complete(now) == null }
    if (steps.size > 1 && incomplete.size != 1) {
      return InterpretationResult.Incomplete(copy(pendingEdit = text, revision = revision + 1))
    }
    return update(incomplete.singleOrNull() ?: 0, text, now)
  }
  private fun update(index: Int, text: String, now: Calendar): InterpretationResult? {
    val step = steps[index]
    val s = PhoneCommandParser.normalize(text).removePrefix("mejor ")
    val o = step.json()
    val patch = JSONObject()
    when (step.type) {
      "timer", "temporary_mode" -> {
        val seconds = CommandDuration.seconds(s.removePrefix("durante ")) ?: return null
        patch.put("seconds", seconds)
      }
      "volume" -> {
        val number = PhoneCommandParser.number(s.removePrefix("al ").removeSuffix(" por ciento").removeSuffix("%")) ?: return null
        patch.put("operation", "SET").put("percent", number)
      }
      "navigate" -> {
        val mode = mapOf("a pie" to "WALKING", "en auto" to "DRIVING", "en bici" to "BICYCLING", "en transporte publico" to "TRANSIT")[s]
        if (mode != null) patch.put("mode", mode) else if (!o.has("destination")) patch.put("destination", text.trim()) else return null
      }
      "alarm" -> {
        val answer = ClockTime.reply(text)
        if (ClockTime.isPeriod(answer)) {
          val period = when (ClockTime.compactPeriod(answer)) {
            "am", "de la manana", "de la madrugada" -> "AM"
            "de la noche" -> if (o.optInt("hour") == 12) "AM" else "PM"
            else -> "PM"
          }
          patch.put("period", period)
        } else {
          val time = ClockTime.parse(answer) as? ClockTime.Exact ?: return null
          patch.put("hour", time.hour).put("minute", time.minute).put("period", "24H")
        }
      }
      "calendar" -> {
        val answer = ClockTime.reply(text)
        val range = EventDays { now }.range(s)?.takeIf { it.range == s.indices }
        val lasts = o.optString("lastDate").takeIf(String::isNotEmpty)
        fun day(value: String) = EventDays { now }.day(value)
        when {
          !o.has("title") -> patch.put("title", text.trim())
          // «Todo el día» and a range of days answer the hour that was missing; one already said is not dropped.
          range != null || EventDays.wholeDay(s)?.value == s -> {
            if (o.has("days")) return InterpretationResult.Rejected(CalendarRequestParser.ALL_DAY_REPEATS, RejectionReason.UNAVAILABLE)
            if (o.has("time")) return null
            range?.problem?.let { return InterpretationResult.Incomplete(this, it) }
            if (range != null) patch.put("date", ContractDates.forCalendar(range.first.toString())).put("lastDate", ContractDates.forCalendar(range.last.toString()))
            patch.put("allDay", true)
          }
          EventRepetition.unsupported(s) -> return InterpretationResult.Rejected(EventRepetition.UNSUPPORTED, RejectionReason.UNAVAILABLE)
          EventRepetition.find(s)?.value == s -> patch.put("date", s).put("days", JSONArray(WeekdayRepetition.days(s)!!))
          Regex("^" + CalendarSelectionParser { now }.datePattern + "$").matches(s) -> {
            // A single date would move or lose the repetition: it is said, never done quietly.
            o.optJSONArray("days")?.takeIf { it.length() > 0 }?.let { days ->
              return InterpretationResult.Rejected(EventRepetition.otherDay(List(days.length()) { days.getInt(it) }))
            }
            patch.put("date", s.removePrefix("el "))
            // The range moves whole.
            val first = day(o.optString("date"))
            if (lasts != null && first != null) day(s)?.let { moved ->
              patch.put("lastDate", ContractDates.forCalendar(day(lasts)!!.plusDays(java.time.temporal.ChronoUnit.DAYS.between(first, moved)).toString())) }
          }
          ClockTime.isPeriod(answer) && o.has("time") -> patch.put("time", ClockTime.replacePeriod(ClockTime.reply(o.getString("time")), answer))
          s.startsWith("durante ") || s.startsWith("que dure ") -> patch.put("durationSeconds", CommandDuration.seconds(s.removePrefix("durante ").removePrefix("que dure ")) ?: return null)
          ClockTime.parse(answer) != ClockTime.Invalid -> {
            if (lasts != null) return InterpretationResult.Incomplete(this, CalendarRequestParser.whichPrompt(day(o.getString("date"))!!, day(lasts), answer, null))
            patch.put("time", answer)
            if (o.has("allDay")) patch.put("allDay", false)
          }
          else -> return null
        }
      }
      "reminder" -> {
        val answer = ClockTime.reply(text)
        when {
          ClockTime.isPeriod(answer) && o.has("time") -> {
            val hours = ContractCommands.spokenHours(o)
            // The half of the day goes to every hour that lacks it.
            val said = hours.zip(ReminderRhythm.clocks(hours)).map { (hour, clock) -> if (clock is ClockTime.Exact && hours.size > 1) hour else ClockTime.replacePeriod(hour, answer) }
            patch.put("time", said.first())
            if (said.size > 1) patch.put("times", JSONArray(said.drop(1)))
          }
          !o.has("text") -> patch.put("text", text.trim())
          ClockTime.parse(answer) != ClockTime.Invalid -> patch.put("time", answer)
          else -> return null
        }
      }
      "message" -> patch.put(listOf("contact", "content").firstOrNull { !o.has(it) } ?: return null, text.trim())
      "calendar_query", "calendar_update", "calendar_delete" -> {
        val time = ClockTime.parse(ClockTime.reply(text)) as? ClockTime.Exact ?: return null
        val hasDay = o.has("from") && !o.has("until") && !o.optBoolean("afternoon")
        val hasSelection = o.has("title") || hasDay && o.has("at")
        val hasChange = listOf("newDate", "newTime", "durationSeconds").any(o::has)
        val field = when (step.type) {
          "calendar_update" -> when {
            hasSelection -> "newTime"
            hasDay && hasChange -> "at"
            else -> return null
          }
          else -> if (hasDay) "at" else return null
        }
        patch.put(field, time.canonical())
      }
      "dial", "maps", "music", "youtube", "open_app" -> {
        val field = mapOf("dial" to "target", "open_app" to "name")[step.type] ?: "query"
        if (o.has(field)) return null
        if (PhoneCommandParser().parse(text) != PhoneRoute.Instinct) return null
        patch.put(field, text.trim())
      }
      else -> return null
    }
    val revised = steps.toMutableList().apply { set(index, step.patch(patch)) }
    return copy(steps = revised, revision = revision + 1, pendingEdit = null, selectedStepId = null).result(now)
  }
  /** Provider corrections preserve ids, order and all previously known omitted fields. */
  fun merge(proposed: DraftPlan): DraftPlan {
    require(steps.map { it.id } == proposed.steps.map { it.id })
    val editableStepId = selectedStepId ?: steps.singleOrNull { it.missing().isNotEmpty() }?.id
    val merged = steps.zip(proposed.steps).map { (old, next) ->
      val patched = old.patch(next.json())
      if (editableStepId != null && old.id != editableStepId) {
        val previous = old.json(); val updated = patched.json()
        require(previous.keys().asSequence().toSet() == updated.keys().asSequence().toSet())
        previous.keys().forEach { key -> require(previous.get(key).toString() == updated.get(key).toString()) { "Se modificó otro paso" } }
      }
      patched
    }
    return copy(steps = merged, revision = revision + 1, pendingEdit = null, selectedStepId = null)
  }
  companion object {
    fun fromCommands(commands: List<PhoneCommand>, now: Calendar = Calendar.getInstance()): DraftPlan = DraftPlan(commands.mapIndexed { index, command ->
      if (command is PhoneCommand.Platform && command.action in CalendarSelection.actions) {
        val selection = CalendarSelection.decode(command)
        require(selection.legacyBegin == null)
        val fields = JSONObject(selection.command(command.action).content!!).apply {
          remove("version")
          put("type", command.action.name.lowercase(java.util.Locale.ROOT))
          selection.title?.let { put("title", it) }
        }
        return@mapIndexed CommandDraft("s${index + 1}", fields)
      }
      val fields = PhoneCommandCodec.encode(command)
      if (command is PhoneCommand.Alarm) fields.put("period", "24H")
      if (command is PhoneCommand.TemporaryMode) {
        require(!command.approximate)
        fields.remove("approximate")
        fields.remove("deadlineMillis")
      }
      if (command is PhoneCommand.CalendarEvent && command.allDay) {
        fields.remove("beginMillis"); fields.remove("endMillis")
        fields.put("date", ContractDates.forCalendar(AllDay.first(command).toString()))
        if (AllDay.last(command) != AllDay.first(command)) fields.put("lastDate", ContractDates.forCalendar(AllDay.last(command).toString()))
      } else if (command is PhoneCommand.CalendarEvent) {
        val date = java.util.Date(command.beginMillis)
        fields.remove("beginMillis"); fields.remove("endMillis")
        fields.put("date", java.text.SimpleDateFormat("dd/MM/yyyy", java.util.Locale.ROOT).apply { timeZone = now.timeZone }.format(date))
        fields.put("time", java.text.SimpleDateFormat("HH:mm", java.util.Locale.ROOT).apply { timeZone = now.timeZone }.format(date))
        fields.put("durationSeconds", (command.endMillis - command.beginMillis) / 1000)
      }
      CommandDraft("s${index + 1}", fields, (command as? PhoneCommand.TemporaryMode)?.deadlineMillis)
    })
  }
}
