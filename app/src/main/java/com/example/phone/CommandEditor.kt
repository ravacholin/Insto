package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import org.json.JSONObject

/**
 * Editing the parameters of a stored command before running it again, on the command model itself: never turned
 * back into words nor sent to a model. Each editable command lists its fields with their current values; [apply]
 * builds the new command and validates it the way a stored one is ([PhoneCommandCodec], or the capability's own
 * validation for Omniremote). The edited command is a new execution: the history entry it came from is not changed.
 */
object CommandEditor {
  enum class Kind { NUMBER, TEXT, DATE, TIME, SWITCH }

  /** One parameter: [value] as text («25», «2027-01-15», «07:30», «true»). NUMBER is bounded by [min]..[max]. */
  data class Field(val key: String, val label: String, val value: String, val kind: Kind, val min: Long? = null, val max: Long? = null)

  sealed interface Edit {
    data class Ok(val command: PhoneCommand) : Edit
    data class Invalid(val reason: String) : Edit
  }

  /** The fields of [command]; empty when it has nothing to edit (an app, a torch, a query). */
  fun fields(command: PhoneCommand, zone: TimeZone = TimeZone.getDefault()): List<Field> = when (command) {
    is PhoneCommand.Timer -> listOf(
      Field("minutes", "Minutos", (command.seconds / 60).toString(), Kind.NUMBER, 0, 1440),
      Field("seconds", "Segundos", (command.seconds % 60).toString(), Kind.NUMBER, 0, 59))
    is PhoneCommand.Alarm -> listOfNotNull(
      Field("time", "Hora", "%02d:%02d".format(command.hour, command.minute), Kind.TIME),
      // A repeating alarm has days, not a date; a one-off one can get or change its date (empty: the next time).
      if (command.days.isEmpty()) Field("date", "Fecha (opcional)", command.date.orEmpty(), Kind.DATE) else null,
      Field("label", "Etiqueta", command.label, Kind.TEXT))
    is PhoneCommand.Volume -> if (command.operation == VolumeOp.SET)
      listOf(Field("percent", "Volumen (%)", command.percent.toString(), Kind.NUMBER, 0, 100)) else emptyList()
    is PhoneCommand.Platform -> when {
      command.action == PlatformAction.BRIGHTNESS && command.percent != null ->
        listOf(Field("percent", "Brillo (%)", command.percent.toString(), Kind.NUMBER, 0, 100))
      InstinctCapabilities.isOmniremote(command) -> omniremoteFields(command)
      else -> emptyList()
    }
    is PhoneCommand.TemporaryMode -> {
      val timing = command.deadlineMillis?.let { dateTimeFields(it, zone, "Fecha de restauración", "Hora de restauración") }
        ?: listOf(Field("minutes", "Duración (min)", ((command.seconds.toLong() + 59) / 60).toString(), Kind.NUMBER, 1, 1440))
      timing + if (command.kind == ModeKind.MEDIA_VOLUME)
        listOf(Field("percent", "Volumen (%)", command.percent.toString(), Kind.NUMBER, 0, 100)) else emptyList()
    }
    is PhoneCommand.CalendarEvent -> if (command.allDay) listOf(Field("title", "Título", command.title, Kind.TEXT),
      Field("first", "Primer día", AllDay.first(command).toString(), Kind.DATE), Field("last", "Último día", AllDay.last(command).toString(), Kind.DATE))
    else listOf(Field("title", "Título", command.title, Kind.TEXT)) +
      dateTimeFields(command.beginMillis, zone,
        if (command.days.isEmpty()) "Fecha" else "Empieza (se repite ${TimeReminderText.repetition(command.days.toSet())})", "Hora") +
      Field("minutes", "Duración (min)", ((command.endMillis - command.beginMillis) / 60_000).toString(), Kind.NUMBER, 1, 31L * 24 * 60)
    else -> emptyList()
  }

  private fun dateTimeFields(millis: Long, zone: TimeZone, dateLabel: String, timeLabel: String): List<Field> {
    val cal = Calendar.getInstance(zone).apply { timeInMillis = millis }
    return listOf(
      Field("date", dateLabel, "%04d-%02d-%02d".format(cal.get(Calendar.YEAR), cal.get(Calendar.MONTH) + 1, cal.get(Calendar.DAY_OF_MONTH)), Kind.DATE),
      Field("time", timeLabel, "%02d:%02d".format(cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE)), Kind.TIME),
    )
  }

  /** Omniremote: the capability's own parameters besides the device (a number within its bounds, or on/off). */
  private fun omniremoteFields(command: PhoneCommand.Platform): List<Field> = runCatching {
    val (spec, params) = InstinctCapabilities.platform(command)
    // An optional parameter the order does not carry («subí el volumen», without points) is not offered.
    spec.parameters.fields.filterKeys { it != "device" && (it in spec.parameters.required || params.has(it)) }.mapNotNull { (key, rule) ->
      when (rule.kind) {
        "integer" -> Field(key, label(key), params.opt(key)?.toString().orEmpty(), Kind.NUMBER, rule.min, rule.max)
        "boolean" -> Field(key, label(key), params.optBoolean(key).toString(), Kind.SWITCH)
        else -> null
      }
    }
  }.getOrDefault(emptyList())

  private fun label(key: String) = when (key) {
    "percent" -> "Volumen (%)"
    "on" -> "Encendido"
    "muted" -> "Silenciado"
    "points" -> "Puntos"
    else -> key
  }

  /** The command with [values] (by [Field.key]); anything missing keeps its current value. */
  fun apply(command: PhoneCommand, values: Map<String, String>, zone: TimeZone = TimeZone.getDefault()): Edit {
    val changes = fields(command, zone).mapNotNull { field ->
      values[field.key]?.takeUnless { it == field.value }?.let { field.key to it }
    }.toMap()
    if (changes.isEmpty()) return Edit.Ok(command)
    return applyChanges(command, changes, zone)
  }

  private fun applyChanges(command: PhoneCommand, values: Map<String, String>, zone: TimeZone): Edit = try {
    fun number(key: String, current: Long, range: LongRange, label: String): Long {
      val raw = values[key]?.trim() ?: return current
      val value = raw.toLongOrNull() ?: throw Rejected("$label: escribí un número.")
      if (value !in range) throw Rejected("$label: entre ${range.first} y ${range.last}.")
      return value
    }
    val edited: PhoneCommand = when (command) {
      is PhoneCommand.Timer -> {
        val seconds = number("minutes", command.seconds / 60L, 0..1440L, "Minutos") * 60 + number("seconds", command.seconds % 60L, 0..59L, "Segundos")
        if (seconds <= 0) throw Rejected("El temporizador tiene que durar al menos un segundo.")
        command.copy(seconds = seconds.toInt())
      }
      is PhoneCommand.Alarm -> {
        val (hour, minute) = values["time"]?.let(::time) ?: (command.hour to command.minute)
        val date = if ("date" in values) values.getValue("date").trim().ifBlank { null }?.also { date(it) } else command.date
        command.copy(hour = hour, minute = minute, date = date, label = values["label"]?.trim()?.take(100) ?: command.label)
      }
      is PhoneCommand.Volume -> if (command.operation != VolumeOp.SET) command
        else command.copy(percent = number("percent", command.percent.toLong(), 0..100L, "Volumen").toInt())
      is PhoneCommand.Platform -> when {
        command.action == PlatformAction.BRIGHTNESS && command.percent != null ->
          command.copy(percent = number("percent", command.percent.toLong(), 0..100L, "Brillo").toInt())
        InstinctCapabilities.isOmniremote(command) -> {
          val (spec, params) = InstinctCapabilities.platform(command)
          val next = JSONObject(params.toString())
          omniremoteFields(command).forEach { field ->
            val raw = values[field.key]?.trim() ?: return@forEach
            when (field.kind) {
              Kind.SWITCH -> next.put(field.key, raw.toBooleanStrictOrNull() ?: throw Rejected("${field.label}: sí o no."))
              else -> next.put(field.key, number(field.key, params.optLong(field.key), (field.min ?: 0)..(field.max ?: 100), field.label).toInt())
            }
          }
          InstinctCapabilities.command(spec.id, next)
        }
        else -> command
      }
      is PhoneCommand.TemporaryMode -> {
        val minutes = number("minutes", (command.seconds + 59) / 60L, 1..1440L, "Duración")
        val percent = if (command.kind == ModeKind.MEDIA_VOLUME) number("percent", command.percent.toLong(), 0..100L, "Volumen").toInt() else command.percent
        if ("minutes" in values) command.copy(seconds = (minutes * 60).toInt(), percent = percent)
        else command.copy(percent = percent, deadlineMillis = command.deadlineMillis?.let { changeDateTime(it, values, zone) })
      }
      is PhoneCommand.CalendarEvent -> {
        val title = values["title"]?.trim()?.take(200)?.ifBlank { throw Rejected("El evento necesita un título.") } ?: command.title
        if (command.allDay) {
          fun day(key: String, current: java.time.LocalDate) = values[key]?.let { raw -> date(raw).let { (y, m, d) -> java.time.LocalDate.of(y, m, d) } } ?: current
          val first = day("first", AllDay.first(command))
          // Moving only the first day of a one-day event moves the event.
          val last = day("last", if (AllDay.first(command) == AllDay.last(command)) first else AllDay.last(command))
          if (last.isBefore(first)) throw Rejected("El último día no puede ser anterior al primero.")
          return Edit.Ok(AllDay.event(title, first, last, command.description).also { PhoneCommandCodec.decode(PhoneCommandCodec.encode(it)) })
        }
        val start = changeDateTime(command.beginMillis, values, zone)
        // The first day of one that repeats is one of its days: another date would move or lose the repetition.
        if (command.days.isNotEmpty() && start != command.beginMillis && !EventRepetition.fallsOn(command.days, start, zone))
          throw Rejected(EventRepetition.otherDay(command.days))
        val originalDuration = command.endMillis - command.beginMillis
        val duration = if ("minutes" in values)
          number("minutes", 0, 1..31L * 24 * 60, "Duración") * 60_000 else originalDuration
        command.copy(title = title, beginMillis = start, endMillis = Math.addExact(start, duration))
      }
      else -> command
    }
    // The same validation as a stored command: bounds, fields, nothing the codec would refuse.
    PhoneCommandCodec.decode(PhoneCommandCodec.encode(edited))
    Edit.Ok(edited)
  } catch (rejected: Rejected) {
    Edit.Invalid(rejected.message.orEmpty())
  } catch (_: Exception) {
    Edit.Invalid("Hay un valor que no es válido. Revisalo.")
  }

  private fun changeDateTime(original: Long, values: Map<String, String>, zone: TimeZone): Long {
    if ("date" !in values && "time" !in values) return original
    return Calendar.getInstance(zone).apply {
      timeInMillis = original
      isLenient = false
      values["date"]?.let { raw ->
        val (y, m, d) = date(raw.trim())
        set(Calendar.YEAR, y)
        set(Calendar.MONTH, m - 1)
        set(Calendar.DAY_OF_MONTH, d)
      }
      values["time"]?.let { raw ->
        val (hour, minute) = time(raw)
        set(Calendar.HOUR_OF_DAY, hour)
        set(Calendar.MINUTE, minute)
      }
    }.timeInMillis
  }

  private class Rejected(message: String) : Exception(message)

  private fun time(text: String): Pair<Int, Int> {
    val match = Regex("""(\d{1,2})[:.](\d{2})""").matchEntire(text.trim()) ?: throw Rejected("Hora: escribila como 07:30.")
    val hour = match.groupValues[1].toInt()
    val minute = match.groupValues[2].toInt()
    if (hour !in 0..23 || minute !in 0..59) throw Rejected("Hora: entre 00:00 y 23:59.")
    return hour to minute
  }

  private fun date(text: String): Triple<Int, Int, Int> {
    val match = Regex("""(\d{4})-(\d{2})-(\d{2})""").matchEntire(text.trim()) ?: throw Rejected("Fecha: escribila como 2027-01-15.")
    val (y, m, d) = match.destructured
    runCatching { Calendar.getInstance().apply { isLenient = false; clear(); set(y.toInt(), m.toInt() - 1, d.toInt()) }.timeInMillis }
      .getOrElse { throw Rejected("Fecha: ese día no existe.") }
    return Triple(y.toInt(), m.toInt(), d.toInt())
  }
}
