package com.example.phone

import android.util.Log
import androidx.core.util.AtomicFile
import java.io.File

/**
 * Helpers for the small JSON stores that rewrite a whole file on every change.
 *
 * - [lockFor]: one lock per file path, shared by every instance. Stores are often built fresh at each call site, so
 *   an instance lock (`@Synchronized`) would not keep two threads from overwriting each other's read-modify-write.
 * - [writeAtomically] (1.43.0): a power cut in the middle of a write leaves the previous content, never half a file.
 *   The content it replaces stays next to it as `<name>.anterior` ([previousOf]).
 * - [setAside]: a file that no longer decodes is renamed next to itself instead of being treated as empty, so the
 *   next write does not silently erase whatever was queued in it.
 * - [readOrSetAside]: a damaged or lost file is recovered from `<name>.anterior` before falling back to empty; both
 *   cases reach the Centro de salud («Datos guardados», [DataIntegrity]).
 */
object DurableFiles {
  private const val TAG = "InstoDurableFiles"
  private const val KEEP_ASIDE = 2

  /**
   * Not `.bak`: AtomicFile (Android's and androidx's) keeps `<name>.bak` as its own legacy backup and moves it over the
   * file on its next write or read, which would bring back an old version.
   */
  const val PREVIOUS_SUFFIX = ".anterior"
  private val locks = HashMap<String, Any>()

  /** Tests only: runs after the bytes are written and before the commit; throwing simulates a cut write. */
  @Volatile internal var beforeCommit: ((File) -> Unit)? = null

  fun lockFor(file: File): Any = synchronized(locks) { locks.getOrPut(file.absolutePath) { Any() } }

  fun previousOf(file: File): File = File(file.path + PREVIOUS_SUFFIX)

  /**
   * Replaces [file]'s content with [text] through an [AtomicFile] (`.new`, fsync, rename; `failWrite` on any error),
   * after keeping the current content as `<name>.anterior`. Throws when the new content could not be committed: the
   * previous one is then intact. Callers hold [lockFor] when they read, change and write.
   */
  fun writeAtomically(file: File, text: String) {
    file.absoluteFile.parentFile?.mkdirs()
    if (file.isFile && file.length() > 0) {
      // The copy is a convenience: a failure to keep it never blocks the save itself.
      runCatching { commit(previousOf(file), file.readBytes()) }
    }
    commit(file, text.toByteArray(Charsets.UTF_8))
  }

  /** Deletes [file] and its previous copy: a deletion that means «off» or «empty» must not be recovered. */
  fun delete(file: File): Boolean {
    previousOf(file).delete()
    if (!file.exists()) return true
    AtomicFile(file).delete()
    return !file.exists()
  }

  /**
   * One small setting file ([value] is the whole content): written atomically, or deleted with its previous copy
   * when [value] is null. Under [lockFor].
   */
  fun writeSetting(file: File, value: String?) = synchronized(lockFor(file)) {
    if (value == null) delete(file) else writeAtomically(file, value)
  }

  /** [file]'s setting decoded with [decode], or [absent]; damaged content is set aside and its previous copy used. */
  inline fun <T> readSetting(file: File, absent: T, decode: (String) -> T): T = synchronized(lockFor(file)) {
    readOrSetAside(file, absent, decode)
  }

  /** «true» or «false», as the switches were always written; anything else is damage. */
  fun flag(text: String): Boolean = when (text.trim()) {
    "true" -> true
    "false" -> false
    else -> throw IllegalArgumentException("interruptor ilegible")
  }

  @PublishedApi internal fun commit(target: File, bytes: ByteArray) {
    val atomic = AtomicFile(target)
    val out = atomic.startWrite()
    try {
      out.write(bytes)
      beforeCommit?.invoke(target)
      atomic.finishWrite(out)
    } catch (error: Throwable) {
      atomic.failWrite(out)
      throw error
    }
  }

  /** Renames the unreadable [file] to `<name>.ilegible-<millis>`, keeping at most [KEEP_ASIDE] such copies. */
  fun setAside(file: File, error: Throwable? = null, now: Long = System.currentTimeMillis()): File? {
    if (!file.exists()) return null
    val parent = file.absoluteFile.parentFile ?: return null
    val aside = File(parent, file.name + ".ilegible-" + now)
    val moved = runCatching { file.renameTo(aside) }.getOrDefault(false)
    runCatching { Log.w(TAG, "${file.name} ilegible; ${if (moved) "apartado como ${aside.name}" else "no se pudo apartar"}", error) }
    if (!moved) return null
    prune(file)
    return aside
  }

  /** The copies of [file] set aside or kept, newest first. */
  internal fun copiesOf(file: File): List<File> = file.absoluteFile.parentFile
    ?.listFiles { f -> f.name.startsWith(file.name + ".ilegible-") }.orEmpty()
    .sortedByDescending { it.name.substringAfterLast('-').toLongOrNull() ?: 0L }

  private fun prune(file: File) { runCatching { copiesOf(file).drop(KEEP_ASIDE).forEach { it.delete() } } }

  /**
   * 1.90.0: copies [file] next to itself, with the names of [setAside], because part of it is damaged and a rewrite would
   * lose that part. The file stays. The same content is copied and noted once, however many times it is read. Under
   * [lockFor]. Throws when the copy could not be written.
   */
  internal fun keepCopy(file: File, error: Throwable, now: Long = System.currentTimeMillis()) {
    val bytes = file.readBytes()
    if (copiesOf(file).any { it.length() == bytes.size.toLong() && it.readBytes().contentEquals(bytes) }) return
    var stamp = now
    while (File(file.path + ".ilegible-" + stamp).exists()) stamp++
    val copy = File(file.path + ".ilegible-" + stamp)
    commit(copy, bytes)
    // When the list was written, not when it was copied: what is newer never belonged to it.
    runCatching { copy.setLastModified(file.lastModified()) }
    prune(file)
    DataIntegrity.note(file.name, DataIntegrity.Kind.PARTIAL, error)
  }

  /**
   * Decodes [file] with [decode]. Content that no longer decodes is set aside; then, as when the file is missing but
   * its previous copy is there, the previous copy is decoded and put back. Otherwise [empty]. A read error (I/O)
   * leaves the file where it is and yields [empty].
   */
  inline fun <T> readOrSetAside(file: File, empty: T, decode: (String) -> T): T {
    if (!file.exists()) return recoverPrevious(file, empty, null, decode)
    val text = try { file.readText() } catch (e: Exception) { return empty }
    return try { decode(text) } catch (e: Exception) { setAside(file, e); recoverPrevious(file, empty, e, decode) }
  }

  /**
   * As [readOrSetAside], for the read of a read-change-write: a read error (I/O) throws instead of yielding [empty],
   * so the write that follows never replaces content that could not be read with only the change (2026-12 audit).
   */
  inline fun <T> readForUpdate(file: File, empty: T, decode: (String) -> T): T {
    if (!file.exists()) return recoverPrevious(file, empty, null, decode)
    val text = file.readText()
    return try { decode(text) } catch (e: Exception) { setAside(file, e); recoverPrevious(file, empty, e, decode) }
  }

  /** [damage] is null when the file was missing: then only a recovery is news, an empty result is not. */
  @PublishedApi internal inline fun <T> recoverPrevious(file: File, empty: T, damage: Exception?, decode: (String) -> T): T {
    val previous = previousOf(file)
    val recovered = if (previous.isFile) try { decode(previous.readText()) to true } catch (e: Exception) { null } else null
    if (recovered == null) {
      if (damage != null) DataIntegrity.note(file.name, DataIntegrity.Kind.SET_ASIDE, damage)
      return empty
    }
    runCatching { commit(file, previous.readBytes()) }
    DataIntegrity.note(file.name, DataIntegrity.Kind.RECOVERED, damage)
    return recovered.first
  }
}
