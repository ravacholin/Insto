package com.example.phone

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Interceptor

/** Manual, read-only check of the real interpretation clients. No session, executor or device action is involved. */
internal object AiHealthProbe {
  private val expected = listOf(PhoneCommand.Timer(600))

  suspend fun run(
    geminiKey: () -> String?,
    groqKey: () -> String?,
    geminiTransport: Interceptor? = null,
    groqTransport: Interceptor? = null,
    decisionsMode: () -> DecisionsModelMode = { DecisionsModelMode.AUTO },
  ): String = withContext(Dispatchers.IO) {
    val request = InterpretationRequest("avisame en diez minutos")
    // The production client as the panel builds it (GeminiSettings.decisionsClient): the center's plan, with the
    // manual rollback still honoured for an installation that never saved a configuration.
    val models = { config: com.example.ai.AiModelConfig -> com.example.ai.AiModelCenter.decisionsModels(decisionsMode(), config) }
    val decisions = GeminiDecisionsClient(geminiKey, geminiTransport, decisionsMode, models)
    val configured = models(com.example.ai.AiModelCenter.config()).firstOrNull() ?: DecisionsModels.primaryOf(decisionsMode())
    var answered: DecisionsAnswer? = null
    val gemini = StructuredCommandClient(geminiKey, geminiTransport)
    val groq = GroqIntentVerifier(groqKey, groqTransport)
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      throw DecisionException("Falla de Decisions simulada para comprobar el respaldo.", GeminiFailureKind.NETWORK)
    })
    val coordinator = GeminiCoordinator(router, gemini, groq, groq, speculation = FallbackSpeculation.NEVER)
    listOf(
      check("Gemini Decisions · configurado $configured", note = { answered?.let(::modelNote) }) {
        val answer = decisions.classifyDetailed(request.text).also { answered = it }
        val decision = answer.decision
        when {
          // The compatibility model answering is not a working primary model: never reported as a passed check.
          answer.model != configured -> HealthCode.MODEL
          decision.choice == "timer" && DecisionsPolicy().hasAffirmativeSafety(decision) -> HealthCode.VERIFIED
          else -> HealthCode.INTERPRETATION
        }
      },
      check("Gemini Structured Extraction") { timerResult(SemanticCommandGuard.review(request, gemini.interpret(request))) },
      check("Groq · verificación") {
        when (val result = groq.confirm(request, "timer")) {
          VerificationResult.Confirmed -> HealthCode.VERIFIED
          VerificationResult.Denied -> HealthCode.INTERPRETATION
          is VerificationResult.Failed -> result.failure.healthCode()
        }
      },
      check("Fallback · extracción real de Groq con Decisions simulado") {
        timerResult(coordinator.interpret(request, PhoneRoute.Instinct))
      },
    ).joinToString("\n", prefix = "Pedido de prueba · aviso en diez minutos\n")
  }

  private fun timerResult(result: InterpretationResult): HealthCode =
    result.failureCause()?.healthCode() ?: if ((result as? InterpretationResult.Plan)?.commands == expected)
      HealthCode.VERIFIED else HealthCode.INTERPRETATION

  /** Who answered: the model, its latency and, after a fallback, why. Never the request or the provider's body. */
  internal fun modelNote(answer: DecisionsAnswer): String =
    "Respondió ${answer.model} en ${answer.millis} ms" + (if (answer.requests > 1) " (${answer.requests} pedidos HTTP)" else "") +
      " · solicitado ${answer.requested.joinToString(" → ")}" +
      (answer.fallback?.let { " · respaldo: ${it.label}" } ?: "") + "."

  private suspend fun check(label: String, note: () -> String? = { null }, probe: suspend () -> HealthCode): String {
    val began = System.nanoTime()
    val code = try {
      // Isolated like the Lab (com.example.ai.AiProbe): no counter, health observation, circuit or model memory moves.
      Simulation.run { probe() }
    } catch (error: CancellationException) {
      throw error
    } catch (error: DecisionException) {
      error.operationalCode
    } catch (_: Exception) {
      HealthCode.RESPONSE
    }
    val elapsed = (System.nanoTime() - began) / 1_000_000
    val action = code.action ?: when (code) {
      HealthCode.TIMEOUT, HealthCode.BUDGET_EXHAUSTED -> "Revisá la conexión y volvé a probar."
      HealthCode.PROVIDER_DOWN -> "Revisá el estado del proveedor y volvé a probar más tarde."
      HealthCode.INTERPRETATION -> "Revisá si el modelo configurado interpreta correctamente el pedido de prueba."
      else -> null
    }
    return listOfNotNull("$label · $elapsed ms · ${code.detail}", note(), action).joinToString(" ")
  }
}
