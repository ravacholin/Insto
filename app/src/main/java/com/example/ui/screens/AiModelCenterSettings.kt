package com.example.ui.screens

import android.content.Context
import android.content.Intent
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.ai.AiCenterText
import com.example.ai.AiFunction
import com.example.ai.AiFunctionChoice
import com.example.ai.AiFunctionStats
import com.example.ai.AiModelCatalog
import com.example.ai.AiModelCenter
import com.example.ai.AiModelConfig
import com.example.ai.AiModelPlanner
import com.example.ai.AiPlan
import com.example.ai.AiProfile
import com.example.ai.AiSpeech
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.phone.DecisionException
import com.example.ai.AiProbe
import com.example.phone.GeminiSettings
import com.example.phone.InterpretationRequest
import com.example.speech.GroqKeyStore
import com.example.speech.GroqSettingsActivity
import com.example.speech.StoredKey
import com.example.speech.TranscriptionDiagnostics
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import com.example.ui.theme.HorizontalDivider
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.TextButton
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Ajustes › Voz e IA › Modelos de IA (docs/MODELOS-IA.md). Progressive: the profile and what each function uses come
 * first; manual models, fallbacks, reasoning, tests and diagnostics live under «Opciones avanzadas». Nothing here
 * reaches the pill or Inicio, and nothing here can skip a check: the verification has no «off», confirmations and
 * authorizations stay where they are, and Solo local is enforced where the upload happens, not here.
 */
@Composable
internal fun AiModelCenterSection(prefs: AssistantPreferences, message: ((String) -> Unit)? = null) {
  val context = LocalContext.current.applicationContext
  val onMessage: (String) -> Unit = message
    ?: { text -> android.widget.Toast.makeText(context, text, android.widget.Toast.LENGTH_LONG).show() }
  val repository = remember { AssistantPreferencesRepository(context) }
  val scope = rememberCoroutineScope()
  val config = prefs.aiModels
  var readiness by remember { mutableStateOf<AiCenterText.Readiness?>(null) }
  var stats by remember { mutableStateOf(AiFunctionStats.snapshot()) }
  var speech by remember { mutableStateOf(TranscriptionDiagnostics.snapshot()) }
  var advanced by rememberSaveable { mutableStateOf(false) }
  var probing by remember { mutableStateOf<AiFunction?>(null) }
  var probeJob by remember { mutableStateOf<Job?>(null) }
  LifecycleResumeEffect(Unit) {
    val job = scope.launch { readiness = withContext(Dispatchers.IO) { readiness(context) } }
    stats = AiFunctionStats.snapshot()
    speech = TranscriptionDiagnostics.snapshot()
    onPauseOrDispose { job.cancel(); probeJob?.cancel(); probing = null }
  }
  fun save(next: AiModelConfig) = scope.launch {
    try {
      repository.setAiModels(next)
      // The «Modelo de Decisions» saved before the center no longer applies once a choice is saved here.
      withContext(Dispatchers.IO) { runCatching { GeminiSettings(context).setDecisionsMode(com.example.phone.DecisionsModelMode.AUTO) } }
    } catch (_: IOException) { onMessage("No se pudo guardar la configuración de modelos.") }
  }

  SettingsDescription("Elegí cómo decide Insto qué modelo usar en cada tarea. Los cambios valen desde el próximo pedido.")
  SettingsChoices(
    options = AiProfile.entries,
    selected = config.profile,
    onSelect = { profile -> save(config.copy(profile = profile, explicit = true)) },
    label = { it.label },
    description = { it.description },
    itemModifier = { Modifier.testTag("ai_profile_${it.id}") },
  )
  if (config.profile == AiProfile.LOCAL_ONLY)
    SettingsDescription("Ningún pedido, audio ni imagen sale hacia Gemini o Groq. Solo cambia los modelos que usa Insto: " +
      "lo que mandás a ChatGPT o a tu agente sigue llegando a ellos.")

  SettingsGroupHeader("Interpretación")
  SettingsChoices(
    options = listOf(true, false),
    selected = config.modelFirst,
    onSelect = { first -> save(config.copy(modelFirst = first, explicit = true)) },
    label = { if (it) "IA primero" else "Clásica" },
    description = { if (it) "El teléfono resuelve solo lo que entiende completo; el resto lo interpreta un modelo en una llamada y vos confirmás lo que corresponda."
      else "Como hasta la versión 1.98: las reglas del teléfono leen primero y el modelo completa. Opción temporal." },
    itemModifier = { Modifier.testTag(if (it) "interpretation_model_first" else "interpretation_classic") },
  )

  SettingsGroupHeader("Qué usa cada función")
  AiFunction.entries.forEach { function ->
    val plan = plan(function, prefs)
    SettingsDescription("${function.label}: " + if (function.sharesCallWith != null)
      "la misma consulta que ${function.sharesCallWith!!.label.lowercase()}" else AiCenterText.configured(plan))
  }

  TextButton(onClick = { advanced = !advanced }, modifier = Modifier.testTag("ai_models_advanced")) {
    Text(if (advanced) "Ocultar opciones avanzadas" else "Opciones avanzadas")
  }
  if (advanced) {
    AiFunction.entries.forEach { function ->
      HorizontalDivider()
      FunctionDetails(function, prefs, readiness,
        entry = if (function.speech) AiCenterText.speechEntry(function, speech) else stats[function],
        probing = probing,
        onChoice = { choice -> save(config.withChoice(function, choice)) },
        onProbe = {
          probeJob?.cancel()
          probing = function
          probeJob = scope.launch {
            try { onMessage(probe(context, function)) }
            catch (_: TimeoutCancellationException) { onMessage("${function.label}: el modelo tardó demasiado.") }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (failure: DecisionException) { onMessage("${function.label}: ${failure.message}") }
            catch (_: Exception) { onMessage("${function.label}: la prueba no se pudo completar.") }
            finally { probing = null; stats = AiFunctionStats.snapshot() }
          }
        },
      )
    }
    HorizontalDivider()
    TextButton(onClick = { stats = AiFunctionStats.snapshot(); speech = TranscriptionDiagnostics.snapshot() }) {
      Text("Actualizar diagnóstico")
    }
  }
  OutlinedButton(onClick = {
    scope.launch {
      try {
        repository.resetAiModels()
        withContext(Dispatchers.IO) { runCatching { GeminiSettings(context).setDecisionsMode(com.example.phone.DecisionsModelMode.AUTO) } }
        onMessage("Modelos de IA con la configuración recomendada.")
      } catch (_: IOException) { onMessage("No se pudo restaurar la configuración de modelos.") }
    }
  }, modifier = Modifier.testTag("ai_models_reset")) { Text("Restaurar configuración recomendada") }
}

@Composable
private fun FunctionDetails(
  function: AiFunction,
  prefs: AssistantPreferences,
  readiness: AiCenterText.Readiness?,
  entry: AiFunctionStats.Entry?,
  probing: AiFunction?,
  onChoice: (AiFunctionChoice) -> Unit,
  onProbe: () -> Unit,
) {
  val context = LocalContext.current
  val config = prefs.aiModels
  val plan = plan(function, prefs)
  SettingsGroupHeader(function.label)
  SettingsDescription(function.summary)
  function.sharesCallWith?.let { owner ->
    SettingsDescription("Se resuelve en la misma consulta que ${owner.label.lowercase()}: se configura allí.")
    return
  }
  SettingsDescription("Configurado: " + AiCenterText.configured(plan))
  // When the fallback is really asked (docs/MODELOS-IA.md, «Respaldo y plazos»): the same rule the clients apply.
  com.example.ai.AiRecoveryPolicy.describe(plan)?.let { SettingsDescription(it) }
  readiness?.let { SettingsDescription("Estado: " + AiCenterText.availability(plan, it)) }
  SettingsDescription(AiCenterText.diagnostics(entry))
  if (function.safety) SettingsDescription("Siempre activa: es parte de las comprobaciones antes de preparar una orden.")
  if (function.speech) {
    if (config.profile == AiProfile.CUSTOM) {
      SettingsDescription("Los reconocedores se eligen en Transcripción.")
      TextButton(onClick = {
        context.startActivity(Intent(context, GroqSettingsActivity::class.java)
          .putExtra(GroqSettingsActivity.EXTRA_PROVIDER, GroqSettingsActivity.PROVIDER_GROQ))
      }) { Text("Abrir Transcripción") }
    }
    return
  }
  if (config.profile == AiProfile.CUSTOM) {
    val choice = config.choice(function)
    val primary = checkNotNull(AiModelCatalog.model(choice.primary))
    SettingsDescription("Modelo principal")
    SettingsChoices(
      options = AiModelCatalog.compatible(function),
      selected = primary,
      onSelect = { model -> onChoice(choice.copy(primary = model.id)) },
      label = { it.label },
      description = { if (it.provider.remote) "${it.provider.label} · plan gratuito" else "En el teléfono: no sube nada" },
    )
    val fallbacks = AiModelCatalog.fallbacks(function, primary)
    if (fallbacks.isNotEmpty()) {
      SettingsSwitch("Usar respaldo", choice.fallbackEnabled, onCheckedChange = { enabled ->
        onChoice(choice.copy(fallbackEnabled = enabled, fallback = choice.fallback ?: fallbacks.first().id))
      }, description = "Si el principal no responde, se pregunta a otro modelo dentro del mismo plazo.")
      if (choice.fallbackEnabled) SettingsChoices(
        options = fallbacks,
        selected = AiModelCatalog.model(choice.fallback) ?: fallbacks.first(),
        onSelect = { model -> onChoice(choice.copy(fallback = model.id)) },
        label = { it.label },
      )
    }
    if (primary.reasoning.isNotEmpty()) {
      SettingsDescription("Razonamiento")
      SettingsChoices(
        options = primary.reasoning,
        selected = primary.reasoningFor(choice.reasoning) ?: primary.reasoning.first(),
        onSelect = { level -> onChoice(choice.copy(reasoning = level)) },
        label = { it.label },
        description = { when {
          it == primary.defaultReasoning -> "Recomendado: el más rápido"
          it == com.example.ai.AiReasoning.XHIGH -> "Más lento y con más tokens; en pedidos simples puede cortar la respuesta"
          else -> null
        } },
      )
    }
  }
  if (plan.remote && function in probes) OutlinedButton(onClick = onProbe, enabled = probing == null,
    modifier = Modifier.testTag("ai_probe_${function.id}")) {
    Text(if (probing == function) "Probando…" else "Probar")
  }
}

/** What a function uses now: speech from Transcripción's settings under the profile, the rest from the planner. */
private fun plan(function: AiFunction, prefs: AssistantPreferences): AiPlan =
  if (function.speech) {
    if (prefs.aiModels.profile == AiProfile.LOCAL_ONLY && function == AiFunction.LIVE_TRANSCRIPTION)
      AiPlan(function, emptyList(), AiModelPlanner.LOCAL_ONLY_REASON)
    else AiSpeech.plan(function, prefs.effectiveTranscriptionProvider, prefs.effectiveWhisperModel, prefs.effectiveLocalFallback)
  } else AiModelPlanner.plan(function, prefs.aiModels)

private fun readiness(context: Context) = AiCenterText.Readiness(
  geminiKey = runCatching { GeminiSettings(context).hasUsableKey() }.getOrDefault(false),
  geminiEnabled = runCatching { GeminiSettings(context).enabledFlag() }.getOrDefault(false),
  groqKey = runCatching { GroqKeyStore(context).read().status == StoredKey.Status.PRESENT }.getOrDefault(false),
)

/** The functions «Probar» exercises; speech is tested in the Centro de salud, which already has its own probes. */
private val probes = setOf(AiFunction.CLASSIFICATION, AiFunction.EXTRACTION, AiFunction.COMPLEX, AiFunction.VERIFICATION,
  AiFunction.ALTERNATIVE, AiFunction.REWRITE, AiFunction.CONTEXT)

/**
 * One harmless request with the configured models, through the same clients as a real one ([AiProbe]). Fixed sample
 * texts: nothing of the person's is sent, nothing is executed, sent or saved, and neither the Centro de salud nor the
 * panel's circuits count it. What it reports (configured, requested, answered, why) comes from the requests that were
 * actually sent, never from process-wide counters another request may have moved meanwhile.
 */
private suspend fun probe(context: Context, function: AiFunction): String {
  val gemini = { GeminiSettings(context).readKey() }
  val groq = { GroqKeyStore(context).readValue() }
  val configured = AiModelCenter.plan(function).primary?.id
  val (result, report) = AiProbe.run(function, configured) {
    when (function) {
      AiFunction.CLASSIFICATION -> GeminiSettings(context).decisionsClient().classifyDetailed("ayudame a estudiar geografía")
      AiFunction.EXTRACTION ->
        com.example.phone.StructuredCommandClient(gemini).interpret(InterpretationRequest("poné una alarma a las 7 de la mañana"))
      AiFunction.COMPLEX -> com.example.phone.StructuredCommandClient(gemini)
        .interpret(InterpretationRequest("poné una alarma a las 7 de la mañana y después bajá el volumen"))
      AiFunction.VERIFICATION -> when (val result = com.example.phone.GroqIntentVerifier(groq)
        .confirm(InterpretationRequest("poné una alarma a las 7 de la mañana"), "alarm")) {
        is com.example.phone.VerificationResult.Failed ->
          throw DecisionException(result.failure.message, result.failure.kind, result.failure.healthCode())
        else -> result
      }
      AiFunction.ALTERNATIVE ->
        com.example.phone.GroqIntentVerifier(groq).interpret(InterpretationRequest("poné una alarma a las 7 de la mañana"))
      AiFunction.REWRITE -> when (val result = com.example.speech.DictationRewriter(gemini, groq)
        .rewrite("eh bueno este mañana llego un poco tarde", "sacale las muletillas")) {
        is com.example.speech.DictationRewriter.Outcome.Failed -> throw DecisionException(result.message)
        is com.example.speech.DictationRewriter.Outcome.Done -> result
      }
      AiFunction.CONTEXT -> when (val result = com.example.context.ContextExtractionClient(gemini)
        .extract("Turno con la dentista el 12/01/2027 a las 10:30", null, com.example.context.EntityOrigin.SELECTED)) {
        is com.example.context.ContextExtractionClient.Outcome.Failed -> throw DecisionException(result.message)
        is com.example.context.ContextExtractionClient.Outcome.Found -> result
      }
      else -> throw DecisionException("Esta función se prueba en el Centro de salud.")
    }
  }
  // A client that answers its failure as a value (rewrite, context) says why in its own words.
  val failure = result.exceptionOrNull()
  return if (failure != null && report.httpCalls == 0) "${function.label}: ${failure.message ?: report.failure?.label}"
  else AiProbe.describe(report)
}

