package com.example.backup

import android.content.Context
import android.content.SharedPreferences
import com.example.data.AssistantRoutingSettings
import com.example.data.PhraseRewriteStore
import com.example.data.PhraseRewrites
import com.example.phone.AssistantRouting
import com.example.phone.Destination
import com.example.phone.DestinationPreferences
import com.example.phone.PhoneCommandParser
import com.example.phone.ProactiveScheduler
import com.example.phone.RainSettings
import com.example.phone.SceneCodec
import com.example.phone.SceneDefinition
import com.example.phone.SceneParser
import com.example.phone.SceneStore
import java.util.Calendar
import java.util.UUID
import org.json.JSONArray
import org.json.JSONObject

// 1.95.0: scenes, text replacements, destination preferences and the settings of the suggestions. Each item is checked
// on its own: one that is not valid is left out and said, and the rest is restored. Never the scene that is on, what
// was already suggested or the corrections counted so far: those belong to this phone.

private fun prepared(changes: List<String>, warnings: List<String>, attention: List<String>,
  snapshot: suspend () -> Restorable, commit: suspend () -> Unit) = object : PreparedChange {
  override val changes = changes.ifEmpty { listOf("Sin cambios.") }
  override val warnings = warnings
  override val attention = attention
  override suspend fun snapshot() = snapshot()
  override suspend fun commit() = commit()
}

private fun count(n: Int, one: String, many: String) = if (n == 1) "1 $one" else "$n $many"

private fun skipped(n: Int): String? = when (n) {
  0 -> null
  1 -> "1 dato no válido se omite"
  else -> "$n datos no válidos se omiten"
}

private fun summary(text: String, skipped: Int) = CategorySummary(listOfNotNull(text, skipped(skipped)).joinToString(" · "))

// ---------------------------------------------------------------------------------------------------------------
// Scenes
// ---------------------------------------------------------------------------------------------------------------

interface ScenesAccess {
  /** Throws when the scenes cannot be read, so a merge never writes over them. */
  fun read(): List<SceneDefinition>
  fun write(scenes: List<SceneDefinition>)
}

/** The person's scenes: name, aliases, steps and when to suggest them. Restoring never activates one. */
class ScenesSection(private val access: ScenesAccess) : BackupSection {
  override val category = BackupCategory.SCENES

  override suspend fun export(): JSONObject? = access.read().takeIf { it.isNotEmpty() }
    ?.let { JSONObject().put("scenes", JSONArray(SceneCodec.encode(it))) }

  override suspend fun describeCurrent(): String? = runCatching { access.read() }.getOrDefault(emptyList())
    .takeIf { it.isNotEmpty() }?.let { count(it.size, "escena", "escenas") }

  private class Parsed(val scenes: List<SceneDefinition>, val skipped: Int)

  private fun parse(json: JSONObject): Parsed {
    val array = requireNotNull(json.optJSONArray("scenes")) { "Falta la lista de escenas." }
    val scenes = ArrayList<SceneDefinition>()
    var skipped = 0
    for (index in 0 until array.length()) {
      val raw = array.optJSONObject(index)
      val scene = raw?.let { runCatching { SceneCodec.decode(JSONArray().put(it).toString()).firstOrNull() }.getOrNull() }
        ?.let { if (raw.optString("id").isBlank()) it.copy(id = UUID.randomUUID().toString()) else it }
        ?.let { fit(it, scenes) }
      if (scene == null || scenes.size >= SceneCodec.MAX_SCENES) { skipped++; continue }
      skipped += ((raw.optJSONArray("steps")?.length() ?: 0) - scene.steps.size).coerceAtLeast(0)
      scenes += scene
    }
    return Parsed(scenes, skipped)
  }

  /** [scene] next to [others]: null when its name is taken; an alias or an id already used goes. */
  private fun fit(scene: SceneDefinition, others: List<SceneDefinition>): SceneDefinition? {
    val taken = others.flatMap { SceneParser.entry(it).keys }.toSet()
    val key = SceneParser.key(scene.name)
    if (key.isEmpty() || key in taken) return null
    return scene.copy(aliases = scene.aliases.filter { SceneParser.key(it) !in taken },
      id = if (others.any { it.id == scene.id }) UUID.randomUUID().toString() else scene.id)
  }

  override fun validate(json: JSONObject) = parse(json).let { summary(count(it.scenes.size, "escena", "escenas"), it.skipped) }

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = parse(json)
    // Replacing is also the way out of scenes that cannot be read.
    val current = if (mode == RestoreMode.REPLACE) runCatching { access.read() }.getOrDefault(emptyList())
      else try { access.read() } catch (_: Exception) { error("No se pudieron leer tus escenas actuales.") }
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val attention = listOfNotNull(skipped(incoming.skipped)?.let { "Escenas: $it." }).toMutableList()
    val final = if (mode == RestoreMode.MERGE) {
      val all = current.toMutableList()
      var repeated = 0
      var full = 0
      for (scene in incoming.scenes) {
        val fitted = fit(scene, all)
        when {
          fitted == null -> repeated++
          all.size >= SceneCodec.MAX_SCENES -> full++
          else -> all += fitted
        }
      }
      val added = all.size - current.size
      if (added > 0) changes += if (added == 1) "Se agrega 1 escena." else "Se agregan $added escenas."
      if (repeated > 0) attention += "${count(repeated, "escena", "escenas")} del respaldo con el nombre de una tuya: se conservaron las tuyas."
      if (full > 0) attention += "${count(full, "escena", "escenas")} del respaldo no entran: el máximo es ${SceneCodec.MAX_SCENES}."
      all
    } else {
      changes += "Se restauran ${count(incoming.scenes.size, "escena", "escenas")}."
      if (current.isNotEmpty()) warnings += "Se reemplazan tus escenas actuales (${current.size})."
      incoming.scenes
    }
    return prepared(changes, warnings, attention,
      snapshot = { Restorable { access.write(current) } },
      commit = { if (final != current) access.write(final) })
  }
}

internal class StoreScenesAccess(context: Context) : ScenesAccess {
  private val app = context.applicationContext
  private val store = SceneStore(app)
  override fun read() = store.readStrict()
  override fun write(scenes: List<SceneDefinition>) {
    store.save(scenes)
    // The places and hours they are suggested at; a suggestion only proposes, it never activates.
    ProactiveScheduler.signal(app)
  }
}

// ---------------------------------------------------------------------------------------------------------------
// Text replacements
// ---------------------------------------------------------------------------------------------------------------

interface RewritesAccess {
  fun read(): List<PhraseRewrites.Rule>
  fun write(rules: List<PhraseRewrites.Rule>)
}

/** «Cuando digo … entendé …» (Ajustes › Aprendizaje), checked with the same rules as one written by hand. */
class RewritesSection(private val access: RewritesAccess) : BackupSection {
  override val category = BackupCategory.REWRITES

  override suspend fun export(): JSONObject? = access.read().takeIf { it.isNotEmpty() }?.let { rules ->
    JSONObject().put("rules", JSONArray(rules.map { JSONObject().put("from", it.from).put("to", it.to).put("at", it.at) }))
  }

  override suspend fun describeCurrent(): String? =
    access.read().takeIf { it.isNotEmpty() }?.let { count(it.size, "reemplazo", "reemplazos") }

  /** The rules of the copy in their order, and how many were left out for not being valid on their own. */
  private fun parse(json: JSONObject): Pair<List<PhraseRewrites.Rule>, Int> {
    val array = requireNotNull(json.optJSONArray("rules")) { "Falta la lista de reemplazos." }
    val rules = ArrayList<PhraseRewrites.Rule>()
    for (index in 0 until array.length()) add(rules, array.optJSONObject(index))
    return rules to array.length() - rules.size
  }

  private fun add(rules: MutableList<PhraseRewrites.Rule>, item: JSONObject?) {
    val from = item?.opt("from") as? String ?: return
    val to = item.opt("to") as? String ?: return
    val check = PhraseRewrites.check(from, to, rules, now = item.optLong("at").coerceAtLeast(0)) as? PhraseRewrites.Check.Valid ?: return
    if (!check.replaces) rules += check.rule
  }

  override fun validate(json: JSONObject) = parse(json).let { (rules, bad) -> summary(count(rules.size, "reemplazo", "reemplazos"), bad) }

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val (incoming, bad) = parse(json)
    val current = access.read()
    val changes = mutableListOf<String>()
    val warnings = mutableListOf<String>()
    val attention = listOfNotNull(skipped(bad)?.let { "Reemplazos de texto: $it." }).toMutableList()
    val final = if (mode == RestoreMode.MERGE) {
      val all = current.toMutableList()
      for (rule in incoming) {
        val check = PhraseRewrites.check(rule.from, rule.to, all, now = rule.at)
        if (check is PhraseRewrites.Check.Valid && !check.replaces) all += check.rule
      }
      val added = all.size - current.size
      val kept = incoming.count { rule -> rule !in all && all.none { it.key == rule.key && it.to == rule.to } }
      if (added > 0) changes += if (added == 1) "Se agrega 1 reemplazo." else "Se agregan $added reemplazos."
      if (kept > 0) attention += "${count(kept, "reemplazo", "reemplazos")} del respaldo no se suman: chocan con los tuyos, que se conservan."
      all
    } else {
      changes += "Se restauran ${count(incoming.size, "reemplazo", "reemplazos")}."
      if (current.isNotEmpty()) warnings += "Se reemplazan tus reemplazos de texto actuales (${current.size})."
      incoming
    }
    return prepared(changes, warnings, attention,
      snapshot = { Restorable { access.write(current) } },
      commit = { if (final != current) access.write(final) })
  }
}

internal class StoreRewritesAccess(context: Context) : RewritesAccess {
  private val store = PhraseRewriteStore(context)
  override fun read() = store.read()
  override fun write(rules: List<PhraseRewrites.Rule>) = check(store.replaceAll(rules)) { "No se pudieron guardar los reemplazos." }
}

// ---------------------------------------------------------------------------------------------------------------
// Preferences: destinations and suggestions
// ---------------------------------------------------------------------------------------------------------------

/** One preferences file by key: its value (String, Boolean, Int or a set of String), null when absent. */
interface PreferencesAccess {
  fun read(key: String): Any?
  /** Writes them all at once; null removes the key. */
  fun write(values: Map<String, Any?>)
}

internal class AndroidPreferencesAccess(context: Context, name: String, private val changed: () -> Unit = {}) : PreferencesAccess {
  private val prefs: SharedPreferences = context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
  override fun read(key: String): Any? = prefs.all[key].let { if (it is Set<*>) it.toSet() else it }
  override fun write(values: Map<String, Any?>) {
    val editor = prefs.edit()
    values.forEach { (key, value) ->
      when (value) {
        null -> editor.remove(key)
        is String -> editor.putString(key, value)
        is Boolean -> editor.putBoolean(key, value)
        is Int -> editor.putInt(key, value)
        is Set<*> -> editor.putStringSet(key, value.filterIsInstance<String>().toSet())
        else -> error("Tipo de preferencia no previsto.")
      }
    }
    check(editor.commit()) { "No se pudieron guardar los ajustes." }
    changed()
  }
}

/** What each key of a preferences file accepts, read from a copy. [read] gives null when the value is not valid. */
internal class Field(val key: String, val read: (Any) -> Any?)

internal fun flag(key: String) = Field(key) { it as? Boolean }
internal fun number(key: String, valid: (Int) -> Boolean) = Field(key) { value -> (value as? Int)?.takeIf(valid) }

/** The settings of a copy that are valid, and the keys whose value was not. */
private class Settings(val values: Map<String, Any>, val invalid: Set<String>)

private fun settings(json: JSONObject, fields: List<Field>): Settings {
  val values = LinkedHashMap<String, Any>()
  val invalid = LinkedHashSet<String>()
  for (field in fields) {
    if (!json.has(field.key)) continue
    val value = field.read(json.get(field.key))
    if (value == null) invalid += field.key else values[field.key] = value
  }
  return Settings(values, invalid)
}

/**
 * What to write: in a merge, only what this phone never set; replacing, the copy's, and back to the default what the
 * copy does not have. A key whose value was not valid is not touched.
 */
private fun plan(access: PreferencesAccess, incoming: Settings, fields: List<Field>, mode: RestoreMode): Map<String, Any?> =
  fields.map { it.key }.filter { it !in incoming.invalid }.mapNotNull { key ->
    val now = access.read(key)
    val next = incoming.values[key]
    if (next == now || mode == RestoreMode.MERGE && (now != null || next == null)) null else key to next
  }.toMap()

/**
 * Ajustes › a dónde va cada pedido: the words that send to the agent, the weather aliases, the automatic sends and
 * the destinations the person fixed. Not the corrections counted so far: that is history.
 */
class RoutingSection(private val access: PreferencesAccess) : BackupSection {
  override val category = BackupCategory.ROUTING
  private val weather = AssistantRouting.WeatherQuery.entries.map { it.name }
  private val fields = (listOf(AssistantRouting.INSTINCT) + weather)
    .map { key -> Field(key) { value -> (value as? String)?.takeIf { it.length <= MAX_TEXT } } } +
    listOf(AssistantRoutingSettings.KEY_AUTO_ROUTING, AssistantRoutingSettings.KEY_AUTO_CHATGPT, AssistantRoutingSettings.KEY_AUTO_DOT,
      com.example.assist.ChatGptSettings.KEY_AUTO_SEND_TEXT).map(::flag)

  /** The destinations stored in [raw]; a store of its own in memory, so its rules stay in one place. */
  private class Memory(var raw: String?) : DestinationPreferences.Storage {
    override fun read() = raw
    override fun write(value: String) { raw = value }
  }

  private fun stored(): String? = access.read(DESTINATIONS) as? String
  private fun entries(raw: String?) = DestinationPreferences(Memory(raw)).entries()

  override suspend fun export(): JSONObject? {
    val out = JSONObject()
    fields.forEach { field -> access.read(field.key)?.let { out.put(field.key, it) } }
    entries(stored()).takeIf { it.isNotEmpty() }?.let { entries ->
      out.put("destinations", JSONArray(entries.map {
        JSONObject().put("phrase", it.phrase).put("destination", it.destination.name).put("savedAt", it.savedAt)
          .put("pattern", it.pattern).put("correction", it.correction)
      }))
    }
    return out.takeIf { it.length() > 0 }
  }

  override suspend fun describeCurrent(): String? {
    val fixed = entries(stored()).size
    val set = fields.count { access.read(it.key) != null }
    return listOfNotNull(count(fixed, "destino fijado", "destinos fijados").takeIf { fixed > 0 },
      count(set, "ajuste", "ajustes").takeIf { set > 0 }).takeIf { it.isNotEmpty() }?.joinToString(" y ")
  }

  private class Parsed(val settings: Settings, val entries: List<DestinationPreferences.Entry>, val skipped: Int)

  private fun parse(json: JSONObject): Parsed {
    val settings = settings(json, fields)
    val array = json.optJSONArray("destinations")
    val entries = ArrayList<DestinationPreferences.Entry>()
    for (index in 0 until (array?.length() ?: 0)) {
      val entry = array!!.optJSONObject(index)?.let(::entry) ?: continue
      if (entries.size < DestinationPreferences.MAX_ENTRIES && entries.none { same(it, entry) }) entries += entry
    }
    val damaged = if (array == null && json.has("destinations")) 1 else (array?.length() ?: 0) - entries.size
    return Parsed(settings, entries, settings.invalid.size + damaged)
  }

  private fun same(a: DestinationPreferences.Entry, b: DestinationPreferences.Entry) = a.phrase == b.phrase && a.pattern == b.pattern

  /** Folded as [DestinationPreferences] saves it: otherwise it would never match a request. */
  private fun entry(o: JSONObject): DestinationPreferences.Entry? {
    val phrase = o.opt("phrase") as? String ?: return null
    if (phrase.isBlank() || phrase.length > DestinationPreferences.EXACT_LIMIT || PhoneCommandParser.normalize(phrase) != phrase) return null
    val destination = Destination.entries.firstOrNull { it.name == o.opt("destination") } ?: return null
    val pattern = o.optBoolean("pattern")
    return DestinationPreferences.Entry(phrase, destination, o.optLong("savedAt").coerceAtLeast(0), pattern, o.optBoolean("correction") && !pattern)
  }

  override fun validate(json: JSONObject) = parse(json).let {
    summary("${count(it.entries.size, "destino fijado", "destinos fijados")} y ${count(it.settings.values.size, "ajuste", "ajustes")}", it.skipped)
  }

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = parse(json)
    val attention = listOfNotNull(skipped(incoming.skipped)?.let { "Preferencias de destino: $it." }).toMutableList()
    var values = plan(access, incoming.settings, fields, mode)
    // Each weather alias leads to one query: when the copy's do not fit together with what stays, this phone's stay.
    val aliases = weather.map { key -> (if (key in values) values[key] else access.read(key)) as? String ?: "" }
    if (weather.any { it in values } && AssistantRouting.duplicateAliases(aliases)) {
      values = values - weather.toSet()
      attention += "Se conservaron tus alias del clima: los del respaldo se repiten entre consultas."
    }
    val current = entries(stored())
    val entries = if (mode == RestoreMode.REPLACE) incoming.entries
      else current + incoming.entries.filter { new -> current.none { same(it, new) } }.take((DestinationPreferences.MAX_ENTRIES - current.size).coerceAtLeast(0))
    val kept = if (mode == RestoreMode.MERGE) incoming.entries.count { new -> entries.none { same(it, new) && it.destination == new.destination } } else 0
    if (kept > 0) attention += "${count(kept, "destino", "destinos")} del respaldo no se suman: se conservaron los tuyos."
    val changes = listOfNotNull(
      "Se restauran ${count(values.size, "ajuste", "ajustes")} de destino.".takeIf { values.isNotEmpty() },
      if (entries == current) null else if (mode == RestoreMode.MERGE) "Se agregan ${count(entries.size - current.size, "destino fijado", "destinos fijados")}."
      else "Se restauran ${count(entries.size, "destino fijado", "destinos fijados")}.")
    val warnings = listOfNotNull("Se reemplazan tus destinos fijados (${current.size}).".takeIf { mode == RestoreMode.REPLACE && entries != current && current.isNotEmpty() })
    return prepared(changes, warnings, attention,
      snapshot = {
        val before = (values.keys + DESTINATIONS).associateWith { access.read(it) }
        Restorable { access.write(before) }
      },
      commit = {
        // The corrections counted on this phone stay.
        val destinations = if (entries == current) emptyMap()
          else mapOf(DESTINATIONS to Memory(stored()).also { DestinationPreferences(it).replaceEntries(entries) }.raw)
        if (values.isNotEmpty() || destinations.isNotEmpty()) access.write(values + destinations)
      })
  }

  private companion object {
    const val DESTINATIONS = AssistantRoutingSettings.KEY_DESTINATIONS
    const val MAX_TEXT = 4_000
  }
}

/** A category that is only settings: each one checked on its own. [of]: «se restauran 3 ajustes de …». */
abstract class PreferencesSection internal constructor(final override val category: BackupCategory, private val access: PreferencesAccess,
  private val fields: List<Field>, private val of: String) : BackupSection {
  override suspend fun export(): JSONObject? {
    val out = JSONObject()
    for (field in fields) {
      val value = access.read(field.key) ?: continue
      if (value is Set<*>) out.put(field.key, JSONArray(value.mapNotNull { it.toString().toIntOrNull() }.sorted())) else out.put(field.key, value)
    }
    return out.takeIf { it.length() > 0 }
  }

  override suspend fun describeCurrent(): String? =
    fields.count { access.read(it.key) != null }.takeIf { it > 0 }?.let { count(it, "ajuste", "ajustes") }

  override fun validate(json: JSONObject) = settings(json, fields).let { summary(count(it.values.size, "ajuste", "ajustes"), it.invalid.size) }

  override suspend fun prepare(json: JSONObject, mode: RestoreMode, options: RestoreOptions): PreparedChange {
    val incoming = settings(json, fields)
    val values = plan(access, incoming, fields, mode)
    val kept = if (mode == RestoreMode.MERGE) incoming.values.count { (key, value) -> access.read(key).let { it != null && it != value } } else 0
    val changes = listOfNotNull("Se restauran ${count(values.size, "ajuste", "ajustes")} de $of.".takeIf { values.isNotEmpty() })
    val attention = listOfNotNull(skipped(incoming.invalid.size)?.let { "${category.label}: $it." },
      "Se conservaron ${count(kept, "ajuste tuyo", "ajustes tuyos")} de $of, distintos de los del respaldo.".takeIf { kept > 0 })
    return prepared(changes, emptyList(), attention,
      snapshot = { val before = values.mapValues { access.read(it.key) }; Restorable { access.write(before) } },
      commit = { if (values.isNotEmpty()) access.write(values) })
  }
}

/**
 * Ajustes › Sugerencias proactivas: the switches, hours, days and threshold. Never what was already suggested, dismissed
 * or notified. Restoring may arm a suggestion; it never activates a scene.
 */
class SuggestionsSection(access: PreferencesAccess, private val onSettled: () -> Unit = {}) :
  PreferencesSection(BackupCategory.SUGGESTIONS, access, FIELDS, "sugerencias") {
  override fun settled() = onSettled()

  private companion object {
    private const val DAYS = "rain.days"
    private const val DAY = 24 * 60
    private val FIELDS = listOf(flag("scenes"), flag("rain"), flag("holidays"), flag("holidays.workday"),
      number("holidays.minute") { it in 0 until DAY }, number("rain.alert") { it in 0 until DAY },
      number("rain.from") { it in 0..DAY }, number("rain.until") { it in 0..DAY },
      number("rain.threshold") { it in RainSettings.THRESHOLDS }, Field(DAYS, ::days),
      // 1.107.0: «Lluvia inminente (prueba)». Its key travels only in a full copy, and without it the switch stays off.
      flag("nowcast"), number("nowcast.from") { it in 0 until DAY }, number("nowcast.until") { it in 0 until DAY }, flag("nowcast.quiet_in_scene"),
      flag("nowcast.radar_confirms"), flag("nowcast.radar_alerts"), flag("nowcast.stop_alerts"))

    private fun days(value: Any): Set<String>? {
      val array = value as? JSONArray ?: return null
      val days = (0 until array.length()).map { array.opt(it) as? Int }
      return days.takeIf { it.isNotEmpty() && it.all { day -> day in Calendar.SUNDAY..Calendar.SATURDAY } }?.map { it.toString() }?.toSet()
    }
  }
}
