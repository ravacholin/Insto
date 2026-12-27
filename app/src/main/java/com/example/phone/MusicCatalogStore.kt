package com.example.phone

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import org.json.JSONArray
import org.json.JSONObject

/**
 * El catálogo musical personal (1.54.0): artistas y playlists de la cuenta de Spotify, con un peso por frecuencia y
 * ranking. Sirve para corregir nombres mal transcriptos ([MusicNameResolver]) y para el prompt de Whisper. Se guarda
 * solo en este teléfono (`noBackupFilesDir`), se vuelve a pedir como mucho una vez cada 24 h y nunca en el camino de
 * un pedido.
 *
 * 1.57.0: también temas y álbumes como entidades propias, cada una con sus artistas, su álbum (un tema), de dónde salió
 * ([sources]), cuántas veces se oyó o se confirmó ([plays]) y cuándo fue la última ([lastAt], 0 si no se sabe). Las
 * claves fonéticas no se guardan: se calculan en memoria ([MusicPhonetics.nameForms]).
 */
internal data class MusicCatalogEntry(
  val name: String,
  val id: String,
  val uri: String,
  val kind: Kind,
  /** 0..1, por tipo: el de más peso de cada tipo vale 1. */
  val weight: Double,
  val artists: List<String> = emptyList(),
  val album: String? = null,
  val sources: Set<Source> = emptySet(),
  val plays: Int = 0,
  val lastAt: Long = 0,
) {
  enum class Kind { ARTIST, PLAYLIST, TRACK, ALBUM }

  /**
   * De dónde salió: el ranking de lo más escuchado, los artistas seguidos, lo escuchado hace poco, la biblioteca
   * (los temas guardados, [SAVED], y desde 1.103.1 los álbumes guardados aparte, [SAVED_ALBUMS]), las playlists propias
   * o un pedido que Insto reprodujo y se confirmó ([CONFIRMED]).
   */
  enum class Source { TOP, FOLLOWED, RECENT, SAVED, SAVED_ALBUMS, PLAYLIST, CONFIRMED }

  /** El tipo de pedido que esta entrada responde. */
  val musicKind: MusicKind get() = when (kind) {
    Kind.ARTIST -> MusicKind.ARTIST
    Kind.PLAYLIST -> MusicKind.PLAYLIST
    Kind.TRACK -> MusicKind.TRACK
    Kind.ALBUM -> MusicKind.ALBUM
  }

  fun link(): SpotifyLink = SpotifyLink(uri, name, artists.firstOrNull())

  companion object {
    fun kindOf(uri: String): Kind? = when {
      uri.startsWith("spotify:artist:") -> Kind.ARTIST
      uri.startsWith("spotify:track:") -> Kind.TRACK
      uri.startsWith("spotify:album:") -> Kind.ALBUM
      uri.startsWith("spotify:playlist:") -> Kind.PLAYLIST
      else -> null
    }
  }
}

internal data class MusicCatalog(
  val entries: List<MusicCatalogEntry> = emptyList(),
  val refreshedAt: Long = 0,
  /** El último intento, exitoso o no: un fallo espera [MusicCatalogRefresh.RETRY_MILLIS] antes de reintentar. */
  val triedAt: Long = 0,
) {
  val artists: List<MusicCatalogEntry> get() = of(MusicCatalogEntry.Kind.ARTIST)
  val playlists: List<MusicCatalogEntry> get() = of(MusicCatalogEntry.Kind.PLAYLIST)
  val tracks: List<MusicCatalogEntry> get() = of(MusicCatalogEntry.Kind.TRACK)
  val albums: List<MusicCatalogEntry> get() = of(MusicCatalogEntry.Kind.ALBUM)

  fun of(kind: MusicCatalogEntry.Kind): List<MusicCatalogEntry> = entries.filter { it.kind == kind }

  /** Las entradas que pueden responder un pedido de [kind]: un pedido sin tipo acepta artistas y temas. */
  fun answering(kind: MusicKind): List<MusicCatalogEntry> = when (kind) {
    MusicKind.ARTIST -> artists
    MusicKind.TRACK -> tracks
    MusicKind.ALBUM -> albums
    MusicKind.PLAYLIST -> playlists
    MusicKind.AUTO -> artists + tracks
  }

  /** Los [n] artistas de más peso, para el prompt de Whisper. */
  fun topArtists(n: Int): List<String> = artists.sortedByDescending { it.weight }.take(n).map { it.name }

  fun weightOfArtist(id: String?, name: String?): Double = artists.firstOrNull {
    (id != null && it.id == id) || (name != null && MusicSimilarity.exact(it.name, name))
  }?.weight ?: 0.0

  /** Cuántas entradas hay de cada tipo, para Ajustes. */
  fun counts(): Map<MusicCatalogEntry.Kind, Int> = MusicCatalogEntry.Kind.entries.associateWith { k -> entries.count { it.kind == k } }

  fun json(): JSONObject = JSONObject().put("version", VERSION).put("refreshed_at", refreshedAt).put("tried_at", triedAt)
    .put("entries", JSONArray(entries.map { e ->
      JSONObject().put("name", e.name).put("id", e.id).put("uri", e.uri).put("kind", e.kind.name).put("weight", e.weight)
        .apply {
          if (e.artists.isNotEmpty()) put("artists", JSONArray(e.artists))
          e.album?.let { put("album", it) }
          if (e.sources.isNotEmpty()) put("sources", JSONArray(e.sources.map { it.name }))
          if (e.plays > 0) put("plays", e.plays)
          if (e.lastAt > 0) put("last_at", e.lastAt)
        }
    }))

  /**
   * Un pedido que Insto reprodujo por nombre y Spotify confirmó: entra (o se refuerza) como [MusicCatalogEntry.Source.CONFIRMED],
   * sin tocar las fechas del refresco. Lo de más peso queda dentro de los límites por tipo.
   */
  fun confirm(link: SpotifyLink, now: Long): MusicCatalog {
    val kind = MusicCatalogEntry.kindOf(link.uri) ?: return this
    val name = link.title?.takeIf { it.isNotBlank() } ?: return this
    val id = link.uri.substringAfterLast(':')
    val current = entries.firstOrNull { it.kind == kind && it.uri == link.uri }
    val next = current?.copy(sources = current.sources + MusicCatalogEntry.Source.CONFIRMED, plays = current.plays + 1,
      lastAt = now, weight = maxOf(current.weight, CONFIRMED_WEIGHT))
      ?: MusicCatalogEntry(name, id, link.uri, kind, CONFIRMED_WEIGHT, listOfNotNull(link.artist?.takeIf { it.isNotBlank() }),
        sources = setOf(MusicCatalogEntry.Source.CONFIRMED), plays = 1, lastAt = now)
    return copy(entries = MusicCatalogBuilder.limited(entries.filterNot { it === current } + next))
  }

  companion object {
    val EMPTY = MusicCatalog()
    /** 3 (1.103.1): los álbumes guardados tienen su propia procedencia. */
    const val VERSION = 3
    /** El peso de algo pedido y confirmado desde Insto: a la mitad, para no tapar lo que la cuenta dice que se escucha. */
    const val CONFIRMED_WEIGHT = 0.5

    /**
     * Hasta la versión 2, [MusicCatalogEntry.Source.SAVED] eran los temas y los álbumes guardados. El tipo dice de cuál
     * salió; un artista pudo salir de los dos, y conserva ambos hasta el próximo refresco.
     */
    private fun separated(kind: MusicCatalogEntry.Kind, sources: Set<MusicCatalogEntry.Source>) = when {
      MusicCatalogEntry.Source.SAVED !in sources || kind == MusicCatalogEntry.Kind.TRACK -> sources
      kind == MusicCatalogEntry.Kind.ALBUM -> sources - MusicCatalogEntry.Source.SAVED + MusicCatalogEntry.Source.SAVED_ALBUMS
      else -> sources + MusicCatalogEntry.Source.SAVED_ALBUMS
    }

    /** Lee las versiones 1 (solo artistas y playlists, sin procedencia), 2 y 3. Una fila ilegible se saltea. */
    fun parse(text: String): MusicCatalog {
      val json = JSONObject(text)
      val rows = json.getJSONArray("entries")
      val version = json.optInt("version", 1)
      val entries = (0 until rows.length()).mapNotNull { i ->
        val o = rows.optJSONObject(i) ?: return@mapNotNull null
        val kind = runCatching { MusicCatalogEntry.Kind.valueOf(o.getString("kind")) }.getOrNull() ?: return@mapNotNull null
        fun strings(key: String) = o.optJSONArray(key)?.let { a -> (0 until a.length()).mapNotNull { a.optString(it).takeIf(String::isNotBlank) } }.orEmpty()
        runCatching {
          MusicCatalogEntry(o.getString("name"), o.getString("id"), o.getString("uri"), kind, o.getDouble("weight"),
            strings("artists"), o.optString("album").takeIf { !o.isNull("album") && it.isNotBlank() },
            strings("sources").mapNotNull { s -> MusicCatalogEntry.Source.entries.firstOrNull { it.name == s } }.toSet()
              .let { if (version < 3) separated(kind, it) else it },
            o.optInt("plays"), o.optLong("last_at"))
        }.getOrNull()
      }
      return MusicCatalog(entries, json.optLong("refreshed_at"), json.optLong("tried_at"))
    }
  }
}

/**
 * Arma el catálogo con las respuestas de la Web API, puro. Cada fuente suma peso: el ranking de top artists y top
 * tracks (corto plazo más que mediano), seguir al artista, aparecer en lo escuchado hace poco, en un tema o un álbum
 * guardado, y las playlists propias. Al final se normaliza a 0..1 por tipo y cada tipo respeta su límite
 * ([LIMITS]): los temas nunca desplazan a los artistas.
 */
internal class MusicCatalogBuilder {
  private class Acc(val name: String, val id: String, val uri: String, val kind: MusicCatalogEntry.Kind) {
    var weight = 0.0
    var artists: List<String> = emptyList()
    var album: String? = null
    val sources = mutableSetOf<MusicCatalogEntry.Source>()
    var plays = 0
    var lastAt = 0L
  }
  private val byKey = linkedMapOf<String, Acc>()

  private fun add(kind: MusicCatalogEntry.Kind, id: String, name: String, uri: String, weight: Double,
    source: MusicCatalogEntry.Source, artists: List<String> = emptyList(), album: String? = null, at: Long = 0, play: Boolean = false) {
    if (id.isBlank() || name.isBlank() || !uri.startsWith("spotify:")) return
    val acc = byKey.getOrPut("${kind.name}:$id") { Acc(name, id, uri, kind) }
    acc.weight += weight
    acc.sources += source
    if (acc.artists.isEmpty() && artists.isNotEmpty()) acc.artists = artists
    if (acc.album == null) acc.album = album
    if (play) acc.plays++
    if (at > acc.lastAt) acc.lastAt = at
  }

  private fun artist(o: JSONObject?, weight: Double, source: MusicCatalogEntry.Source) {
    o ?: return
    val id = o.optString("id")
    add(MusicCatalogEntry.Kind.ARTIST, id, o.optString("name"), o.optString("uri").ifBlank { "spotify:artist:$id" }, weight, source)
  }

  private fun names(o: JSONObject) = o.optJSONArray("artists").objects().map { it.optString("name") }.filter { it.isNotBlank() }

  private fun track(o: JSONObject?, weight: Double, source: MusicCatalogEntry.Source, at: Long = 0, play: Boolean = false) {
    o ?: return
    val id = o.optString("id").ifBlank { o.optString("uri").substringAfterLast(':') }
    add(MusicCatalogEntry.Kind.TRACK, id, o.optString("name"), o.optString("uri"), weight, source, names(o),
      o.optJSONObject("album")?.optString("name")?.takeIf { it.isNotBlank() }, at, play)
  }

  private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

  /** `me/top/artists`: el primero pesa [base], el último la mitad. */
  fun topArtists(answer: JSONObject, base: Double) = apply {
    val items = answer.optJSONArray("items").objects()
    items.forEachIndexed { rank, a -> artist(a, base * (1 - 0.5 * rank / maxOf(1, items.size)), MusicCatalogEntry.Source.TOP) }
  }

  /** `me/top/tracks` (1.57.0, el mismo permiso `user-top-read`): los temas, y medio punto para sus artistas. */
  fun topTracks(answer: JSONObject, base: Double) = apply {
    val items = answer.optJSONArray("items").objects()
    items.forEachIndexed { rank, t -> track(t, base * (1 - 0.5 * rank / maxOf(1, items.size)), MusicCatalogEntry.Source.TOP) }
    capped(items, MusicCatalogEntry.Source.TOP)
  }

  /** `me/following?type=artist`. */
  fun followed(answer: JSONObject) = apply {
    answer.optJSONObject("artists")?.optJSONArray("items").objects().forEach { artist(it, 1.5, MusicCatalogEntry.Source.FOLLOWED) }
  }

  /** `me/player/recently-played`: cada tema, medio punto por reproducción y su hora; sus artistas, hasta 2 puntos. */
  fun recent(answer: JSONObject) = apply {
    val items = answer.optJSONArray("items").objects()
    items.forEach { track(it.optJSONObject("track"), 0.5, MusicCatalogEntry.Source.RECENT, time(it.optString("played_at")), play = true) }
    capped(items.map { it.optJSONObject("track") }, MusicCatalogEntry.Source.RECENT)
  }

  /** `me/tracks` (1.57.0, el mismo permiso `user-library-read`): los temas guardados; sus artistas, hasta 2 puntos. */
  fun savedTracks(answer: JSONObject) = apply {
    val items = answer.optJSONArray("items").objects()
    items.forEach { track(it.optJSONObject("track"), 1.0, MusicCatalogEntry.Source.SAVED, time(it.optString("added_at"))) }
    capped(items.map { it.optJSONObject("track") }, MusicCatalogEntry.Source.SAVED)
  }

  /** `me/albums`: cada álbum guardado (1.57.0) y medio punto para sus artistas, hasta 2 por artista. */
  fun savedAlbums(answer: JSONObject) = apply {
    val items = answer.optJSONArray("items").objects()
    items.forEach { item ->
      val a = item.optJSONObject("album") ?: return@forEach
      val id = a.optString("id").ifBlank { a.optString("uri").substringAfterLast(':') }
      add(MusicCatalogEntry.Kind.ALBUM, id, a.optString("name"), a.optString("uri"), 1.0, MusicCatalogEntry.Source.SAVED_ALBUMS,
        names(a), at = time(item.optString("added_at")))
    }
    capped(items.map { it.optJSONObject("album") }, MusicCatalogEntry.Source.SAVED_ALBUMS)
  }

  private fun capped(items: List<JSONObject?>, source: MusicCatalogEntry.Source) {
    val counts = HashMap<String, Int>()
    items.filterNotNull().forEach { item ->
      item.optJSONArray("artists").objects().forEach { a ->
        val id = a.optString("id")
        val n = counts.merge(id, 1, Int::plus) ?: 1
        if (n <= 4) artist(a, 0.5, source)
      }
    }
  }

  /** `me/playlists`: el nombre de cada playlist propia. */
  fun playlists(answer: JSONObject) = apply {
    answer.optJSONArray("items").objects().forEach {
      add(MusicCatalogEntry.Kind.PLAYLIST, it.optString("id"), it.optString("name"), it.optString("uri"), 1.0, MusicCatalogEntry.Source.PLAYLIST)
    }
  }

  /**
   * Lo que este refresco no pudo traer se conserva del catálogo anterior: las entradas de una fuente que falló
   * ([failed]) y, siempre, lo confirmado desde Insto. Así un 403 en una fuente o un 429 a mitad de camino no borran nada.
   * Lo que esa misma fuente alcanzó a traer antes de fallar ya tiene su peso: no se suma otra vez.
   */
  fun carry(previous: MusicCatalog, failed: Set<MusicCatalogEntry.Source>) = apply {
    val keep = failed + MusicCatalogEntry.Source.CONFIRMED
    previous.entries.filter { e -> e.sources.any { it in keep } || (e.sources.isEmpty() && failed.isNotEmpty()) }.forEach { e ->
      val acc = byKey.getOrPut("${e.kind.name}:${e.id}") { Acc(e.name, e.id, e.uri, e.kind) }
      if (MusicCatalogEntry.Source.CONFIRMED in e.sources || e.sources.none { it in failed && it in acc.sources }) acc.weight += e.weight
      acc.sources += e.sources.filter { it in keep }
      if (acc.artists.isEmpty()) acc.artists = e.artists
      if (acc.album == null) acc.album = e.album
      acc.plays += e.plays
      acc.lastAt = maxOf(acc.lastAt, e.lastAt)
    }
  }

  fun build(now: Long): MusicCatalog {
    val entries = MusicCatalogEntry.Kind.entries.flatMap { kind ->
      val of = byKey.values.filter { it.kind == kind }
      val max = of.maxOfOrNull { it.weight }?.takeIf { it > 0 } ?: 1.0
      of.map {
        MusicCatalogEntry(it.name, it.id, it.uri, it.kind, (it.weight / max).coerceIn(0.0, 1.0), it.artists, it.album,
          it.sources.toSet(), it.plays, it.lastAt)
      }
    }
    return MusicCatalog(limited(entries), now, now)
  }

  companion object {
    /** Cuántas entradas de cada tipo, como mucho: unas 650 en total, decenas de KB. */
    val LIMITS = mapOf(MusicCatalogEntry.Kind.ARTIST to 250, MusicCatalogEntry.Kind.TRACK to 200,
      MusicCatalogEntry.Kind.ALBUM to 100, MusicCatalogEntry.Kind.PLAYLIST to 100)
    val MAX_ENTRIES = LIMITS.values.sum()

    /** Las de más peso de cada tipo, dentro de [LIMITS]; ordenadas por tipo y peso. */
    fun limited(entries: List<MusicCatalogEntry>): List<MusicCatalogEntry> = MusicCatalogEntry.Kind.entries.flatMap { kind ->
      entries.filter { it.kind == kind }.sortedByDescending { it.weight }.take(LIMITS.getValue(kind))
    }

    /** Una fecha ISO 8601 de Spotify («2026-12-01T10:00:00.000Z») en milisegundos; 0 si no se entiende. */
    fun time(value: String?): Long {
      if (value.isNullOrBlank()) return 0
      for (pattern in listOf("yyyy-MM-dd'T'HH:mm:ss.SSS'Z'", "yyyy-MM-dd'T'HH:mm:ss'Z'")) {
        val format = SimpleDateFormat(pattern, Locale.ROOT).apply { timeZone = TimeZone.getTimeZone("UTC"); isLenient = false }
        runCatching { return format.parse(value)?.time ?: 0 }
      }
      return 0
    }
  }
}

/** El archivo del catálogo: escritura atómica ([DurableFiles]), lectura tolerante a daños. */
internal class MusicCatalogStore(private val file: File) {
  constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, FILE))

  fun read(): MusicCatalog = DurableFiles.readSetting(file, MusicCatalog.EMPTY, MusicCatalog::parse)

  fun write(catalog: MusicCatalog) = DurableFiles.writeSetting(file, catalog.json().toString())

  /** Anota un intento fallido sin tocar lo que ya había. */
  fun tried(now: Long) = update { it.copy(triedAt = now) }

  /** 1.57.0: lo que Insto reprodujo por nombre y se confirmó ([MusicCatalog.confirm]). */
  fun confirm(link: SpotifyLink, now: Long) = update { it.confirm(link, now) }

  private fun update(change: (MusicCatalog) -> MusicCatalog) = synchronized(DurableFiles.lockFor(file)) {
    val current = DurableFiles.readForUpdate(file, MusicCatalog.EMPTY, MusicCatalog::parse)
    val next = change(current)
    if (next != current) DurableFiles.writeAtomically(file, next.json().toString())
  }

  fun clear() = DurableFiles.writeSetting(file, null)

  companion object {
    const val FILE = "music-catalog.json"
  }
}
