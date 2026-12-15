package com.example.phone

import android.content.Context
import android.util.AtomicFile
import com.example.phone.OmniremoteAdapter.Control
import com.example.phone.OmniremoteAdapter.Setting
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

internal object OmniremoteCommands {
  /**
   * [params]: the capability's own parameters besides the device (new forms). [explicit]: a new form that always names
   * a device; it is weighed even when the phone's own reading is local («pausá Spotify en la Mac»), and falls back to
   * that reading only when the name is no Omniremote device and does not sound like one. [sharedLink]: «abrí este
   * enlace», whose URL comes from the shared text. [refusal]: what Insto answers instead (Apple Music).
   */
  data class Order(
    val target: String,
    val control: Control,
    val setting: Setting?,
    val params: Map<String, Any> = emptyMap(),
    val explicit: Boolean = false,
    val sharedLink: Boolean = false,
    val refusal: String? = null,
  )

  private val power = Regex("^(enciende|prende|apaga) (.+)$")
  private val volume = Regex("^(?:subi|baja|aumenta|reduce|pone|ajusta|fija) (?:el )?volumen (.+?) (?:al?|en) (.+)$")
  private val mute = Regex("^(silencia|mutea|mutear|mute|desilencia|desilenciar|desmutea|desmutear) (.+)$")
  private val tvPrefix = Regex("^(?:tv|tele|televisor) ")
  private val articles = Regex("^(?:de la|de los|de las|del|de|el|la|los|las) ")

  // ---- New forms (docs/OMNIREMOTE-MAC.md). Matched on the folded text: lower case, without accents. ----
  private const val T = "(.+)"
  private const val PLAYER = "(spotify (?:web|en (?:el )?(?:chrome|navegador))|(?:la )?web de spotify|(?:la )?(?:app|aplicacion) de spotify|" +
    "spotify (?:nativo|de escritorio|app)|youtube music|youtube|spotify|apple music|(?:la )?(?:app )?musica de apple|itunes)"
  private const val OBJECT = "(?:la musica|el video|la cancion|el tema|el audio|la reproduccion|lo que (?:esta )?(?:sonando|suena))"
  private const val PAUSE = "pausa|pausar|pausame|pone en pausa|pone pausa|deten|detene|detener|frena|frenar|para|parar"
  private const val PLAY = "reanuda|reanudar|reanudame|retoma|retomar|continua|continuar|segui con|segui|reproduci|reproducir|dale play a|pone play a|play a|play"
  private const val TOGGLE = "play pausa|play pause|play o pausa|alterna la reproduccion de|alterna"
  private const val REVEAL = "mostrame|mostra|traeme|trae|traer|pone al frente|poneme al frente"
  private const val TRACK = "(?:cancion|tema|pista|video)"
  private val media = Regex("^($PAUSE|$PLAY|$TOGGLE|$REVEAL)(?: al frente)?(?: $OBJECT)?(?: (?:de |en )?$PLAYER)?(?: al frente)? (?:en|de) $T$")
  private val next = listOf(
    Regex("^(?:pasa|pasar|pasame|saltea|saltear|salta|saltar|cambia|cambiar)(?: de| a la siguiente| a la proxima| al siguiente| al proximo| la| el| esta| este)? $TRACK(?: siguiente)?(?: (?:de|en) $PLAYER)? (?:en|de) $T$"),
    Regex("^(?:pone |pasa a |anda a )?(?:la |el )?(?:siguiente|proxima|proximo) $TRACK(?: (?:de|en) $PLAYER)? (?:en|de) $T$"),
    Regex("^(?:siguiente|adelanta|adelantar|avanza|avanzar)(?: (?:de|en) $PLAYER)? en $T$"),
  )
  private val previous = listOf(
    Regex("^(?:volve|volver|regresa|regresar|pone|pasa|anda|vuelve)(?: a)? (?:la |el |al )$TRACK anterior(?: (?:de|en) $PLAYER)? (?:en|de) $T$"),
    Regex("^(?:la |el )?$TRACK anterior(?: (?:de|en) $PLAYER)? en $T$"),
    Regex("^(?:anterior|retrocede|retroceder)(?: (?:de|en) $PLAYER)? en $T$"),
  )
  private val toggle = Regex("^(?:$TOGGLE)(?: (?:de |en )?$PLAYER)? (?:en|de) $T$")
  private val link = Regex("^(?:abri|abre|abrir|abrime|abrilo|lanza|reproduci|reproducime|pone|poneme)(?: (?:este|ese|esta|esa|el|la|el siguiente|aquel))? " +
    "(?:enlace|link|video|url|pagina|vinculo|direccion)(?: compartido| que te (?:pase|comparti|mande))?(?: enlace)? (?:en|de) $T$")
  private val linkBare = Regex("^(?:abri|abre|abrir|abrime|lanza|pone|poneme) enlace (?:en|de) $T$")
  private val sleep = Regex("^(?:apaga|apagame|duerme|dormi|dormir|suspende|suspender|bloquea|pone a dormir|pone en reposo|mandale a dormir)" +
    " (?:la |el )?(?:pantalla|monitor|display) (?:de|del|en) $T$")
  private val stepVerbs = Regex("^(subi|subile|subir|sube|aumenta|aumentale|aumentar|mas|baja|bajale|bajar|reduce|reducile|reducir|disminui|disminuile|menos)" +
    "(?: el| al| de)? volumen (?:de |del |a |al |en )?$T$")
  private val amount = Regex("\\b(?:en |unos |un )?(\\d{1,3}|[a-z]+(?: y [a-z]+)?) (?:puntos?|por ciento|%)|\\b(\\d{1,3}) ?%")
  /** «Al 30 %», «hasta 40 puntos»: an absolute level, which the existing volume form reads. */
  private val absolute = Regex("\\b(?:al?|hasta) (?:\\d{1,3}|[a-z]+(?: y [a-z]+)?) ?(?:puntos?|por ciento|%)")
  private val soft = Regex("\\b(?:un poquitito|un poquito|un poco|un toque|un cachito|apenas|algo)\\b")
  private val queries = listOf(
    "volume" to Regex("^(?:a )?(?:que|cuanto|cual es el|que nivel de) (?:volumen|nivel de volumen)(?: tiene| esta| hay)?(?: puesto)? (?:en |de )?$T$"),
    "volume" to Regex("^(?:a que volumen|a cuanto|a que nivel) esta(?: el volumen de)? $T$"),
    "muted" to Regex("^esta (?:silenciad[ao]|mutead[ao]|en silencio|en mute|sin sonido) $T$"),
    "muted" to Regex("^esta (.+?) (?:silenciad[ao]|mutead[ao]|en silencio|en mute|sin sonido)$"),
    "muted" to Regex("^(.+?) esta (?:silenciad[ao]|mutead[ao]|en silencio|en mute|sin sonido)$"),
    "reachable" to Regex("^esta (?:accesible|disponible|conectad[ao]|en linea|online) $T$"),
    "reachable" to Regex("^esta (.+?) (?:accesible|disponible|conectad[ao]|en linea|online)$"),
    "reachable" to Regex("^responde ((?:la |el |mi )?(?:mac|imac|macbook|compu|computadora|tele|tv|televisor)\\b.*)$"),
    "reachable" to Regex("^(?:se puede|puedo) (?:acceder|conectar(?:me)?) (?:a|con) $T$"),
  )
  private val playing = listOf(
    Regex("^(?:esta )?(?:reproduciendo|sonando|tocando) $PLAYER en $T$"),
    Regex("^(?:esta )?$PLAYER (?:reproduciendo|sonando|en reproduccion|en pausa|pausado) en $T$"),
    Regex("^suena $PLAYER en $T$"),
  )
  private val players = listOf(
    Regex("^que (?:reproductores|players|apps de musica)(?: hay| tengo| estan)?(?: abiertos?)? en $T$"),
    Regex("^que (?:esta sonando|suena|se esta reproduciendo|esta reproduciendo|hay sonando) en $T$"),
  )
  private val phone = Regex("^(?:este |mi |el |la )?(?:celu|celular|telefono|movil|aca|aqui)$")
  private val timeWords = Regex("\\d|\\b(?:minutos?|segundos?|horas?|rato|momento|manana|noche|tarde)\\b")
  /** Names that can only mean a remote device: an unknown one is answered, never left to the phone's own reading. */
  private val deviceWords = Regex("\\b(?:mac|imac|macbook|compu|computadora|computador|ordenador|pc|tele|tv|televisor|television)\\b")
  private const val APPLE_MUSIC = "Insto no controla Apple Music. Podés usar Spotify o YouTube en la Mac."

  fun parse(text: String): Order? {
    if (RequestSafetyPolicy.rejection(text) != null) return null
    val links = OmniremoteMac.links(text)
    val written = OmniremoteMac.withoutLinks(text)
    val folded = PhoneCommandParser.normalizeForClock(written)
    val syntax = PhoneCommandParser.canonicalRequest(folded)
    if (RequestSafetyPolicy.hasJoinedActions(written) || ConversationSession.splitSteps(written).size != 1) return null
    query(syntax)?.let { return it }
    if ('?' in written || '¿' in written) return null
    linkOrder(syntax, links)?.let { return it }
    sleep.matchEntire(syntax)?.let { return order(it.groupValues.last(), Control.DISPLAY_SLEEP) }
    volumeStep(syntax)?.let { return it }
    mediaOrder(syntax)?.let { return it }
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

  /** A new form with an explicit target, or null when the target is the phone itself or a time. */
  private fun order(target: String, control: Control, params: Map<String, Any> = emptyMap(), sharedLink: Boolean = false,
    refusal: String? = null): Order? {
    val name = target.trim()
    if (name.isEmpty() || phone.matches(name) || timeWords.containsMatchIn(name) || " y " in " $name ") return null
    return Order(name, control, null, params, explicit = true, sharedLink = sharedLink, refusal = refusal)
  }

  private fun player(name: String?): Pair<OmniremoteMac.Player?, Boolean> {
    val value = name?.trim().orEmpty()
    return when {
      value.isEmpty() -> null to false
      Regex("apple music|musica de apple|itunes").containsMatchIn(value) -> null to true
      value.startsWith("spotify ") && value != "spotify app" && Regex("web|chrome|navegador").containsMatchIn(value) ||
        value.endsWith("web de spotify") -> OmniremoteMac.Player.SPOTIFY_WEB to false
      value.contains("de spotify") || value.startsWith("spotify ") -> OmniremoteMac.Player.SPOTIFY_APP to false
      value == "youtube music" -> OmniremoteMac.Player.YOUTUBE_MUSIC to false
      value == "youtube" -> OmniremoteMac.Player.YOUTUBE to false
      else -> OmniremoteMac.Player.SPOTIFY to false
    }
  }

  private fun mediaParams(operation: OmniremoteMac.Operation, player: OmniremoteMac.Player?) =
    buildMap<String, Any> {
      put("operation", operation.param)
      player?.let { put("player", it.param) }
    }

  private fun media(target: String, operation: OmniremoteMac.Operation, playerName: String?): Order? {
    val (chosen, apple) = player(playerName)
    return order(target, Control.MEDIA, mediaParams(operation, chosen), refusal = APPLE_MUSIC.takeIf { apple })
  }

  private fun mediaOrder(syntax: String): Order? {
    toggle.matchEntire(syntax)?.let { return media(it.groupValues[2], OmniremoteMac.Operation.PLAY_PAUSE, it.groupValues[1]) }
    for (pattern in next) pattern.matchEntire(syntax)?.let {
      return media(it.groupValues[2], OmniremoteMac.Operation.NEXT, it.groupValues[1])
    }
    for (pattern in previous) pattern.matchEntire(syntax)?.let {
      return media(it.groupValues[2], OmniremoteMac.Operation.PREVIOUS, it.groupValues[1])
    }
    val match = media.matchEntire(syntax) ?: return null
    val (verb, playerName, target) = match.destructured
    val operation = when {
      Regex("^(?:$TOGGLE)$").matches(verb) -> OmniremoteMac.Operation.PLAY_PAUSE
      Regex("^(?:$PAUSE)$").matches(verb) -> OmniremoteMac.Operation.PAUSE
      Regex("^(?:$REVEAL)$").matches(verb) -> OmniremoteMac.Operation.REVEAL
      else -> OmniremoteMac.Operation.PLAY
    }
    // «Mostrame la Mac» names no player: showing needs one («mostrame Spotify en la Mac»).
    if (operation == OmniremoteMac.Operation.REVEAL && playerName.isEmpty()) return null
    return media(target, operation, playerName)
  }

  private fun volumeStep(syntax: String): Order? {
    if (absolute.containsMatchIn(syntax)) return null
    var points: Int? = null
    amount.find(syntax)?.let { found ->
      val value = found.groupValues[1].ifEmpty { found.groupValues[2] }
      points = PhoneCommandParser.number(value)?.takeIf { it in 1..100 } ?: return null
    }
    val plain = syntax.replace(amount, " ").replace(soft, " ").replace(Regex("\\s+"), " ").trim()
    val match = stepVerbs.matchEntire(plain) ?: return null
    val (verb, target) = match.destructured
    // «Subí el volumen de la Mac al 30» is an absolute setting, not a step.
    if (Regex("\\b(?:al?|en) [a-z0-9]+$").find(target)?.value?.substringAfter(' ')?.let(PhoneCommandParser::number) != null) return null
    val up = verb.startsWith("sub") || verb.startsWith("aument") || verb == "mas"
    return order(target, Control.VOLUME_STEP, buildMap {
      put("direction", if (up) "up" else "down")
      points?.let { put("points", it) }
    })
  }

  private fun linkOrder(syntax: String, links: List<String>): Order? {
    // «Abrí https://a y https://b en la Mac»: several links read as one, then refused below.
    val single = syntax.replace(Regex("\\benlace(?:(?: y|,)? enlace)+\\b"), "enlace")
    val target = (link.matchEntire(single) ?: linkBare.matchEntire(single))?.groupValues?.last() ?: return null
    return when (links.size) {
      0 -> order(target, Control.OPEN_LINK, sharedLink = true)
      1 -> order(target, Control.OPEN_LINK, mapOf("url" to links.single()))
      else -> order(target, Control.OPEN_LINK, refusal = "El pedido tiene más de un enlace. Pedí abrir uno por vez.")
    }
  }

  private fun query(syntax: String): Order? {
    for ((field, pattern) in queries) pattern.matchEntire(syntax)?.let {
      return order(it.groupValues.last(), Control.STATE, mapOf("field" to field))
    }
    for (pattern in playing) pattern.matchEntire(syntax)?.let {
      val (chosen, apple) = player(it.groupValues[1])
      return order(it.groupValues[2], Control.MEDIA_QUERY, chosen?.let { p -> mapOf("player" to p.param) }.orEmpty(),
        refusal = APPLE_MUSIC.takeIf { apple })
    }
    for (pattern in players) pattern.matchEntire(syntax)?.let { return order(it.groupValues.last(), Control.MEDIA_QUERY) }
    return null
  }

  /**
   * Resolve against the authorized catalogue on a worker thread. [sharedText]: the text shared with this session, the
   * only source of «este enlace». [localFallback]: the phone has its own reading of these words; a new form whose
   * target is no Omniremote device (and does not sound like one) then gives way to it (null).
   */
  fun resolve(context: Context, order: Order, sharedText: String? = null, localFallback: Boolean = false): PhoneRoute? {
    order.refusal?.let { return PhoneRoute.Unsupported(it) }
    val remoteName = deviceWords.containsMatchIn(order.target)
    // The phone has its own reading («subí el volumen de la música»): ask Omniremote only for a name it may know.
    if (order.explicit && localFallback && !remoteName && !plausible(context, key(order.target))) return null
    val devices = try {
      InstinctDeviceCapabilities.omniremoteProvider.devices(context)
    } catch (error: OmniremoteAdapter.DiscoveryFailure) {
      if (order.explicit && !remoteName) return null
      return PhoneRoute.Unsupported("${error.message} Revisá Ajustes → Omniremote.")
    }
    val aliases = OmniremoteAliases(context).read()
    val target = key(order.target)
    val matches = devices.filter { device ->
      (aliases[device.id].orEmpty() + listOf(device.name, device.room)).any { it.isNotBlank() && key(it) == target }
    }
    if (matches.isEmpty()) return if (order.control == Control.VOLUME || order.explicit && remoteName) PhoneRoute.Unsupported(
      "No encontré «${order.target}» en Omniremote. Revisá el nombre o el alias en Ajustes → Omniremote.",
    ) else null
    val device = matches.singleOrNull() ?: return PhoneRoute.Unsupported(
      "«${order.target}» coincide con ${matches.joinToString { it.label }}. Usá un nombre único o elegí un alias en Ajustes → Omniremote.",
    )
    // POWER_OFF on a Mac only sleeps its display: say so instead of «apagar».
    val control = if (order.control == Control.POWER && order.setting == Setting.Power(false) && device.isMac &&
      Control.DISPLAY_SLEEP in device.controls) Control.DISPLAY_SLEEP else order.control
    // The provider validates the Mute button for a direct request.
    val canPressMute = order.setting == Setting.Mute(true)
    if (control !in device.controls && !canPressMute) return PhoneRoute.Unsupported(when {
      control in macOnly && !device.isMac -> "${device.label} no es una Mac: ese control solo funciona en una Mac de Omniremote."
      else -> "${device.label} no admite ese control en Omniremote."
    })
    val params = JSONObject().put("device", device.id)
    if (control == order.control) when (val setting = order.setting) {
      is Setting.Power -> params.put("on", setting.on)
      is Setting.Volume -> params.put("percent", setting.percent)
      is Setting.Mute -> params.put("muted", setting.muted)
      null -> if (control.kind == OmniremoteAdapter.Kind.SETTING)
        return PhoneRoute.Unsupported("Indicá un volumen entre 0 y 100 para ${device.label}.")
    }
    order.params.forEach { (name, value) -> params.put(name, value) }
    if (control == Control.OPEN_LINK && !params.has("url")) {
      val shared = OmniremoteMac.links(sharedText.orEmpty())
      params.put("url", shared.singleOrNull() ?: return PhoneRoute.Unsupported(
        if (shared.isEmpty()) "No tengo un enlace para abrir. Compartí el enlace con Insto o incluilo en el pedido."
        else "El texto compartido tiene más de un enlace. Pedí abrir uno por vez."))
    }
    return try {
      PhoneRoute.Local(InstinctCapabilities.command(control.capability, params))
    } catch (_: IllegalArgumentException) {
      PhoneRoute.Unsupported(if (control == Control.OPEN_LINK) "Solo abro enlaces web http o https válidos." else
        "No pude armar esa orden para ${device.label}.")
    }
  }

  /** An alias, or a name or room of the last catalogue read in this process; true when none was read yet. */
  private fun plausible(context: Context, target: String): Boolean {
    if (OmniremoteAliases(context).read().values.flatten().any { key(it) == target }) return true
    val names = InstinctDeviceCapabilities.omniremoteProvider.knownNames() ?: return true
    return names.any { it.isNotBlank() && key(it) == target }
  }

  private val macOnly = setOf(Control.MEDIA, Control.MEDIA_QUERY, Control.OPEN_LINK, Control.DISPLAY_SLEEP)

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
