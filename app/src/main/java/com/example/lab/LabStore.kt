package com.example.lab

import android.content.Context
import com.example.phone.DecisionClassifier
import com.example.phone.DecisionsModels
import com.example.phone.DurableFiles
import com.example.phone.GeminiDecisionsClient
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
  const val NAMES = "Gemini (Decisions y extracción) y Groq (verificación y respaldo)"

  fun available(context: Context): Boolean = runCatching { GeminiSettings(context).isEnabled() }.getOrDefault(false)

  fun build(context: Context): LabSimulator.Providers {
    val app = context.applicationContext
    val geminiKey = { runCatching { GeminiSettings(app).readKey() }.getOrNull() }
    val groq = GroqIntentVerifier({ runCatching { GroqKeyStore(app).readValue() }.getOrNull() })
    // The production client, exactly as the panel builds it: the center's plan (docs/MODELOS-IA.md), not the
    // pre-center mode alone. Its circuits and model memory are the simulation's while the Lab runs (Simulation).
    val decisions = GeminiSettings(app).decisionsClient()
    return LabSimulator.Providers(NAMES, online = true, classifier = DecisionClassifier { decisions.classify(it) },
      extractor = StructuredCommandClient(geminiKey), verifier = groq, fallback = groq)
  }

  /** What the Decision 1 / Decision 2 comparison's dialog names, with how many requests it sends. */
  fun comparisonDisclosure(phrases: Int): String =
    "Se envían $phrases frases de prueba de Insto (no tus pedidos) a ${DecisionsModels.COMPATIBILITY} (clásica), a " +
      "${DecisionsModels.PRIMARY} (clásica) y a ${DecisionsModels.PRIMARY} (multidimensional): ${phrases * ARCHITECTURES.size} " +
      "pedidos a Gemini Decisions con tu clave, uno por frase y variante, que pueden consumir cuota. Solo clasifica: no " +
      "se ejecuta, no se envía ni se guarda nada."

  /** The variants the comparison asks, in order: the same phrases, the same key, one request each. */
  val ARCHITECTURES: List<Pair<String, com.example.ai.DecisionsArchitecture>> = listOf(
    DecisionsModels.COMPATIBILITY to com.example.ai.DecisionsArchitecture.CLASSIC,
    DecisionsModels.PRIMARY to com.example.ai.DecisionsArchitecture.CLASSIC,
    DecisionsModels.PRIMARY to com.example.ai.DecisionsArchitecture.MULTIDIMENSIONAL,
  )

  fun variantName(model: String, architecture: com.example.ai.DecisionsArchitecture): String =
    "${com.example.ai.AiModelCatalog.model(model)?.label ?: model} · ${architecture.label.lowercase()}"

  /**
   * Decision 1 and Decision 2 classic and Decision 2 multidimensional, each pinned (no fallback between them), for
   * [DecisionsModelComparison]. Only after the
   * person authorized it in the dialog that shows [comparisonDisclosure].
   */
  fun decisionsModels(context: Context): List<DecisionsModelComparison.Model> {
    val app = context.applicationContext
    val geminiKey = { runCatching { GeminiSettings(app).readKey() }.getOrNull() }
    return ARCHITECTURES.map { (model, architecture) ->
      val client = GeminiDecisionsClient.pinned(geminiKey, model, architecture = architecture)
      DecisionsModelComparison.Model(variantName(model, architecture)) { text ->
        client.classifyDetailed(text).let { DecisionsModelComparison.Classified(it.decision, it.requests, it.notes) }
      }
    }
  }
}
