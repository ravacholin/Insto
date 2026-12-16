package com.example.speech

import com.example.ui.theme.HorizontalDivider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.material3.Text
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSection
import com.example.ui.components.SettingsSwitch
import com.example.ui.screens.CustomVocabularySection
import com.example.ui.theme.TextButton
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Voz e IA → Transcripción: the recognizer (Gemini Live + Transcribe, Gemini Transcribe 1, Groq Whisper or local) with each one's availability,
 * the Whisper model, the language, the vocabulary sent with each audio, the personal
 * dictionary and what [TranscriptionDiagnostics] saw since Insto started. «Restaurar» brings back the defaults.
 */
@Composable
internal fun GroqTranscriptionSettingsSection(
  prefs: AssistantPreferences?,
  preferences: AssistantPreferencesRepository,
  onMessage: (String) -> Unit,
) {
  val scope = rememberCoroutineScope()
  val context = LocalContext.current.applicationContext
  fun save(failure: String, block: suspend () -> Unit) = scope.launch {
    try { block() } catch (_: IOException) { onMessage(failure) }
  }
  var availability by remember { mutableStateOf<TranscriptionAvailability?>(null) }
  LifecycleResumeEffect(Unit) {
    val job = scope.launch { availability = withContext(Dispatchers.IO) { TranscriptionAvailability.read(context) } }
    onPauseOrDispose { job.cancel() }
  }
  // Modelos de IA (docs/MODELOS-IA.md): these are the manual choice of Personalizado; another profile decides them.
  val manual = prefs == null || prefs.aiModels.profile == com.example.ai.AiProfile.CUSTOM
  SettingsSection("Motor de transcripción") {
    if (!manual) SettingsDescription("Lo decide el perfil «${prefs?.aiModels?.profile?.label}» de Modelos de IA. Elegí " +
      "Personalizado en Ajustes › Voz e IA › Modelos de IA para cambiarlo acá.")
    SettingsChoices(
      options = TranscriptionProvider.entries.toList(),
      selected = prefs?.effectiveTranscriptionProvider ?: TranscriptionProvider.DEFAULT,
      enabled = { manual },
      onSelect = { provider -> save("No se pudo guardar el motor.") { preferences.setTranscriptionProvider(provider) } },
      label = { if (it == TranscriptionProvider.DEFAULT) "${it.label} (predeterminado)" else it.label },
      description = { TranscriptionAvailability.describeChoice(it) },
    )
    availability?.let { SettingsDescription(it.describe()) }
  }
  SettingsSection("Modelo de Groq") {
    SettingsChoices(
      options = GroqWhisperModel.entries.toList(),
      selected = prefs?.effectiveWhisperModel ?: GroqWhisperModel.DEFAULT,
      enabled = { manual },
      onSelect = { model -> save("No se pudo guardar el modelo.") { preferences.setGroqWhisperModel(model) } },
      label = { it.label },
      description = {
        when (it) {
          GroqWhisperModel.TURBO -> "Predeterminado: el que Insto usó siempre. Rápido y con menos cuota."
          GroqWhisperModel.LARGE_V3 -> "Opcional. Más lento y consume unas 2,8 veces más cuota; en tus pedidos " +
            "cortos no está probado que transcriba mejor."
        }
      },
    )
    SettingsSwitch(
      "Detectar el idioma automáticamente",
      checked = prefs?.groqLanguageAuto == true,
      enabled = prefs != null,
      description = "Apagado, Groq transcribe siempre en español y Gemini en español e inglés: es más preciso y " +
        "rápido para tus pedidos.",
      onCheckedChange = { auto -> save("No se pudo guardar el idioma.") { preferences.setGroqLanguageAuto(auto) } },
    )
  }
  SettingsSection("Vocabulario de transcripción") {
    SettingsSwitch(
      "Enviar vocabulario con el audio",
      checked = prefs?.groqVocabularyEnabled == true,
      enabled = prefs != null,
      description = "Envía junto con el audio una lista de palabras: tu diccionario, rutinas, lugares, frases " +
        "aprendidas, música y nombres de apps. Groq recibe un resumen de 600 caracteres; Gemini (también Live), hasta " +
        "1000 términos.",
      onCheckedChange = { enabled ->
        save("No se pudo guardar el ajuste de vocabulario.") { preferences.setGroqVocabularyEnabled(enabled) }
      },
    )
    HorizontalDivider()
    SettingsSwitch(
      "Incluir contactos fijados",
      checked = prefs?.groqVocabularyEnabled == true && prefs.groqPinnedContactHintsEnabled,
      enabled = prefs?.groqVocabularyEnabled == true,
      description = "Agrega los nombres del contacto fijado y del contacto para conducir.",
      onCheckedChange = { enabled ->
        save("No se pudo guardar el ajuste de contactos.") { preferences.setGroqPinnedContactHintsEnabled(enabled) }
      },
    )
    HorizontalDivider()
    CustomVocabularySection()
  }
  TranscriptionStatsSection()
  TextButton(onClick = {
    save("No se pudieron restaurar los valores.") {
      preferences.resetGroqTranscription()
      // The dictionary is switched on again and its suggestions paused; the person's own words are never touched.
      withContext(Dispatchers.IO) { runCatching { CustomVocabularyStore.of(context).restoreDefaults() } }
      onMessage("Transcripción con los valores predeterminados.")
    }
  }) { Text("Restaurar valores de transcripción") }
}

/** The process-wide numbers of [TranscriptionDiagnostics], refreshed each time the screen comes back. */
@Composable
private fun TranscriptionStatsSection() {
  var stats by remember { mutableStateOf(TranscriptionDiagnostics.snapshot()) }
  LifecycleResumeEffect(Unit) { stats = TranscriptionDiagnostics.snapshot(); onPauseOrDispose { } }
  SettingsSection("Calidad y latencia") {
    SettingsDescription(TranscriptionStats.describe(stats))
    TextButton(onClick = { stats = TranscriptionDiagnostics.snapshot() }) { Text("Actualizar") }
  }
}

/** The text of «Calidad y latencia». Pure, so it is tested without Android. */
internal object TranscriptionStats {
  fun describe(stats: TranscriptionDiagnostics.Snapshot): String {
    if (stats.requests == 0L && stats.used.isEmpty() && stats.gemini.requests == 0L && stats.providers.isEmpty() &&
      stats.live.sessions == 0L)
      return "Todavía no hubo transcripciones desde que se abrió Insto."
    val lines = mutableListOf<String>()
    lines += providers(stats)
    lines += live(stats)
    lines += "Pedidos a Groq: ${stats.requests} · respuestas recibidas: ${stats.received} · errores: ${stats.errors}"
    lines += "Rechazadas: ${stats.rejected} (vacías: ${stats.empty} · dudosas: ${stats.doubtful}) · aceptadas con algún " +
      "tramo dudoso: ${stats.acceptedWithDoubt} · anticipadas descartadas: ${stats.speculationsDiscarded}"
    lines += "Textos usados: " + TranscriptionDiagnostics.Source.entries.joinToString(" · ") { "${it.label} ${stats.used[it] ?: 0}" }
    stats.lastUsed?.let { lines += "Último texto usado: ${it.label}" }
    stats.byModel.forEach { (model, s) ->
      lines += "${model.label}: ${s.requests} pedidos" + (s.meanMillis?.let { " · latencia media $it ms" } ?: "")
    }
    val last = mutableListOf<String>()
    stats.lastModel?.let { last += it.label }
    stats.lastMillis?.let { last += "$it ms" }
    stats.lastError?.let { last += "error $it" }
    last += "vocabulario ${stats.lastPromptChars} caracteres (≈${stats.lastPromptTokens} de ${VocabularyHints.GROQ_PROMPT_TOKENS} tokens)"
    if (stats.requests > 0) lines += "Último pedido a Groq: " + last.joinToString(" · ")
    stats.lastQuality?.let { q ->
      val parts = mutableListOf("${q.segments} tramos")
      q.audioSeconds?.let { parts += "audio ${format(it, 1)} s" }
      q.minAvgLogprob?.let { parts += "avg_logprob mín. ${format(it, 2)}" }
      q.maxNoSpeechProb?.let { parts += "no_speech_prob máx. ${format(it, 2)}" }
      q.maxCompressionRatio?.let { parts += "compression_ratio máx. ${format(it, 2)}" }
      q.maxTemperature?.let { parts += "temperatura ${format(it, 1)}" }
      q.language?.let { parts += "idioma $it" }
      lines += parts.joinToString(" · ")
    }
    if (stats.gemini.requests > 0) {
      val g = stats.gemini
      lines += "Pedidos a Gemini Transcribe 1: ${g.requests} · respondidos: ${g.answered} (vacíos: ${g.empty}) · " +
        "errores: ${g.errors}" + (g.meanMillis?.let { " · latencia media $it ms" } ?: "") +
        " · vocabulario ${g.lastVocabularyTerms} términos" + (g.lastError?.let { " · último error $it" } ?: "")
    }
    lines += "Son indicadores para comparar, no probabilidades de acierto. Los respaldos locales y los totales por día " +
      "están en el Centro de salud."
    return lines.joinToString("\n")
  }

  /** The chain by provider: texts given, failures, skips, success rate and latency; the last provider and fallback. */
  fun providers(stats: TranscriptionDiagnostics.Snapshot): List<String> {
    if (stats.providers.isEmpty()) return emptyList()
    val lines = stats.providers.entries.sortedBy { it.key.ordinal }.map { (source, p) ->
      "${source.label}: ${p.answered} textos · ${p.failed} fallas · ${p.skipped} salteados" +
        (p.successPercent?.let { " · éxito $it %" } ?: "") + (p.meanMillis?.let { " · latencia media $it ms" } ?: "")
    }.toMutableList()
    stats.lastProvider?.let { last ->
      lines += "Último proveedor usado: ${last.label}" + (stats.lastProviderMillis?.let { " ($it ms)" } ?: "") +
        (stats.lastFallback?.let { " · motivo del respaldo: $it" } ?: "")
    }
    return lines
  }

  /**
   * Gemini Transcribe Live 1: sessions, finals, failures by kind, the three latencies, and the mean time to the text
   * used compared with Gemini Transcribe 1 and Groq (from the end of the recording to the text, by engine).
   */
  fun live(stats: TranscriptionDiagnostics.Snapshot): List<String> {
    val l = stats.live
    if (l.sessions == 0L) return emptyList()
    val lines = mutableListOf<String>()
    lines += "Gemini Live: ${l.sessions} sesiones · ${l.finals} textos definitivos · ${l.empty} vacíos · " +
      "${l.fallbacks} pasaron a la cadena (desconexiones ${l.disconnects} · cuota ${l.quotas} · demoras ${l.timeouts} · " +
      "otras ${l.otherFailures}) · ${l.cancelled} canceladas" + (l.successPercent?.let { " · éxito $it %" } ?: "") +
      (l.lastFailure?.let { " · última falla $it" } ?: "")
    val times = listOfNotNull(
      l.meanConnectMillis?.let { "conexión $it ms" },
      l.meanFirstPartialMillis?.let { "primer parcial $it ms" },
      l.meanSpeechToFinalMillis?.let { "fin del habla a texto definitivo $it ms" },
    )
    if (times.isNotEmpty()) lines += "Gemini Live, medias: " + times.joinToString(" · ")
    val compared = listOf(TranscriptionSource.GEMINI_LIVE, TranscriptionSource.GEMINI, TranscriptionSource.GROQ)
      .mapNotNull { source -> stats.providers[source]?.meanMillis?.let { "${source.label} $it ms" } }
    if (compared.size > 1) lines += "Espera media hasta el texto: " + compared.joinToString(" · ")
    return lines
  }

  private fun format(value: Double, decimals: Int) = String.format(Locale.US, "%.${decimals}f", value)
}
