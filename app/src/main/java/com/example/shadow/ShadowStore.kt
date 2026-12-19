package com.example.shadow

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import com.example.phone.DurableFiles
import java.io.File
import org.json.JSONObject

/**
 * The shadow mode's files, in `noBackupFilesDir`: never the network, Android's backup or the app's backup file. The
 * records are deleted with [clear], kept at most 30 days and 500 records ([ShadowRecords.retain]).
 */
class ShadowStore internal constructor(private val dir: File, private val clock: () -> Long = System::currentTimeMillis) : ShadowLedger {
  private val settingsFile = File(dir, SETTINGS_FILE)
  private val dayFile = File(dir, DAY_FILE)
  private val recordsFile = File(dir, RECORDS_FILE)
  private val lock = Any()

  override fun settings(): ShadowSettings = synchronized(lock) {
    ShadowSettings.decode(settingsFile.takeIf { it.isFile }?.readText())
  }

  override fun saveSettings(settings: ShadowSettings) = synchronized(lock) {
    DurableFiles.writeAtomically(settingsFile, ShadowSettings.encode(settings))
  }

  override fun day(day: String): ShadowDay = synchronized(lock) {
    runCatching {
      val o = JSONObject(dayFile.readText())
      ShadowDay(o.getString("day"), o.getInt("runs"), o.getInt("tokens")).takeIf { it.day == day }
    }.getOrNull() ?: ShadowDay(day)
  }

  override fun saveDay(day: ShadowDay) = synchronized(lock) {
    DurableFiles.writeAtomically(dayFile, JSONObject().put("day", day.day).put("runs", day.runs).put("tokens", day.tokens).toString())
  }

  override fun records(): List<ShadowRecord> = synchronized(lock) {
    ShadowRecords.retain(ShadowRecords.decode(recordsFile.takeIf { it.isFile }?.readText()), clock())
  }

  private fun write(records: List<ShadowRecord>) {
    if (records.isEmpty()) DurableFiles.delete(recordsFile)
    else DurableFiles.writeAtomically(recordsFile, ShadowRecords.encode(ShadowRecords.retain(records, clock())))
  }

  override fun add(record: ShadowRecord) = synchronized(lock) { write(records() + record) }

  override fun review(id: String, verdict: ShadowVerdict?) = synchronized(lock) {
    write(records().map { if (it.id == id) it.copy(verdict = verdict) else it })
  }

  @Volatile private var generation = 0L

  override fun generation(): Long = generation

  override fun clear() = synchronized(lock) {
    generation++
    DurableFiles.delete(recordsFile)
    DurableFiles.delete(dayFile)
    Unit
  }

  override fun settle(generation: Long, day: String, reserved: Int, tokens: Int, record: ShadowRecord?): Boolean =
    synchronized(lock) {
      if (generation != this.generation) return@synchronized false
      val stored = day(day)
      // day(day) is a fresh, empty day when the stored one is another: then today's file is not touched.
      if (dayFile.isFile && stored.runs > 0) saveDay(stored.copy(tokens = maxOf(0, stored.tokens - reserved + tokens)))
      record?.let(::add)
      true
    }

  companion object {
    const val SETTINGS_FILE = "shadow-settings.json"
    const val DAY_FILE = "shadow-day.json"
    const val RECORDS_FILE = "shadow-records.json"
    @Volatile private var instance: ShadowStore? = null

    fun of(context: Context): ShadowStore = instance ?: synchronized(this) {
      instance ?: ShadowStore(context.applicationContext.noBackupFilesDir).also { instance = it }
    }

    /**
     * Installs the runner at process start. It costs nothing while the mode is off: the gate reads the settings and
     * returns before any call.
     */
    fun install(context: Context, scope: kotlinx.coroutines.CoroutineScope) {
      val app = context.applicationContext
      val store = of(app)
      val key = { runCatching { com.example.phone.GeminiSettings(app).readKey() }.getOrNull() }
      ShadowDecisions.runner = ShadowRunner(store, scope, online = { online(app) }, classify = { text ->
        // The primary model, the multidimensional architecture, no fallback: one request at most.
        com.example.phone.GeminiDecisionsClient.pinned(key, com.example.phone.DecisionsModels.PRIMARY,
          architecture = com.example.ai.DecisionsArchitecture.MULTIDIMENSIONAL).classifyDetailed(text)
      })
    }

    private fun online(context: Context): Boolean {
      val manager = context.getSystemService(ConnectivityManager::class.java) ?: return false
      val capabilities = manager.getNetworkCapabilities(manager.activeNetwork) ?: return false
      return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
  }
}
