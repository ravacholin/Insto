package com.example.phone

import java.text.Normalizer
import java.util.Calendar
import java.util.Locale

/** Match folded command syntax while retaining the original text of every payload. */
class FoldedRequest private constructor(val raw: String, val text: String, private val offsets: List<Int>) {
  fun capture(match: MatchResult, group: Int): String {
    val range = match.groups[group]?.range ?: return ""
    return capture(range)
  }

  internal fun capture(range: IntRange): String {
    if (range.isEmpty()) return ""
    return raw.substring(offsets[range.first], offsets.getOrNull(range.last + 1) ?: raw.length).trim()
  }

  internal fun withCommandHead(): FoldedRequest {
    val start = PhoneCommandParser.requestHeadStart(text)
    val body = text.substring(start)
    val head = PhoneCommandParser.leadingWord.find(body)
    val verb = head?.let { PhoneCommandParser.canonicalVerb(it.groupValues[1]) }
    if (head == null || verb == null || verb == head.value) {
      return if (start == 0) this else FoldedRequest(raw, body, offsets.drop(start))
    }
    val end = start + head.value.length
    return FoldedRequest(raw, verb + text.substring(end), List(verb.length) { offsets[start] } + offsets.drop(end))
  }

  companion object {
    private val marks = Regex("\\p{M}+")
    private val literalText = Regex("\\b(?:que diga|con el texto|diciendo)\\b|\\b(?:comparti|compartir|comparte|compartas) (?:el |este )?texto\\b")

    fun of(input: String): FoldedRequest {
      val raw = input.trim().trimStart('¿', '¡').trim()
      val text = StringBuilder()
      val offsets = mutableListOf<Int>()
      raw.forEachIndexed { index, char ->
        if (char == ' ' || char == '\t') {
          if (text.lastOrNull() != ' ') { text.append(' '); offsets.add(index) }
        } else {
          val folded = Normalizer.normalize(char.toString().lowercase(Locale.ROOT), Normalizer.Form.NFD).replace(marks, "")
          folded.forEach { text.append(it); offsets.add(index) }
        }
      }
      val courtesy = PhoneCommandParser.courtesySuffix.find(text)
      if (courtesy != null && !literalText.containsMatchIn(text)) {
        val end = courtesy.range.first
        return FoldedRequest(raw.substring(0, offsets[end]), text.substring(0, end), offsets.subList(0, end))
      }
      return FoldedRequest(raw, text.toString(), offsets)
    }
  }
}

internal class EverydayCommandParser(private val now: () -> Calendar) {
  fun parse(r: FoldedRequest): PhoneRoute? {
    fun match(pattern: String) = Regex("^$pattern$").matchEntire(r.text)
    fun local(command: PhoneCommand) = PhoneRoute.Local(command)
    fun navigate(destination: String, mode: String): PhoneRoute {
      return if (PhoneCommandParser.normalize(destination) in setOf("lugar", "el lugar", "destino", "el destino", "ahi", "alla"))
        PhoneRoute.Clarify("¿A dónde querés ir?", "navigate")
      else local(PhoneCommand.Navigate(destination.trimEnd('.', '!', '?'), travelMode(mode)))
    }
    val structural = RequestSafetyPolicy.withoutQuotedText(r.text)
    if (Regex("^(?:llevame|navega|guiame)\\b").containsMatchIn(r.text) &&
      Regex("\\b(?:sin peajes|evitando peajes|sin autopistas|evitando autopistas|pasando por|con (?:una )?parada|en avion|en moto|en tren|en subte)\\b").containsMatchIn(r.text)) {
      return PhoneRoute.Unsupported("Ese detalle de la ruta no está disponible desde Insto. Podés completarlo directamente en Maps.")
    }
    match("(?:guarda|recorda)\\s+(?:mi\\s+)?(casa|trabajo)\\s+en\\s+(.+)")?.let {
      return local(PhoneCommand.SavePlace(it.groupValues[1], r.capture(it, 2)))
    }
    match("mi\\s+(casa|trabajo)\\s+es\\s+(.+)")?.let {
      return local(PhoneCommand.SavePlace(it.groupValues[1], r.capture(it, 2)))
    }
    val travelModes = "a pie|caminando|en auto|en coche|en bici|en bicicleta|en colectivo|en transporte publico"
    match("(?:llevame|navega|guiame)\\s+(?:a|al|hasta)\\s+(.+?)\\s+($travelModes)[.!?]*")?.let {
      return navigate(r.capture(it, 1), it.groupValues[2])
    }
    match("(?:llevame|navega|guiame)\\s+(?:($travelModes)\\s+)?(?:a|al|hasta)\\s+(.+)")?.let {
      return navigate(r.capture(it, 2), it.groupValues[1])
    }
    fun platformSearch(platform: String, query: String): PhoneRoute {
      // Conditions and extra actions are syntax, unless quoted as part of a title.
      if (Regex("\\b(?:si|cuando|despues|luego|hasta que)\\b").containsMatchIn(structural)) {
        return PhoneRoute.Unsupported("Pedí la búsqueda sin condiciones; no abrí otra aplicación.")
      }
      return local(if (platform == "youtube") PhoneCommand.YouTubeSearch(query) else PhoneCommand.SpotifySearch(query))
    }
    match("(?:busca|encontra|mostra)\\s+(.+?)\\s+en\\s+((?:videos de )?youtube|spotify)[.!?]*")?.let {
      return platformSearch(it.groupValues[2].removePrefix("videos de "), r.capture(it, 1))
    }
    match("(?:busca|encontra|mostra)\\s+en\\s+(youtube|spotify)\\s+(.+)")?.let {
      return platformSearch(it.groupValues[1], r.capture(it, 2))
    }
    // 1.50.0: orders to play (an artist, a track, an album, a playlist), never a search.
    MusicRequestParser.parse(r)?.let { return it }
    match("(?:busca|encontra|mostra)\\s+en\\s+(?:google\\s+)?maps\\s+(.+)")?.let {
      return local(PhoneCommand.MapSearch(r.capture(it, 1)))
    }
    match("(?:busca|encontra|mostra)\\s+(.+?)\\s+en\\s+(?:google\\s+)?maps[.!?]*")?.let {
      return local(PhoneCommand.MapSearch(r.capture(it, 1)))
    }
    match("(?:busca|encontra|mostra)\\s+(.+\\s+(?:cerca(?: de mi)?|cercan[oa]s?))[.!?]*")?.let {
      return local(PhoneCommand.MapSearch(r.capture(it, 1)))
    }
    // 1.90.0: never the phone's dialler with «mamá por whatsapp» as a name.
    if (whatsappCall.containsMatchIn(structural)) return PhoneRoute.Unsupported(NO_WHATSAPP_CALLS)
    if (laterCall.containsMatchIn(structural)) return PhoneRoute.Unsupported(NO_LATER_CALLS)
    match("(?:llama|marca)\\s+(?:(?:el\\s+)?numero\\s+de\\s+|(?:a|al)\\s+)(.+?)(?:,?\\s+(?:ahora|ya)(?:\\s+mismo)?)?[.!?]*")?.let {
      return local(PhoneCommand.Dial(r.capture(it, 1).trimEnd('.', '!', '?', ',')))
    }
    match("prepara el marcador para (.+)")?.let {
      if (!RequestSafetyPolicy.fixedActionHasExtraParameters(r.raw) &&
        !Regex("\\b(?:hoy|manana|despues|luego|cuando|si)\\b").containsMatchIn(structural)) {
        return local(PhoneCommand.Dial(r.capture(it, 1).trimEnd('.', '!', '?')))
      }
    }
    match("abri\\s+(?:la\\s+)?camara(?:\\s+(para grabar|en modo video|de video))?[.!?]*")?.let {
      return local(PhoneCommand.Camera(it.groupValues[1].isNotEmpty()))
    }
    CalendarRequestParser(now).parse(r)?.let { return it }
    val incomplete = listOf(
      "(?:llevame|navega|guiame)(?: a| al| hasta)?" to ("¿A dónde querés ir?" to "navigate"),
      "(?:llama|marca)(?: a| al)?" to ("¿A quién querés llamar? Podés indicar un nombre o número." to "dial"),
      "(?:busca|encontra|mostra) en youtube" to ("¿Qué querés buscar en YouTube?" to "youtube"),
      "(?:busca|encontra|mostra) en spotify" to ("¿Qué querés buscar en Spotify?" to "spotify"),
      "(?:busca|encontra|mostra) en (?:google )?maps" to ("¿Qué lugar querés buscar?" to "maps"),
      "(?:pone|reproduci) musica(?: de)?" to ("¿Qué música querés escuchar?" to "music"),
    )
    incomplete.forEach { (pattern, clarification) ->
      if (match("$pattern[.!?]*") != null) return PhoneRoute.Clarify(clarification.first, clarification.second)
    }
    if (Regex("^(?:llevame|navega|guiame|llama|guarda (?:mi )?(?:casa|trabajo))\\b").containsMatchIn(r.text)) {
      return PhoneRoute.Unsupported("No pude interpretar todos los detalles del pedido. Indicá el destino, contacto o dirección completos.")
    }
    return null
  }

  private companion object {
    const val WHATSAPP = "(?:whats ?app|whats|wh?ats?ap+|wasap|guasap|wpp|wsp|wp)"
    val whatsappCall = Regex("^(?:(?:(?:video ?)?llama|marca)\\b.*\\b(?:por|en|via|con|desde|a traves de)|" +
      "hace (?:una )?(?:video ?)?llamada\\b.*\\b(?:por|en|de|via|con)) (?:el |un )?$WHATSAPP\\b")
    /** «Llamá a Juan en 10 minutos»: a later call, never a contact called «Juan en 10 minutos». */
    val laterCall = Regex("^(?:llama|marca) .+?,? (?:en|dentro de) ${CommandDuration.PATTERN}[.!?]*$")
    const val NO_LATER_CALLS = "Insto no programa llamadas. No llamé ni busqué el contacto. Pedime la llamada en el momento, por ejemplo, «llamá a mamá»."
    const val NO_WHATSAPP_CALLS = "Insto todavía no hace llamadas de WhatsApp. No llamé a nadie. Para una llamada común, pedí, por ejemplo, «llamá a mamá»."
  }

  private fun travelMode(mode: String): TravelMode = when (mode) {
    "a pie", "caminando" -> TravelMode.WALKING
    "en bici", "en bicicleta" -> TravelMode.BICYCLING
    "en colectivo", "en transporte publico" -> TravelMode.TRANSIT
    // Nothing said: the mode chosen in Ajustes › Cómo llegar (1.45.0).
    "" -> RouteDefaults.mode
    else -> TravelMode.DRIVING
  }
}
