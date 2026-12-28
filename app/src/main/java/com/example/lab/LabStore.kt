package com.example.lab

import android.content.Context
import com.example.phone.DecisionClassifier
import com.example.phone.DurableFiles
import com.example.phone.GeminiSettings
import com.example.phone.GroqIntentVerifier
import com.example.phone.LocalCounters
import com.example.phone.StructuredCommandClient
import com.example.speech.GroqKeyStore
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Insto Lab's cases on the phone: one JSON file in noBackupFilesDir, written atomically ([DurableFiles], 1.43.0), at
 * most [LabCodec.MAX_CASES] cases and the retention the person chose. Never sent over the network, never in a backup,
 * never copied into learned phrases, habits or memories. Expired cases go at the next read, which the Centro de
 * salud's maintenance already does; nothing runs in the background for it. Call from a background thread.
 */
class LabStore private constructor(private val path: File) {
  private val lock = DurableFiles.lockFor(path)
  private val state = MutableStateFlow<LabState?>(null)
  val updates: StateFlow<LabState?> = state.asStateFlow()

  fun read(now: Long = System.currentTimeMillis()): LabState = synchronized(lock) {
    val stored = state.value ?: DurableFiles.readOrSetAside(path, LabState(), LabCodec::decode)
    val pruned = LabCodec.prune(stored, now)
    if (pruned != stored) runCatching { write(pruned) }
    pruned.also { state.value = it }
  }

  /** Changes the state; false when it could not be written (the change is then not kept). */
  fun update(now: Long = System.currentTimeMillis(), change: (LabState) -> LabState): Boolean = synchronized(lock) {
    val before = read(now)
    val after = LabCodec.prune(change(before), now)
    if (after == before) return@synchronized true
    val ok = runCatching { write(after) }.isSuccess
    if (ok) state.value = after
    ok
  }

  fun save(case: LabCase): Boolean = update { s ->
    s.copy(cases = listOf(case.copy(text = case.text.takeIf { s.keepText })) + s.cases.filter { it.id != case.id })
  }.also { if (it) LocalCounters.add(LocalCounters.Key.LAB_CASE_SAVED) }

  fun delete(ids: Set<String>): Boolean = update { s -> s.copy(cases = s.cases.filter { it.id !in ids }) }

  fun clear(): Boolean = synchronized(lock) {
    val ok = DurableFiles.delete(path)
    if (ok) state.value = LabState()
    ok
  }

  private fun write(value: LabState) {
    if (value == LabState()) DurableFiles.delete(path) else DurableFiles.writeAtomically(path, LabCodec.encode(value))
  }

  companion object {
    const val FILE_NAME = "lab-cases.json"
    @Volatile private var instance: LabStore? = null

    fun of(context: Context): LabStore = instance ?: synchronized(this) {
      instance ?: LabStore(File(context.applicationContext.noBackupFilesDir, FILE_NAME)).also { instance = it }
    }

    fun newId(): String = UUID.randomUUID().toString().replace("-", "").take(16)

    fun version(): String = com.example.BuildConfig.VERSION_NAME
  }
}

/**
 * The real providers for «Interpretación real», built only after the person authorized them in a dialog that names
 * them. Never used by the deterministic replay, never by the normal path of an order. Each call may consume quota:
 * the dialog says so. Interpretation only: nothing is executed.
 */
object LabRealProviders {
  /** The names the authorization dialog shows, in the order they may answer. */
  const val NAMES = "Gemini (interpretación) y Groq (respaldo y verificación)"

  fun available(context: Context): Boolean = runCatching { GeminiSettings(context).isEnabled() }.getOrDefault(false)

  /**
   * What decides who answers, without any key: an evaluation continues only while it stays the same. The profile, the
   * models of every function an interpretation uses, and which providers have a key.
   */
  fun configuration(context: Context): String {
    val app = context.applicationContext
    val config = com.example.ai.AiModelCenter.config()
    val functions = listOf(com.example.ai.AiFunction.EXTRACTION, com.example.ai.AiFunction.COMPLEX, com.example.ai.AiFunction.VERIFICATION,
      com.example.ai.AiFunction.ALTERNATIVE).map { function -> function.id + "=" + com.example.ai.AiModelPlanner.plan(function, config).steps
        .joinToString("+") { "${it.model.id}/${it.reasoning?.id}" } }
    val decisions = "decisions=" + com.example.ai.AiModelCenter.decisionsModels(GeminiSettings(app).decisionsMode(), config).joinToString("+")
    val groq = runCatching { GroqKeyStore(app).readValue() }.getOrNull() != null
    return (listOf(config.profile.id, "gemini=${available(app)}", "groq=$groq", decisions) + functions).joinToString(" ")
  }

  /** [modelFirst]: the path of «IA primero» instead of the classic one. */
  fun build(context: Context, modelFirst: Boolean = com.example.ai.AiModelCenter.config().modelFirst): LabSimulator.Providers {
    val app = context.applicationContext
    val geminiKey = { runCatching { GeminiSettings(app).readKey() }.getOrNull() }
    val groq = GroqIntentVerifier({ runCatching { GroqKeyStore(app).readValue() }.getOrNull() })
    // The production client, exactly as the panel builds it: the center's plan (docs/MODELOS-IA.md), not the
    // pre-center mode alone. Its circuits and model memory are the simulation's while the Lab runs (Simulation).
    val decisions = GeminiSettings(app).decisionsClient()
    return LabSimulator.Providers(NAMES, online = true, classifier = DecisionClassifier { decisions.classify(it) },
      extractor = StructuredCommandClient(geminiKey), verifier = groq, fallback = groq,
      readers = if (modelFirst) listOf(StructuredCommandClient(geminiKey), groq).filter { it.ready() } else emptyList())
  }
}
