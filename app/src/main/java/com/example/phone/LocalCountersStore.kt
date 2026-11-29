package com.example.phone

import android.content.Context
import android.util.AtomicFile
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * [LocalCounterDays] in private storage excluded from backups, with atomic writes. [start] moves the in-memory
 * counts to disk once a minute, on one background thread; [read] also includes the counts not written yet.
 */
class LocalCountersStore(context: Context) {
  private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))

  fun read(now: Long = System.currentTimeMillis()): List<LocalCounterDays.Day> = synchronized(lock) {
    LocalCounterDays.record(stored(), dayOf(now), LocalCounters.peek())
  }

  private fun stored(): List<LocalCounterDays.Day> =
    runCatching { LocalCounterDays.decode(file.readFully().toString(Charsets.UTF_8)) }.getOrDefault(emptyList())

  /** Writes the pending counts; on failure they go back to memory. Never throws. */
  fun flush(now: Long = System.currentTimeMillis()) {
    val counts = LocalCounters.drain()
    if (counts.isEmpty()) return
    val written = runCatching {
      synchronized(lock) {
        val updated = LocalCounterDays.record(stored(), dayOf(now), counts)
        val stream = file.startWrite()
        try {
          stream.write(LocalCounterDays.encode(updated).toByteArray(Charsets.UTF_8))
          file.finishWrite(stream)
        } catch (error: Exception) {
          file.failWrite(stream)
          throw error
        }
      }
    }.isSuccess
    if (!written) LocalCounters.restore(counts)
  }

  companion object {
    const val FILE_NAME = "local-counters.json"
    private const val FLUSH_SECONDS = 60L
    private val lock = Any()
    @Volatile private var started = false
    private val writer by lazy {
      Executors.newSingleThreadScheduledExecutor { Thread(it, "insto-counters").apply { isDaemon = true } }
    }

    fun start(context: Context) {
      if (started) return
      started = true
      val store = LocalCountersStore(context)
      writer.scheduleWithFixedDelay({ store.flush() }, FLUSH_SECONDS, FLUSH_SECONDS, TimeUnit.SECONDS)
    }

    fun dayOf(millis: Long): String = SimpleDateFormat("yyyy-MM-dd", Locale.ROOT).format(Date(millis))
  }
}
