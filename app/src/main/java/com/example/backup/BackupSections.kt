package com.example.backup

import com.example.data.FloatingPillMode
import com.example.data.OrbHoldBehavior
import com.example.data.VolumeKeyTrigger
import com.example.data.WhatsAppFlavor
import com.example.phone.ConfiguredRoutine
import com.example.phone.ConfiguredRoutineStore
import com.example.phone.RoutineOrigin
import com.example.phone.QuickActionMarks
import com.example.phone.QuickMark
import com.example.phone.PhoneCommandParser
import com.example.whatsapp.PhoneNumberUtils
import org.json.JSONArray
import org.json.JSONObject

private fun change(changes: List<String>, warnings: List<String>, attention: List<String>,
  snapshot: suspend () -> Restorable, commit: suspend () -> Unit) = object : PreparedChange {
  override val changes = changes.ifEmpty { listOf("Sin cambios.") }
  override val warnings = warnings
  override val attention = attention
  override suspend fun snapshot() = snapshot()
  override suspend fun commit() = commit()
}

// ---------------------------------------------------------------------------------------------------------------
// Credentials
// ---------------------------------------------------------------------------------------------------------------

/** A key of a service that only needs to be saved (1.122.0). [field]: its stable name in a copy. */
enum class ServiceKey(val field: String, val label: String) {
  RAINBOW("rainbowKey", "Rainbow Weather"),
  ROUTES("routesKey", "Google Routes"),
}

/** The app's own secure storage of provider keys (Android Keystore through GroqKeyStore and GeminiSettings). */
interface CredentialAccess {
  fun groqKey(): String?
  fun saveGroqKey(value: String)
  fun clearGroqKey()
  fun geminiKey(): String?
  /** Saves the key without changing the Decisions switch. */
  fun saveGeminiKey(value: String)
  /** Removes the key and the switch. */
  fun clearGeminiKey()
  fun geminiEnabled(): Boolean
  fun setGeminiEnabled(value: Boolean)
  fun localChoice(): Boolean
  fun setLocalChoice(value: Boolean)
  fun serviceKey(service: ServiceKey): String?
  fun saveServiceKey(service: ServiceKey, value: String)
  fun clearServiceKey(service: ServiceKey)
}

/** «Groq, Gemini y Rainbow Weather». */
private fun listed(names: List<String>) = if (names.size < 2) names.joinToString() else names.dropLast(1).joinToString() + " y " + names.last()

/**
 * API keys travel only inside the encrypted payload: read here through the app's own storage and written back with
 * the same methods, so the destination phone encrypts them with its own Keystore key. A key missing from the backup
 * never deletes the local one; an existing different key is replaced only with explicit consent.
 */
class CredentialsSection(private val access: CredentialAccess) : BackupSection {
  override val category = BackupCategory.CREDENTIALS

  override suspend fun export(): JSONObject? {
    val groq = access.groqKey()
    val gemini = access.geminiKey()
    val services = services()
    if (groq == null && gemini == null && services.isEmpty() && !access.localChoice()) return null
    return JSONObject().apply {
      groq?.let { put("groqKey", it) }
      gemini?.let { put("geminiKey", it); put("geminiEnabled", access.geminiEnabled()) }
      put("geminiLocalChoice", access.localChoice())
      services.forEach { (service, key) -> put(service.field, key) }
    }
  }

  private fun services(): Map<ServiceKey, String> =
    ServiceKey.entries.mapNotNull { service -> access.serviceKey(service)?.let { service to it } }.toMap()

  override suspend fun describeCurrent(): String? = (listOfNotNull(
    "Groq".takeIf { access.groqKey() != null }, "Gemini".takeIf { access.geminiKey() != null },
  ) + services().keys.map { it.label }).takeIf { it.isNotEmpty() }?.let { "Claves de ${listed(it)}" }

  private class Keys(val groq: String?, val gemini: String?, val enabled: Boolean?, val localChoice: Boolean?, val services: Map<ServiceKey, String>)

  private fun keys(json: JSONObject): Keys {
    fun key(name: String): String? {
      if (!json.has(name)) return null
      val value = json.get(name)
      require(value is String && value.isNotEmpty() && value.length <= 512 && value.none(Char::isWhitespace)) {
        "Una clave de API del archivo no tiene un formato válido."
      }
      return value
    }
    fun flag(name: String): Boolean? = if (!json.has(name)) null else (json.get(name) as? Boolean
      ?: throw IllegalArgumentException("Un ajuste de proveedores no es válido."))
    return Keys(key("groqKey"), key("geminiKey"), flag("geminiEnabled"), flag("geminiLocalChoice"),
      ServiceKey.entries.mapNotNull { service -> key(service.field)?.let { service to it } }.toMap())
  }

  override fun validate(json: JSONObject): CategorySummary {
    val keys = keys(json)
    val parts = listOfNotNull("clave de Groq".takeIf { keys.groq != null }, "clave de Gemini".takeIf { keys.gemini != null }) +
      keys.services.keys.map { "clave de ${it.label}" }
    val decisions = keys.enabled?.let { if (it) " · Gemini Decisions activado" else " · Gemini Decisions desactivado" }.orEmpty()
    return CategorySummary((if (parts.isEmpty()) "Sin claves" else "Incluye " + listed(parts)) + decisions)
  }

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = keys(json)
    val groqNow = access.groqKey()
    val geminiNow = access.geminiKey()
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val attention = mutableListOf<String>()
    fun decide(name: String, now: String?, backup: String?, consent: Boolean): Boolean = when {
      backup == null || backup == now -> false
      now == null -> { changes += "Se restaura la clave de $name."; true }
      mode == RestoreMode.REPLACE || consent -> {
        changes += "Se reemplaza la clave de $name."
        warnings += "La clave de $name actual se reemplaza por la del respaldo."
        true
      }
      else -> { attention += "Se conservó tu clave de $name actual: la del respaldo es distinta."; false }
    }
    val writeGroq = decide("Groq", groqNow, incoming.groq, options.replaceGroqKey)
    val writeGemini = decide("Gemini", geminiNow, incoming.gemini, options.replaceGeminiKey)
    val writeServices = incoming.services.filter { (service, key) ->
      decide(service.label, access.serviceKey(service), key, service in options.replaceServiceKeys) }
    val geminiAfter = if (writeGemini) incoming.gemini else geminiNow
    // The switch follows the backup when the key came from it, or always in replace mode if a key will exist.
    val enabled = incoming.enabled?.takeIf { geminiAfter != null && (writeGemini || mode == RestoreMode.REPLACE) }
    if (enabled != null && enabled != access.geminiEnabled()) changes += if (enabled) "Se activa Gemini Decisions." else "Se desactiva Gemini Decisions."
    val choice = incoming.localChoice?.takeIf { it != access.localChoice() && (it || mode == RestoreMode.REPLACE) }
    return change(changes, warnings, attention,
      snapshot = {
        val groq = access.groqKey(); val gemini = access.geminiKey()
        val flag = access.geminiEnabled(); val local = access.localChoice()
        val services = writeServices.keys.associateWith { access.serviceKey(it) }
        Restorable {
          if (groq == null) access.clearGroqKey() else access.saveGroqKey(groq)
          if (gemini == null) access.clearGeminiKey() else { access.saveGeminiKey(gemini); access.setGeminiEnabled(flag) }
          access.setLocalChoice(local)
          services.forEach { (service, key) -> if (key == null) access.clearServiceKey(service) else access.saveServiceKey(service, key) }
        }
      },
      commit = {
        if (writeGroq) access.saveGroqKey(incoming.groq!!)
        if (writeGemini) access.saveGeminiKey(incoming.gemini!!)
        if (enabled != null) access.setGeminiEnabled(enabled)
        if (choice != null) access.setLocalChoice(choice)
        writeServices.forEach { (service, key) -> access.saveServiceKey(service, key) }
      })
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Assistant preferences
// ---------------------------------------------------------------------------------------------------------------

/** AssistantPreferencesRepository's backup methods, behind an interface for tests. */
interface AssistantAccess {
  suspend fun values(): Map<String, Any>
  suspend fun write(set: Map<String, Any>, remove: Set<String>)
}

/**
 * Assistant settings by stable name. Content: `{"values":{name: value}, "cleared":[names]}`. A name in «cleared» was
 * unset (default) when exported: it is removed only by a replace, after a warning. A name in neither list is unknown
 * and is never touched.
 */
class AssistantSection(private val access: AssistantAccess) : BackupSection {
  override val category = BackupCategory.ASSISTANT

  private sealed interface Type {
    data class Choice(val names: Set<String>) : Type
    data object Flag : Type
    data object Name : Type
    data object Phone : Type
    /** «No sugerir esto»: keys of [com.example.phone.HabitSuggestions], never free text. */
    data object HabitKeys : Type
    /** Modelos de IA: the JSON of [com.example.ai.AiModelConfig]; models outside the catalog are dropped on read. */
    data object AiModels : Type
  }

  private fun choices(values: Array<out Enum<*>>) = Type.Choice(values.map { it.name }.toSet())

  /** Must match AssistantPreferencesRepository.BACKUP_KEYS; a test checks it. */
  private val schema: Map<String, Type> = linkedMapOf(
    "contact_name" to Type.Name, "contact_phone" to Type.Phone,
    "orb_hold_behavior" to choices(OrbHoldBehavior.entries.toTypedArray()),
    "whatsapp_flavor" to choices(WhatsAppFlavor.entries.toTypedArray()),
    "volume_key_trigger" to choices(VolumeKeyTrigger.entries.toTypedArray()),
    "floating_pill_mode" to choices(FloatingPillMode.entries.toTypedArray()),
    "eyes_free_cues" to Type.Flag,
    "groq_vocabulary" to Type.Flag, "groq_pinned_contact_hints" to Type.Flag, "early_transcription" to Type.Flag,
    "groq_whisper_model_choice" to choices(com.example.speech.GroqWhisperModel.entries.toTypedArray()),
    "groq_language_auto" to Type.Flag,
    "transcription_provider" to choices(com.example.speech.TranscriptionProvider.entries.toTypedArray()),
    "ai_models" to Type.AiModels,
    "open_keyboard_with_assistant" to Type.Flag, "local_transcription_fallback" to Type.Flag,
    "answer_speech" to choices(com.example.speech.AnswerSpeechMode.entries.toTypedArray()),
    "habit_suggestions" to Type.Flag, "habit_suggestions_muted" to Type.HabitKeys,
    "follow_up_listening" to choices(com.example.phone.FollowUpMode.entries.toTypedArray()),
    "confirm_hold" to Type.Flag,
  )
  val names: Set<String> get() = schema.keys

  private val contacts = listOf("contact_name" to "contact_phone")
  private val labels = mapOf("contact_phone" to "contacto fijado")

  override suspend fun export(): JSONObject? {
    val values = access.values().filterKeys { it in schema }
    if (values.isEmpty()) return null
    return JSONObject().put("values", JSONObject(values)).put("cleared", JSONArray(schema.keys.filter { it !in values }))
  }

  override suspend fun describeCurrent(): String? {
    val values = access.values()
    if (values.isEmpty()) return null
    val people = listOfNotNull("contacto fijado".takeIf { "contact_phone" in values })
    return "${values.size} ajustes" + if (people.isEmpty()) "" else " · " + people.joinToString(" y ")
  }

  private class Parsed(val values: Map<String, Any>, val cleared: Set<String>)

  private fun parse(json: JSONObject): Parsed {
    val rawValues = json.optJSONObject("values") ?: JSONObject()
    val values = linkedMapOf<String, Any>()
    for (name in rawValues.keys()) {
      // A setting from a newer Insto, or one retired ([com.example.data.RetiredPreferences]): skipped, never guessed.
      val type = schema[name] ?: continue
      // 1.73.0: a pill «only in the car or with Bluetooth» from an older file restores as «off», like the migration.
      val value = rawValues.get(name).let {
        if (name == com.example.data.RetiredPreferences.PILL_KEY && it == com.example.data.RetiredPreferences.RETIRED_PILL_MODE)
          FloatingPillMode.OFF.name else it
      }
      val valid = when (type) {
        is Type.Choice -> value is String && value in type.names
        Type.Flag -> value is Boolean
        Type.Name -> value is String && value.isNotBlank() && value.length <= 100
        Type.Phone -> value is String && value.length <= 40 && PhoneNumberUtils.isValidPhoneNumber(value)
        Type.HabitKeys -> value is String && com.example.phone.HabitSuggestions.validMuted(value)
        Type.AiModels -> value is String && com.example.ai.AiModelConfig.valid(value)
      }
      require(valid) { "El ajuste «$name» del archivo no es válido." }
      values[name] = value
    }
    val clearedJson = json.optJSONArray("cleared") ?: JSONArray()
    val cleared = (0 until clearedJson.length()).map { clearedJson.getString(it) }.filter { it in schema && it !in values }.toSet()
    for ((nameKey, phoneKey) in contacts) {
      require(nameKey !in values || phoneKey in values) { "Un contacto del archivo no tiene número." }
    }
    return Parsed(values, cleared)
  }

  override fun validate(json: JSONObject): CategorySummary {
    val parsed = parse(json)
    val people = contacts.mapNotNull { (_, phone) -> labels[phone]?.takeIf { phone in parsed.values } }
    return CategorySummary("${parsed.values.size} ajustes" + if (people.isEmpty()) "" else " · " + people.joinToString(" y "))
  }

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = parse(json)
    val current = access.values()
    val set = linkedMapOf<String, Any>()
    val remove = mutableSetOf<String>()
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val attention = mutableListOf<String>()
    val contactKeys = contacts.flatMap { it.toList() }.toSet()
    for ((nameKey, phoneKey) in contacts) {
      val label = labels.getValue(phoneKey)
      val phone = incoming.values[phoneKey] as String?
      when {
        phone == null && phoneKey in incoming.cleared && mode == RestoreMode.REPLACE && phoneKey in current -> {
          remove += listOf(nameKey, phoneKey); warnings += "Se borra el $label actual."
        }
        phone == null -> Unit
        current[phoneKey] == phone && current[nameKey] == incoming.values[nameKey] -> Unit
        phoneKey !in current || mode == RestoreMode.REPLACE -> {
          set[phoneKey] = phone
          incoming.values[nameKey]?.let { set[nameKey] = it } ?: remove.add(nameKey)
          changes += "Se restaura el $label."
          if (phoneKey in current) warnings += "Se reemplaza el $label actual."
        }
        else -> attention += "Se conservó tu $label actual: el del respaldo es distinto."
      }
    }
    var restored = 0
    var replaced = 0
    for ((name, value) in incoming.values) {
      if (name in contactKeys) continue
      when {
        current[name] == value -> Unit
        name !in current -> { set[name] = value; restored++ }
        mode == RestoreMode.REPLACE -> { set[name] = value; replaced++ }
      }
    }
    if (mode == RestoreMode.REPLACE) {
      val reset = incoming.cleared.filter { it !in contactKeys && it in current }
      remove += reset
      if (reset.isNotEmpty()) warnings += "${reset.size} ajustes vuelven a su valor predeterminado."
    }
    if (restored > 0) changes += "Se restauran $restored ajustes."
    if (replaced > 0) { changes += "Se reemplazan $replaced ajustes."; warnings += "Se sobrescriben $replaced ajustes actuales." }
    return change(changes, warnings, attention,
      snapshot = {
        val before = access.values().filterKeys { it in schema }
        Restorable { access.write(before, schema.keys - before.keys) }
      },
      commit = { if (set.isNotEmpty() || remove.isNotEmpty()) access.write(set, remove) })
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Routines
// ---------------------------------------------------------------------------------------------------------------

/**
 * Configured routines, validated by [ConfiguredRoutineStore.decode]. Restoring only stores them; nothing runs. Which
 * of them are the panel's quick actions travels beside them («quick», optional: a backup without it, or an older
 * version reading this one, keeps working). Without it, the quick actions are found again as on an update
 * ([QuickActionMarks.migrate]), and nothing is deleted.
 */
class RoutinesSection(private val store: ConfiguredRoutineStore) : BackupSection {
  override val category = BackupCategory.ROUTINES

  override suspend fun export(): JSONObject? {
    val (routines, quick) = store.readState()
    if (routines.isEmpty()) return null
    // Keep the legacy routines and quick arrays readable by older versions.
    val ids = JSONObject().apply { routines.forEach { put(it.name, it.id) } }
    // 1.48.0: «guardá eso como…» travels beside them too, so an older version still reads the routines.
    val origins = JSONObject().apply { routines.filter { it.origin != RoutineOrigin.IMPORTED }.forEach { put(it.name, it.origin.name) } }
    return JSONObject().put("routines", JSONArray(ConfiguredRoutineStore.encode(routines, includeIds = false, includeOrigin = false)))
      .put("routineIds", ids).put("routineOrigins", origins).put("quick", JSONObject(QuickActionMarks.encode(quick)).getJSONArray("items"))
  }

  override suspend fun describeCurrent(): String? = runCatching { store.read() }.getOrDefault(emptyList())
    .takeIf { it.isNotEmpty() }?.let { "${it.size} rutinas" }

  private fun parse(json: JSONObject): List<ConfiguredRoutine> {
    val array = JSONArray(requireNotNull(json.optJSONArray("routines")) { "Falta la lista de rutinas." }.toString())
    val ids = json.optJSONObject("routineIds")
    if (ids != null) for (index in 0 until array.length()) {
      val routine = array.optJSONObject(index) ?: continue
      ids.optString(routine.optString("name")).takeIf(String::isNotBlank)?.let { routine.put("id", it) }
    }
    val origins = json.optJSONObject("routineOrigins")
    if (origins != null) for (index in 0 until array.length()) {
      val routine = array.optJSONObject(index) ?: continue
      origins.optString(routine.optString("name")).takeIf { it in RoutineOrigin.entries.map(RoutineOrigin::name) }?.let { routine.put("origin", it) }
    }
    return try { ConfiguredRoutineStore.decode(array.toString()) }
      catch (error: IllegalArgumentException) { throw IllegalArgumentException(error.message?.takeIf { it.length < 120 } ?: "Hay rutinas no válidas.") }
      catch (error: org.json.JSONException) { throw IllegalArgumentException("Hay rutinas dañadas.") }
  }

  private fun parseQuick(json: JSONObject, routines: List<ConfiguredRoutine>): List<QuickMark> {
    val array = json.optJSONArray("quick") ?: return QuickActionMarks.migrate(routines)
    val marks = runCatching { QuickActionMarks.decode(JSONObject().put("items", array).toString()) }.getOrDefault(emptyList())
    return QuickActionMarks.resolve(marks, routines)
  }

  override fun validate(json: JSONObject) = CategorySummary("${parse(json).size} rutinas")

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = parse(json)
    val incomingQuick = parseQuick(json, incoming)
    val current = store.readState()
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val attention = mutableListOf<String>()
    val final = if (mode == RestoreMode.MERGE) {
      val names = current.routines.map { PhoneCommandParser.normalize(it.name) }.toSet()
      val ids = current.routines.map { it.id }.toSet()
      val added = incoming.filter { PhoneCommandParser.normalize(it.name) !in names && it.id !in ids }
      val kept = incoming.size - added.size
      require(current.routines.size + added.size <= 50) { "Al fusionar habría más de 50 rutinas. Elegí reemplazar o borrá alguna." }
      if (added.isNotEmpty()) changes += "Se agregan ${added.size} rutinas."
      if (kept > 0) attention += "$kept rutinas del respaldo coinciden con una tuya; se conservaron las tuyas."
      val addedIds = added.map { it.id }.toSet()
      ConfiguredRoutineStore.Snapshot(current.routines + added, current.quick + incomingQuick.filter { it.routineId in addedIds })
    } else {
      changes += "Se restauran ${incoming.size} rutinas."
      if (current.routines.isNotEmpty()) warnings += "Se reemplazan tus ${current.routines.size} rutinas actuales."
      ConfiguredRoutineStore.Snapshot(incoming, incomingQuick)
    }
    ConfiguredRoutineStore.decode(ConfiguredRoutineStore.encode(final.routines))
    var committed: ConfiguredRoutineStore.Snapshot? = null
    return change(changes, warnings, attention,
      snapshot = { Restorable { committed?.let { store.replace(current, expected = it) } } },
      commit = { committed = store.replace(final, expected = current) })
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Saved places
// ---------------------------------------------------------------------------------------------------------------

interface PlacesAccess {
  fun address(alias: String): String?
  fun save(alias: String, address: String)
  fun remove(alias: String)
  /** «Usar el wifi de casa» (1.39.0): the network's name and the source chosen («wifi» or «ubicacion»). */
  fun wifi(alias: String): String? = null
  fun source(alias: String): String? = null
  fun restoreWifi(alias: String, ssid: String?, source: String?) = Unit
}

/** «casa» and «trabajo». Content: `{"casa": "…" | null, "trabajo": "…" | null}`; an absent alias is not touched. */
class PlacesSection(private val access: PlacesAccess) : BackupSection {
  override val category = BackupCategory.PLACES
  private val aliases = listOf("casa", "trabajo")

  override suspend fun export(): JSONObject? {
    val values = aliases.associateWith { access.address(it) }
    val wifi = aliases.associateWith { access.wifi(it) }.filterValues { it != null }
    val sources = aliases.associateWith { access.source(it) }.filterValues { it != null }
    if (values.values.all { it == null } && wifi.isEmpty()) return null
    return JSONObject().apply {
      values.forEach { (alias, address) -> put(alias, address ?: JSONObject.NULL) }
      if (wifi.isNotEmpty()) put("wifi", JSONObject(wifi))
      if (sources.isNotEmpty()) put("source", JSONObject(sources))
    }
  }

  /** The wifi of each place and its source (1.39.0); a backup from before has none and changes nothing. */
  private fun wifi(json: JSONObject): Map<String, Pair<String?, String?>> {
    val wifi = json.optJSONObject("wifi")
    val source = json.optJSONObject("source")
    if (wifi == null && source == null) return emptyMap()
    return aliases.associateWith { alias ->
      val ssid = wifi?.optString(alias)?.takeIf { it.isNotEmpty() }
      val chosen = source?.optString(alias)?.takeIf { it.isNotEmpty() }
      require(ssid == null || ssid.length <= 64) { "El wifi de «$alias» no es válido." }
      require(chosen == null || chosen in setOf("wifi", "ubicacion")) { "La fuente de «$alias» no es válida." }
      ssid to chosen
    }
  }

  override suspend fun describeCurrent(): String? = aliases.filter { access.address(it) != null }
    .takeIf { it.isNotEmpty() }?.joinToString(" y ")

  private fun parse(json: JSONObject): Map<String, String?> = aliases.filter { json.has(it) }.associateWith { alias ->
    if (json.isNull(alias)) null else (json.get(alias) as? String)?.takeIf { it.isNotBlank() && it.length <= 500 }
      ?: throw IllegalArgumentException("La dirección de «$alias» no es válida.")
  }

  override fun validate(json: JSONObject): CategorySummary {
    wifi(json)
    val present = parse(json).filterValues { it != null }.keys
    return CategorySummary(if (present.isEmpty()) "Sin lugares" else present.joinToString(" y "))
  }

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = parse(json)
    val save = linkedMapOf<String, String>()
    val remove = mutableListOf<String>()
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val attention = mutableListOf<String>()
    for ((alias, address) in incoming) {
      val now = access.address(alias)
      when {
        address == null -> if (mode == RestoreMode.REPLACE && now != null) { remove += alias; warnings += "Se borra la dirección de «$alias»." }
        address == now -> Unit
        now == null -> { save[alias] = address; changes += "Se restaura «$alias»." }
        mode == RestoreMode.REPLACE -> { save[alias] = address; changes += "Se reemplaza «$alias»."; warnings += "Se reemplaza la dirección actual de «$alias»." }
        else -> attention += "Se conservó tu dirección de «$alias»: la del respaldo es distinta."
      }
    }
    val networks = wifi(json).filter { (alias, value) -> mode == RestoreMode.REPLACE || access.wifi(alias) == null && value.first != null }
    if (networks.isNotEmpty()) changes += "Se restaura el wifi de ${networks.keys.joinToString(" y ")}."
    return change(changes, warnings, attention,
      snapshot = {
        val before = aliases.associateWith { access.address(it) }
        val beforeWifi = aliases.associateWith { access.wifi(it) to access.source(it) }
        Restorable {
          before.forEach { (alias, address) -> if (address == null) access.remove(alias) else access.save(alias, address) }
          beforeWifi.forEach { (alias, value) -> access.restoreWifi(alias, value.first, value.second) }
        }
      },
      commit = {
        save.forEach { (alias, address) -> access.save(alias, address) }; remove.forEach(access::remove)
        networks.forEach { (alias, value) -> access.restoreWifi(alias, value.first, value.second) }
      })
  }
}
