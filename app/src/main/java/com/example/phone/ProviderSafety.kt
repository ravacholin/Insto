package com.example.phone

import org.json.JSONObject

/**
 * A provider's own safety refusal, recognized in one place for every client (docs/MODELOS-IA.md, «Rechazos de
 * seguridad»). It is never a technical failure: no other model and no other provider is asked to answer what the first
 * one refused for safety ([com.example.ai.AiFailure.SAFETY_BLOCK] ends the recovery), and no circuit counts it.
 *
 * - Decisions answers HTTP 400 with `error.code` = `safety`, `prohibited_content`, `blocklist`, `image_safety` or
 *   `content_blocked` and no answers (aistudio.google.com/docs/decisions-api, «Errors», read 17/12/2026);
 * - generateContent finishes a candidate with a safety reason, or blocks the prompt (`promptFeedback.blockReason`);
 * - Groq's chat completions finish with `content_filter`.
 */
internal object ProviderSafety {
  const val MESSAGE = "El proveedor bloqueó el pedido por su política de seguridad. No se envió a otro proveedor; " +
    "reformulalo si corresponde."

  private val decisionsCodes = setOf("safety", "prohibited_content", "blocklist", "image_safety", "content_blocked")
  private val geminiFinish = setOf("SAFETY", "PROHIBITED_CONTENT", "BLOCKLIST", "SPII", "IMAGE_SAFETY", "RECITATION")
  private const val GROQ_FILTER = "content_filter"

  fun blocked(): DecisionException =
    DecisionException(MESSAGE, GeminiFailureKind.INVALID_REQUEST, HealthCode.SAFETY_BLOCK)

  /** Whether an HTTP error body is a safety block (Decisions' documented codes, or a Gemini status naming one). */
  fun isBlockedError(body: String?): Boolean {
    val error = body?.let { runCatching { JSONObject(it).optJSONObject("error") }.getOrNull() } ?: return false
    val code = error.opt("code")
    if (code is String && code.trim().lowercase() in decisionsCodes) return true
    val status = error.optString("status")
    return status.isNotEmpty() && status.lowercase() in decisionsCodes
  }

  /** Throws [blocked] when a generateContent answer was refused for safety; otherwise does nothing. */
  fun checkGemini(response: JSONObject) {
    response.optJSONObject("promptFeedback")?.optString("blockReason")?.takeIf { it.isNotEmpty() }?.let { throw blocked() }
    val candidate = response.optJSONArray("candidates")?.optJSONObject(0) ?: return
    if (candidate.optString("finishReason") in geminiFinish) throw blocked()
  }

  /** Throws [blocked] when a Groq choice finished on its content filter. */
  fun checkGroq(finishReason: String?) {
    if (finishReason == GROQ_FILTER) throw blocked()
  }
}
