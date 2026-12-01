package com.example.phone

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.util.concurrent.Executors

/**
 * [SpeculationPolicy] with its evidence kept in private storage excluded from backups (it describes this phone's
 * network and providers, not a setting). In memory first: [allow] never touches the disk; each [report] is written
 * afterwards on one background thread. An unreadable file means today's behaviour.
 */
class AdaptiveSpeculation private constructor(
  private val file: AtomicFile,
  private val clock: () -> Long = System::currentTimeMillis,
) : SpeculationGate {
  private val lock = Any()
  @Volatile private var states: Map<SpeculativeOp, SpeculationState>? = null

  private fun loaded(): Map<SpeculativeOp, SpeculationState> = states ?: synchronized(lock) {
    states ?: runCatching { SpeculationPolicy.decode(file.readFully().toString(Charsets.UTF_8)) }.getOrDefault(emptyMap())
      .also { states = it }
  }

  override fun allow(op: SpeculativeOp): Boolean = synchronized(lock) {
    val current = loaded()
    val (allowed, next) = SpeculationPolicy.allow(current[op] ?: SpeculationState(), clock())
    if (next != current[op]) states = current + (op to next)
    allowed
  }

  override fun report(op: SpeculativeOp, sample: SpeculationSample) {
    val snapshot = synchronized(lock) {
      val current = loaded()
      (current + (op to SpeculationPolicy.record(op, current[op] ?: SpeculationState(), sample))).also { states = it }
    }
    writer.execute { write(snapshot) }
  }

  /** For the Centro de salud: every operation, measured or not. */
  fun snapshot(): Map<SpeculativeOp, SpeculationState> = synchronized(lock) {
    val current = loaded()
    SpeculativeOp.entries.associateWith { current[it] ?: SpeculationState() }
  }

  private fun write(snapshot: Map<SpeculativeOp, SpeculationState>) = synchronized(file) {
    runCatching {
      val stream = file.startWrite()
      try {
        stream.write(SpeculationPolicy.encode(snapshot).toByteArray(Charsets.UTF_8))
        file.finishWrite(stream)
      } catch (error: Exception) {
        file.failWrite(stream)
        throw error
      }
    }
  }

  companion object {
    const val FILE_NAME = "speculation-policy.json"
    private val instances = HashMap<String, AdaptiveSpeculation>()
    private val writer by lazy {
      Executors.newSingleThreadExecutor { Thread(it, "insto-speculation").apply { isDaemon = true } }
    }

    fun of(context: Context): AdaptiveSpeculation {
      val path = File(context.applicationContext.noBackupFilesDir, FILE_NAME)
      return synchronized(instances) { instances.getOrPut(path.absolutePath) { AdaptiveSpeculation(AtomicFile(path)) } }
    }
  }
}
