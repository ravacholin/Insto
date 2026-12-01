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
    is PhoneCommand.TemporaryMode -> listOfNotNull(
      Field("minutes", "Duración (min)", ((command.seconds + 59) / 60).toString(), Kind.NUMBER, 1, 1440),
      if (command.kind == ModeKind.MEDIA_VOLUME) Field("percent", "Volumen (%)", command.percent.toString(), Kind.NUMBER, 0, 100) else null)
    is PhoneCommand.CalendarEvent -> {
      val begin = Calendar.getInstance(zone).apply { timeInMillis = command.beginMillis }
      listOf(
        Field("title", "Título", command.title, Kind.TEXT),
        Field("date", "Fecha", "%04d-%02d-%02d".format(begin.get(Calendar.YEAR), begin.get(Calendar.MONTH) + 1, begin.get(Calendar.DAY_OF_MONTH)), Kind.DATE),
        Field("time", "Hora", "%02d:%02d".format(begin.get(Calendar.HOUR_OF_DAY), begin.get(Calendar.MINUTE)), Kind.TIME),
        Field("minutes", "Duración (min)", ((command.endMillis - command.beginMillis) / 60_000).toString(), Kind.NUMBER, 1, 31L * 24 * 60))
    }
    else -> emptyList()
  }

  /** Omniremote: the capability's own parameters besides the device (a number within its bounds, or on/off). */
  private fun omniremoteFields(command: PhoneCommand.Platform): List<Field> = runCatching {
    val (spec, params) = InstinctCapabilities.platform(command)
    spec.parameters.fields.filterKeys { it != "device" }.mapNotNull { (key, rule) ->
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
    else -> key
  }

  /** The command with [values] (by [Field.key]); anything missing keeps its current value. */
  fun apply(command: PhoneCommand, values: Map<String, String>, zone: TimeZone = TimeZone.getDefault()): Edit = try {
    fun text(key: String, current: String) = values[key]?.trim() ?: current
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
        val (hour, minute) = time(text("time", "%02d:%02d".format(command.hour, command.minute)))
        val date = if (command.days.isNotEmpty()) null else text("date", command.date.orEmpty()).ifBlank { null }?.also { date(it) }
        command.copy(hour = hour, minute = minute, date = date, label = text("label", command.label).take(100))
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
        // A duration chosen now is relative: the end that was fixed before no longer applies.
        command.copy(seconds = (minutes * 60).toInt(), percent = percent, approximate = false, deadlineMillis = null)
      }
      is PhoneCommand.CalendarEvent -> {
        val title = text("title", command.title).take(200).ifBlank { throw Rejected("El evento necesita un título.") }
        val begin = Calendar.getInstance(zone).apply { timeInMillis = command.beginMillis }
        val (y, m, d) = date(text("date", "%04d-%02d-%02d".format(begin.get(Calendar.YEAR), begin.get(Calendar.MONTH) + 1, begin.get(Calendar.DAY_OF_MONTH))))
        val (hour, minute) = time(text("time", "%02d:%02d".format(begin.get(Calendar.HOUR_OF_DAY), begin.get(Calendar.MINUTE))))
        val minutes = number("minutes", (command.endMillis - command.beginMillis) / 60_000, 1..31L * 24 * 60, "Duración")
        val start = Calendar.getInstance(zone).apply { isLenient = false; clear(); set(y, m - 1, d, hour, minute, 0) }.timeInMillis
        command.copy(title = title, beginMillis = start, endMillis = start + minutes * 60_000)
      }
      else -> command
    }
    // The same validation as a stored command: bounds, fields, nothing the codec would refuse.
    Edit.Ok(PhoneCommandCodec.decode(PhoneCommandCodec.encode(edited)))
  } catch (rejected: Rejected) {
    Edit.Invalid(rejected.message.orEmpty())
  } catch (_: Exception) {
    Edit.Invalid("Hay un valor que no es válido. Revisalo.")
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
