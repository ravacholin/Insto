package com.example.phone

import android.util.Log
import java.io.File

/**
 * Helpers for the small JSON stores that rewrite a whole file on every change.
 *
 * - [lockFor]: one lock per file path, shared by every instance. Stores are often built fresh at each call site, so
 *   an instance lock (`@Synchronized`) would not keep two threads from overwriting each other's read-modify-write.
 * - [setAside]: a file that no longer decodes is renamed next to itself instead of being treated as empty, so the
 *   next write does not silently erase whatever was queued in it.
 */
object DurableFiles {
  private const val TAG = "InstoDurableFiles"
  private const val KEEP_ASIDE = 2
  private val locks = HashMap<String, Any>()

  fun lockFor(file: File): Any = synchronized(locks) { locks.getOrPut(file.absolutePath) { Any() } }

  /** Renames the unreadable [file] to `<name>.ilegible-<millis>`, keeping at most [KEEP_ASIDE] such copies. */
  fun setAside(file: File, error: Throwable? = null, now: Long = System.currentTimeMillis()): File? {
    if (!file.exists()) return null
    val parent = file.absoluteFile.parentFile ?: return null
    val aside = File(parent, file.name + ".ilegible-" + now)
    val moved = runCatching { file.renameTo(aside) }.getOrDefault(false)
    runCatching { Log.w(TAG, "${file.name} ilegible; ${if (moved) "apartado como ${aside.name}" else "no se pudo apartar"}", error) }
    if (!moved) return null
    runCatching {
      parent.listFiles { f -> f.name.startsWith(file.name + ".ilegible-") }
        ?.sortedByDescending { it.name.substringAfterLast('-').toLongOrNull() ?: 0L }
        ?.drop(KEEP_ASIDE)?.forEach { it.delete() }
    }
    return aside
  }

  /** Decodes [file] with [decode]; a failure sets the file aside and yields [empty]. A missing file is [empty]. */
  inline fun <T> readOrSetAside(file: File, empty: T, decode: (String) -> T): T {
    if (!file.exists()) return empty
    // A read error (I/O) leaves the file where it is; only content that no longer decodes is set aside.
    val text = try { file.readText() } catch (e: Exception) { return empty }
    return try { decode(text) } catch (e: Exception) { setAside(file, e); empty }
  }
}
