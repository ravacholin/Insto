package com.example.speech

import androidx.compose.material3.HorizontalDivider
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
 * Voz e IA → Transcripción: the Whisper model, the language, the vocabulary sent with each audio, the personal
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
  SettingsSection("Modelo de transcripción") {
    SettingsChoices(
      options = GroqWhisperModel.entries.toList(),
      selected = prefs?.groqWhisperModel ?: GroqWhisperModel.DEFAULT,
      onSelect = { model -> save("No se pudo guardar el modelo.") { preferences.setGroqWhisperModel(model) } },
      label = { it.label },
      description = {
        when (it) {
          GroqWhisperModel.LARGE_V3 -> "Más preciso. Predeterminado."
          GroqWhisperModel.TURBO -> "Un poco más rápido y consume menos cuota; algo menos preciso."
        }
      },
    )
    SettingsSwitch(
      "Detectar el idioma automáticamente",
      checked = prefs?.groqLanguageAuto == true,
      enabled = prefs != null,
      description = "Apagado, Groq transcribe siempre en español: es más preciso y rápido para tus pedidos.",
      onCheckedChange = { auto -> save("No se pudo guardar el idioma.") { preferences.setGroqLanguageAuto(auto) } },
    )
  }
  SettingsSection("Vocabulario de transcripción") {
    SettingsSwitch(
      "Enviar vocabulario a Groq",
      checked = prefs?.groqVocabularyEnabled == true,
      enabled = prefs != null,
      description = "Envía junto con el audio una lista de palabras: tu diccionario, nombres de apps, rutinas y lugares. " +
        "Nunca frases ni pedidos completos.",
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
    if (stats.requests == 0L) return "Todavía no hubo transcripciones con Groq desde que se abrió Insto."
    val lines = mutableListOf<String>()
    lines += "Pedidos a Groq: ${stats.requests} · errores: ${stats.errors} · vacíos: ${stats.empty} · " +
      "dudosos: ${stats.doubtful} · con algún tramo dudoso: ${stats.acceptedWithDoubt}"
    stats.byModel.forEach { (model, s) ->
      lines += "${model.label}: ${s.requests} pedidos" + (s.meanMillis?.let { " · latencia media $it ms" } ?: "")
    }
    val last = mutableListOf<String>()
    stats.lastModel?.let { last += it.label }
    stats.lastMillis?.let { last += "$it ms" }
    stats.lastError?.let { last += "error $it" }
    last += "vocabulario ${stats.lastPromptChars} caracteres (≈${stats.lastPromptTokens} de ${VocabularyHints.GROQ_PROMPT_TOKENS} tokens)"
    lines += "Último: " + last.joinToString(" · ")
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
    lines += "Son indicadores para comparar, no probabilidades de acierto. Los respaldos locales y los totales por día " +
      "están en el Centro de salud."
    return lines.joinToString("\n")
  }

  private fun format(value: Double, decimals: Int) = String.format(Locale.US, "%.${decimals}f", value)
}
