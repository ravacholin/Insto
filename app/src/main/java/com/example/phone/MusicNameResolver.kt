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
 * contenido de un alias aprendido con su uri, o una entrada del catálogo con el nombre exacto y única, que se reproduce
 * sin buscar. [local] son las opciones del catálogo personal que se parecen (con su uri, 1.57.0): entran junto a las
 * de la búsqueda sin costar un pedido a Spotify.
 */
internal data class MusicResolution(
  val command: PhoneCommand.MusicSearch,
  val corrections: List<MusicCorrection> = emptyList(),
  val doubt: PhoneCommand.MusicSearch? = null,
  val doubtScore: Double = 0.0,
  val direct: SpotifyLink? = null,
  val local: List<MusicCandidate> = emptyList(),
  /** De dónde salió [direct]. */
  val directSource: MusicCorrection.Source? = null,
)

/**
 * Corrección post-transcripción (1.54.0), solo para pedidos de música: después de [MusicRequestParser] y antes de
 * [SpotifyLookup]. Compara el artista, el título o la búsqueda oída primero con los alias aprendidos y después con el
 * catálogo personal ([MusicCatalog]), con [MusicSimilarity]. ≥ 0,90 reemplaza en silencio; entre 0,75 y 0,90 es una
 * duda; por debajo no toca nada. Nunca corrige un nombre que ya coincide exacto con el catálogo. Puro: el catálogo y
 * los alias llegan leídos.
 *
 * 1.57.0: los umbrales miran solo la similitud (el peso personal ya no convierte una duda en un reemplazo), un
 * reemplazo exige que la segunda entrada del catálogo quede lejos ([MusicThresholds.FUZZY_GAP]), los alias se buscan
 * por tipo de entidad (un alias de tema nunca cambia un artista) y los temas y álbumes también se resuelven contra el
 * catálogo. Lo que la persona rechazó ([rejected]) no se usa por ningún camino.
 */
internal object MusicNameResolver {
  /** Hasta esto ordena (nunca decide) el peso en el catálogo: para el artista o la playlist que más se escucha. */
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

  fun withArtist(c: PhoneCommand.MusicSearch, value: String): PhoneCommand.MusicSearch {
    val name = when (c.kind) {
      MusicKind.TRACK -> c.title
      MusicKind.ALBUM -> c.album
      else -> return c
    }
    return if (name == null) c.copy(artist = value) else c.copy(artist = value, query = join(name, value))
  }

  private fun join(name: String, artist: String?) = listOfNotNull(name, artist).joinToString(" ")

  fun fits(kind: MusicKind, uri: String): Boolean = when (kind) {
    MusicKind.ARTIST -> uri.startsWith("spotify:artist:")
    MusicKind.TRACK -> uri.startsWith("spotify:track:")
    MusicKind.ALBUM -> uri.startsWith("spotify:album:")
    MusicKind.PLAYLIST -> uri.startsWith("spotify:playlist:")
    MusicKind.AUTO -> uri.startsWith("spotify:")
  }

  /**
   * El mejor del catálogo para [heard], con su similitud (el peso solo ordena entre iguales), y la del segundo
   * distinto; null si alguno es exacto o no hay nada.
   */
  fun bestOf(heard: String, entries: List<MusicCatalogEntry>): Pair<MusicCatalogEntry, Double>? = ranked(heard, entries)?.first

  private fun ranked(heard: String, entries: List<MusicCatalogEntry>): Pair<Pair<MusicCatalogEntry, Double>, Double>? {
    if (entries.any { MusicSimilarity.exact(it.name, heard) }) return null
    val scored = entries.map { it to MusicSimilarity.score(heard, it.name) }
      .sortedWith(compareByDescending<Pair<MusicCatalogEntry, Double>> { it.second }.thenByDescending { it.first.weight })
    val best = scored.firstOrNull() ?: return null
    val second = scored.drop(1).firstOrNull { !MusicSimilarity.exact(it.first.name, best.first.name) }?.second ?: 0.0
    return best to second
  }

  /**
   * Las entradas del catálogo que responden un pedido de [command] y se parecen (≥ [MusicThresholds.DOUBT]), puntuadas
   * como cualquier resultado de Spotify ([MusicScoring]) con su peso personal: candidatas locales, sin red.
   */
  fun localCandidates(command: PhoneCommand.MusicSearch, catalog: MusicCatalog, heard: String = heardName(command),
    artist: String? = command.artist?.takeIf { command.kind == MusicKind.TRACK || command.kind == MusicKind.ALBUM }): List<MusicCandidate> =
    catalog.answering(command.kind).mapNotNull { e ->
      val c = when (e.kind) {
        MusicCatalogEntry.Kind.TRACK, MusicCatalogEntry.Kind.ALBUM ->
          if (command.kind == MusicKind.AUTO) MusicScoring.loose(heard, e.link(), e.artists, e.weight, origin = MusicOrigin.CATALOG)
          else MusicScoring.titled(heard, artist, e.link(), e.artists, e.weight, origin = MusicOrigin.CATALOG)
        else -> MusicScoring.named(heard, e.link(), e.weight, origin = MusicOrigin.CATALOG)
      }
      c.takeIf { it.similarity >= MusicThresholds.DOUBT }
    }.sortedByDescending { it.score }.take(MAX_LOCAL)

  const val MAX_LOCAL = 5

  fun resolve(command: PhoneCommand.MusicSearch, catalog: MusicCatalog, aliases: List<MusicAlias>,
    rejected: Set<String> = emptySet()): MusicResolution {
    var current = command
    val corrections = mutableListOf<MusicCorrection>()
    var doubt: PhoneCommand.MusicSearch? = null
    var doubtScore = 0.0
    var direct: SpotifyLink? = null
    val usableAliases = aliases.filter { it.uri.isBlank() || it.uri !in rejected }

    // 1. Los alias, antes que todo: el nombre principal y, en un tema o un álbum, el artista. Cada uno con su tipo.
    val heard = heardName(command)
    val alias = MusicAliases.find(usableAliases, heard, command.kind)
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
    if (artist != null) MusicAliases.find(usableAliases, artist, MusicKind.ARTIST)?.let { a ->
      artistFromAlias = true
      if (!MusicSimilarity.exact(artist, a.canonical)) {
        current = withArtist(current, a.canonical)
        corrections += MusicCorrection(MusicCorrection.Field.ARTIST, artist, a.canonical,
          MusicSimilarity.score(artist, a.heard), MusicCorrection.Source.ALIAS)
      }
    }
    if (direct != null) return MusicResolution(current, corrections, direct = direct, directSource = MusicCorrection.Source.ALIAS)

    // 2. El catálogo personal: corrige el nombre a buscar solo con un parecido alto y sin otra entrada cerca.
    fun consider(field: MusicCorrection.Field, said: String, entries: List<MusicCatalogEntry>, apply: (PhoneCommand.MusicSearch, String) -> PhoneCommand.MusicSearch) {
      val (best, second) = ranked(said, entries.filter { it.uri !in rejected }) ?: return
      val (entry, score) = best
      val verdict = MusicThresholds.verdict(score).let {
        if (it == MusicThresholds.Verdict.REPLACE && score - second < MusicThresholds.FUZZY_GAP && second >= MusicThresholds.DOUBT)
          MusicThresholds.Verdict.DOUBT else it
      }
      when (verdict) {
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

    // 3. Las entradas del catálogo con su uri: si una tiene el nombre exacto pedido y es la única, no hace falta buscar.
    val local = localCandidates(current, catalog, heardName(current), current.artist?.takeIf { artist != null })
      .filter { it.link.uri !in rejected }
    val exact = local.filter { it.exact }
    // Un tema o un álbum sin artista dicho puede ser de otro («Creep»): ahí se busca igual; lo de la cuenta solo desempata.
    val specific = when (command.kind) {
      MusicKind.TRACK, MusicKind.ALBUM -> artist != null
      MusicKind.AUTO -> exact.singleOrNull()?.link?.uri?.startsWith("spotify:artist:") == true
      else -> true
    }
    val unique = exact.singleOrNull()?.takeIf { only ->
      specific && catalog.answering(command.kind).count { MusicSimilarity.exact(it.name, only.link.title) } == 1 &&
        fits(command.kind, only.link.uri)
    }
    if (unique != null && corrections.isEmpty())
      return MusicResolution(current, corrections, direct = unique.link, local = local, directSource = MusicCorrection.Source.CATALOG)
    return MusicResolution(current, corrections, doubt, doubtScore, local = local)
  }
}
