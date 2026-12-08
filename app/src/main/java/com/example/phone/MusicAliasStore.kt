package com.example.phone

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Un alias aprendido (1.53.0): «lo oído → nombre canónico + uri». [uri] vacío cuando se enseñó solo el nombre (desde
 * «Lo que no entendí»): entonces se busca el nombre canónico en Spotify.
 */
internal data class MusicAlias(
  val heard: String,
  val canonical: String,
  val uri: String = "",
  val artist: String? = null,
  val at: Long = 0,
) {
  val key: String get() = MusicAliases.keyOf(heard)
}

/** La parte pura de los alias: alta, baja y búsqueda. Se consultan antes que todo lo demás. */
internal object MusicAliases {
  const val MAX = 200

  fun keyOf(heard: String): String = MusicPhonetics.fold(heard)

  /**
   * Agrega o reemplaza el alias de [heard]. Nunca uno que no corrige nada (lo oído ya es el nombre) ni uno vacío. El
   * más reciente primero; a lo sumo [MAX].
   */
  fun put(list: List<MusicAlias>, alias: MusicAlias): List<MusicAlias> {
    if (alias.key.isEmpty() || alias.canonical.isBlank() || MusicSimilarity.exact(alias.heard, alias.canonical)) return list
    return (listOf(alias) + list.filterNot { it.key == alias.key }).take(MAX)
  }

  fun remove(list: List<MusicAlias>, heard: String): List<MusicAlias> = list.filterNot { it.key == keyOf(heard) }

  /**
   * El alias de [heard]: el mismo texto plegado, o uno que suena igual (similitud ≥ [MusicThresholds.SILENT]) cuando no
   * hay uno exacto. Null si ninguno.
   */
  fun find(list: List<MusicAlias>, heard: String): MusicAlias? {
    val key = keyOf(heard)
    if (key.isEmpty()) return null
    list.firstOrNull { it.key == key }?.let { return it }
    return list.map { it to MusicSimilarity.score(heard, it.heard) }
      .filter { it.second >= MusicThresholds.SILENT }.maxByOrNull { it.second }?.first
  }

  fun json(list: List<MusicAlias>): String = JSONObject().put("version", 1).put("aliases", JSONArray(list.map {
    JSONObject().put("heard", it.heard).put("canonical", it.canonical).put("uri", it.uri).put("artist", it.artist).put("at", it.at)
  })).toString()

  fun parse(text: String): List<MusicAlias> {
    val rows = JSONObject(text).getJSONArray("aliases")
    return (0 until rows.length()).map { i ->
      val o = rows.getJSONObject(i)
      MusicAlias(o.getString("heard"), o.getString("canonical"), o.optString("uri"),
        o.optString("artist").takeIf { !o.isNull("artist") && it.isNotBlank() }, o.optLong("at"))
    }
  }
}

/** El archivo de alias, local y atómico ([DurableFiles]); [changes] avisa a Ajustes › Spotify. */
internal class MusicAliasStore(private val file: File) {
  constructor(context: Context) : this(File(context.applicationContext.noBackupFilesDir, FILE))

  fun read(): List<MusicAlias> = DurableFiles.readSetting(file, emptyList(), MusicAliases::parse)

  fun update(change: (List<MusicAlias>) -> List<MusicAlias>): List<MusicAlias> = synchronized(DurableFiles.lockFor(file)) {
    val current = DurableFiles.readOrSetAside(file, emptyList(), MusicAliases::parse)
    val next = change(current)
    if (next != current) {
      if (next.isEmpty()) DurableFiles.delete(file) else DurableFiles.writeAtomically(file, MusicAliases.json(next))
      changes.value++
    }
    next
  }

  fun learn(alias: MusicAlias) = update { MusicAliases.put(it, alias) }
  fun remove(heard: String) = update { MusicAliases.remove(it, heard) }

  companion object {
    const val FILE = "music-aliases.json"
    val changes = MutableStateFlow(0L)
  }
}
