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
  ): String = withContext(Dispatchers.IO) {
    val request = InterpretationRequest("avisame en diez minutos")
    val decisions = GeminiDecisionsClient(geminiKey, geminiTransport)
    val gemini = StructuredCommandClient(geminiKey, geminiTransport)
    val groq = GroqIntentVerifier(groqKey, groqTransport)
    val router = HybridPhoneRouter({ true }, DecisionClassifier {
      throw DecisionException("Falla de Decisions simulada para comprobar el respaldo.", GeminiFailureKind.NETWORK)
    })
    val coordinator = GeminiCoordinator(router, gemini, groq, groq, speculation = FallbackSpeculation.NEVER)
    listOf(
      check("Gemini Decisions") {
        val decision = decisions.classify(request.text)
        if (decision.choice == "timer" && DecisionsPolicy().hasAffirmativeSafety(decision)) HealthCode.VERIFIED
        else HealthCode.INTERPRETATION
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

  private suspend fun check(label: String, probe: suspend () -> HealthCode): String {
    val began = System.nanoTime()
    val code = try {
      GeminiDiagnostics.withoutHealthObservations(probe)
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
    return listOfNotNull("$label · $elapsed ms · ${code.detail}", action).joinToString(" ")
  }
}
