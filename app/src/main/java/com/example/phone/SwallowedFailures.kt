package com.example.phone

import java.io.File
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * Where the reliability records live (1.43.0): `noBackupFilesDir`, set once by the application. Until then (tests,
 * a receiver that runs before the application) the records stay in memory only.
 */
object ReliabilityFiles {
  @Volatile var dir: File? = null
    private set

  fun init(directory: File) { dir = directory }

  /** Tests only. */
  internal fun reset() { dir = null }

  /**
   * Runs [work] off the caller's thread; a failure is dropped (these records never break what they observe). [key]
   * names what [work] writes: [work] saves a snapshot of what is in memory when it runs, so a write of the same [key]
   * still waiting covers this one too (the queue merges them).
   *
   * 2026-12: when the maintenance queue is full the write no longer runs on the caller's thread (it may be the main
   * one, and the queue is full exactly when the phone is busiest). It runs once, [RETRY_MILLIS] later, off it; what it
   * writes is still in memory meanwhile.
   */
  fun later(key: String, work: () -> Unit) {
    val queued = runCatching { submit(key) { runCatching(work) } }.getOrDefault(false)
    if (queued) return
    // Already counted by the queue as refused («Fondo: tareas no urgentes rechazadas»).
    if (!deferred.add(key)) return
    runCatching { defer { deferred.remove(key); runCatching(work) } }.onFailure { deferred.remove(key) }
  }

  const val RETRY_MILLIS = 5_000L
  private val deferred: MutableSet<String> = java.util.concurrent.ConcurrentHashMap.newKeySet()

  /** The maintenance queue; tests replace it to see a full queue. */
  @androidx.annotation.VisibleForTesting internal var submit: (String, () -> Unit) -> Boolean = { key, work ->
    com.example.BackgroundScope.submit(com.example.WorkPriority.MAINTENANCE, "reliability:$key") { work() }
  }

  /** What runs a refused write later, off the caller's thread; tests replace it with virtual time. */
  @androidx.annotation.VisibleForTesting internal var defer: (() -> Unit) -> Unit = { work ->
    com.example.BackgroundScope.scope.launch { kotlinx.coroutines.delay(RETRY_MILLIS); work() }
  }
}

/**
 * Errors that critical paths catch and go on from (1.43.0): a light counter by fixed area, never the error's message
 * or what was being saved, sent or transcribed — only the exception's class and the time. Shown in the Centro de
 * salud with the last 24 hours. Used only in the silent catches of those paths, not in every `runCatching`.
 */
object SwallowedFailures {
  enum class Area(val label: String) {
    GUARDADO("Guardado de archivos"),
    PROGRAMACION("Programación de alarmas"),
    ENVIO_WHATSAPP("Envío automático"),
    BITACORA("Bitácora"),
    VOZ("Transcripción"),
  }

  data class Row(val area: Area, val count: Int, val lastClass: String?, val lastAt: Long?)

  const val FILE = "swallowed-failures.json"
  const val WINDOW_MILLIS = 24 * 60 * 60_000L
  private const val MAX_TIMES = 100

  private data class Entry(val times: List<Long>, val lastClass: String?, val lastAt: Long?)

  private val lock = Any()
  private var memory: MutableMap<Area, Entry>? = null

  /** Notes one swallowed [error] of [area]. Never throws and never blocks the caller on disk. */
  fun note(area: Area, error: Throwable? = null, now: Long = System.currentTimeMillis()) {
    // 1.59.1: a missing method or field says which one (code, never data): «NoSuchMethodError» alone does not say what.
    val name = error?.let { e -> e::class.java.name + ((e as? LinkageError)?.message?.let { ": " + it.take(160) } ?: "") }
    runCatching {
      synchronized(lock) {
        val all = memory ?: HashMap()
        memory = all
        val old = all[area] ?: Entry(emptyList(), null, null)
        all[area] = Entry((old.times + now).filter { now - it < WINDOW_MILLIS }.takeLast(MAX_TIMES), name ?: old.lastClass, now)
      }
    }
    ReliabilityFiles.later(FILE) { persist() }
  }

  /** Each area with its count in the last 24 hours and the last exception class. Reads the file; off the main thread. */
  fun rows(now: Long = System.currentTimeMillis()): List<Row> = synchronized(lock) {
    val all = loaded()
    Area.entries.map { area ->
      val e = all[area]
      Row(area, e?.times?.count { now - it in 0 until WINDOW_MILLIS } ?: 0, e?.lastClass, e?.lastAt)
    }
  }

  /** 1.88.0: «Bitácora: último IOException, 12/12/26 17:26»: with its date, an old error does not look like a new one. */
  fun last(row: Row, time: (Long) -> String): String? =
    listOfNotNull(row.lastClass?.substringAfterLast('.'), row.lastAt?.let(time)).takeIf { it.isNotEmpty() }
      ?.let { "${row.area.label}: último ${it.joinToString(", ")}" }

  /** The part of «Copiar informe»: every area, with its last error and when it was. */
  fun report(rows: List<Row>, time: (Long) -> String): String = "Errores silenciosos (24 h)\n" + rows.joinToString("\n") { row ->
    "${row.area.name}: ${row.count}" + (if (row.lastClass == null && row.lastAt == null) "" else
      " · último: " + listOfNotNull(row.lastClass, row.lastAt?.let(time)).joinToString(" · "))
  }

  private fun loaded(): MutableMap<Area, Entry> {
    memory?.let { return it }
    val file = ReliabilityFiles.dir?.let { File(it, FILE) }
    val read = if (file == null) HashMap() else DurableFiles.readOrSetAside(file, HashMap()) { decode(it) }
    memory = read
    return read
  }

  private fun persist() {
    val dir = ReliabilityFiles.dir ?: return
    val file = File(dir, FILE)
    synchronized(lock) {
      // What is on disk from an earlier process joins what this one noted.
      val disk = DurableFiles.readOrSetAside(file, HashMap()) { decode(it) }
      val mine = memory ?: return
      for ((area, entry) in disk) {
        val current = mine[area]
        mine[area] = if (current == null) entry
          else Entry((entry.times + current.times).distinct().sorted().takeLast(MAX_TIMES), current.lastClass ?: entry.lastClass,
            maxOf(current.lastAt ?: 0, entry.lastAt ?: 0).takeIf { it > 0 })
      }
      DurableFiles.writeAtomically(file, encode(mine))
    }
  }

  private fun encode(all: Map<Area, Entry>): String = JSONObject().apply {
    all.forEach { (area, e) ->
      put(area.name, JSONObject().put("times", JSONArray(e.times)).put("last", e.lastClass).put("at", e.lastAt))
    }
  }.toString()

  private fun decode(text: String): HashMap<Area, Entry> {
    val o = JSONObject(text)
    val out = HashMap<Area, Entry>()
    for (area in Area.entries) {
      val e = o.optJSONObject(area.name) ?: continue
      val times = e.optJSONArray("times") ?: JSONArray()
      out[area] = Entry((0 until times.length()).map { times.getLong(it) }.takeLast(MAX_TIMES),
        e.optString("last").takeIf { it.isNotEmpty() && it != "null" }, e.optLong("at").takeIf { it > 0 })
    }
    return out
  }

  /** Tests only. */
  internal fun reset() = synchronized(lock) { memory = null }
}

/**
 * «Datos guardados» (1.43.0): files Insto had to set aside, or recovered from their previous copy. Only the file's
 * name and the time: never its content.
 */
object DataIntegrity {
  /** [PARTIAL] (1.90.0): only some records were damaged; the rest goes on and a copy of the original was kept. */
  enum class Kind { SET_ASIDE, RECOVERED, PARTIAL }
  data class Event(val file: String, val kind: Kind, val at: Long)

  const val FILE = "saved-data-events.json"
  private const val MAX = 10
  private val lock = Any()
  private val pending = ArrayList<Event>()

  fun note(fileName: String, kind: Kind, error: Throwable?, now: Long = System.currentTimeMillis()) {
    // Its own file never reports about itself (a loop through readOrSetAside).
    if (fileName == FILE) return
    SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error, now)
    synchronized(lock) { pending += Event(fileName, kind, now) }
    ReliabilityFiles.later(FILE) { flush() }
  }

  /** The latest events, newest first. Off the main thread. */
  fun events(): List<Event> {
    flush()
    val dir = ReliabilityFiles.dir ?: return synchronized(lock) { pending.toList().asReversed() }
    val file = File(dir, FILE)
    return synchronized(DurableFiles.lockFor(file)) { read(file) }.sortedByDescending { it.at }
  }

  private fun flush() {
    val dir = ReliabilityFiles.dir ?: return
    val file = File(dir, FILE)
    val batch = synchronized(lock) { pending.toList().also { pending.clear() } }
    if (batch.isEmpty()) return
    runCatching {
      synchronized(DurableFiles.lockFor(file)) {
        val all = (read(file) + batch).sortedBy { it.at }.takeLast(MAX)
        DurableFiles.writeAtomically(file, JSONArray(all.map {
          JSONObject().put("file", it.file).put("kind", it.kind.name).put("at", it.at)
        }).toString())
      }
    }
  }

  private fun read(file: File): List<Event> = DurableFiles.readOrSetAside(file, emptyList()) { text ->
    val a = JSONArray(text)
    (0 until a.length()).mapNotNull { i ->
      runCatching { a.getJSONObject(i).let { Event(it.getString("file"), Kind.valueOf(it.getString("kind")), it.getLong("at")) } }.getOrNull()
    }
  }

  /** What the person recognizes in a file's name; a file Insto does not name here is «un archivo de configuración». */
  fun describe(fileName: String): String = when (fileName) {
    "contact-memory.json" -> "tus contactos recordados"
    NotesStore.NOTES_FILE -> "tus notas y listas"
    TimeReminderBook.FILE -> "tus recordatorios con hora"
    com.example.backup.AndroidCopies.MIRROR_FILE -> "la copia de Android de tus notas y recordatorios"
    AiLearnPolicy.DECLINED_FILE -> "las frases que no querés aprender"
    "place-presence.json", "place-geocode.json" -> "los avisos por lugar"
    PendingRequestStore.FILE -> "los pedidos en espera"
    Punctuality.FILE -> "las mediciones de puntualidad"
    CrashLog.FILE -> "el registro de cierres"
    DotOutbox.FILE -> "los envíos al agente"
    DotRequestTracker.FILE -> "el seguimiento de pedidos"
    InstinctLogOutbox.FILE -> "lo que falta anotar en la bitácora"
    else -> "un archivo de configuración"
  }

  /** The Centro de salud's sentence for [event]. */
  fun sentence(event: Event): String = when (event.kind) {
    Kind.RECOVERED -> "Se recuperó la copia anterior de ${describe(event.file)}"
    Kind.SET_ASIDE -> "Se apartó un archivo dañado: ${describe(event.file)} volvió a empezar"
    Kind.PARTIAL -> "Se dejó de lado una parte dañada (${describe(event.file)}): lo demás sigue y se guardó una copia"
  }

  /** Tests only. */
  internal fun reset() = synchronized(lock) { pending.clear() }
}
