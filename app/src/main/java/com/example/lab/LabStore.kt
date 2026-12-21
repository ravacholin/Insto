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

  /** The variants of «Comparación de arquitecturas»: Decision 2 classic and multidimensional, Decision 1 only if asked. */
  fun architectures(includeDecision1: Boolean) = if (includeDecision1) ARCHITECTURES else ARCHITECTURES.drop(1)

  /** What «Comparación de arquitecturas» sends, said before anything is sent. */
  fun architectureDisclosure(kind: ArchitectureComparison.Kind, includeDecision1: Boolean, remaining: Int? = null): String {
    val variants = architectures(includeDecision1)
    val total = remaining ?: (kind.cases.size * variants.size)
    return "${kind.label}: ${kind.cases.size} frases de prueba de Insto (no tus pedidos) a " +
      variants.joinToString(", ") { (m, a) -> variantName(m, a) } + ". Son $total pedidos a Gemini Decisions con tu " +
      "clave, uno por frase y variante, que pueden consumir cuota. Podés cancelar y reanudar sin repetir lo ya " +
      "respondido. Va a un ritmo limitado para no pasar la cuota por minuto de Google: la prueba rápida tarda unos " +
      "minutos y la completa, cerca de una hora, con la pantalla encendida. Solo clasifica: no se ejecuta, no se " +
      "envía ni se guarda ningún pedido tuyo."
  }

  fun architectureModels(context: Context, includeDecision1: Boolean): List<DecisionsModelComparison.Model> {
    val app = context.applicationContext
    val geminiKey = { runCatching { GeminiSettings(app).readKey() }.getOrNull() }
    return architectures(includeDecision1).map { (model, architecture) ->
      val client = GeminiDecisionsClient.pinned(geminiKey, model, architecture = architecture)
      DecisionsModelComparison.Model(variantName(model, architecture)) { text ->
        client.classifyDetailed(text).let { DecisionsModelComparison.Classified(it.decision, it.requests, it.notes) }
      }
    }
  }

  /** The schema a variant's answers were given under, for [ThresholdCalibration]. */
  fun schemaOf(variant: String): String =
    if (variant.endsWith(com.example.ai.DecisionsArchitecture.MULTIDIMENSIONAL.label.lowercase()))
      com.example.phone.DecisionsDimensions.VERSION else "clásico"

  fun variantName(model: String, architecture: com.example.ai.DecisionsArchitecture): String =
    "${com.example.ai.AiModelCatalog.label(model) ?: model} · ${architecture.label.lowercase()}"

  /**
   * Decision 1 and Decision 2 classic and Decision 2 multidimensional, each pinned (no fallback between them), for
   * [DecisionsModelComparison]. Only after the
   * person authorized it in the dialog that shows [comparisonDisclosure].
   */
  fun decisionsModels(context: Context): List<DecisionsModelComparison.Model> = architectureModels(context, includeDecision1 = true)

  /** The models «Comparación de extracción» asks, in order: today's recommended one and Helium. */
  val EXTRACTION_MODELS = listOf(com.example.ai.AiModelCatalog.FLASH_LITE_35, com.example.ai.AiModelCatalog.HELIUM)

  /** What «Comparación de extracción» sends, said before anything is sent. */
  fun extractionDisclosure(helium: com.example.ai.AiReasoning, phrases: Int = ExtractionModelComparison.CORPUS.size): String =
    "Se envían $phrases frases de prueba de Insto (no tus pedidos), con el mismo contexto, a " +
      "${com.example.ai.AiModelCatalog.FLASH_LITE_35.label} (razonamiento mínimo) y a " +
      "${com.example.ai.AiModelCatalog.HELIUM.label} (razonamiento ${helium.label.lowercase()}): " +
      "${phrases * EXTRACTION_MODELS.size} pedidos a Gemini con tu clave, sin respaldo entre ellos, que pueden " +
      "consumir cuota. Va a un ritmo de 15 pedidos por minuto. Solo extrae: no se ejecuta, no se envía ni se guarda nada."

  /**
   * The production extraction client ([StructuredCommandClient]) once per model, each pinned through the request's
   * own configuration ([com.example.ai.AiRequestConfig]): the same plan, timeouts, circuits and parser as the panel,
   * without a fallback between the two. 3.5 Flash-Lite at its recommended level, Helium at [helium].
   */
  fun extractionModels(context: Context, helium: com.example.ai.AiReasoning = com.example.ai.AiReasoning.MINIMAL):
    List<ExtractionModelComparison.Model> {
    val app = context.applicationContext
    val client = StructuredCommandClient({ runCatching { GeminiSettings(app).readKey() }.getOrNull() })
    return EXTRACTION_MODELS.map { model ->
      val level = if (model == com.example.ai.AiModelCatalog.HELIUM) helium else com.example.ai.AiReasoning.MINIMAL
      val config = pinnedExtraction(model, level)
      ExtractionModelComparison.Model("${model.label} · ${level.label.lowercase()}") { request ->
        kotlinx.coroutines.withContext(com.example.ai.AiRequestConfig(config)) { client.interpret(request) }
      }
    }
  }

  /** Extraction and complex requests on [model] alone, at [level]: what one side of the comparison asks. */
  fun pinnedExtraction(model: com.example.ai.AiModel, level: com.example.ai.AiReasoning): com.example.ai.AiModelConfig {
    val choice = com.example.ai.AiFunctionChoice(model.id, null, false, level)
    return com.example.ai.AiModelConfig(com.example.ai.AiProfile.CUSTOM, mapOf(
      com.example.ai.AiFunction.EXTRACTION to choice, com.example.ai.AiFunction.COMPLEX to choice), explicit = true)
  }

}

/** The progress of «Comparación de arquitecturas», kept so a cancelled run resumes: numbers only, no phrase of yours. */
object ArchitectureRunFile {
  private fun file(context: Context) = File(context.applicationContext.noBackupFilesDir, "architecture-run.json")

  fun read(context: Context): ArchitectureComparison.Progress? =
    file(context).takeIf { it.isFile }?.let { runCatching { ArchitectureComparison.decode(it.readText()) }.getOrNull() }

  fun write(context: Context, progress: ArchitectureComparison.Progress) =
    DurableFiles.writeAtomically(file(context), ArchitectureComparison.encode(progress))

  fun delete(context: Context) { DurableFiles.delete(file(context)) }
}
