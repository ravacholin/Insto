package com.example.context

import android.content.Context
import com.example.phone.DurableFiles
import com.example.phone.LocalCounters
import com.example.phone.SavedPlacesRepository
import java.io.File

/**
 * Ajustes › Context (1.47.0), in the preferences `context`: [enabled] (on by default: it only reads what the person
 * shares with «Entender con Insto»), [ai] (off by default: Gemini reads an image or a text the phone could not) and
 * [remember] (off by default: keep for 7 days what was shown). Each one independent of Ambient.
 */
class ContextSettings(context: Context) {
  private val prefs = context.applicationContext.getSharedPreferences("context", Context.MODE_PRIVATE)
  fun enabled(): Boolean = prefs.getBoolean("enabled", true)
  fun ai(): Boolean = prefs.getBoolean("ai", false)
  fun remember(): Boolean = prefs.getBoolean("remember", false)
  fun setEnabled(on: Boolean) = prefs.edit().putBoolean("enabled", on).apply()
  fun setAi(on: Boolean) = prefs.edit().putBoolean("ai", on).apply()
  fun setRemember(on: Boolean) = prefs.edit().putBoolean("remember", on).apply()
}

/**
 * Context's memory on disk ([MEMORY_FILE] in `noBackupFilesDir`: never in a backup, a log or a diagnosis). Entities
 * only ([ContextMemoryPolicy]); read once per process, off the main thread, and pruned on each read and write. Turning
 * «Recordar» off stops adding to it and never deletes what the person kept on purpose; «Borrar todo» does.
 */
object ContextMemoryStore {
  const val MEMORY_FILE = "context-memory.json"
  private val lock = Any()
  @Volatile private var cached: List<ContextEntity>? = null
  internal var clock: () -> Long = System::currentTimeMillis

  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, MEMORY_FILE)

  fun all(context: Context): List<ContextEntity> = synchronized(lock) {
    val now = clock()
    val loaded = cached ?: runCatching { DurableFiles.readOrSetAside(file(context), emptyList()) { ContextMemoryPolicy.decode(it, now) } }
      .getOrDefault(emptyList())
    val live = ContextMemoryPolicy.prune(loaded, now)
    if (cached != null && live.size != loaded.size) {
      LocalCounters.add(LocalCounters.Key.CONTEXT_FORGOTTEN, (loaded.size - live.size).toLong())
      write(context, live)
    }
    cached = live
    live
  }

  /** In memory already: no disk read on the request's path. Empty until [all] ran once. */
  fun cachedOrEmpty(): List<ContextEntity> = cached?.let { ContextMemoryPolicy.prune(it, clock()) }.orEmpty()

  fun keep(context: Context, entity: ContextEntity, tier: Tier): ContextEntity? = synchronized(lock) {
    val now = clock()
    val linked = link(context, entity)
    val next = ContextMemoryPolicy.add(all(context), linked, tier, now)
    write(context, next)
    cached = next
    LocalCounters.add(LocalCounters.Key.CONTEXT_KEPT)
    next.firstOrNull { it.identity == linked.identity }
  }

  fun replace(context: Context, entity: ContextEntity) = synchronized(lock) {
    val next = all(context).map { if (it.id == entity.id) entity.copy(tier = it.tier, expiresAt = it.expiresAt) else it }
    write(context, next); cached = next
  }

  fun forget(context: Context, id: String) = synchronized(lock) {
    val next = all(context).filter { it.id != id }
    write(context, next); cached = next
    LocalCounters.add(LocalCounters.Key.CONTEXT_FORGOTTEN)
  }

  fun clear(context: Context) = synchronized(lock) {
    val count = all(context).size
    cached = emptyList()
    runCatching { DurableFiles.delete(file(context)) }
    if (count > 0) LocalCounters.add(LocalCounters.Key.CONTEXT_FORGOTTEN, count.toLong())
  }

  private fun write(context: Context, list: List<ContextEntity>) {
    runCatching { if (list.isEmpty()) DurableFiles.delete(file(context)) else DurableFiles.writeAtomically(file(context), ContextMemoryPolicy.encode(list)) }
  }

  /** An address that is a saved place is kept as a reference to it, not as a copy. */
  private fun link(context: Context, entity: ContextEntity): ContextEntity {
    if (entity.type != EntityType.ADDRESS) return entity
    val places = runCatching { SavedPlacesRepository(context) }.getOrNull() ?: return entity
    val folded = LocalEntityExtractor.fold(entity.value)
    val alias = places.aliases().firstOrNull { alias -> places.address(alias)?.let { LocalEntityExtractor.fold(it).contains(folded) } == true }
    return if (alias != null) entity.copy(value = alias, sourceRef = "place:$alias") else entity
  }

  internal fun forgetForTest() = synchronized(lock) { cached = null }
}
