package com.example.phone

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * El catálogo musical personal (1.53.0): artistas y playlists de la cuenta de Spotify, con un peso por frecuencia y
 * ranking. Sirve para corregir nombres mal transcriptos ([MusicNameResolver]) y para el prompt de Whisper. Se guarda
 * solo en este teléfono (`noBackupFilesDir`), se vuelve a pedir como mucho una vez cada 24 h y nunca en el camino de
 * un pedido.
 */
internal data class MusicCatalogEntry(
  val name: String,
  val id: String,
  val uri: String,
  val kind: Kind,
  /** 0..1: el de más peso del catálogo vale 1. */
  val weight: Double,
) {
  enum class Kind { ARTIST, PLAYLIST }
}

internal data class MusicCatalog(
  val entries: List<MusicCatalogEntry> = emptyList(),
  val refreshedAt: Long = 0,
  /** El último intento, exitoso o no: un fallo espera [MusicCatalogRefresh.RETRY_MILLIS] antes de reintentar. */
  val triedAt: Long = 0,
) {
  val artists: List<MusicCatalogEntry> get() = entries.filter { it.kind == MusicCatalogEntry.Kind.ARTIST }
  val playlists: List<MusicCatalogEntry> get() = entries.filter { it.kind == MusicCatalogEntry.Kind.PLAYLIST }

  /** Los [n] artistas de más peso, para el prompt de Whisper. */
  fun topArtists(n: Int): List<String> = artists.sortedByDescending { it.weight }.take(n).map { it.name }

  fun weightOfArtist(id: String?, name: String?): Double = artists.firstOrNull {
    (id != null && it.id == id) || (name != null && MusicSimilarity.exact(it.name, name))
  }?.weight ?: 0.0

  fun json(): JSONObject = JSONObject().put("version", 1).put("refreshed_at", refreshedAt).put("tried_at", triedAt)
    .put("entries", JSONArray(entries.map {
      JSONObject().put("name", it.name).put("id", it.id).put("uri", it.uri).put("kind", it.kind.name).put("weight", it.weight)
    }))

  companion object {
    val EMPTY = MusicCatalog()

    fun parse(text: String): MusicCatalog {
      val json = JSONObject(text)
      val rows = json.getJSONArray("entries")
      val entries = (0 until rows.length()).map { i ->
        val o = rows.getJSONObject(i)
        MusicCatalogEntry(o.getString("name"), o.getString("id"), o.getString("uri"),
          MusicCatalogEntry.Kind.valueOf(o.getString("kind")), o.getDouble("weight"))
      }
      return MusicCatalog(entries, json.optLong("refreshed_at"), json.optLong("tried_at"))
    }
  }
}

/**
 * Arma el catálogo con las respuestas de la Web API, puro. Cada fuente suma peso: el ranking de top artists (corto
 * plazo más que mediano), seguir al artista, aparecer en lo escuchado hace poco o en un álbum guardado, y las playlists
 * propias. Al final se normaliza a 0..1.
 */
internal class MusicCatalogBuilder {
  private class Acc(val name: String, val id: String, val uri: String, val kind: MusicCatalogEntry.Kind, var weight: Double)
  private val byKey = linkedMapOf<String, Acc>()

  private fun add(kind: MusicCatalogEntry.Kind, id: String, name: String, uri: String, weight: Double) {
    if (id.isBlank() || name.isBlank() || !uri.startsWith("spotify:")) return
    val acc = byKey.getOrPut("${kind.name}:$id") { Acc(name, id, uri, kind, 0.0) }
    acc.weight += weight
  }

  private fun artist(o: JSONObject?, weight: Double) {
    o ?: return
    val id = o.optString("id")
    add(MusicCatalogEntry.Kind.ARTIST, id, o.optString("name"), o.optString("uri").ifBlank { "spotify:artist:$id" }, weight)
  }

  private fun JSONArray?.objects(): List<JSONObject> = if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }

  /** `me/top/artists`: el primero pesa [base], el último la mitad. */
  fun topArtists(answer: JSONObject, base: Double) = apply {
    val items = answer.optJSONArray("items").objects()
    items.forEachIndexed { rank, a -> artist(a, base * (1 - 0.5 * rank / maxOf(1, items.size))) }
  }

  /** `me/following?type=artist`. */
  fun followed(answer: JSONObject) = apply {
    answer.optJSONObject("artists")?.optJSONArray("items").objects().forEach { artist(it, 1.5) }
  }

  /** `me/player/recently-played`: medio punto por reproducción, hasta 2 por artista. */
  fun recent(answer: JSONObject) = apply { capped(answer.optJSONArray("items").objects().map { it.optJSONObject("track") }) }

  /** `me/albums`: medio punto por álbum guardado, hasta 2 por artista. */
  fun savedAlbums(answer: JSONObject) = apply { capped(answer.optJSONArray("items").objects().map { it.optJSONObject("album") }) }

  private fun capped(items: List<JSONObject?>) {
    val counts = HashMap<String, Int>()
    items.filterNotNull().forEach { item ->
      item.optJSONArray("artists").objects().forEach { a ->
        val id = a.optString("id")
        val n = counts.merge(id, 1, Int::plus) ?: 1
        if (n <= 4) artist(a, 0.5)
      }
    }
  }

  /** `me/playlists`: el nombre de cada playlist propia. */
  fun playlists(answer: JSONObject) = apply {
    answer.optJSONArray("items").objects().forEach {
      add(MusicCatalogEntry.Kind.PLAYLIST, it.optString("id"), it.optString("name"), it.optString("uri"), 1.0)
    }
  }

  fun build(now: Long): MusicCatalog {
    val max = byKey.values.maxOfOrNull { it.weight }?.takeIf { it > 0 } ?: 1.0
    val entries = byKey.values.sortedByDescending { it.weight }.take(MAX_ENTRIES)
      .map { MusicCatalogEntry(it.name, it.id, it.uri, it.kind, (it.weight / max).coerceIn(0.0, 1.0)) }
    return MusicCatalog(entries, now, now)
  }

  companion object {
    const val MAX_ENTRIES = 400
  }
}

/** El archivo del catálogo: escritura atómica ([DurableFiles]), lectura tolerante a daños. */
internal class MusicCatalogStore(private val file: File) {
  constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, FILE))

  fun read(): MusicCatalog = DurableFiles.readSetting(file, MusicCatalog.EMPTY, MusicCatalog::parse)

  fun write(catalog: MusicCatalog) = DurableFiles.writeSetting(file, catalog.json().toString())

  /** Anota un intento fallido sin tocar lo que ya había. */
  fun tried(now: Long) = synchronized(DurableFiles.lockFor(file)) {
    val current = DurableFiles.readOrSetAside(file, MusicCatalog.EMPTY, MusicCatalog::parse)
    DurableFiles.writeAtomically(file, current.copy(triedAt = now).json().toString())
  }

  fun clear() = DurableFiles.writeSetting(file, null)

  companion object {
    const val FILE = "music-catalog.json"
  }
}
