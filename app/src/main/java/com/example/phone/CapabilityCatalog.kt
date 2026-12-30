package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/** Semantic catalogue only. Android executors remain the authority for permissions and effects. */
object CapabilityCatalog {
  data class Field(val kind: String, val values: List<String> = emptyList(), val min: Long? = null, val max: Long? = null, val maxLength: Int = 2000) {
    fun schema(): JSONObject = if (kind == "strings") JSONObject().put("type", "array").put("maxItems", 20)
      .put("items", JSONObject().put("type", "string").put("maxLength", maxLength))
    else JSONObject().put("type", kind).apply {
      if (values.isNotEmpty()) put("enum", JSONArray(values))
      if (min != null) put("minimum", min)
      if (max != null) put("maximum", max)
      if (kind == "string") put("maxLength", maxLength)
      if (kind == "array") put("items", JSONObject().put("type", "integer").put("minimum", 1).put("maximum", 7)).put("maxItems", 7)
    }
  }
  data class Spec(val type: String, val fields: Map<String, Field>, val required: Set<String>) {
    fun schema(partial: Boolean = false, includeType: Boolean = true): JSONObject {
      val properties = JSONObject().apply { if (includeType) put("type", Field("string", listOf(type)).schema()) }
      fields.forEach { (name, field) -> properties.put(name, field.schema()) }
      return JSONObject().put("type", "object").put("properties", properties)
        .put("required", JSONArray((if (includeType) listOf("type") else emptyList()) + if (partial) emptyList() else required.toList()))
        .put("additionalProperties", false)
    }
  }
  private fun text(vararg values: String) = Field("string", values.toList())
  private fun integer(min: Long = 0, max: Long = Int.MAX_VALUE.toLong()) = Field("integer", min = min, max = max)
  private fun spec(type: String, required: String, vararg fields: Pair<String, Field>) =
    Spec(type, fields.toMap(), required.split(' ').filter { it.isNotEmpty() }.toSet())

  // Device-resolved identities use their own allowlist. The general extractor never emits this schema.
  internal val appShortcut = spec(ShortcutResolver.CAPABILITY, "shortcut", "shortcut" to Field("string", maxLength = 64))

  val specs = listOf(
    spec("timer", "seconds", "seconds" to integer(1), "label" to text()),
    spec("alarm", "hour minute", "hour" to integer(0, 23), "minute" to integer(0, 59), "period" to text("AM", "PM", "24H"), "days" to Field("array"), "label" to text(), "date" to text()),
    spec("volume", "operation", "operation" to text("UP", "DOWN", "SET"), "percent" to integer(0, 100)),
    spec("torch", "enabled", "enabled" to Field("boolean")),
    spec("open_app", "name", "name" to text()),
    spec("navigate", "destination", "destination" to text(), "mode" to text("DRIVING", "WALKING", "BICYCLING", "TRANSIT")),
    spec("maps", "query", "query" to text()),
    spec("dial", "target", "target" to text()),
    spec("calendar", "title date time", "title" to text(), "date" to text(), "time" to text(), "durationSeconds" to integer(1), "description" to text(), "days" to Field("array")),
    spec("calendar_query", "", "title" to text(), "from" to text(), "until" to text(), "at" to text(), "orAt" to text(), "afternoon" to Field("boolean"), "next" to Field("boolean")),
    spec("calendar_update", "", "title" to text(), "from" to text(), "until" to text(), "at" to text(), "orAt" to text(), "afternoon" to Field("boolean"), "newDate" to text(), "newTime" to text(), "durationSeconds" to integer(1)),
    spec("calendar_delete", "", "title" to text(), "from" to text(), "until" to text(), "at" to text(), "orAt" to text(), "afternoon" to Field("boolean")),
    spec("camera", "video", "video" to Field("boolean")),
    spec("youtube", "query", "query" to text()),
    spec("spotify", "query", "query" to text()),
    spec("music", "query", "query" to text(), "app" to text(*MediaApp.entries.map { it.name }.toTypedArray())),
    spec("stopwatch", "operation", "operation" to text("START", "PAUSE", "RESUME", "RESET", "STATUS")),
    spec("clock_list", "alarms", "alarms" to Field("boolean")),
    spec("settings", "kind", "kind" to text("wifi", "bluetooth", "internet", "conectividad", "ajustes")),
    spec("media", "operation", "operation" to text(*MediaOp.entries.map { it.name }.toTypedArray()),
      "packageName" to text(*MediaApp.entries.map { it.packageName }.toTypedArray())),
    spec("temporary_mode", "kind seconds", "kind" to text("MEDIA_VOLUME", "SILENT", "DND"), "seconds" to integer(1, 86400), "percent" to integer(0, 100)),
    spec("platform", "action", "action" to text("SILENT_ON", "SILENT_OFF", "VIBRATE_ON", "DND_ON", "DND_OFF")),
    spec("end_mode", ""),
  ).associateBy { it.type }

  private val texts = Field("strings", maxLength = NotesBook.MAX_ITEM_CHARS)
  private val travel = "mode" to text("DRIVING", "WALKING", "BICYCLING", "TRANSIT")

  /**
   * The catalogue of the single interpretation call ([RequestContract]): [specs] plus every other local action Insto
   * already runs. Apart from [specs] so the Clásica path keeps the schema it was measured with; when Clásica goes, both
   * become one. [ContractCommands] turns these types into the existing commands: nothing here is a new capability.
   */
  val contractSpecs: Map<String, Spec> = specs + listOf(
    spec("volume", "operation", "operation" to text("UP", "DOWN", "SET"), "percent" to integer(0, 100), "points" to integer(1, 100)),
    // 1.114.0: whole days; [CommandDraft.missing] does not ask an hour of them.
    spec("calendar", "title date time", *specs.getValue("calendar").fields.map { it.key to it.value }.toTypedArray(),
      "allDay" to Field("boolean"), "lastDate" to text()),
    spec("media", "operation", "operation" to text(*MediaOp.entries.map { it.name }.toTypedArray()),
      "packageName" to text(*MediaApp.entries.map { it.packageName }.toTypedArray()), "seconds" to integer(1, 3600)),
    spec("platform", "action", "action" to text(*ContractCommands.plainActions.map { it.name }.toTypedArray())),
    spec("timer_control", "operation", "operation" to text(*TimerOp.entries.map { it.name }.toTypedArray()), "label" to text(),
      "seconds" to integer(1, com.example.clock.LocalTimers.MAX_SECONDS.toLong())),
    spec("brightness", "operation", "operation" to text("UP", "DOWN", "SET"), "percent" to integer(0, 100)),
    spec("message", "contact content", "contact" to text(), "content" to text()),
    spec("message_reply", "contact content", "contact" to text(), "content" to text()),
    spec("call_direct", "number", "number" to text()),
    spec("reminder", "text time", "text" to text(), "date" to text(), "time" to text(), "days" to Field("array"),
      "times" to texts, "monthDay" to integer(1, 31)),
    spec("reminder_when", "text condition", "text" to text(), "condition" to text(), "repeat" to Field("boolean"),
      "forDays" to integer(1, ContextRuleSpec.MAX_DAYS.toLong())),
    spec("reminder_event", "event", "text" to text(), "event" to text(), "minutes" to integer(0, EventAnchor.MAX_MINUTES.toLong()),
      "operation" to text("BEFORE", "AFTER"), "kind" to text("START", "END"), "date" to text()),
    spec("reminder_list", ""),
    spec("reminder_delete", "query", "query" to text()),
    spec("note", "text", "text" to text()),
    spec("notes_read", ""),
    spec("list_add", "items", "list" to text(), "items" to texts),
    spec("list_check", "items", "list" to text(), "items" to texts),
    spec("list_remove", "items", "list" to text(), "items" to texts),
    spec("list_read", "", "list" to text()),
    spec("list_clear", "", "list" to text()),
    spec("lists_show", ""),
    spec("weather", "query", "query" to text("NOW", "FEELS_LIKE", "RAIN", "TODAY", "TOMORROW", "DAY", "WEEKEND"), "date" to text(), "place" to text()),
    spec("weather_location", "operation", "operation" to text("refresh", "adaptive", "habitual", "end", "travel", "status")),
    spec("route_time", "destination", "destination" to text(), travel),
    spec("arrival", "contact", "contact" to text(), "destination" to text(), travel),
    spec("scene", "name", "name" to text(), "seconds" to integer(1, 86400), "end" to Field("boolean")),
    spec("routine_run", "name", "name" to text()),
    spec("save_place", "alias address", "alias" to text("casa", "trabajo"), "address" to text()),
    spec("contact_search", "name", "name" to text()),
    spec("contact_phones", "name", "name" to text()),
    spec("app_settings", "name", "name" to text()),
    spec("alarm_dismiss", "label", "label" to text()),
    spec("notification_open", "name", "name" to text()),
    spec("notification_dismiss", "name", "name" to text()),
    spec("text_share", "text", "text" to text()),
    spec("file", "operation", "operation" to text("OPEN", "SEARCH", "SHARE", "COPY", "MOVE", "DELETE"), "name" to text()),
    spec("file_rename", "name newName", "name" to text(), "newName" to text()),
  ).associateBy { it.type }

  val fixed: Map<String, PhoneCommand> = linkedMapOf(
    "torch_on" to PhoneCommand.Torch(true), "torch_off" to PhoneCommand.Torch(false),
    "volume_up" to PhoneCommand.Volume(VolumeOp.UP), "volume_down" to PhoneCommand.Volume(VolumeOp.DOWN),
    "camera_photo" to PhoneCommand.Camera(), "camera_video" to PhoneCommand.Camera(true),
    "stopwatch_start" to PhoneCommand.Stopwatch(StopwatchOp.START), "stopwatch_pause" to PhoneCommand.Stopwatch(StopwatchOp.PAUSE),
    "stopwatch_resume" to PhoneCommand.Stopwatch(StopwatchOp.RESUME), "stopwatch_reset" to PhoneCommand.Stopwatch(StopwatchOp.RESET),
    "stopwatch_show" to PhoneCommand.Stopwatch(StopwatchOp.STATUS),
    "alarms_show" to PhoneCommand.ClockList(true), "timers_show" to PhoneCommand.ClockList(false),
    "media_play" to PhoneCommand.Media(MediaOp.PLAY), "media_pause" to PhoneCommand.Media(MediaOp.PAUSE),
    "media_next" to PhoneCommand.Media(MediaOp.NEXT), "media_previous" to PhoneCommand.Media(MediaOp.PREVIOUS),
    "media_status" to PhoneCommand.Media(MediaOp.STATUS), "end_mode" to PhoneCommand.EndMode,
  )
  val parameterChoices = linkedMapOf(
    "timer" to "Crear temporizador; duración y etiqueta si se indica.",
    "alarm" to "Crear alarma; hora y período explícitos, repetición opcional; sin fecha especial.",
    "navigate" to "Navegar a destino en Maps; modo opcional, sin restricciones de ruta.",
    "maps" to "Buscar lugares en Maps.", "dial" to "Preparar llamada a nombre o número, sin llamar automáticamente.",
    "calendar" to "Preparar evento con título, fecha, hora y duración.",
    "calendar_query" to "Consultar el calendario local por título, intervalo u horario.",
    "calendar_update" to "Modificar fecha, hora o duración de un evento seleccionado localmente.",
    "calendar_delete" to "Eliminar un evento seleccionado localmente, tras confirmación.",
    "youtube" to "Buscar en YouTube.", "music" to "Reproducir un título; conservar Spotify o YouTube si se indicó. Es distinto de buscar o de controlar la reproducción actual.",
    "volume_set" to "Ajustar volumen multimedia a porcentaje explícito.",
    "open_app" to "Abrir aplicación por su nombre.", "settings" to "Abrir ajustes de conectividad; no cambiar conectividad automáticamente.",
    "temporary_mode" to "Aplicar volumen multimedia/silencio/No molestar por duración explícita y restaurar.",
    "workflow" to "Secuencia explícita de dos a diez acciones admitidas para hacer ahora; sin condiciones ni pasos omitidos.",
  )
  /**
   * Categories Decisions offered twice under two names until 2.x (docs/ENRUTAMIENTO-SEMANTICO.md, «Identificadores
   * canónicos»). One name per intent is offered now; the other is still read wherever it was written (answers
   * recorded in tests and fixtures, Lab cases, scripted classifiers, older logs) and means exactly the canonical one.
   * Each canonical name keeps the path its fixtures were written for: opening an app is the registry's `app_open`
   * (local reading first, then extraction); ending a temporary mode is the fixed action `end_mode`, whose own checks
   * (extra parameters, questions) already apply. The command types of [PhoneCommandCodec] are unchanged.
   */
  val aliases: Map<String, String> = mapOf("open_app" to "app_open", "temporary_mode_end" to "end_mode")

  /** The canonical category of [choice]: itself, or the one an alias stands for. */
  fun canonical(choice: String): String = aliases[choice] ?: choice

  val choices: Map<String, String> = LinkedHashMap(LocalIntentRegistry.default.choices).apply {
    // The registry's own id for ending a temporary mode stays a local intent; Decisions is offered the fixed action.
    remove("temporary_mode_end")?.let { put("end_mode", it) }
    put("settings", "Abrir ajustes de conectividad, sin activar ni desactivar redes. Obligatorios: kind.")
    parameterChoices.forEach { (key, description) -> if (key !in aliases) putIfAbsent(key, description) }
  }

  // Groq confirmation keeps the metadata it used before Decisions descriptions were compacted.
  internal fun verificationCriterion(choice: String): String =
    LocalIntentRegistry.default.verificationCriterion(choice)
      ?: fixed[choice]?.let { PhoneCommandCodec.summary(it) + "; sin parámetros ni condiciones adicionales." }
      ?: parameterChoices[choice]
      ?: choices.getValue(choice)

  private fun fixedCommand(choice: String): PhoneCommand? =
    fixed[choice] ?: LocalIntentRegistry.default.definitions.firstOrNull { it.id == choice }?.fixed

  fun extractionType(choice: String): String = when (choice) {
    "volume_set" -> "volume"
    "app_open" -> "open_app"
    else -> fixedCommand(choice)?.let { PhoneCommandCodec.encode(it).getString("type") } ?: choice
  }

  fun acceptsDraft(choice: String, draft: CommandDraft): Boolean {
    if (draft.type != extractionType(choice)) return false
    val expected = fixedCommand(choice)?.let(PhoneCommandCodec::encode) ?: return true
    val actual = draft.json()
    return expected.keys().asSequence().all { actual.opt(it) == expected.get(it) } &&
      actual.keys().asSequence().all(expected::has)
  }

  fun accepts(choice: String, command: PhoneCommand): Boolean = when {
    choice == "workflow" -> true
    choice in fixed -> fixed[choice] == command
    choice == "volume_set" -> command is PhoneCommand.Volume && command.operation == VolumeOp.SET
    else -> LocalIntentRegistry.default.definitions.firstOrNull { it.id == choice }?.accepts?.invoke(command)
      ?: (PhoneCommandCodec.encode(command).getString("type") == choice)
  }

  /** [types]: only those command types (a narrowed proposal for a choice already known); null: the whole catalogue. */
  fun commandSchema(partial: Boolean = false, types: Set<String>? = null, catalog: Map<String, Spec> = specs): JSONObject {
    val variants = catalog.values.filter { types == null || it.type in types }.flatMap { spec -> when (spec.type) {
      "volume" -> listOf(
        spec.copy(fields = spec.fields + ("operation" to text("UP", "DOWN"))),
        spec.copy(fields = spec.fields + ("operation" to text("SET")), required = spec.required + "percent"))
      "temporary_mode" -> listOf(
        spec.copy(fields = spec.fields + ("kind" to text("SILENT", "DND"))),
        spec.copy(fields = spec.fields + ("kind" to text("MEDIA_VOLUME")), required = spec.required + "percent"))
      else -> listOf(spec)
    } }
    return JSONObject().put("anyOf", JSONArray(variants.map { it.schema(partial) }))
  }
}
