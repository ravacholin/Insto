package com.example.backup

import com.example.phone.DataIntegrity
import com.example.phone.DurableFiles
import com.example.phone.NotesBook
import com.example.phone.SwallowedFailures
import com.example.phone.TimeReminder
import java.io.File
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The copy of the notes, the lists and the person's reminders that Android's own backup carries (1.98.0). The originals
 * live where that backup does not reach; [mirror] is a file it does copy, with what [NotesSection] and
 * [UserRemindersSection] write in Insto's own backup and nothing else. Without Android, for the tests.
 *
 * [marker] stays on this phone and is written before the first [mirror]. So a mirror without a marker can only have come
 * from Android's backup, to a new installation: it is brought back once, before anything else is written ([ready]).
 * After that the mirror only follows the originals ([sync]).
 */
internal class AndroidCopy(
  private val mirror: File,
  /** Exists while the person has the copy off. It travels in Android's backup, so that a new phone respects it. */
  private val off: File,
  private val marker: File,
  private val notes: Original<NotesBook>,
  private val timed: Original<List<TimeReminder>>,
  private val rules: Original<List<UserReminderBackup>>,
  private val now: () -> Long = System::currentTimeMillis,
  private val zone: () -> ZoneId = ZoneId::systemDefault,
) {
  /** Where one of the things copied lives. */
  interface Original<T> {
    /** Whether it is or ever was here, damaged included: then nothing is restored over it. */
    fun known(): Boolean
    /** What it has now; null when there is none. Throws when it cannot be read: the mirror then keeps what it had. */
    fun stored(): T?
    /** Writes [value], whole or not at all. */
    fun restore(value: T)
  }

  @Volatile private var ready = false

  val enabled: Boolean get() = !off.exists()

  /**
   * Every store calls it before it writes. Brings back, once per installation, what Android's backup kept. Throws when it
   * could not be written; then nothing was marked, and the next call tries again with what is still missing.
   */
  fun ready() {
    if (ready) return
    synchronized(this) {
      if (ready) return
      if (!marker.exists()) {
        if (!enabled) erase() else if (mirror.isFile) bringBack()
        DurableFiles.commit(marker, "1".toByteArray())
      }
      ready = true
    }
  }

  private fun bringBack() {
    val text = runCatching { mirror.readText() }.recoverCatching { mirror.readText() }.getOrNull()
    var damage: Throwable? = null
    var failure: Throwable? = null
    fun <T> bring(original: Original<T>, decode: () -> T?) {
      runCatching {
        if (original.known()) return
        val value = runCatching(decode).getOrElse { damage = it; null } ?: return
        original.restore(value)
      }.onFailure { failure = it }
    }
    /** One by one: a damaged reminder does not take the others with it. */
    fun <T> each(json: JSONObject?, key: String, decode: (JSONObject) -> List<T>): List<T>? = json?.optJSONArray(key)?.let { array ->
      (0 until array.length()).flatMap { i ->
        runCatching { decode(JSONObject().put(key, JSONArray().put(array.get(i)))) }.getOrElse { damage = it; emptyList() }
      }
    }
    val json = runCatching { JSONObject(text!!) }.getOrElse { damage = it; JSONObject() }
    val reminders = json.optJSONObject(BackupCategory.REMINDERS.id)
    bring(notes) { json.optJSONObject(BackupCategory.NOTES.id)?.let(NotesSection::decode)?.prune(now()) }
    bring(timed) { each(reminders, "timed", UserRemindersSection::decodeTimed)?.let { TimeReminder.restorable(it, now(), zone()) } }
    bring(rules) { each(reminders, "reminders", UserRemindersSection::decode)?.filter { it.expiresAt > now() } }
    failure?.let { note(it); throw it }
    damage?.let { error ->
      // What could not be read stays on this phone, out of Android's backup, before the mirror is written again.
      if (text != null) DurableFiles.commit(File(marker.absoluteFile.parentFile, mirror.name + ".ilegible-" + now()), text.toByteArray())
      DataIntegrity.note(mirror.name, DataIntegrity.Kind.PARTIAL, error)
    }
  }

  /** Brings the mirror up to date. A failure is noted; the originals are only read. */
  fun sync() {
    runCatching {
      ready()
      synchronized(this) {
        if (!enabled) { erase(); return }
        val old = if (mirror.isFile) runCatching { mirror.readText() }.getOrNull() else null
        val text = encode(old?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject())
        if (text != old) DurableFiles.commit(mirror, text.toByteArray())
      }
    }.onFailure(::note)
  }

  /** [before]: the mirror as it was. What is damaged or lost here keeps there its last good copy. */
  private fun encode(before: JSONObject): String {
    fun <T> now(original: Original<T>, last: () -> T?): T? = try { original.stored() ?: runCatching(last).getOrNull() }
      catch (error: Exception) { note(error); runCatching(last).getOrNull() }
    val reminders = before.optJSONObject(BackupCategory.REMINDERS.id)
    val book = now(notes) { before.optJSONObject(BackupCategory.NOTES.id)?.let(NotesSection::decode) } ?: NotesBook()
    val atTime = now(timed) { reminders?.let(UserRemindersSection::decodeTimed) }.orEmpty()
    val byState = now(rules) { reminders?.let(UserRemindersSection::decode) }.orEmpty()
    return JSONObject().apply {
      NotesSection.encode(book)?.let { put(BackupCategory.NOTES.id, it) }
      UserRemindersSection.encode(byState, atTime)?.let { put(BackupCategory.REMINDERS.id, it) }
    }.toString()
  }

  /** The switch of Ajustes. Throws when it could not be changed. */
  fun enable(on: Boolean) {
    ready()
    synchronized(this) {
      if (on) check(off.delete() || !off.exists()) { "no se pudo encender" } else { DurableFiles.commit(off, "off".toByteArray()); erase() }
    }
    if (on) sync()
  }

  private fun erase() {
    // A write cut in the middle leaves its own file.
    File(mirror.path + ".new").delete()
    check(mirror.delete() || !mirror.exists()) { "no se pudo borrar la copia" }
  }

  private fun note(error: Throwable) = SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
}

/** Runs [work] once for all the calls of [wait] milliseconds, off the caller's thread. */
internal class Grouped(private val scope: CoroutineScope, private val wait: Long, private val work: () -> Unit) {
  private val waiting = AtomicBoolean()

  fun ask() {
    if (!waiting.compareAndSet(false, true)) return
    scope.launch {
      delay(wait)
      // Before reading: a change that arrives while it works asks again.
      waiting.set(false)
      work()
    }
  }
}
