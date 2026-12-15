package com.example.phone

import java.net.URI
import org.json.JSONArray
import org.json.JSONObject

/**
 * The Mac side of Omniremote's v1 contract, as Insto uses it (docs/OMNIREMOTE-MAC.md). Pure: parsing of
 * `MAC_MEDIA_LIST`, the choice of one source for a directed media key, link validation and the wording of answers.
 *
 * Insto only ever controls Spotify (app or web) and YouTube or YouTube Music in Chrome. Omniremote may also report
 * Apple Music (`MUSIC`): that source is dropped here, before any choice, so it is never listed, suggested or controlled.
 */
internal object OmniremoteMac {
  /** The sources Omniremote reports that Insto accepts, by their wire name. Anything else (Apple Music) is ignored. */
  enum class Service(val wire: String, val label: String) {
    SPOTIFY("SPOTIFY", "Spotify (app)"),
    SPOTIFY_WEB("SPOTIFY_WEB", "Spotify en Chrome"),
    YOUTUBE("YOUTUBE", "YouTube en Chrome"),
    YOUTUBE_MUSIC("YOUTUBE_MUSIC", "YouTube Music en Chrome"),
    ;
    companion object { fun of(wire: String): Service? = entries.firstOrNull { it.wire == wire } }
  }

  /** What the person named. [SPOTIFY] covers the app and the web player; the others are exact. */
  enum class Player(val param: String, val label: String, val services: Set<Service>) {
    SPOTIFY("spotify", "Spotify", setOf(Service.SPOTIFY, Service.SPOTIFY_WEB)),
    SPOTIFY_APP("spotify_app", "la app de Spotify", setOf(Service.SPOTIFY)),
    SPOTIFY_WEB("spotify_web", "Spotify en Chrome", setOf(Service.SPOTIFY_WEB)),
    YOUTUBE("youtube", "YouTube", setOf(Service.YOUTUBE)),
    YOUTUBE_MUSIC("youtube_music", "YouTube Music", setOf(Service.YOUTUBE_MUSIC)),
    ;
    companion object { fun of(param: String?): Player? = entries.firstOrNull { it.param == param } }
  }

  /** [action]: the name in a source's `actions`; [key]: the `MAC_MEDIA_KEY` key; null for [REVEAL]. */
  enum class Operation(val param: String, val action: String?, val key: String?, val verb: String) {
    PLAY("play", "PLAY", "PLAY", "reanudar"),
    PAUSE("pause", "PAUSE", "PAUSE", "pausar"),
    PLAY_PAUSE("play_pause", "PLAY_PAUSE", "PLAY_PAUSE", "alternar la reproducción"),
    NEXT("next", "NEXT", "FAST_FORWARD", "pasar a la pista siguiente"),
    PREVIOUS("previous", "PREVIOUS", "REWIND", "volver a la pista anterior"),
    REVEAL("reveal", null, null, "traer al frente"),
    ;
    companion object { fun of(param: String?): Operation? = entries.firstOrNull { it.param == param } }
  }

  enum class Playback { PLAYING, PAUSED }

  data class Source(val id: String, val service: Service, val playback: Playback? = null, val actions: Set<String> = emptySet())

  /** [excluded]: sources dropped (Apple Music or unknown). [issues]: Omniremote's list-level issue codes. */
  data class Listing(val sources: List<Source>, val issues: Set<String> = emptySet(), val excluded: Int = 0)

  sealed interface Choice {
    data class One(val source: Source) : Choice
    /** Nothing compatible is open: no order is sent. */
    data class Missing(val message: String) : Choice
    /** A real ambiguity: the person must say which one. */
    data class Ambiguous(val message: String) : Choice
    /** The source is there but reported that it cannot do this now. */
    data class Unsupported(val message: String) : Choice
  }

  const val MAX_URL = 2000
  private const val MAX_SOURCE_ID = 128

  /** `MAC_MEDIA_LIST` data. A malformed row is skipped; a missing `sources` array is an incompatible reply. */
  fun parse(data: JSONObject): Listing {
    val rows = data.getJSONArray("sources")
    var excluded = 0
    val sources = (0 until rows.length()).mapNotNull { index ->
      val row = rows.optJSONObject(index) ?: return@mapNotNull null
      val id = row.optString("sourceId").takeIf { it.isNotBlank() && it.length <= MAX_SOURCE_ID } ?: return@mapNotNull null
      val service = Service.of(row.optString("service"))
      if (service == null) { excluded++; return@mapNotNull null }
      val playback = when (row.optString("playback")) {
        "PLAYING" -> Playback.PLAYING
        "PAUSED" -> Playback.PAUSED
        else -> null
      }
      Source(id, service, playback, row.optJSONArray("actions").strings())
    }.distinctBy { it.id }
    return Listing(sources, data.optJSONArray("issues").strings(), excluded)
  }

  /** A single `MAC_MEDIA_STATE` or `MAC_MEDIA_KEY` report; null when it is not a compatible source. */
  fun source(data: JSONObject?): Source? = data?.let { parse(JSONObject().put("sources", JSONArray().put(it))).sources.singleOrNull() }

  /**
   * One source for [operation], or why not. A source the person did not name is never picked when another
   * compatible one could be meant: with several candidates, only their reported playback narrows the choice (pausing
   * or skipping acts on the one that plays, resuming on the one paused). Two tabs of the same service in the same
   * state cannot be told apart (Omniremote reports no titles), so the person is asked.
   */
  fun choose(listing: Listing, player: Player?, operation: Operation, device: String): Choice {
    val candidates = listing.sources.filter { player == null || it.service in player.services }
    if (candidates.isEmpty()) return Choice.Missing(missing(listing, player, device))
    val chosen = candidates.singleOrNull() ?: narrow(candidates, operation)
      ?: return Choice.Ambiguous(ambiguity(candidates, player, device))
    val action = operation.action
    if (action != null && chosen.actions.isNotEmpty() && action !in chosen.actions)
      return Choice.Unsupported("${chosen.service.label} en $device no permite ${operation.verb} ahora.")
    return Choice.One(chosen)
  }

  private fun narrow(candidates: List<Source>, operation: Operation): Source? {
    val wanted = when (operation) {
      Operation.PLAY -> Playback.PAUSED
      Operation.REVEAL, Operation.PAUSE, Operation.PLAY_PAUSE, Operation.NEXT, Operation.PREVIOUS -> Playback.PLAYING
    }
    return candidates.filter { it.playback == wanted }.singleOrNull()
  }

  private fun missing(listing: Listing, player: Player?, device: String): String {
    val what = player?.label ?: "Spotify ni YouTube"
    val base = if (player == null) "No hay $what abiertos en $device." else "No encontré $what abierto en $device."
    return base + hint(listing, player)
  }

  /** Omniremote's list-level issues, when they explain why a source may be missing. */
  private fun hint(listing: Listing, player: Player?): String {
    val web = player == null || player.services.any { it != Service.SPOTIFY }
    return when {
      web && "CHROME_JAVASCRIPT" in listing.issues ->
        " Para las pestañas de Chrome, activá en la Mac «Permitir JavaScript desde eventos de Apple» en Chrome."
      "AUTOMATION_DENIED" in listing.issues -> " Revisá en la Mac el permiso de Automatización de Omniremote."
      else -> ""
    }
  }

  private fun ambiguity(candidates: List<Source>, player: Player?, device: String): String {
    val services = candidates.map { it.service }.distinct()
    if (services.size == 1) {
      val service = services.single()
      return "Hay ${candidates.size} pestañas de ${service.label} en $device y no puedo distinguirlas. " +
        "Dejá abierta la que querés controlar y repetí el pedido."
    }
    val names = describe(candidates)
    val ask = if (player == Player.SPOTIFY) "Decime «la app de Spotify» o «Spotify web»." else "Decime cuál, por ejemplo «pausá Spotify en $device»."
    return "En $device hay varios reproductores: $names. $ask"
  }

  /** «Spotify (app), reproduciendo; 2 pestañas de YouTube en Chrome». Never mentions excluded sources. */
  fun describe(sources: List<Source>): String = sources.groupBy { it.service }.entries.joinToString("; ") { (service, rows) ->
    val name = if (rows.size == 1) service.label else "${rows.size} pestañas de ${service.label}"
    val states = rows.mapNotNull { it.playback }.distinct()
    when {
      Playback.PLAYING in states -> "$name, reproduciendo"
      states == listOf(Playback.PAUSED) -> "$name, en pausa"
      else -> name
    }
  }

  /** «¿Qué reproductores hay abiertos en la Mac?» */
  fun inventory(listing: Listing, device: String): String =
    if (listing.sources.isEmpty()) "No hay Spotify ni YouTube abiertos en $device." + hint(listing, null)
    else "En $device: ${describe(listing.sources)}."

  /** HTTP(S) only, with a host and without credentials; never another scheme. Omniremote validates it again. */
  fun validLink(url: String): Boolean {
    if (url.length !in 8..MAX_URL || url.any { it.isWhitespace() || it.isISOControl() }) return false
    val uri = try { URI(url) } catch (_: Exception) { return false }
    val scheme = uri.scheme?.lowercase(java.util.Locale.ROOT)
    return (scheme == "https" || scheme == "http") && !uri.host.isNullOrBlank() && uri.rawUserInfo == null && uri.isAbsolute
  }

  private val link = Regex("https?://[^\\s<>\"]+", RegexOption.IGNORE_CASE)

  /** [text] with each link replaced by the word «enlace», so the order's syntax can be read around it. */
  fun withoutLinks(text: String): String = link.replace(text, " enlace ")

  /** Every distinct valid HTTP(S) link in [text], in order, without trailing punctuation. */
  fun links(text: String): List<String> = link.findAll(text).map { it.value.trimEnd('.', ',', ';', ':', '!', '?', ')', ']', '»', '\'') }
    .filter(::validLink).distinct().toList()

  /**
   * The new absolute level for «subí/bajá N puntos», within 0..100. Null [current] (not reported) gives null: an
   * unanswered read never counts as zero.
   */
  fun stepTarget(current: Int?, up: Boolean, points: Int): Int? =
    current?.takeIf { it in 0..100 }?.let { (if (up) it + points else it - points).coerceIn(0, 100) }

  private fun JSONArray?.strings(): Set<String> =
    if (this == null) emptySet() else (0 until length()).mapNotNull { opt(it) as? String }.toSet()
}
