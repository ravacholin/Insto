package com.example.ai

import org.json.JSONObject

/**
 * Centro de modelos de IA (docs/MODELOS-IA.md): the one place that names every model Insto may ask, what each one can
 * do and how a profile turns into the models a function actually uses. Model ids written anywhere else are a bug: the
 * clients ask [AiModelCenter.plan] on every call, so a change in Ajustes applies to the next request without
 * restarting Insto.
 *
 * Pure Kotlin: no Android, no network, no clock. Tested in the JVM.
 */
enum class AiProvider(val label: String, val remote: Boolean) {
  GEMINI("Gemini", true),
  GROQ("Groq", true),
  /** Runs on the phone: the local rules and the offline recognizer. Never uploads anything. */
  PHONE("Teléfono", false),
}

/** A reasoning level as the provider names it on the wire (Gemini `thinkingLevel`, Groq `reasoning_effort`). */
enum class AiReasoning(val id: String, val label: String) {
  MINIMAL("minimal", "Mínimo"),
  LOW("low", "Bajo"),
  MEDIUM("medium", "Medio"),
  HIGH("high", "Alto"),
  /** Gemini Helium only. Google warns it can exhaust the output budget on simple prompts such as JSON extraction. */
  XHIGH("xhigh", "Muy alto");

  /**
   * The output budget of a request whose [base] was sized for the least reasoning: Gemini counts the thinking in the
   * same `maxOutputTokens`, so a higher level gets room for it instead of an interrupted answer.
   */
  fun outputTokens(base: Int): Int = minOf(MAX_OUTPUT_TOKENS, when (this) {
    MINIMAL, LOW -> base
    MEDIUM -> base * 2
    HIGH -> base * 4
    XHIGH -> base * 8
  })

  companion object {
    /** The default output limit per request of the Gemini models in the catalog. */
    const val MAX_OUTPUT_TOKENS = 65_536

    fun of(id: String?): AiReasoning? = entries.firstOrNull { it.id == id }

    /** [base] for the wire level [thinkingLevel] (unknown: [base]). */
    fun outputTokens(thinkingLevel: String?, base: Int): Int = of(thinkingLevel)?.outputTokens(base) ?: base
  }
}

/**
 * What Insto uses a model for. [sharesCallWith]: the function is answered by the same request as another one, so it is
 * configured there (Decisions classifies and routes in one call; splitting it is a later step of the plan).
 * [safety]: part of the checks before an effect; no profile and no manual choice can switch it off.
 */
enum class AiFunction(val id: String, val label: String, val summary: String, val safety: Boolean = false) {
  CLASSIFICATION("classification", "Clasificación de intenciones",
    "Decide si un pedido nuevo es una acción del teléfono, una consulta o una tarea."),
  ROUTING("routing", "Enrutamiento",
    "Elige si el pedido lo resuelve Insto, va a ChatGPT o a tu agente."),
  EXTRACTION("extraction", "Extracción de parámetros",
    "Lee horas, contactos, textos y demás datos de una orden."),
  VERIFICATION("verification", "Verificación semántica",
    "Confirma que la orden elegida es lo que pediste antes de prepararla.", safety = true),
  COMPLEX("complex", "Pedidos complejos",
    "Interpreta pedidos de varios pasos o con un borrador en curso."),
  ALTERNATIVE("alternative", "Interpretación alternativa",
    "Segunda opinión cuando la interpretación principal no responde."),
  REWRITE("rewrite", "Reescritura de dictados",
    "Trabaja el texto dictado cuando tocás «IA»."),
  CONTEXT("context", "Contexto e imágenes",
    "Lee lo que compartís o capturás, solo cuando lo autorizás."),
  FILE_TRANSCRIPTION("files", "Transcripción de archivos",
    "Convierte grabaciones y audios compartidos en texto."),
  LIVE_TRANSCRIPTION("live", "Reconocimiento en directo",
    "Transcribe mientras hablás."),
  OFFLINE_RECOGNITION("offline", "Reconocimiento offline",
    "Transcribe en el teléfono, sin conexión.");

  val sharesCallWith: AiFunction? get() = if (this == ROUTING) CLASSIFICATION else null

  /** Whether its models are text models chosen here (true) or a recognizer chain kept in Transcripción (false). */
  val speech: Boolean get() = this == FILE_TRANSCRIPTION || this == LIVE_TRANSCRIPTION || this == OFFLINE_RECOGNITION

  companion object {
    fun of(id: String?): AiFunction? = entries.firstOrNull { it.id == id }
  }
}

/**
 * One model. [functions] is the whole truth about compatibility: a model is offered, planned and accepted from a
 * backup only for those. [reasoning] lists the levels the model accepts, in order; empty when it takes none.
 * [free]: usable with the provider's free tier, the only kind a default may name.
 */
data class AiModel(
  val id: String,
  val label: String,
  val provider: AiProvider,
  val functions: Set<AiFunction>,
  val reasoning: List<AiReasoning> = emptyList(),
  val defaultReasoning: AiReasoning? = reasoning.firstOrNull(),
  val free: Boolean = true,
) {
  fun accepts(level: AiReasoning?): Boolean = level == null && reasoning.isEmpty() || level in reasoning
  /** [level] when this model accepts it, otherwise its own default. */
  fun reasoningFor(level: AiReasoning?): AiReasoning? = level?.takeIf { it in reasoning } ?: defaultReasoning
}

object AiModelCatalog {
  private val gemini = listOf(AiReasoning.MINIMAL, AiReasoning.LOW, AiReasoning.MEDIUM, AiReasoning.HIGH)
  private val gptOss = listOf(AiReasoning.LOW, AiReasoning.MEDIUM, AiReasoning.HIGH)

  val DECISION_2 = AiModel("gemini-decision-2", "Gemini Decision 2", AiProvider.GEMINI,
    setOf(AiFunction.CLASSIFICATION, AiFunction.ROUTING))
  val DECISION_1 = AiModel("gemini-decision-1", "Gemini Decision 1", AiProvider.GEMINI,
    setOf(AiFunction.CLASSIFICATION, AiFunction.ROUTING))
  val FLASH_LITE_35 = AiModel("gemini-3.5-flash-lite", "Gemini 3.5 Flash-Lite", AiProvider.GEMINI,
    setOf(AiFunction.EXTRACTION, AiFunction.COMPLEX, AiFunction.REWRITE, AiFunction.CONTEXT), gemini)
  val FLASH_LITE_31 = AiModel("gemini-3.1-flash-lite", "Gemini 3.1 Flash-Lite", AiProvider.GEMINI,
    setOf(AiFunction.EXTRACTION, AiFunction.COMPLEX, AiFunction.REWRITE, AiFunction.CONTEXT), gemini)
  /**
   * Gemini Helium (stable, Gemini API free and paid tiers; verified 21/12/2026 on aistudio.google.com/docs/models/
   * gemini-helium, /docs/whats-new-gemini-helium, /docs/thinking and /docs/pricing). Google's successor of Gemini 4
   * Hydrogen, which it replaces here ([RETIRED]). Reads text, images, audio, video and PDF; structured output. Thinking
   * levels minimal, low, medium, high and xhigh; Google's default is high, so every request names its level
   * explicitly. Offered at «Mínimo» by default, the fastest it accepts: Insto is interactive. Not a recommended
   * default of any function until measured against 3.5 Flash-Lite (Laboratorio, «Comparación de extracción»).
   */
  val HELIUM = AiModel("gemini-helium", "Gemini Helium", AiProvider.GEMINI,
    setOf(AiFunction.EXTRACTION, AiFunction.COMPLEX, AiFunction.REWRITE, AiFunction.CONTEXT),
    listOf(AiReasoning.MINIMAL, AiReasoning.LOW, AiReasoning.MEDIUM, AiReasoning.HIGH, AiReasoning.XHIGH),
    defaultReasoning = AiReasoning.MINIMAL)
  val GPT_OSS_20B = AiModel("openai/gpt-oss-20b", "GPT-OSS 20B (Groq)", AiProvider.GROQ,
    setOf(AiFunction.VERIFICATION, AiFunction.ALTERNATIVE, AiFunction.REWRITE), gptOss)
  val GEMINI_TRANSCRIBE = AiModel("gemini-transcribe-1", "Gemini Transcribe 1", AiProvider.GEMINI,
    setOf(AiFunction.FILE_TRANSCRIPTION))
  val WHISPER_TURBO = AiModel("whisper-large-v3-turbo", "Whisper Large V3 Turbo (Groq)", AiProvider.GROQ,
    setOf(AiFunction.FILE_TRANSCRIPTION))
  val WHISPER_V3 = AiModel("whisper-large-v3", "Whisper Large V3 (Groq)", AiProvider.GROQ,
    setOf(AiFunction.FILE_TRANSCRIPTION))
  val GEMINI_LIVE = AiModel("gemini-transcribe-live-1", "Gemini Transcribe Live 1", AiProvider.GEMINI,
    setOf(AiFunction.LIVE_TRANSCRIPTION))
  val VOSK = AiModel("vosk-es", "Reconocedor local (Vosk)", AiProvider.PHONE,
    setOf(AiFunction.FILE_TRANSCRIPTION, AiFunction.OFFLINE_RECOGNITION))
  /** The phone's own parser and rules. It always runs first; as the only model of a function, nothing is uploaded. */
  val PHONE_RULES = AiModel("insto-local", "Reglas del teléfono", AiProvider.PHONE,
    setOf(AiFunction.CLASSIFICATION, AiFunction.ROUTING, AiFunction.EXTRACTION, AiFunction.COMPLEX))

  val models: List<AiModel> = listOf(DECISION_2, DECISION_1, FLASH_LITE_35, FLASH_LITE_31, HELIUM, GPT_OSS_20B,
    GEMINI_TRANSCRIBE, WHISPER_TURBO, WHISPER_V3, GEMINI_LIVE, VOSK, PHONE_RULES)

  fun model(id: String?): AiModel? = models.firstOrNull { it.id == id }

  /**
   * Models no request may name any more, by id, with the model that takes their place and the label they had. Read
   * only to migrate a saved choice ([sanitize]: a configuration, a backup, an older version) and to name a retired
   * model in history and diagnostics ([label]); [model] never returns one, so nothing plans or sends it.
   */
  data class Retired(val label: String, val replacement: AiModel)

  val RETIRED: Map<String, Retired> = mapOf(
    // Replaced by Helium on 21/12/2026: same functions, and every level Hydrogen accepted (low…xhigh) Helium accepts.
    "gemini-4-hydrogen" to Retired("Gemini 4 Hydrogen", HELIUM),
  )

  /** [id], or the model that replaced it when it was retired: a saved choice survives the change of catalog. */
  fun current(id: String?): String? = RETIRED[id]?.replacement?.id ?: id

  /** What to show for a model id, also for a retired one that history or diagnostics still name. */
  fun label(id: String?): String? = model(id)?.label ?: RETIRED[id]?.label ?: id

  /** The models a function may use, in the order the settings show them. */
  fun compatible(function: AiFunction): List<AiModel> = models.filter { function in it.functions }

  /** The models a function may fall back to after [primary]: compatible, different, and never back to the phone rules. */
  fun fallbacks(function: AiFunction, primary: AiModel): List<AiModel> =
    compatible(function).filter { it != primary && it != PHONE_RULES }

  /**
   * The recommended choice of each function (Automático). Only free providers, and exactly the models Insto used
   * before the center existed, so nothing changes for whoever never opens it.
   */
  fun recommended(function: AiFunction): AiFunctionChoice = when (function) {
    AiFunction.CLASSIFICATION, AiFunction.ROUTING -> AiFunctionChoice(DECISION_2.id, DECISION_1.id, true, null)
    AiFunction.EXTRACTION, AiFunction.COMPLEX ->
      AiFunctionChoice(FLASH_LITE_35.id, FLASH_LITE_31.id, true, AiReasoning.MINIMAL)
    AiFunction.VERIFICATION, AiFunction.ALTERNATIVE -> AiFunctionChoice(GPT_OSS_20B.id, null, false, AiReasoning.LOW)
    AiFunction.REWRITE -> AiFunctionChoice(FLASH_LITE_35.id, GPT_OSS_20B.id, true, AiReasoning.MINIMAL)
    AiFunction.CONTEXT -> AiFunctionChoice(FLASH_LITE_35.id, FLASH_LITE_31.id, false, AiReasoning.MINIMAL)
    AiFunction.FILE_TRANSCRIPTION -> AiFunctionChoice(GEMINI_TRANSCRIBE.id, WHISPER_TURBO.id, true, null)
    AiFunction.LIVE_TRANSCRIPTION -> AiFunctionChoice(GEMINI_LIVE.id, null, false, null)
    AiFunction.OFFLINE_RECOGNITION -> AiFunctionChoice(VOSK.id, null, false, null)
  }

  /**
   * [choice] made valid for [function]: an unknown or incompatible primary is the recommended one, an incompatible
   * fallback is dropped, the reasoning is one the primary accepts. Whatever a backup, an old version or a damaged value
   * says, nothing outside the catalog reaches a client.
   */
  fun sanitize(function: AiFunction, choice: AiFunctionChoice?): AiFunctionChoice {
    val recommended = recommended(function)
    // No manual choice: the recommended one, fallback included.
    if (choice == null) return recommended
    // A retired model becomes its replacement, keeping the fallback and the reasoning when the replacement accepts it.
    val primary = model(current(choice.primary))?.takeIf { function in it.functions } ?: checkNotNull(model(recommended.primary))
    val fallback = model(current(choice.fallback))?.takeIf { it in fallbacks(function, primary) }
    val enabled = choice.fallbackEnabled && fallback != null
    return AiFunctionChoice(primary.id, fallback?.id, enabled, primary.reasoningFor(choice.reasoning))
  }
}

/** One function's manual choice (Personalizado). [reasoning] applies to the primary, and to the fallback if it accepts it. */
data class AiFunctionChoice(
  val primary: String,
  val fallback: String?,
  val fallbackEnabled: Boolean,
  val reasoning: AiReasoning?,
)

/** The profiles of Ajustes › Voz e IA › Modelos de IA. */
enum class AiProfile(val id: String, val label: String, val description: String) {
  AUTO("auto", "Automático (recomendado)",
    "Insto elige el modelo de cada función según la tarea, la disponibilidad y la latencia."),
  /**
   * The recommended models, with more semantic help when Insto doubts (docs/INTERPRETACION-HIBRIDA.md, «Etapa 3»):
   * up to two reconsiderations per request and a Decisions review of plans with several steps. More requests to
   * Decisions, never lower thresholds and never more permissions.
   */
  SMART("smart", "Inteligente",
    "Como Automático, y cuando duda vuelve a leer el pedido con preguntas especializadas y revisa los planes de " +
      "varios pasos. Hace más consultas a Gemini Decisions."),
  FAST("fast", "Rápido",
    "Prioriza el teléfono y los modelos más rápidos, con el menor razonamiento y sin segundas opiniones."),
  LOCAL_ONLY("local", "Solo local",
    "Nada sale del teléfono hacia servicios de IA. Lo que necesita un modelo remoto queda sin hacer."),
  CUSTOM("custom", "Personalizado",
    "Elegís modelo, respaldo y razonamiento de cada función.");

  /**
   * The extra specialized questions one request may ask Decisions when it doubts (a reconsideration, a plan review;
   * [com.example.phone.RecoveryBudget]): none in Rápido («sin segundas opiniones») and Solo local, two in Inteligente.
   */
  val semanticBudget: Int get() = when (this) {
    SMART -> 2
    FAST, LOCAL_ONLY -> 0
    AUTO, CUSTOM -> 1
  }

  /** Whether Decisions reviews plans of several steps ([com.example.phone.PlanReview]); only Inteligente. */
  val reviewsPlans: Boolean get() = this == SMART

  companion object {
    fun of(id: String?): AiProfile? = entries.firstOrNull { it.id == id }
  }
}

/**
 * How Gemini Decisions is asked (docs/DECISIONS-MULTIDIMENSIONAL.md). [CLASSIC], the default, asks one category and
 * one «unconditional» question, as Insto always did. [MULTIDIMENSIONAL] (experimental) asks, in the same single HTTP
 * request, independent questions about the destination, the intent and the request's shape, and a deterministic policy
 * in Kotlin combines them ([com.example.phone.MultidimensionalPolicy]). Both answer the same contract downstream, so
 * the thresholds, the verification and the confirmations are the same for both.
 */
enum class DecisionsArchitecture(val id: String, val label: String, val description: String) {
  CLASSIC("classic", "Clásica",
    "Una categoría y una pregunta de seguridad por pedido. Es la arquitectura probada."),
  MULTIDIMENSIONAL("multidimensional", "Multidimensional experimental",
    "En la misma consulta, preguntas independientes sobre destino, intención, prohibiciones, condiciones, pasos y " +
      "contexto, combinadas en el teléfono. Experimental: comparala en el Laboratorio antes de usarla.");

  companion object {
    fun of(id: String?): DecisionsArchitecture? = entries.firstOrNull { it.id == id }
  }
}

/**
 * What the person saved. [explicit]: false when nothing was saved yet and the profile was inferred from older
 * settings; the first change in the center makes it true.
 */
data class AiModelConfig(
  val profile: AiProfile = AiProfile.AUTO,
  val custom: Map<AiFunction, AiFunctionChoice> = emptyMap(),
  val explicit: Boolean = false,
  /** How Decisions is asked; travels with the request ([AiRequestConfig]) like the models. */
  val decisionsArchitecture: DecisionsArchitecture = DecisionsArchitecture.CLASSIC,
) {
  fun choice(function: AiFunction): AiFunctionChoice = AiModelCatalog.sanitize(function, custom[function])

  /** The architecture changes alone: the profile and the manual choices stay as they are. */
  fun withArchitecture(architecture: DecisionsArchitecture): AiModelConfig =
    copy(decisionsArchitecture = architecture, explicit = true)

  fun withChoice(function: AiFunction, choice: AiFunctionChoice): AiModelConfig =
    copy(profile = AiProfile.CUSTOM, custom = custom + (function to AiModelCatalog.sanitize(function, choice)), explicit = true)

  /** The stored form: profile and the sanitized manual choices, by stable ids. */
  fun encode(): String = JSONObject().put("v", 1).put("profile", profile.id).apply {
    // Written only when it is not the default, so a configuration that never chose it reads exactly as before.
    if (decisionsArchitecture != DecisionsArchitecture.CLASSIC) put("decisionsArchitecture", decisionsArchitecture.id)
  }.put("functions", JSONObject().apply {
    custom.keys.sortedBy { it.ordinal }.forEach { function ->
      val c = choice(function)
      put(function.id, JSONObject().put("primary", c.primary).put("fallbackEnabled", c.fallbackEnabled).apply {
        c.fallback?.let { put("fallback", it) }
        c.reasoning?.let { put("reasoning", it.id) }
      })
    }
  }).toString()

  companion object {
    /** Whether [text] is a configuration a backup may carry: a JSON object of at most 8 KiB with a known profile. */
    fun valid(text: String): Boolean = text.length <= 8_192 &&
      runCatching { AiProfile.of(JSONObject(text).getString("profile")) != null }.getOrDefault(false)

    /**
     * Reads [text]; damaged or unknown parts read as the recommended configuration, never as an error. [legacyCustom]
     * is the profile of an installation that never saved one: Personalizado when it had chosen a recognizer or a
     * Whisper model by hand (so an update changes nothing), Automático otherwise.
     */
    fun decode(text: String?, legacyCustom: Boolean = false): AiModelConfig {
      if (text.isNullOrBlank()) return AiModelConfig(if (legacyCustom) AiProfile.CUSTOM else AiProfile.AUTO)
      val json = runCatching { JSONObject(text) }.getOrNull() ?: return AiModelConfig()
      val functions = json.optJSONObject("functions")
      val custom = buildMap {
        functions?.keys()?.forEach { key ->
          val function = AiFunction.of(key) ?: return@forEach
          val o = functions.optJSONObject(key) ?: return@forEach
          put(function, AiModelCatalog.sanitize(function, AiFunctionChoice(o.optString("primary"),
            o.optString("fallback").takeIf { it.isNotEmpty() }, o.optBoolean("fallbackEnabled"),
            AiReasoning.of(o.optString("reasoning").takeIf { it.isNotEmpty() }))))
        }
      }
      return AiModelConfig(AiProfile.of(json.optString("profile")) ?: AiProfile.AUTO, custom, explicit = true,
        // Missing (every configuration before it existed) or unknown: the classic architecture.
        decisionsArchitecture = DecisionsArchitecture.of(json.optString("decisionsArchitecture")) ?: DecisionsArchitecture.CLASSIC)
    }
  }
}

/** One model of a plan and the reasoning to ask it with. */
data class AiStep(val model: AiModel, val reasoning: AiReasoning?)

/**
 * What a function uses now: [steps] in order (the second only when the first fails), or none with [unavailable] saying
 * why. Speech functions report their plan here too; their chain itself stays in Transcripción.
 */
data class AiPlan(val function: AiFunction, val steps: List<AiStep>, val unavailable: String? = null) {
  val primary: AiModel? get() = steps.firstOrNull()?.model
  val remote: Boolean get() = steps.any { it.model.provider.remote }
  fun models(): List<String> = steps.map { it.model.id }
}

object AiModelPlanner {
  const val LOCAL_ONLY_REASON = "Desactivado en Solo local: necesita un servicio remoto."
  const val FAST_REASON = "Desactivado en Rápido: es una llamada adicional."

  /**
   * The plan of [function] under [config]. Safety functions always keep their model in the profiles that can reach
   * it; Solo local never plans a remote model, whatever was chosen by hand.
   */
  fun plan(function: AiFunction, config: AiModelConfig): AiPlan {
    val owner = function.sharesCallWith ?: function
    return when (config.profile) {
      AiProfile.AUTO, AiProfile.SMART -> steps(owner, AiModelCatalog.recommended(owner), function)
      AiProfile.CUSTOM -> steps(owner, config.choice(owner), function)
      AiProfile.FAST -> fast(owner, function)
      AiProfile.LOCAL_ONLY -> local(owner, function)
    }
  }

  fun all(config: AiModelConfig): List<AiPlan> = AiFunction.entries.map { plan(it, config) }

  private fun steps(owner: AiFunction, raw: AiFunctionChoice, reported: AiFunction): AiPlan {
    val choice = AiModelCatalog.sanitize(owner, raw)
    val primary = checkNotNull(AiModelCatalog.model(choice.primary))
    val list = mutableListOf(AiStep(primary, primary.reasoningFor(choice.reasoning)))
    if (choice.fallbackEnabled) AiModelCatalog.model(choice.fallback)?.let { list += AiStep(it, it.reasoningFor(choice.reasoning)) }
    return AiPlan(reported, list)
  }

  /** Rápido: the recommended models, the lowest reasoning each accepts, and no second opinion (never a safety check). */
  private fun fast(owner: AiFunction, reported: AiFunction): AiPlan {
    if (owner == AiFunction.ALTERNATIVE) return AiPlan(reported, emptyList(), FAST_REASON)
    val recommended = AiModelCatalog.recommended(owner)
    val primary = checkNotNull(AiModelCatalog.model(recommended.primary))
    return steps(owner, recommended.copy(reasoning = primary.reasoning.firstOrNull()), reported)
  }

  /** Solo local: only phone models; a function without one is unavailable and says so. */
  private fun local(owner: AiFunction, reported: AiFunction): AiPlan {
    val phone = AiModelCatalog.compatible(owner).firstOrNull { !it.provider.remote }
      ?: return AiPlan(reported, emptyList(), LOCAL_ONLY_REASON)
    return AiPlan(reported, listOf(AiStep(phone, null)))
  }
}
