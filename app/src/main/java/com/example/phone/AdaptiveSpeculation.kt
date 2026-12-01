package com.example.phone

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit

/**
 * [SpeculationPolicy] with its evidence kept in private storage excluded from backups (it describes this phone's
 * network and providers, not a setting).
 *
 * Memory first, the disk never on the caller's thread:
 * - the file is read once, asynchronously, when the policy is created ([of] at the panel's start); until it is
 *   loaded [allow] answers today's behaviour (speculate) without blocking, and samples reported meanwhile are kept
 *   and folded into what was read, so none is lost;
 * - every [report] updates the state in memory; writing is debounced ([WRITE_DELAY_MILLIS]) on one background
 *   thread, so a burst of samples is one write of the latest state;
 * - each write carries a version: an older snapshot never replaces a newer one on disk;
 * - writes are atomic ([AtomicFile]: a crash leaves the previous file). A file that cannot be read is set aside as
 *   `.damaged` (kept for diagnosis) and the policy starts over as today's behaviour: never a reason to stop
 *   speculating.
 * No database, no new dependency.
 */
class AdaptiveSpeculation internal constructor(
  private val file: Storage,
  private val clock: () -> Long = System::currentTimeMillis,
  private val executor: ScheduledExecutorService = sharedExecutor,
  private val writeDelayMillis: Long = WRITE_DELAY_MILLIS,
) : SpeculationGate {
  private val lock = Any()
  private val storageLock = Any()
  /** Null until the file was read. */
  private var states: Map<SpeculativeOp, SpeculationState>? = null
  /** Reported before the file was read: applied on top of it. */
  private val early = mutableListOf<Pair<SpeculativeOp, SpeculationSample>>()
  /** The in-memory version, the one last written, and whether a write is already scheduled. */
  private var version = 0L
  private var written = 0L
  private var scheduled: ScheduledFuture<*>? = null
  private var failures = 0
  private var lastFailureNanos = 0L

  /** Starts reading the file in the background; called once by [of]. */
  internal fun preload() { executor.execute { load() } }

  /** Whether the evidence on disk was read (tests; the Centro de salud says «cargando» otherwise). */
  val loaded: Boolean get() = synchronized(lock) { states != null }

  private fun load(): Unit = synchronized(storageLock) {
    if (synchronized(lock) { states != null }) return
    val read = read()
    val pending = synchronized(lock) {
      if (states != null) return
      var current = read
      early.forEach { (op, sample) -> current = current + (op to SpeculationPolicy.record(op, current[op] ?: SpeculationState(), sample)) }
      val folded = early.isNotEmpty()
      early.clear()
      states = current
      if (folded) { version++; true } else false
    }
    if (pending) synchronized(lock) { schedule() }
  }

  /** The file's evidence, or nothing (today's behaviour) when it is absent or unreadable. */
  private fun read(): Map<SpeculativeOp, SpeculationState> {
    val text = runCatching { file.read() }.getOrElse { runCatching { file.setAside() }; return emptyMap() } ?: return emptyMap()
    SpeculationPolicy.decodeOrNull(text)?.let { return it }
    // Damaged: kept aside for diagnosis, never read again; the policy starts over.
    runCatching { file.setAside() }
    return emptyMap()
  }

  override fun allow(op: SpeculativeOp): Boolean = synchronized(lock) {
    // Never reduced, whatever an older file recorded ([SpeculativeOp.adaptive]).
    if (!op.adaptive) return true
    val current = states ?: return true
    val (allowed, next) = SpeculationPolicy.allow(current[op] ?: SpeculationState(), clock())
    if (next != current[op]) { states = current + (op to next); version++; schedule() }
    allowed
  }

  override fun report(op: SpeculativeOp, sample: SpeculationSample) {
    synchronized(lock) {
      val current = states
      if (current == null) {
        if (early.size >= MAX_EARLY_SAMPLES) early.removeAt(0)
        early += op to sample
        return
      }
      states = current + (op to SpeculationPolicy.record(op, current[op] ?: SpeculationState(), sample))
      version++
      schedule()
    }
  }

  /** For the Centro de salud: every operation, measured or not (read from memory; empty until loaded). */
  fun snapshot(): Map<SpeculativeOp, SpeculationState> = synchronized(lock) {
    val current = states.orEmpty()
    SpeculativeOp.entries.associateWith { current[it] ?: SpeculationState() }
  }

  /** Under [lock]: one write is scheduled at a time; it takes whatever state is newest when it runs. */
  private fun schedule() {
    if (scheduled != null) return
    if (failures >= MAX_ATTEMPTS) {
      if (System.nanoTime() - lastFailureNanos < TimeUnit.MILLISECONDS.toNanos(RETRY_COOLDOWN_MILLIS)) return
      failures = 0
    }
    val retryDelay = if (failures == 0) 0L else RETRY_MILLIS shl (failures - 1)
    scheduled = executor.schedule({ write() }, maxOf(writeDelayMillis, retryDelay), TimeUnit.MILLISECONDS)
  }

  /** Snapshot selection and disk write are serialized together, including a flush. */
  internal fun write(): Unit = synchronized(storageLock) {
    val (snapshot, at) = synchronized(lock) {
      scheduled?.cancel(false)
      scheduled = null
      val current = states ?: return
      if (version <= written || failures >= MAX_ATTEMPTS) return
      current to version
    }
    val ok = runCatching { file.write(SpeculationPolicy.encode(snapshot)) }.isSuccess
    synchronized(lock) {
      if (ok) {
        written = at
        failures = 0
      } else {
        failures++
        lastFailureNanos = System.nanoTime()
      }
      if (version > written) schedule()
    }
  }

  /** Requests a new bounded attempt on the background executor, even after persistent failure. */
  fun flush() {
    executor.execute {
      synchronized(storageLock) {
        load()
        synchronized(lock) { failures = 0 }
        write()
      }
    }
  }

  /** Where the evidence lives: one text, replaced atomically. */
  interface Storage {
    /** The text, or null when there is none yet. Throws when it exists but cannot be read. */
    fun read(): String?
    /** Replaces the text atomically: a crash leaves the previous one. */
    fun write(text: String)
    /** Moves an unreadable text aside (`.damaged`), kept for diagnosis. */
    fun setAside()
  }

  /** [Storage] on [AtomicFile]. */
  internal class FileStorage(locate: () -> File) : Storage {
    /** Resolved on the policy's thread, at the first read: creating the policy touches no storage. */
    private val path by lazy(locate)
    private val file by lazy { AtomicFile(path) }
    override fun read(): String? = try {
      file.readFully().toString(Charsets.UTF_8)
    } catch (error: java.io.FileNotFoundException) {
      if (path.exists()) throw error
      null
    }
    override fun write(text: String) {
      val stream = file.startWrite()
      try {
        stream.write(text.toByteArray(Charsets.UTF_8))
        file.finishWrite(stream)
      } catch (error: Exception) {
        file.failWrite(stream)
        throw error
      }
    }
    override fun setAside() { runCatching { path.renameTo(File(path.path + ".damaged")) } }
  }

  companion object {
    private const val MAX_ATTEMPTS = 4
    private const val MAX_EARLY_SAMPLES = 120
    private const val RETRY_MILLIS = 250L
    private const val RETRY_COOLDOWN_MILLIS = 60_000L
    const val FILE_NAME = "speculation-policy.json"
    /** Samples within this time are one write. */
    const val WRITE_DELAY_MILLIS = 2_000L
    private val instances = HashMap<String, AdaptiveSpeculation>()
    private val sharedExecutor: ScheduledExecutorService by lazy {
      Executors.newSingleThreadScheduledExecutor { Thread(it, "insto-speculation").apply { isDaemon = true } }
    }

    /** The process's policy for this file, read in the background from the first call. Never touches the disk itself. */
    fun of(context: Context): AdaptiveSpeculation {
      val app = context.applicationContext
      return synchronized(instances) {
        instances.getOrPut(app.packageName) {
          AdaptiveSpeculation(FileStorage { File(app.noBackupFilesDir, FILE_NAME) }).also { it.preload() }
        }
      }
    }
  }
}
