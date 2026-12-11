package com.example.phone

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.io.FileNotFoundException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Escenas (1.45.0): a named list of steps the person sets up in Ajustes («Modo clase»: No molestar, vibración, brillo al
 * 30 %, pausar la música) and calls by voice, optionally for a while («modo clase por dos horas»). This file is the
 * pure part: the steps, their JSON, the wording and the grammar. [SceneRunner] applies them on the phone.
 */
sealed interface SceneStep {
  /** No molestar on (with the person's exceptions: priority only; without them: total silence) or off. */
  data class Dnd(val on: Boolean, val exceptions: Boolean = true) : SceneStep
  data class Ringer(val mode: RingerChoice) : SceneStep
  data class Brightness(val percent: Int) : SceneStep
  data object PauseMedia : SceneStep
  data class Timer(val seconds: Int, val label: String = "") : SceneStep
  data class OpenApp(val label: String, val packageName: String) : SceneStep
  /** A fixed text to a contact by WhatsApp: asks like any message (autonomy and confirmation). */
  data class WhatsApp(val contact: String, val number: String, val text: String) : SceneStep
  /** An order for Instinct, by the signed mailbox: Instinct's own autonomy decides whether it asks. */
  data class Instinct(val order: String) : SceneStep

  /** WhatsApp and Instinct never run without the person's confirmation (or Instinct's autonomy). */
  val gated: Boolean get() = this is WhatsApp || this is Instinct
}

enum class RingerChoice(val label: String) { SILENT("silencio"), VIBRATE("vibración"), NORMAL("sonido normal") }

data class SceneDefinition(
  val id: String,
  val name: String,
  val aliases: List<String> = emptyList(),
  val steps: List<SceneStep> = emptyList(),
  /** «Sugerirla cuando…» (1.46.0): when Insto proposes it by a notification. Empty: never. */
  val suggest: SceneSuggestion = SceneSuggestion(),
  /** The length «Activar» uses from a suggestion when the event has no end (1.46.0); 0: until it is ended. */
  val defaultMinutes: Int = 0,
)

/**
 * «Sugerirla cuando…» (1.46.0): arriving at «casa» or «trabajo» of Ajustes › Lugares ([places], their aliases) and the
 * start of an event of the person's own calendars whose title has one of the [keywords]. Either, both or none.
 */
data class SceneSuggestion(val places: Set<String> = emptySet(), val keywords: List<String> = emptyList()) {
  val isEmpty: Boolean get() = places.isEmpty() && keywords.isEmpty()

  companion object {
    const val MAX_KEYWORDS = 6
    val PLACES = listOf("casa", "trabajo")

    /** «clase, taller» → [«clase», «taller»]: trimmed, distinct, at most [MAX_KEYWORDS] of up to 40 characters. */
    fun keywords(text: String): List<String> = text.split(',').map { it.trim().take(40) }.filter { it.isNotEmpty() }
      .distinctBy { PhoneCommandParser.normalize(it) }.take(MAX_KEYWORDS)
  }
}

object SceneText {
  /** «Modo clase» for «clase» or «modo clase»; kept as written otherwise. */
  fun title(name: String): String {
    val clean = name.trim().replace(Regex("\\s+"), " ")
    if (clean.isEmpty()) return "Escena"
    val lower = clean.lowercase(Locale.ROOT)
    return if (lower.startsWith("modo ")) "Modo " + clean.substring(5) else "Modo $clean"
  }

  fun step(step: SceneStep): String = when (step) {
    is SceneStep.Dnd -> if (!step.on) "Sin No molestar" else if (step.exceptions) "No molestar" else "No molestar total"
    is SceneStep.Ringer -> when (step.mode) {
      RingerChoice.SILENT -> "Silencio"
      RingerChoice.VIBRATE -> "Vibrar"
      RingerChoice.NORMAL -> "Sonido"
    }
    is SceneStep.Brightness -> "Brillo ${step.percent} %"
    SceneStep.PauseMedia -> "Pausar música"
    is SceneStep.Timer -> "Temporizador " + CompoundChainPolicy.duration(step.seconds)
    is SceneStep.OpenApp -> "Abrir ${step.label}"
    is SceneStep.WhatsApp -> "WhatsApp a ${step.contact}"
    is SceneStep.Instinct -> "${AgentIdentity.current}: " + step.order.take(40)
  }

  /** «No molestar · Vibrar · Brillo 30 %». */
  fun steps(steps: List<SceneStep>): String = steps.joinToString(" · ", transform = ::step).ifBlank { "Sin pasos" }

  /** «Termina en 1 h 59 min»; null once it is over. */
  fun remaining(endsAt: Long, now: Long): String? {
    if (endsAt <= 0 || endsAt <= now) return null
    val seconds = ((endsAt - now + 59_999) / 60_000 * 60).toInt()
    return "Termina en " + CompoundChainPolicy.duration(seconds.coerceAtLeast(60))
  }
}

object SceneCodec {
  const val MAX_SCENES = 20
  const val MAX_STEPS = 12
  const val MAX_ALIASES = 6

  fun encode(scenes: List<SceneDefinition>): String = JSONArray().apply {
    scenes.forEach { scene ->
      put(JSONObject().put("id", scene.id).put("name", scene.name).put("aliases", JSONArray(scene.aliases))
        .put("steps", JSONArray().apply { scene.steps.forEach { put(step(it)) } })
        .apply {
          if (!scene.suggest.isEmpty) put("suggest", JSONObject().put("places", JSONArray(scene.suggest.places.sorted()))
            .put("keywords", JSONArray(scene.suggest.keywords)))
          if (scene.defaultMinutes > 0) put("defaultMinutes", scene.defaultMinutes)
        })
    }
  }.toString()

  fun decode(text: String?): List<SceneDefinition> {
    if (text.isNullOrBlank()) return emptyList()
    val array = runCatching { JSONArray(text) }.getOrNull() ?: return emptyList()
    return decodeArray(array)
  }

  internal fun decodeStrict(text: String): List<SceneDefinition> = decodeArray(JSONArray(text))

  private fun decodeArray(array: JSONArray): List<SceneDefinition> =
    (0 until array.length()).mapNotNull { i ->
      val o = array.optJSONObject(i) ?: return@mapNotNull null
      val name = o.optString("name").trim().takeIf { it.isNotEmpty() && it.length <= 60 } ?: return@mapNotNull null
      val aliases = o.optJSONArray("aliases")?.let { a -> (0 until a.length()).map { a.optString(it).trim() } }.orEmpty()
        .filter { it.isNotEmpty() && it.length <= 60 }.take(MAX_ALIASES)
      val steps = o.optJSONArray("steps")?.let { a -> (0 until a.length()).mapNotNull { a.optJSONObject(it)?.let(::step) } }.orEmpty()
      val suggest = o.optJSONObject("suggest")?.let { x ->
        SceneSuggestion(
          x.optJSONArray("places")?.let { a -> (0 until a.length()).map { a.optString(it) } }.orEmpty()
            .filter { it in SceneSuggestion.PLACES }.toSet(),
          SceneSuggestion.keywords(x.optJSONArray("keywords")?.let { a -> (0 until a.length()).joinToString(",") { a.optString(it).replace(",", " ") } }.orEmpty()))
      } ?: SceneSuggestion()
      SceneDefinition(o.optString("id").ifBlank { "scene-$i" }, name, aliases, steps.take(MAX_STEPS), suggest,
        o.optInt("defaultMinutes", 0).coerceIn(0, 1440))
    }.take(MAX_SCENES)

  fun step(step: SceneStep): JSONObject = when (step) {
    is SceneStep.Dnd -> JSONObject().put("type", "dnd").put("on", step.on).put("exceptions", step.exceptions)
    is SceneStep.Ringer -> JSONObject().put("type", "ringer").put("mode", step.mode.name)
    is SceneStep.Brightness -> JSONObject().put("type", "brightness").put("percent", step.percent)
    SceneStep.PauseMedia -> JSONObject().put("type", "pause_media")
    is SceneStep.Timer -> JSONObject().put("type", "timer").put("seconds", step.seconds).put("label", step.label)
    is SceneStep.OpenApp -> JSONObject().put("type", "open_app").put("label", step.label).put("package", step.packageName)
    is SceneStep.WhatsApp -> JSONObject().put("type", "whatsapp").put("contact", step.contact).put("number", step.number).put("text", step.text)
    is SceneStep.Instinct -> JSONObject().put("type", "instinct").put("order", step.order)
  }

  fun step(o: JSONObject): SceneStep? = runCatching {
    when (o.optString("type")) {
      "dnd" -> SceneStep.Dnd(o.optBoolean("on", true), o.optBoolean("exceptions", true))
      "ringer" -> SceneStep.Ringer(RingerChoice.valueOf(o.getString("mode")))
      "brightness" -> SceneStep.Brightness(o.getInt("percent").also { require(it in 0..100) })
      "pause_media" -> SceneStep.PauseMedia
      "timer" -> SceneStep.Timer(o.getInt("seconds").also { require(it in 1..86_400) }, o.optString("label").take(60))
      "open_app" -> SceneStep.OpenApp(o.getString("label").take(60), o.getString("package").also { require(it.isNotBlank()) })
      "whatsapp" -> SceneStep.WhatsApp(o.getString("contact").take(60), o.getString("number").also { require(it.isNotBlank()) },
        o.getString("text").also { require(it.isNotBlank() && it.length <= 1000) })
      "instinct" -> SceneStep.Instinct(o.getString("order").trim().also { require(it.isNotEmpty() && it.length <= 500) })
      else -> null
    }
  }.getOrNull()
}

/**
 * Invoking a scene by voice, read on the phone: «modo clase», «activá modo rodaje», «poné modo clase por dos horas»,
 * «terminá modo clase», «salí del modo rodaje». Only the names and aliases the person set up ([entries]) match, so
 * «modo avión» keeps going to the rest of the grammar. Reads the canonical request (lowercase, no accents).
 */
object SceneParser {
  /** A scene's [name] and the keys it answers to: its name and aliases, normalized, without a leading «modo». */
  data class Entry(val name: String, val keys: Set<String>)

  /** The scenes on this phone; set by [SceneStore] (empty in tests unless given). */
  @Volatile var entries: List<Entry> = emptyList()

  /** At most a day. */
  const val MAX_SECONDS = 86_400

  private val start = Regex("^(?:(?:activa|activame|pone|poneme|prende|arranca|inicia|empeza|entra en|entra a|pasa a|cambia a|quiero|activar|poner)(?: el| al| en)? )?")
  private val end = Regex("^(?:termina|terminar|desactiva|desactivar|apaga|apagar|sali|salir|saca|sacar|fin|finaliza|corta|cancela|cerra|cerrar|basta)(?: (?:el|del|de|con el|con))? (.+)$")
  private val duration = Regex("^(.+?) (?:por|durante) (${CommandDuration.PATTERN}|.+)$")

  fun entry(scene: SceneDefinition): Entry =
    Entry(scene.name, (listOf(scene.name) + scene.aliases).map(::key).filter { it.isNotEmpty() }.toSet())

  /** «Modo Clase» → «clase». */
  fun key(text: String): String = PhoneCommandParser.normalize(text).removePrefix("el ").removePrefix("modo ").trim()

  fun parse(s: String, entries: List<Entry> = this.entries): PhoneRoute? {
    if (entries.isEmpty()) return null
    val text = s.trim()
    end.matchEntire(text)?.let { match ->
      val rest = match.groupValues[1].trim()
      val explicit = rest.startsWith("modo ")
      val found = find(rest, entries) ?: return null
      if (!explicit && rest != found.first) return null
      return PhoneRoute.Local(PhoneCommand.Scene(found.second.name, end = true))
    }
    val head = start.find(text)?.value.orEmpty()
    val body = text.substring(head.length).trim()
    if (body.isEmpty()) return null
    val timed = duration.matchEntire(body)
    val target = timed?.groupValues?.get(1) ?: body
    val found = find(target, entries) ?: return null
    // Without a verb, only «modo X» calls a scene: a bare word is too easy to say by chance.
    if (head.isEmpty() && !target.startsWith("modo ") && !target.startsWith("el modo ")) return null
    val seconds = timed?.let { CommandDuration.seconds(it.groupValues[2]) }
    if (timed != null && seconds == null)
      return PhoneRoute.Clarify("¿Por cuánto tiempo? Por ejemplo, ${found.second.name} por dos horas.", "scene")
    if (seconds != null && seconds > MAX_SECONDS) return PhoneRoute.Unsupported("Una escena dura como mucho un día.")
    return PhoneRoute.Local(PhoneCommand.Scene(found.second.name, seconds = seconds ?: 0))
  }

  private fun find(text: String, entries: List<Entry>): Pair<String, Entry>? {
    val k = key(text)
    return entries.firstOrNull { k in it.keys }?.let { k to it }
  }
}

/**
 * The scenes on this phone, in the order the person gave them (Ajustes › Escenas). One JSON file, written atomically;
 * every change refreshes the grammar ([SceneParser.entries]) and Instinct's catalog.
 */
class SceneStore(context: Context) {
  private val app = context.applicationContext
  private val file = AtomicFile(File(app.filesDir, "scenes.json"))

  fun read(): List<SceneDefinition> = runCatching { readStrict() }.getOrDefault(emptyList())

  internal fun readStrict(): List<SceneDefinition> = synchronized(LOCK) {
    try {
      SceneCodec.decodeStrict(file.readFully().toString(Charsets.UTF_8))
    } catch (_: FileNotFoundException) {
      emptyList()
    }
  }

  fun find(name: String): SceneDefinition? {
    val key = SceneParser.key(name)
    return read().firstOrNull { scene -> SceneParser.entry(scene).keys.contains(key) }
  }

  fun save(scenes: List<SceneDefinition>) {
    synchronized(LOCK) { write(scenes) }
    runCatching { InstinctCatalogPublisher.changed(app) }
  }

  /** Applied under the same lock as writes from Ajustes or restore. */
  internal fun edit(id: String, change: (SceneDefinition) -> SceneDefinition?): Boolean {
    synchronized(LOCK) {
      val current = readStrict()
      val original = current.firstOrNull { it.id == id } ?: return false
      val next = change(original)
      if (next != null && next.name != original.name) {
        val key = SceneParser.key(next.name)
        if (key.isBlank() || current.any { it.id != id && key in SceneParser.entry(it).keys }) return false
      }
      if (next != original) write(current.mapNotNull { if (it.id == id) next else it })
    }
    runCatching { InstinctCatalogPublisher.changed(app) }
    return true
  }

  internal fun restoreDeleted(scene: SceneDefinition): Boolean {
    synchronized(LOCK) {
      val current = readStrict()
      if (current.size >= SceneCodec.MAX_SCENES || current.any {
          it.id == scene.id || SceneParser.key(it.name) == SceneParser.key(scene.name)
        }) return false
      write(current + scene)
    }
    runCatching { InstinctCatalogPublisher.changed(app) }
    return true
  }

  private fun write(scenes: List<SceneDefinition>) {
    val saved = scenes.take(SceneCodec.MAX_SCENES)
    val out = file.startWrite()
    try {
      out.write(SceneCodec.encode(saved).toByteArray(Charsets.UTF_8))
      file.finishWrite(out)
    } catch (e: Exception) {
      file.failWrite(out)
      throw e
    }
    publish(saved)
    changes.update { it + 1 }
  }

  /** Loads the grammar's names at start. */
  fun warm() = synchronized(LOCK) { publish(read()) }

  private fun publish(scenes: List<SceneDefinition>) {
    SceneParser.entries = scenes.map(SceneParser::entry)
  }

  companion object {
    private val LOCK = Any()
    private val changes = MutableStateFlow(0L)
    internal val updates = changes.asStateFlow()
  }
}
