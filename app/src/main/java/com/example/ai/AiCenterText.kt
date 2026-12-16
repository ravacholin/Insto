package com.example.ai

import com.example.speech.TranscriptionDiagnostics
import com.example.speech.TranscriptionSource

/**
 * The words of Modelos de IA (docs/MODELOS-IA.md): availability and diagnostics of each function. Pure, so the JVM tests
 * read them without Android. Only numbers Insto already kept: no call is made to fill them.
 */
object AiCenterText {
  /** What is usable now, from what is stored on the phone; no network check. */
  data class Readiness(val geminiKey: Boolean, val geminiEnabled: Boolean, val groqKey: Boolean) {
    fun ready(provider: AiProvider): Boolean = when (provider) {
      AiProvider.PHONE -> true
      AiProvider.GEMINI -> geminiKey && geminiEnabled
      AiProvider.GROQ -> groqKey
    }
    fun missing(provider: AiProvider): String = when (provider) {
      AiProvider.GEMINI -> if (!geminiKey) "falta la clave de Gemini" else "Gemini está en pausa"
      AiProvider.GROQ -> "falta la clave de Groq"
      AiProvider.PHONE -> "el teléfono no tiene el modelo"
    }
  }

  /** The configured chain in a line: «Gemini 3.5 Flash-Lite · razonamiento Mínimo → Gemini 3.1 Flash-Lite». */
  fun configured(plan: AiPlan): String {
    if (plan.steps.isEmpty()) return plan.unavailable ?: "Desactivada"
    return plan.steps.joinToString(" → ") { step ->
      step.model.label + (step.reasoning?.let { " · razonamiento ${it.label.lowercase()}" } ?: "")
    }
  }

  /** «Disponible», «Solo el respaldo: falta la clave de Gemini» or why nothing can answer. */
  fun availability(plan: AiPlan, readiness: Readiness): String {
    if (plan.steps.isEmpty()) return plan.unavailable ?: "Desactivada"
    val first = plan.steps.first().model.provider
    if (readiness.ready(first)) return "Disponible"
    val backup = plan.steps.drop(1).firstOrNull { readiness.ready(it.model.provider) }
    if (backup != null) return "Responde el respaldo: " + readiness.missing(first)
    return "No disponible: " + readiness.missing(first)
  }

  /** The numbers of a function since Insto started, in one or two lines; «Todavía sin uso» before the first call. */
  fun diagnostics(entry: AiFunctionStats.Entry?): String {
    if (entry == null || entry.calls == 0L) return "Todavía sin uso desde que se abrió Insto."
    val parts = mutableListOf<String>()
    parts += "Último en responder: " + (AiModelCatalog.model(entry.lastModel)?.label ?: entry.lastModel ?: "ninguno")
    entry.meanMillis?.let { parts += "latencia media $it ms" }
    entry.successPercent?.let { parts += "éxito $it % de ${entry.calls}" }
    return parts.joinToString(" · ") + (entry.lastChange?.let { "\nÚltimo cambio de modelo: $it" } ?: "")
  }

  /** The same numbers for a speech function, read from [TranscriptionDiagnostics] (they are already kept there). */
  fun speechEntry(function: AiFunction, stats: TranscriptionDiagnostics.Snapshot): AiFunctionStats.Entry? {
    val sources = when (function) {
      AiFunction.FILE_TRANSCRIPTION -> listOf(TranscriptionSource.GEMINI, TranscriptionSource.GROQ, TranscriptionSource.LOCAL)
      AiFunction.LIVE_TRANSCRIPTION -> listOf(TranscriptionSource.GEMINI_LIVE)
      AiFunction.OFFLINE_RECOGNITION -> listOf(TranscriptionSource.LOCAL)
      else -> return null
    }
    val used = sources.mapNotNull { source -> stats.providers[source]?.let { source to it } }
    if (used.isEmpty()) return null
    val answered = used.sumOf { it.second.answered }
    val attempts = used.sumOf { it.second.attempts }
    val total = used.sumOf { it.second.totalMillis }
    val last = stats.lastProvider?.takeIf { it in sources }
    return AiFunctionStats.Entry(calls = attempts, successes = answered, totalMillis = total,
      lastModel = last?.let(::modelOf), lastChange = stats.lastFallback?.takeIf { last != null })
  }

  private fun modelOf(source: TranscriptionSource): String = when (source) {
    TranscriptionSource.GEMINI -> AiModelCatalog.GEMINI_TRANSCRIBE.id
    TranscriptionSource.GEMINI_LIVE -> AiModelCatalog.GEMINI_LIVE.id
    // The Whisper model is not recorded per answer: the engine's name, as Transcripción shows it.
    TranscriptionSource.GROQ -> source.label
    TranscriptionSource.LOCAL -> AiModelCatalog.VOSK.id
  }
}
