package com.example.speech

import android.content.Context
import com.example.phone.DurableFiles
import com.example.phone.DurableRecords
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * What has been dictated, kept on this phone until it is deleted or ages out (1.113.0, docs/architecture/persistence.md):
 * one record per dictation in [FILE] and, in [AUDIO], the recordings that have no text yet. Both in `noBackupFilesDir`:
 * they travel in no backup, and no text reaches a log, a metric or the Centro de salud.
 *
 * Every operation runs on [io] in [scope] (the process's, so it outlives the screen), one at a time and in the order it
 * was asked for: an old write never lands over a new one. A change that could not be written is kept in memory and goes
 * with the next write; until then its dictation is not [saved]. A recording is deleted only after its text is written.
 */
class DictationStore internal constructor(
  directory: File,
  internal val scope: CoroutineScope,
  private val io: CoroutineDispatcher,
  private val now: () -> Long = System::currentTimeMillis,
  private val maxAudioBytes: Long = MAX_AUDIO_BYTES,
) {
  private val file = File(directory, FILE)
  private val audio = File(directory, AUDIO)

  private val all = MutableStateFlow<List<DictationRecord>>(emptyList())
  /** Newest first. Includes the one being dictated ([DictationRecord.Status.OPEN]). */
  val records: StateFlow<List<DictationRecord>> = all

  private val queue = Any()
  private var tail: Deferred<*>? = null
  /** Operations asked for and not finished, by dictation. Under [queue]. */
  private val queued = HashMap<String, Int>()
  /** Never dropped by a limit: the dictation on screen. */
  @Volatile private var onScreen: String? = null
  @Volatile private var unwritten: Set<String> = emptySet()

  // Only inside an operation (one at a time).
  private var written: List<DictationRecord>? = null
  private val changed = LinkedHashMap<String, DictationRecord>()
  private val removed = HashSet<String>()
  /** Discarded in this process: a phrase of theirs that is still closing is deleted, never kept. */
  private val discarded = HashSet<String>()
  private var undoable: DictationRecord? = null
  /** Recordings that could not be moved into [audio]: usable while the process lives. */
  private val loose = HashMap<String, File>()

  fun show(id: String?) { onScreen = id }

  /** Everything asked for this dictation is on disk. */
  fun saved(id: String): Boolean = synchronized(queue) { (queued[id] ?: 0) == 0 } && id !in unwritten

  /** The last write that held this dictation failed: it is only in memory. */
  fun unwritten(id: String): Boolean = id in unwritten

  /** Reads the list: a dictation cut by the death of the process becomes [DictationRecord.Status.INTERRUPTED]. */
  fun load(): Deferred<Boolean> = enqueue(null) { commit() }

  /**
   * A phrase of [dictation] was closed: its recording comes here before it is transcribed. The file to transcribe, or
   * null when the dictation was discarded meanwhile (the recording is deleted).
   */
  fun adopt(dictation: DictationRecord, index: Int, recording: File): Deferred<File?> = enqueue(dictation.id) {
    if (dictation.id in removed || dictation.id in discarded) { recording.delete(); return@enqueue null }
    val target = audioFile(dictation.id, index)
    val kept = if (move(recording, target)) target else recording.also { synchronized(loose) { loose[target.name] = it } }
    change(dictation.id, dictation) { it.heard(index) }
    commit()
    kept
  }

  /** A phrase was said but its recording could not be made: the dictation is there all the same, with its place. */
  fun heard(dictation: DictationRecord, index: Int): Deferred<Boolean> = enqueue(dictation.id) {
    if (dictation.id in removed || dictation.id in discarded) return@enqueue true
    change(dictation.id, dictation) { it.heard(index) }
    commit()
  }

  /** Changes a stored dictation; one that is not there (nothing said yet, or deleted) stays out. True when written. */
  fun update(id: String, change: (DictationRecord) -> DictationRecord): Deferred<Boolean> = enqueue(id) {
    change(id, null, change)
    commit()
  }

  /** Tries again to write a dictation whose last write failed. */
  fun flush(id: String): Deferred<Boolean> = enqueue(id) { commit() }

  /** The recording of a phrase without text, if it is still there. */
  internal fun recording(id: String, index: Int): File? = audioFile(id, index).let { file ->
    file.takeIf { it.isFile } ?: synchronized(loose) { loose[file.name] }?.takeIf { it.isFile }
  }

  /** Discarded for real: its text, its recordings and every copy with its text. */
  fun discard(id: String): Deferred<Boolean> = enqueue(id) {
    discarded += id
    drop(id)
    erase(listOf(id))
    commit().also { if (it) purge(listOf(id)) }
  }

  /** «Borrar» in «Últimos dictados»; [restore] brings it back until another one goes or [forget]. */
  fun remove(id: String): Deferred<Boolean> = enqueue(id) {
    undoable?.takeIf { it.id != id }?.let { erase(listOf(it.id)) }
    val going = find(id) ?: return@enqueue true
    undoable = going
    drop(id)
    commit().also { if (it) purge(listOf(id)) }
  }

  fun restore(): Deferred<Boolean> = enqueue(null) {
    val back = undoable ?: return@enqueue false
    undoable = null
    removed -= back.id
    changed[back.id] = back
    commit()
  }

  /** «Deshacer» is no longer offered: the recordings of the deleted dictation go too. */
  fun forget(): Deferred<Boolean> = enqueue(null) {
    val gone = undoable ?: return@enqueue true
    undoable = null
    erase(listOf(gone.id))
    true
  }

  /** «Borrar todos», confirmed. The one on screen stays. */
  fun removeAll(): Deferred<Boolean> = enqueue(null) {
    val base = base() ?: return@enqueue false
    val gone = base.map { it.id }.filter { it != onScreen } + listOfNotNull(undoable?.id)
    undoable = null
    gone.forEach { drop(it) }
    erase(gone)
    commit().also { if (it) purge(gone) }
  }

  private fun <T> enqueue(id: String?, operation: () -> T): Deferred<T> = synchronized(queue) {
    if (id != null) queued[id] = (queued[id] ?: 0) + 1
    val before = tail
    scope.async(io) {
      before?.join()
      try { synchronized(DurableFiles.lockFor(file)) { operation() } } finally {
        if (id != null) synchronized(queue) { queued[id]?.let { if (it <= 1) queued.remove(id) else queued[id] = it - 1 } }
      }
    }.also { tail = it }
  }

  private fun change(id: String, seed: DictationRecord?, change: (DictationRecord) -> DictationRecord) {
    if (id in removed || id in discarded) return
    val was = find(id) ?: seed ?: return
    val next = change(was)
    if (next != was || find(id) == null) changed[id] = next
  }

  private fun find(id: String): DictationRecord? {
    val base = base() // First: what it recovers is already a change.
    return if (id in removed) null else changed[id] ?: base?.firstOrNull { it.id == id }
  }

  private fun drop(id: String) { changed -= id; removed += id }

  /** The list on disk; null while it cannot be read (nothing is written over it then). */
  private fun base(): List<DictationRecord>? = written ?: try {
    recovered(DurableRecords.readForUpdate(file, ::decode)).also { written = it }
  } catch (_: Exception) {
    null
  }

  /** Once per process: what was being dictated was cut; a recording without its record's phrase goes back to it. */
  private fun recovered(stored: List<DictationRecord>): List<DictationRecord> {
    DurableFiles.copiesOf(file).filter { now() - it.lastModified() > MAX_AGE_MS }.forEach { it.delete() }
    val orphans = audio.listFiles().orEmpty().mapNotNull { file ->
      NAME.matchEntire(file.name)?.let { it.groupValues[1] to it.groupValues[2].toInt() }
    }.groupBy({ it.first }, { it.second })
    stored.forEach { record ->
      var next = record
      if (record.status == DictationRecord.Status.OPEN) next = next.copy(status = DictationRecord.Status.INTERRUPTED, announce = true)
      orphans[record.id].orEmpty().filter { index -> record.fragments.none { it.index == index } }
        .forEach { next = next.heard(it) }
      if (next != record && record.id !in changed) changed[record.id] = next
    }
    return stored
  }

  private fun commit(): Boolean {
    val base = base()
    val merged = ((base.orEmpty().filter { it.id !in changed && it.id !in removed }) + changed.values)
      .sortedByDescending { it.startedAt }
    if (base == null) return unsaved(merged)
    val list = limited(merged)
    if (list != base) try {
      DurableFiles.writeAtomically(file, JSONArray().also { array -> list.forEach { array.put(it.encode()) } }.toString())
    } catch (_: Exception) {
      return unsaved(merged)
    }
    written = list
    changed.clear()
    removed.clear()
    unwritten = emptySet()
    all.value = list
    val dropped = merged.map { it.id } - list.map { it.id }.toSet()
    if (dropped.isNotEmpty()) purge(dropped)
    sweep(list)
    return true
  }

  private fun unsaved(list: List<DictationRecord>): Boolean {
    unwritten = changed.keys.toSet()
    all.value = list
    return false
  }

  /** 20 dictations of 30 days; recordings, 7 days and [maxAudioBytes] in all. Never the one on screen or being dictated. */
  private fun limited(list: List<DictationRecord>): List<DictationRecord> {
    val time = now()
    fun kept(record: DictationRecord) = record.id == onScreen || record.status == DictationRecord.Status.OPEN
    val inTime = list.filter { kept(it) || time - it.startedAt <= MAX_AGE_MS && !it.empty }
    val room = (MAX_DICTATIONS - inTime.count(::kept)).coerceAtLeast(0)
    val newest = inTime.filterNot(::kept).take(room).mapTo(HashSet()) { it.id }
    var result = inTime.filter { kept(it) || it.id in newest }
    fun lose(id: String, index: Int) { result = result.map { if (it.id == id) it.lost(index) else it } }
    class Held(val id: String, val index: Int, val file: File, val free: Boolean)
    val held = ArrayList<Held>()
    result.forEach { record -> record.waiting.forEach { index ->
      val file = recording(record.id, index)
      if (file == null) lose(record.id, index)
      else held += Held(record.id, index, file, !kept(record))
    } }
    var total = held.sumOf { it.file.length() }
    held.sortedBy { it.file.lastModified() }.filter { it.free }.forEach { old ->
      if (total <= maxAudioBytes && time - old.file.lastModified() <= MAX_AUDIO_AGE_MS) return@forEach
      total -= old.file.length()
      lose(old.id, old.index)
    }
    return result
  }

  /** After a write: the recordings that no phrase waits for. A damaged list's are kept while they may still be needed. */
  private fun sweep(list: List<DictationRecord>) {
    val waiting = (list + listOfNotNull(undoable)).flatMapTo(HashSet()) { r -> r.waiting.map { audioFile(r.id, it).name } }
    val known = list.mapTo(HashSet()) { it.id }
    val damaged = DurableFiles.copiesOf(file).isNotEmpty()
    audio.listFiles().orEmpty().filter { it.name !in waiting }.forEach { recording ->
      val id = NAME.matchEntire(recording.name)?.groupValues?.get(1)
      val keep = damaged && id != null && id !in known && now() - recording.lastModified() <= MAX_AUDIO_AGE_MS
      if (!keep) recording.delete()
    }
    synchronized(loose) { loose.keys.filter { it !in waiting }.forEach { loose.remove(it)?.delete() } }
  }

  private fun erase(ids: List<String>) {
    audio.listFiles().orEmpty().filter { f -> ids.any { f.name.startsWith("$it-") } }.forEach { it.delete() }
    synchronized(loose) { loose.keys.filter { name -> ids.any { name.startsWith("$it-") } }.forEach { loose.remove(it)?.delete() } }
  }

  /** The copies that writes and repairs leave next to the list no longer hold these dictations. */
  private fun purge(ids: List<String>) {
    DurableFiles.previousOf(file).delete()
    DurableFiles.copiesOf(file).filter { copy ->
      now() - copy.lastModified() > MAX_AGE_MS || runCatching { copy.readText().let { text -> ids.any(text::contains) } }.getOrDefault(true)
    }.forEach { it.delete() }
  }

  private fun audioFile(id: String, index: Int) = File(audio, "$id-$index.m4a")

  private fun move(from: File, to: File): Boolean = runCatching {
    audio.mkdirs()
    if (from.renameTo(to)) return true
    from.copyTo(to, overwrite = true)
    from.delete()
    true
  }.getOrElse { to.delete(); false }

  companion object {
    const val FILE = "dictations.json"
    const val AUDIO = "dictation_audio"
    const val MAX_DICTATIONS = 20
    const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
    const val MAX_AUDIO_AGE_MS = 7L * 24 * 60 * 60 * 1000
    const val MAX_AUDIO_BYTES = 50L * 1_048_576
    private val NAME = Regex("([A-Za-z0-9]{1,64})-([0-9]{1,6})\\.m4a")

    private val open = HashMap<String, DictationStore>()

    /** The one store of the process: two would write over each other's list. */
    internal fun of(context: Context, scope: CoroutineScope, io: CoroutineDispatcher): DictationStore =
      synchronized(open) { open.getOrPut(context.noBackupFilesDir.absolutePath) { DictationStore(context.noBackupFilesDir, scope, io) } }

    /** Centro de salud (1.122.0): how many are kept and how many parts still have no text. Numbers only; null when there are none. */
    fun healthLine(context: Context): String? {
      val kept = decode(File(context.applicationContext.noBackupFilesDir, FILE).takeIf(File::exists)?.readText() ?: return null).healthy
      return if (kept.isEmpty()) null else healthLine(kept.size, kept.sumOf { it.waiting.size }, kept.sumOf { it.lost })
    }

    internal fun healthLine(kept: Int, waiting: Int, lost: Int): String = "Últimos dictados: " + listOfNotNull(
      if (kept == 1) "1 guardado" else "$kept guardados",
      if (waiting == 0) null else "${if (waiting == 1) "1 parte" else "$waiting partes"} sin transcribir: abrilos en Notas y tocá «Reintentar»",
      if (lost == 0) null else if (lost == 1) "1 parte perdida" else "$lost partes perdidas").joinToString(" · ")

    /** What JSON says of broken text quotes the text itself, and the error reaches the log: only that it is broken. */
    private fun decode(text: String): DurableRecords<DictationRecord> = quiet {
      DurableRecords.of(JSONArray(text)) { o: JSONObject -> quiet { DictationRecord.decode(o) } }
    }

    private inline fun <T> quiet(read: () -> T): T =
      try { read() } catch (_: Exception) { throw IllegalStateException("dictado ilegible") }
  }
}
