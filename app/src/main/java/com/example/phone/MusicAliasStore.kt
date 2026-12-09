package com.example.phone

import android.content.Context
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Un alias aprendido (1.54.0): «lo oído → nombre canónico + uri». [uri] vacío cuando se enseñó solo el nombre (desde
 * «Lo que no entendí»): entonces se busca el nombre canónico en Spotify.
 *
 * 1.57.0: el alias sabe qué es ([kind]: artista, tema, álbum o playlist; de la uri si no se dijo), cómo se supo
 * ([status]) y cuántas veces se confirmó o se rechazó. La identidad ya no es solo lo oído: es lo oído, el tipo y la
 * entidad ([identity]), así «radio jed» puede ser el artista y también un tema sin que uno pise al otro.
 */
internal data class MusicAlias(
  val heard: String,
  val canonical: String,
  val uri: String = "",
  val artist: String? = null,
  val at: Long = 0,
  val kind: MusicKind? = null,
  val status: Status = Status.CONFIRMED,
  val confirmations: Int = 1,
  val rejections: Int = 0,
) {
  /**
   * [CONFIRMED]: la persona lo eligió, lo corrigió o lo enseñó; es lo único que se usa directo. [INFERRED]: Insto lo
   * resolvió solo (la recuperación, la segunda escucha) y nadie lo rechazó; sirve de pista, nunca de atajo, y no se
   * vuelve confirmado por repetirse. [REJECTED]: «No era esto» para esa entidad con ese nombre; no se vuelve a ofrecer.
   * La preferencia de escucha no es un alias: es el peso del catálogo ([MusicCatalog]).
   */
  enum class Status { CONFIRMED, INFERRED, REJECTED }

  val key: String get() = MusicAliases.keyOf(heard)

  /** El tipo de la entidad: el dicho o el de la uri; null en un alias de solo nombre (vale para cualquier pedido). */
  val entityKind: MusicKind? get() = kind ?: MusicCatalogEntry.kindOf(uri)?.let { k ->
    when (k) {
      MusicCatalogEntry.Kind.ARTIST -> MusicKind.ARTIST
      MusicCatalogEntry.Kind.TRACK -> MusicKind.TRACK
      MusicCatalogEntry.Kind.ALBUM -> MusicKind.ALBUM
      MusicCatalogEntry.Kind.PLAYLIST -> MusicKind.PLAYLIST
    }
  }

  val identity: String get() = key + "|" + (entityKind?.name ?: "") + "|" + uri.ifBlank { MusicPhonetics.fold(canonical) }

  /** Se usa para resolver: confirmado y no más rechazado que confirmado. */
  val usable: Boolean get() = status == Status.CONFIRMED && confirmations > rejections
}

/** La parte pura de los alias: alta, baja y búsqueda. Se consultan antes que todo lo demás. */
internal object MusicAliases {
  const val MAX = 200

  fun keyOf(heard: String): String = MusicPhonetics.fold(heard)

  /** Un pedido de [request] puede usar un alias de [alias]: el mismo tipo, uno sin tipo, o cualquiera si el pedido no lo dice. */
  fun fits(request: MusicKind, alias: MusicKind?): Boolean = alias == null || request == MusicKind.AUTO || alias == request

  private fun trimmed(list: List<MusicAlias>): List<MusicAlias> =
    if (list.size <= MAX) list else list.sortedByDescending { it.at }.take(MAX).let { keep -> list.filter { it in keep } }

  /**
   * Un alias confirmado por la persona: agrega o refuerza el de la misma entidad, y reemplaza a los confirmados o
   * inferidos de lo mismo oído y el mismo tipo que nombraban otra cosa (la corrección más nueva manda). Los de otro tipo
   * y los rechazos quedan. Nunca uno que no corrige nada (lo oído ya es el nombre) ni uno vacío. El más reciente primero;
   * a lo sumo [MAX].
   */
  fun put(list: List<MusicAlias>, alias: MusicAlias): List<MusicAlias> {
    if (alias.key.isEmpty() || alias.canonical.isBlank() || MusicSimilarity.exact(alias.heard, alias.canonical)) return list
    val same = list.firstOrNull { it.identity == alias.identity }
    val merged = alias.copy(status = MusicAlias.Status.CONFIRMED,
      confirmations = (same?.takeIf { it.status != MusicAlias.Status.INFERRED }?.confirmations ?: 0) + 1,
      rejections = same?.rejections ?: 0)
    val rest = list.filterNot { other ->
      other.identity == alias.identity || (other.key == alias.key && other.entityKind == alias.entityKind &&
        other.status != MusicAlias.Status.REJECTED)
    }
    return trimmed(listOf(merged) + rest)
  }

  /**
   * Lo que Insto resolvió solo, sin rechazo: se anota como pista ([MusicAlias.Status.INFERRED]) si no hay ya un alias
   * para eso. Nunca pisa a un confirmado ni a un rechazo, y repetirse no lo confirma.
   */
  fun infer(list: List<MusicAlias>, alias: MusicAlias): List<MusicAlias> {
    if (alias.key.isEmpty() || alias.canonical.isBlank() || MusicSimilarity.exact(alias.heard, alias.canonical)) return list
    val same = list.firstOrNull { it.identity == alias.identity }
    if (same != null) {
      if (same.status != MusicAlias.Status.INFERRED) return list
      return listOf(same.copy(confirmations = same.confirmations + 1, at = alias.at)) + list.filterNot { it === same }
    }
    if (list.any { it.key == alias.key && it.entityKind == alias.entityKind && it.status == MusicAlias.Status.CONFIRMED }) return list
    return trimmed(listOf(alias.copy(status = MusicAlias.Status.INFERRED, confirmations = 1, rejections = 0)) + list)
  }

  /**
   * «No era esto»: lo que sonó para [heard] ([uri]) no era. Marca solo ese alias como rechazado (o anota el rechazo si
   * no había alias); los demás alias de lo mismo oído quedan como estaban.
   */
  fun reject(list: List<MusicAlias>, heard: String, uri: String, title: String?, artist: String?, at: Long): List<MusicAlias> {
    if (keyOf(heard).isEmpty() || uri.isBlank()) return list
    val hits = list.filter { it.key == keyOf(heard) && it.uri == uri }
    if (hits.isNotEmpty()) return list.map { a ->
      if (a in hits) a.copy(status = MusicAlias.Status.REJECTED, rejections = a.rejections + 1, at = at) else a
    }
    return trimmed(listOf(MusicAlias(heard.trim(), title?.takeIf { it.isNotBlank() } ?: uri, uri, artist, at,
      status = MusicAlias.Status.REJECTED, confirmations = 0, rejections = 1)) + list)
  }

  /** Borra todos los alias de lo oído (Ajustes, a pedido de la persona). */
  fun remove(list: List<MusicAlias>, heard: String): List<MusicAlias> = list.filterNot { it.key == keyOf(heard) }

  /** Borra un alias solo, por su identidad. */
  fun removeOne(list: List<MusicAlias>, identity: String): List<MusicAlias> = list.filterNot { it.identity == identity }

  /** Las uris que la persona rechazó para lo que suena como [heard]. */
  fun rejectedUris(list: List<MusicAlias>, heard: String): Set<String> {
    val key = keyOf(heard)
    if (key.isEmpty()) return emptySet()
    return list.filter { it.status == MusicAlias.Status.REJECTED && it.uri.isNotBlank() &&
      (it.key == key || MusicSimilarity.score(heard, it.heard) >= MusicThresholds.SILENT) }.map { it.uri }.toSet()
  }

  /**
   * El alias confirmado de [heard] para un pedido de [kind]: el mismo texto plegado, o uno que suena igual (similitud ≥
   * [MusicThresholds.SILENT]) cuando no hay uno exacto; entre varios, el más confirmado y después el más nuevo. Nunca
   * uno inferido o rechazado, ni uno de otro tipo de entidad. Null si ninguno.
   */
  fun find(list: List<MusicAlias>, heard: String, kind: MusicKind = MusicKind.AUTO): MusicAlias? {
    val key = keyOf(heard)
    if (key.isEmpty()) return null
    val usable = list.filter { it.usable && fits(kind, it.entityKind) }
    val order = compareByDescending<MusicAlias> { it.confirmations - it.rejections }.thenByDescending { it.at }
    usable.filter { it.key == key }.sortedWith(order).firstOrNull()?.let { return it }
    return usable.map { it to MusicSimilarity.score(heard, it.heard) }
      .filter { it.second >= MusicThresholds.SILENT }
      .sortedWith(compareByDescending<Pair<MusicAlias, Double>> { it.second }.thenByDescending { it.first.confirmations })
      .firstOrNull()?.first
  }

  /**
   * Los nombres canónicos confirmados, para el prompt de Whisper: el más confirmado y el más nuevo primero. Nunca lo
   * oído (la forma mal transcripta no es una referencia de cómo se escribe), ni lo inferido ni lo rechazado.
   */
  fun canonicals(list: List<MusicAlias>, n: Int): List<String> = list.filter { it.usable }
    .sortedWith(compareByDescending<MusicAlias> { it.confirmations }.thenByDescending { it.at })
    .map { it.canonical.trim() }.filter { it.isNotEmpty() }.distinctBy { MusicPhonetics.fold(it) }.take(n)

  fun json(list: List<MusicAlias>): String = JSONObject().put("version", 2).put("aliases", JSONArray(list.map {
    JSONObject().put("heard", it.heard).put("canonical", it.canonical).put("uri", it.uri).put("artist", it.artist).put("at", it.at)
      .put("kind", it.kind?.name).put("status", it.status.name.lowercase()).put("confirmations", it.confirmations)
      .put("rejections", it.rejections)
  })).toString()

  /** Lee las versiones 1 (todo confirmado: se elegía, se corregía o se enseñaba) y 2. */
  fun parse(text: String): List<MusicAlias> {
    val rows = JSONObject(text).getJSONArray("aliases")
    return (0 until rows.length()).mapNotNull { i ->
      val o = rows.optJSONObject(i) ?: return@mapNotNull null
      runCatching {
        MusicAlias(o.getString("heard"), o.getString("canonical"), o.optString("uri"),
          o.optString("artist").takeIf { !o.isNull("artist") && it.isNotBlank() }, o.optLong("at"),
          o.optString("kind").takeIf { !o.isNull("kind") }?.let { k -> MusicKind.entries.firstOrNull { it.name == k } },
          MusicAlias.Status.entries.firstOrNull { it.name.equals(o.optString("status"), true) } ?: MusicAlias.Status.CONFIRMED,
          if (o.has("confirmations")) o.optInt("confirmations") else 1, o.optInt("rejections"))
      }.getOrNull()
    }
  }
}

/** El archivo de alias, local y atómico ([DurableFiles]); [changes] avisa a Ajustes › Spotify y al prompt de Whisper. */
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
  fun infer(alias: MusicAlias) = update { MusicAliases.infer(it, alias) }
  fun reject(heard: String, link: SpotifyLink, at: Long) = update { MusicAliases.reject(it, heard, link.uri, link.title, link.artist, at) }
  fun remove(heard: String) = update { MusicAliases.remove(it, heard) }
  fun removeOne(identity: String) = update { MusicAliases.removeOne(it, identity) }

  companion object {
    const val FILE = "music-aliases.json"
    val changes = MutableStateFlow(0L)
  }
}
