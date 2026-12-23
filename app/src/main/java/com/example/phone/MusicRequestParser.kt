package com.example.phone

/**
 * Orders to play something (1.50.0), read on the phone and never by a model: «reproducí Billordo en Spotify», «poné el
 * álbum Artaud», «quiero escuchar a Billordo en Spotify», «poneme algo de Billordo», «reproducí mi playlist Domingo».
 * A search («buscá…», «mostrame…»), opening an app or controlling what already plays are other grammars and never end
 * here. Reads the folded request ([FoldedRequest]: lowercase, no accents, the verb folded) and keeps the original
 * spelling of every title.
 *
 * The kind ([MusicKind]) is set only when the words name it: «el álbum/disco» (album), «la canción» (track), «mi
 * playlist» (playlist), «escuchar a X» or «música del artista X» (artist). A title and its artist are split only where
 * the request marks the boundary (a quoted title, «del artista», «de la banda», «del grupo»): «la canción Muchacha ojos
 * de papel» has a «de» of its own, so a «de» alone never splits and such a request stays [MusicKind.AUTO] with the
 * whole text. Without an app, only those marked shapes are read: «poné X» alone is far too common («poné un timer»).
 */
internal object MusicRequestParser {
  private const val VERB = "(?:reproduci|pone|escucha|escuchar)"
  private val withApp = Regex("^$VERB\\s+(.+?)\\s+en\\s+(youtube|spotify)[.!?]*$")
  private val withoutApp = Regex("^$VERB\\s+(.+?)[.!?]*$")
  private val setting = Regex("^(?:el |la )?(?:volumen|brillo|sonido|modo)\\b")

  private val playlist = Regex("^(?:(?:mi|mis|la|una|tu) )?(?:playlist|lista de reproduccion) (.+)$")
  private val album = Regex("^(?:(?:el|un|mi) )?(?:album|disco) (.+)$")
  private val track = Regex("^(?:(?:la|una) )?cancion (.+)$")
  // «El tema» is also the look of the phone («poné el tema oscuro»): a song only with an app named.
  private val song = Regex("^(?:(?:el|un) )?tema (.+)$")
  private val artist = Regex("^(?:(?:la )?musica|canciones|temas) (?:del|de la) (?:artista|banda|grupo|cantante) (.+)$")
  private val personal = Regex("^a (.+)$")
  private val something = Regex("^algo (?:de|del) (.+)$")
  private val music = Regex("^(?:la )?musica (?:de |del )?(.+)$")
  // Without an app, «algo de X» is music only when X could be an artist or a genre: not «algo de comer», nor another
  // service («algo de Netflix»), which belong to other requests.
  private val notMusic = Regex("^(?:[a-z]+(?:ar|er|ir)|netflix|disney|prime video|hbo|max|deezer|tidal|soundcloud|apple music|amazon music|youtube music|la tele|la radio)$")
  private val vague = setOf("musica", "la musica", "algo", "algo de musica", "cualquier cosa", "lo que sea", "de", "del")

  fun parse(r: FoldedRequest): PhoneRoute? {
    val named = withApp.matchEntire(r.text)
    val match = named ?: withoutApp.matchEntire(r.text) ?: return null
    val body = match.groups[1]!!.range
    val app = named?.let { m -> MediaApp.entries.first { it.label.equals(m.groupValues[2], ignoreCase = true) } }
    val folded = r.text.substring(body.first, body.last + 1)
    if (app != null && r.text.startsWith("pone ") && setting.containsMatchIn(folded))
      return PhoneRoute.Unsupported("Ese ajuste no se puede aplicar a una sola aplicación.")
    if (app == null) control(folded)?.let { return it }
    val command = command(r, body.first, folded, app) ?: return null
    if (command.query.length !in 1..2000 || PhoneCommandParser.normalize(command.query) in vague)
      return if (app != null) PhoneRoute.Unsupported("Indicá un título válido para reproducir en ${app.label}.") else null
    return PhoneRoute.Local(command)
  }

  /**
   * «Poné la música más bajo», «otra vez», «en 10 minutos» (1.97.0): how, or when, to play is never a title. Only
   * without quotes and without an app; «música más tranquila» is still a search.
   */
  private fun control(body: String): PhoneRoute? {
    val how = aboutMusic.matchEntire(body)?.groupValues?.get(1) ?: return null
    if (how.any { it in "\"“«" }) return null
    return when {
      quieter.matches(how) -> PhoneRoute.Local(PhoneCommand.Volume(VolumeOp.DOWN))
      louder.matches(how) -> PhoneRoute.Local(PhoneCommand.Volume(VolumeOp.UP))
      again.matches(how) -> PhoneRoute.Local(PhoneCommand.Media(MediaOp.PLAY))
      shuffled.containsMatchIn(how) -> PhoneRoute.Unsupported(NO_SHUFFLE)
      later.containsMatchIn(how) -> PhoneRoute.Unsupported(NO_LATER)
      else -> null
    }
  }

  private val aboutMusic = Regex("^(?:la )?musica,? (.+)$")
  private const val LITTLE = "(?:(?:un poco|un poquito|mucho) )?"
  private val quieter = Regex("^(?:${LITTLE}mas (?:baj[oa]|bajit[oa]|despacio)|bajit[oa])$")
  private val louder = Regex("^${LITTLE}mas (?:fuerte|alt[oa])$")
  private val again = Regex("^(?:otra vez|de nuevo|nuevamente)$")
  private val shuffled = Regex("(?:^| )(?:en (?:modo |orden )?aleatori[oa]|en shuffle|al azar)$")
  private val later = Regex("(?:^| )(?:(?:en|dentro de) ${CommandDuration.PATTERN}|a las? ${ClockTime.EMBEDDED}|(?:al|a la) (?:mediodia|medianoche))" +
    "(?: (?:hoy|manana|pasado manana|en punto))?$")
  private const val NO_SHUFFLE = "Insto no puede poner la música en aleatorio. No cambié nada; podés activarlo en tu app de música."
  private const val NO_LATER = "Insto no programa música para más tarde. No puse nada. Pedímela en el momento."

  private fun command(r: FoldedRequest, offset: Int, body: String, app: MediaApp?): PhoneCommand.MusicSearch? {
    fun said(m: MatchResult): String {
      val range = m.groups[1]!!.range
      return r.capture(IntRange(range.first + offset, range.last + offset)).trimEnd('.', '!', '?').trim()
    }
    playlist.matchEntire(body)?.let { return PhoneCommand.MusicSearch(unquote(said(it)), app, MusicKind.PLAYLIST) }
    album.matchEntire(body)?.let { return titled(said(it), app, MusicKind.ALBUM) }
    track.matchEntire(body)?.let { return titled(said(it), app, MusicKind.TRACK) }
    if (app != null) song.matchEntire(body)?.let { return titled(said(it), app, MusicKind.TRACK) }
    // «Escuchar a X» names a person; «poné a X» only with an app, since «poné a…» starts other requests too.
    (artist.matchEntire(body) ?: personal.matchEntire(body)?.takeIf { app != null || r.text.startsWith("escucha") })?.let {
      val name = unquote(said(it))
      return PhoneCommand.MusicSearch(name, app, MusicKind.ARTIST, artist = name)
    }
    something.matchEntire(body)?.let {
      if (app == null && notMusic.matches(it.groupValues[1])) return null
      return PhoneCommand.MusicSearch(unquote(said(it)), app)
    }
    music.matchEntire(body)?.let { return PhoneCommand.MusicSearch(unquote(said(it)), app) }
    // With the app named, anything else is a title to play, as before 1.50.0.
    return if (app != null) PhoneCommand.MusicSearch(unquote(r.capture(IntRange(offset, offset + body.length - 1))), app) else null
  }

  private val byArtist = Regex("^(?:de|del artista|de la banda|del grupo|de la cantante|del cantante)\\s+(.+)$", RegexOption.IGNORE_CASE)
  private val marked = Regex("\\s+(?:del artista|de la banda|del grupo|de la cantante|del cantante)\\s+(.+)$", RegexOption.IGNORE_CASE)
  private val ownDe = Regex("\\s(?:de|del)\\s")

  /**
   * A track or an album, [text] as said. Its artist only where the request marks the boundary; a «de» alone may be part
   * of the title, so the request then stays AUTO with the whole text rather than guessing where the title ends.
   */
  private fun titled(text: String, app: MediaApp?, kind: MusicKind): PhoneCommand.MusicSearch {
    quoted(text)?.let { (name, rest) ->
      if (rest.isBlank()) return build(name, null, app, kind)
      byArtist.matchEntire(rest.trim())?.let { return build(name, unquote(it.groupValues[1]), app, kind) }
      return PhoneCommand.MusicSearch(unquote(text), app)
    }
    marked.find(text)?.let {
      val name = text.substring(0, it.range.first).trim()
      if (name.isNotEmpty()) return build(unquote(name), unquote(it.groupValues[1]), app, kind)
    }
    if (ownDe.containsMatchIn(PhoneCommandParser.normalize(text))) return PhoneCommand.MusicSearch(unquote(text), app)
    return build(unquote(text), null, app, kind)
  }

  private fun build(name: String, artist: String?, app: MediaApp?, kind: MusicKind): PhoneCommand.MusicSearch {
    val query = listOfNotNull(name, artist).joinToString(" ")
    return if (kind == MusicKind.ALBUM) PhoneCommand.MusicSearch(query, app, kind, artist = artist, album = name)
      else PhoneCommand.MusicSearch(query, app, kind, artist = artist, title = name)
  }

  private val quotes = mapOf('«' to '»', '"' to '"', '“' to '”', '\'' to '\'')

  /** A title between quotes at the start: the title and what follows it. */
  private fun quoted(text: String): Pair<String, String>? {
    val close = quotes[text.firstOrNull() ?: return null] ?: return null
    val end = text.indexOf(close, 1).takeIf { it > 1 } ?: return null
    return text.substring(1, end).trim() to text.substring(end + 1)
  }

  private fun unquote(text: String): String = text.trim().trimEnd('.', '!', '?').trim()
    .removeSurrounding("\"").removeSurrounding("“", "”").removeSurrounding("«", "»").trim()
}

/** How a playback request is named on cards, summaries and answers. */
internal object MusicRequestText {
  fun what(command: PhoneCommand.MusicSearch): String = when (command.kind) {
    MusicKind.AUTO -> command.query
    MusicKind.ARTIST -> "música de ${command.artist ?: command.query}"
    MusicKind.TRACK -> "«${command.title ?: command.query}»" + command.artist?.let { " de $it" }.orEmpty()
    MusicKind.ALBUM -> "el álbum «${command.album ?: command.query}»" + command.artist?.let { " de $it" }.orEmpty()
    MusicKind.PLAYLIST -> "la playlist «${command.query}»"
  }

  /**
   * El pedido de [command] otra vez como frase (1.54.0, «No era esto»): vuelve al campo para corregir el nombre, y
   * [MusicRequestParser] la lee como el mismo pedido. El título va entre comillas, que admiten su propio «de».
   */
  fun phrase(command: PhoneCommand.MusicSearch): String {
    val by = command.artist?.let { " de $it" }.orEmpty()
    return when (command.kind) {
      MusicKind.AUTO -> "Reproducí ${command.query} en Spotify"
      MusicKind.ARTIST -> "Quiero escuchar a ${command.artist ?: command.query} en Spotify"
      MusicKind.TRACK -> "Reproducí la canción «${command.title ?: command.query}»${if (command.title != null) by else ""} en Spotify"
      MusicKind.ALBUM -> "Reproducí el álbum «${command.album ?: command.query}»${if (command.album != null) by else ""} en Spotify"
      MusicKind.PLAYLIST -> "Reproducí la playlist «${command.query}» en Spotify"
    }
  }
}
