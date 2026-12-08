package com.example.phone

/** Una corrección de lo oído: qué parte del pedido, qué se oyó, qué quedó, con qué puntuación y de dónde salió. */
internal data class MusicCorrection(
  val field: Field,
  val heard: String,
  val chosen: String,
  val score: Double,
  val source: Source,
) {
  enum class Field { NAME, ARTIST }
  enum class Source { ALIAS, CATALOG }
}

/**
 * Lo que [MusicNameResolver] dejó del pedido: [command] con lo corregido en silencio, [doubt] la misma orden con la
 * sugerencia del catálogo que quedó entre 0,75 y 0,90 (se busca también y se pregunta «¿Cuál?»), y [direct] el
 * contenido de un alias aprendido con su uri, que se reproduce sin buscar.
 */
internal data class MusicResolution(
  val command: PhoneCommand.MusicSearch,
  val corrections: List<MusicCorrection> = emptyList(),
  val doubt: PhoneCommand.MusicSearch? = null,
  val doubtScore: Double = 0.0,
  val direct: SpotifyLink? = null,
)

/**
 * Corrección post-transcripción (1.53.0), solo para pedidos de música: después de [MusicRequestParser] y antes de
 * [SpotifyLookup]. Compara el artista, el título o la búsqueda oída primero con los alias aprendidos y después con el
 * catálogo personal ([MusicCatalog]), con [MusicSimilarity] más un bonus por peso. ≥ 0,90 reemplaza en silencio; entre
 * 0,75 y 0,90 es una duda; por debajo no toca nada. Nunca corrige un nombre que ya coincide exacto con el catálogo.
 * Puro: el catálogo y los alias llegan leídos.
 */
internal object MusicNameResolver {
  /** Bonus por peso en el catálogo: hasta esto, para el artista o la playlist que más se escucha. */
  const val WEIGHT_BONUS = 0.05

  /** Lo que se oyó como nombre principal del pedido. */
  fun heardName(c: PhoneCommand.MusicSearch): String = when (c.kind) {
    MusicKind.ARTIST -> c.artist ?: c.query
    MusicKind.TRACK -> c.title ?: c.query
    MusicKind.ALBUM -> c.album ?: c.query
    MusicKind.PLAYLIST, MusicKind.AUTO -> c.query
  }

  /** [c] con su nombre principal cambiado por [value]; la búsqueda se rearma con el artista, si lo hay. */
  fun withName(c: PhoneCommand.MusicSearch, value: String): PhoneCommand.MusicSearch = when (c.kind) {
    MusicKind.ARTIST -> c.copy(query = value, artist = value)
    MusicKind.TRACK -> if (c.title == null) c.copy(query = value) else c.copy(title = value, query = join(value, c.artist))
    MusicKind.ALBUM -> if (c.album == null) c.copy(query = value) else c.copy(album = value, query = join(value, c.artist))
    MusicKind.PLAYLIST, MusicKind.AUTO -> c.copy(query = value)
  }

  private fun withArtist(c: PhoneCommand.MusicSearch, value: String): PhoneCommand.MusicSearch {
    val name = when (c.kind) {
      MusicKind.TRACK -> c.title
      MusicKind.ALBUM -> c.album
      else -> return c
    }
    return if (name == null) c.copy(artist = value) else c.copy(artist = value, query = join(name, value))
  }

  private fun join(name: String, artist: String?) = listOfNotNull(name, artist).joinToString(" ")

  private fun fits(kind: MusicKind, uri: String): Boolean = when (kind) {
    MusicKind.ARTIST -> uri.startsWith("spotify:artist:")
    MusicKind.TRACK -> uri.startsWith("spotify:track:")
    MusicKind.ALBUM -> uri.startsWith("spotify:album:")
    MusicKind.PLAYLIST -> uri.startsWith("spotify:playlist:")
    MusicKind.AUTO -> uri.startsWith("spotify:")
  }

  /** El mejor del catálogo para [heard], con su puntuación (similitud + bonus por peso); null si alguno es exacto. */
  fun bestOf(heard: String, entries: List<MusicCatalogEntry>): Pair<MusicCatalogEntry, Double>? {
    if (entries.any { MusicSimilarity.exact(it.name, heard) }) return null
    return entries.map { it to MusicSimilarity.score(heard, it.name) + WEIGHT_BONUS * it.weight }.maxByOrNull { it.second }
  }

  fun resolve(command: PhoneCommand.MusicSearch, catalog: MusicCatalog, aliases: List<MusicAlias>): MusicResolution {
    var current = command
    val corrections = mutableListOf<MusicCorrection>()
    var doubt: PhoneCommand.MusicSearch? = null
    var doubtScore = 0.0
    var direct: SpotifyLink? = null

    // 1. Los alias, antes que todo: el nombre principal y, en un tema o un álbum, el artista.
    val heard = heardName(command)
    val alias = MusicAliases.find(aliases, heard)
    if (alias != null) {
      val artistAgrees = command.artist == null || command.kind == MusicKind.ARTIST || alias.artist == null ||
        MusicSimilarity.score(command.artist, alias.artist) >= 0.8
      if (alias.uri.isNotBlank() && fits(command.kind, alias.uri) && artistAgrees)
        direct = SpotifyLink(alias.uri, alias.canonical, alias.artist)
      if (!MusicSimilarity.exact(heard, alias.canonical)) {
        current = withName(current, alias.canonical)
        corrections += MusicCorrection(MusicCorrection.Field.NAME, heard, alias.canonical,
          MusicSimilarity.score(heard, alias.heard), MusicCorrection.Source.ALIAS)
      }
    }
    val artist = command.artist?.takeIf { command.kind == MusicKind.TRACK || command.kind == MusicKind.ALBUM }
    var artistFromAlias = false
    if (artist != null) MusicAliases.find(aliases, artist)?.let { a ->
      artistFromAlias = true
      if (!MusicSimilarity.exact(artist, a.canonical)) {
        current = withArtist(current, a.canonical)
        corrections += MusicCorrection(MusicCorrection.Field.ARTIST, artist, a.canonical,
          MusicSimilarity.score(artist, a.heard), MusicCorrection.Source.ALIAS)
      }
    }
    if (direct != null) return MusicResolution(current, corrections, direct = direct)

    // 2. El catálogo personal.
    fun consider(field: MusicCorrection.Field, said: String, entries: List<MusicCatalogEntry>, apply: (PhoneCommand.MusicSearch, String) -> PhoneCommand.MusicSearch) {
      val (entry, score) = bestOf(said, entries) ?: return
      when (MusicThresholds.verdict(score)) {
        MusicThresholds.Verdict.REPLACE -> {
          current = apply(current, entry.name)
          corrections += MusicCorrection(field, said, entry.name, score, MusicCorrection.Source.CATALOG)
        }
        MusicThresholds.Verdict.DOUBT -> if (doubt == null) {
          doubt = apply(current, entry.name)
          doubtScore = score
        }
        MusicThresholds.Verdict.KEEP -> Unit
      }
    }
    if (alias == null) when (command.kind) {
      MusicKind.ARTIST, MusicKind.AUTO -> consider(MusicCorrection.Field.NAME, heard, catalog.artists, ::withName)
      MusicKind.PLAYLIST -> consider(MusicCorrection.Field.NAME, heard, catalog.playlists, ::withName)
      MusicKind.TRACK, MusicKind.ALBUM -> Unit
    }
    if (artist != null && !artistFromAlias) consider(MusicCorrection.Field.ARTIST, artist, catalog.artists, ::withArtist)
    return MusicResolution(current, corrections, doubt, doubtScore)
  }
}
