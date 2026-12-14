package com.example.phone

import android.content.Context
import android.util.AtomicFile
import com.example.phone.OmniremoteAdapter.Control
import com.example.phone.OmniremoteAdapter.Setting
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal object OmniremoteCommands {
  data class Order(val target: String, val control: Control, val setting: Setting?)

  private val power = Regex("^(enciende|prende|apaga) (.+)$")
  private val volume = Regex("^(?:subi|baja|aumenta|reduce|pone|ajusta|fija) (?:el )?volumen (.+?) (?:al?|en) (.+)$")
  private val mute = Regex("^(silencia|mutea|mutear|mute|desilencia|desilenciar|desmutea|desmutear) (.+)$")
  private val tvPrefix = Regex("^(?:tv|tele|televisor) ")
  private val articles = Regex("^(?:de la|de los|de las|del|de|el|la|los|las) ")

  fun parse(text: String): Order? {
    if ('?' in text || '¿' in text || RequestSafetyPolicy.rejection(text) != null) return null
    val syntax = PhoneCommandParser.canonicalRequest(PhoneCommandParser.normalizeForClock(text))
    if (RequestSafetyPolicy.hasJoinedActions(text) || ConversationSession.splitSteps(text).size != 1) return null
    power.matchEntire(syntax)?.destructured?.let { (verb, target) ->
      return Order(target, Control.POWER, Setting.Power(verb != "apaga"))
    }
    volume.matchEntire(syntax)?.destructured?.let { (target, amount) ->
      val percent = PhoneCommandParser.number(amount.removeSuffix("%").removeSuffix(" por ciento").trim())
      return Order(target, Control.VOLUME, percent?.takeIf { it in 0..100 }?.let { Setting.Volume(it) })
    }
    mute.matchEntire(syntax)?.destructured?.let { (verb, target) ->
      return Order(target, Control.MUTE, Setting.Mute(!verb.startsWith("des")))
    }
    return null
  }

  /** Resolve against the authorized catalogue on a worker thread. */
  fun resolve(context: Context, order: Order): PhoneRoute? {
    val devices = try {
      InstinctDeviceCapabilities.omniremoteProvider.devices(context)
    } catch (error: OmniremoteAdapter.DiscoveryFailure) {
      return PhoneRoute.Unsupported("${error.message} Revisá Ajustes → Omniremote.")
    }
    val aliases = OmniremoteAliases(context).read()
    val target = key(order.target)
    val matches = devices.filter { device ->
      (aliases[device.id].orEmpty() + listOf(device.name, device.room)).any { it.isNotBlank() && key(it) == target }
    }
    if (matches.isEmpty()) return if (order.control == Control.VOLUME) PhoneRoute.Unsupported(
      "No encontré «${order.target}» en Omniremote. Revisá el nombre o el alias en Ajustes → Omniremote.",
    ) else null
    val device = matches.singleOrNull() ?: return PhoneRoute.Unsupported(
      "«${order.target}» coincide con ${matches.joinToString { it.label }}. Usá un nombre único o elegí un alias en Ajustes → Omniremote.",
    )
    // The provider validates the Mute button for a direct request.
    val canPressMute = order.setting == Setting.Mute(true)
    if (order.control !in device.controls && !canPressMute)
      return PhoneRoute.Unsupported("${device.label} no admite ese control en Omniremote.")
    val params = JSONObject().put("device", device.id)
    when (val setting = order.setting) {
      is Setting.Power -> params.put("on", setting.on)
      is Setting.Volume -> params.put("percent", setting.percent)
      is Setting.Mute -> params.put("muted", setting.muted)
      null -> return PhoneRoute.Unsupported("Indicá un volumen entre 0 y 100 para ${device.label}.")
    }
    return PhoneRoute.Local(InstinctCapabilities.command(order.control.capability, params))
  }

  fun key(value: String): String {
    val name = PhoneCommandParser.normalize(value).replaceFirst(articles, "")
    return name.replaceFirst(tvPrefix, "").replaceFirst(articles, "")
  }
}

/** Aliases belong to this Android profile and reference Omniremote's local device IDs. */
internal class OmniremoteAliases(context: Context) {
  private val app = context.applicationContext
  private val file = AtomicFile(File(app.noBackupFilesDir, "omniremote-aliases.json"))

  fun read(): Map<String, List<String>> = synchronized(lock) {
    if (owner === app) cached?.let { return it }
    val values = try { decode(stored()) } catch (_: Exception) { return emptyMap() }
    owner = app
    cached = values
    values
  }

  /**
   * Saves [input] as the aliases of [id]. [registered]: the devices Omniremote lists now (id → label), when that list
   * was read. An alias stays exclusive among registered devices; one left under an id Omniremote no longer lists (a
   * device removed and added again gets a new id) resolves nothing ([OmniremoteCommands.resolve] reads only listed
   * devices), so it no longer blocks the alias and is moved here. Without [registered] every stored id counts.
   * A file that cannot be read is never replaced: saving then fails instead of erasing the other devices' aliases.
   */
  fun save(id: String, input: String, registered: Map<String, String>? = null): List<String> = synchronized(lock) {
    val aliases = input.split(',').map(String::trim).filter(String::isNotEmpty)
    require(aliases.size <= 12 && aliases.all { it.length <= 60 && aliasPattern.matches(it) }) {
      "Usá hasta 12 alias de 60 caracteres, separados por comas."
    }
    val names = aliases.distinctBy(OmniremoteCommands::key)
    val keys = names.mapTo(mutableSetOf(), OmniremoteCommands::key)
    val stored = (if (owner === app) cached else null)?.toMutableMap() ?: try {
      decode(stored()).toMutableMap()
    } catch (error: java.io.IOException) { throw error } catch (error: Exception) {
      throw java.io.IOException("Unreadable aliases", error)
    }
    val holder = stored.entries.firstOrNull { (other, values) ->
      other != id && (registered == null || other in registered) && values.any { OmniremoteCommands.key(it) in keys }
    }
    require(holder == null) {
      val label = holder?.key?.let { registered?.get(it) }
      if (label != null) "Uno de esos alias ya está asignado a «$label»." else "Uno de esos alias ya está asignado a otro dispositivo."
    }
    if (registered != null) for (other in stored.keys.filter { it != id && it !in registered }) {
      val kept = stored.getValue(other).filterNot { OmniremoteCommands.key(it) in keys }
      if (kept.isEmpty()) stored.remove(other) else stored[other] = kept
    }

    if (names.isEmpty()) stored.remove(id) else stored[id] = names
    val data = JSONObject().apply { stored.forEach { (device, values) -> put(device, JSONArray(values)) } }
    val stream = file.startWrite()
    try {
      stream.write(data.toString().toByteArray(Charsets.UTF_8))
      file.finishWrite(stream)
    } catch (error: Exception) {
      file.failWrite(stream)
      throw error
    }
    owner = app
    cached = stored.toMap()
    names
  }

  /** The stored object; an absent file is empty. Throws when the file exists but cannot be read or parsed. */
  private fun stored(): JSONObject = try {
    JSONObject(file.readFully().toString(Charsets.UTF_8))
  } catch (_: java.io.FileNotFoundException) {
    JSONObject()
  }

  private fun decode(stored: JSONObject): Map<String, List<String>> = stored.keys().asSequence().mapNotNull { id ->
    val aliases = stored.optJSONArray(id) ?: return@mapNotNull null
    id to (0 until aliases.length()).mapNotNull { aliases.opt(it) as? String }
  }.toMap()

  private companion object {
    val lock = Any()
    var owner: Context? = null
    var cached: Map<String, List<String>>? = null
    val aliasPattern = Regex("[\\p{L}\\p{N}][\\p{L}\\p{M}\\p{N} _-]*")
  }
}
