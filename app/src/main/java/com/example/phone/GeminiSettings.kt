package com.example.phone

import android.content.Context
import com.example.speech.GroqKeyStore
import com.example.speech.StoredKey
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/** Personal credentials and activation never enter the APK, preferences backup, or logs. */
class GeminiSettings internal constructor(directory: File, private val keys: GroqKeyStore) {
  constructor(context: Context) : this(context.noBackupFilesDir, GroqKeyStore(context, "gemini"))

  private val cacheKey = directory.path
  private val localChoice = File(directory, "gemini-local-choice")
  private val enabled = File(directory, "gemini-enabled")
  /** Absent (every installation before Decision 2, and the default): [DecisionsModelMode.AUTO]. */
  private val decisionsModel = File(directory, "gemini-decisions-model")
  /** A usable key, or null when it is missing or unreadable: an unreadable key is never treated as valid. */
  fun readKey(): String? = keys.readValue()
  /** Missing, present or unreadable, for the settings screen. */
  fun keyStatus(): StoredKey.Status = keys.read().status
  /**
   * Whether a usable key is stored. From the process cache when [warmCache] already ran; otherwise the same Keystore
   * read as before, so a missing cache never shows a wrong state, only a slower one.
   */
  fun hasUsableKey(): Boolean = cached()?.keyUsable ?: (readKey() != null)
  fun shouldPromptSetup(): Boolean = GeminiSetupPolicy.shouldPrompt(hasUsableKey(), localChoice.exists())
  fun continueLocally() = changing { DurableFiles.writeSetting(localChoice, "true") }
  fun isEnabled(): Boolean = enabledFlag() && hasUsableKey()
  fun saveKey(value: String) = changing { keys.save(value); setEnabled(true) }
  fun setEnabled(value: Boolean) = changing { DurableFiles.writeSetting(enabled, value.toString()) }
  fun clear() = changing { keys.clear(); if (enabled.exists()) check(DurableFiles.delete(enabled)) }
  /** The stored switch, independent of whether a key exists. For backup and restore only. */
  fun enabledFlag(): Boolean = cached()?.enabled ?: readEnabledFile()
  fun hasLocalChoice(): Boolean = localChoice.exists()
  fun setLocalChoice(value: Boolean) = changing {
    if (value) DurableFiles.writeSetting(localChoice, "true") else if (localChoice.exists()) check(DurableFiles.delete(localChoice))
  }
  /**
   * The Decisions model mode, read on every classification (from the process cache when warm). A missing or damaged
   * file is [DecisionsModelMode.AUTO]: existing installations move to Decision 2 with no step and keep their key.
   */
  fun decisionsMode(): DecisionsModelMode = cached()?.mode ?: readModeFile()
  /** [DecisionsModelMode.AUTO] deletes the file, so the recommended mode is also what a missing file means. */
  fun setDecisionsMode(mode: DecisionsModelMode) = changing {
    DurableFiles.writeSetting(decisionsModel, mode.stored.takeIf { mode != DecisionsModelMode.AUTO })
  }
  /**
   * The production Decisions client (routing, shortcuts, the connection test, the health probe): this key and this
   * mode, both read on every call, so a manual rollback applies to the next request without restarting anything.
   */
  fun decisionsClient(): GeminiDecisionsClient =
    GeminiDecisionsClient(::readKey, mode = { runCatching { decisionsMode() }.getOrDefault(DecisionsModelMode.AUTO) },
      models = { config -> com.example.ai.AiModelCenter.decisionsModels(runCatching { decisionsMode() }.getOrDefault(DecisionsModelMode.AUTO), config) })
  /** Saves a restored key keeping the restored switch, unlike [saveKey], which turns Decisions on. */
  fun restoreKey(value: String) = changing { keys.save(value) }

  /**
   * Computes the two cached facts (a usable key, the switch) once, off the main thread: [InstoApplication] calls it
   * at process start. The decrypted key itself is never kept here. A change made while it runs wins: the result of a
   * computation that started before an invalidation is dropped.
   */
  fun warmCache() {
    val generation = Cache.generation(cacheKey)
    val snapshot = Snapshot(keyUsable = readKey() != null, enabled = readEnabledFile(), mode = readModeFile())
    Cache.store(cacheKey, generation, snapshot)
  }

  private fun readEnabledFile(): Boolean = DurableFiles.readSetting(enabled, false, DurableFiles::flag)
  private fun readModeFile(): DecisionsModelMode =
    DurableFiles.readSetting(decisionsModel, DecisionsModelMode.AUTO, DecisionsModelMode::decode)
  private fun cached(): Snapshot? = Cache.get(cacheKey)
  /** Every write to gemini-key.enc, gemini-enabled, gemini-local-choice or gemini-decisions-model goes through here, even when it fails. */
  private inline fun changing(block: () -> Unit) {
    Cache.invalidate(cacheKey)
    try { block() } finally { Cache.invalidate(cacheKey) }
  }

  internal data class Snapshot(val keyUsable: Boolean, val enabled: Boolean,
    val mode: DecisionsModelMode = DecisionsModelMode.AUTO)

  /** Process-wide, by settings directory, so every [GeminiSettings] instance sees the same values. Volatile reads. */
  internal object Cache {
    private val snapshots = ConcurrentHashMap<String, Snapshot>()
    private val generations = ConcurrentHashMap<String, AtomicLong>()
    private fun counter(key: String) = generations.getOrPut(key) { AtomicLong() }
    fun get(key: String): Snapshot? = snapshots[key]
    fun generation(key: String): Long = counter(key).get()
    fun invalidate(key: String) = synchronized(this) { counter(key).incrementAndGet(); snapshots.remove(key); Unit }
    fun store(key: String, generation: Long, snapshot: Snapshot) = synchronized(this) {
      if (counter(key).get() == generation) snapshots[key] = snapshot
    }
    /** Tests: back to «not computed yet». */
    fun reset() = synchronized(this) { snapshots.clear(); generations.values.forEach { it.incrementAndGet() } }
  }
}
