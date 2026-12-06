package com.example.ui.screens

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.speech.AnswerSpeechMode
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import kotlinx.coroutines.launch

/** Voz e IA → «Respuestas y sugerencias» (1.39.0): reading answers aloud and the suggestions from habits. */
@Composable
internal fun AnswerHabitSettingsSection(prefs: AssistantPreferences) {
  val context = LocalContext.current
  val repository = remember { AssistantPreferencesRepository(context.applicationContext) }
  val scope = rememberCoroutineScope()
  SettingsGroupHeader("Leer respuestas en voz alta")
  SettingsChoices(
    options = AnswerSpeechMode.entries,
    selected = prefs.answerSpeech,
    onSelect = { mode -> scope.launch { runCatching { repository.setAnswerSpeech(mode) } } },
    label = { it.label },
    description = {
      when (it) {
        AnswerSpeechMode.NEVER -> null
        AnswerSpeechMode.PRIVATE -> "Lee el clima, la agenda y los resultados cortos si tenés auriculares o la pantalla bloqueada."
        AnswerSpeechMode.ALWAYS -> "Siempre en voz alta, salvo en silencio o No molestar sin auriculares."
      }
    },
  )
  SettingsDescription("Nunca lee mensajes, notificaciones ni lo que va a Instinct. Tocá la tarjeta para callarlo.")
  HorizontalDivider()
  SettingsGroupHeader("Seguir escuchando después de responder")
  SettingsChoices(
    options = com.example.phone.FollowUpMode.entries,
    selected = prefs.followUpListening,
    onSelect = { mode -> scope.launch { runCatching { repository.setFollowUpListening(mode) } } },
    label = { it.label },
    description = {
      when (it) {
        com.example.phone.FollowUpMode.NEVER -> null
        com.example.phone.FollowUpMode.PRIVATE -> "Después de leer una respuesta o de hacerte una pregunta, escucha 6 segundos si tenés auriculares o la pantalla bloqueada."
        com.example.phone.FollowUpMode.ALWAYS -> "Siempre escucha 6 segundos después de una respuesta leída o de una pregunta."
      }
    },
  )
  SettingsDescription("Aceptá seguimientos cortos como «¿y mañana?» o «mejor a las 8». Nunca después de un mensaje, una llamada, " +
    "algo de Instinct o un error, ni mientras suena una alarma. Tocá la pantalla para cortarlo.")
  HorizontalDivider()
  SettingsSwitch("Sugerencias según tus hábitos", prefs.habitSuggestions,
    onCheckedChange = { value -> scope.launch { runCatching { repository.setHabitSuggestions(value) } } },
    description = "Hasta 3 atajos según lo que solés pedir a esta hora. Se calculan en el teléfono y no salen de él.")
  if (prefs.habitSuggestionsMuted.isNotEmpty()) {
    SettingsDescription("Silenciaste ${prefs.habitSuggestionsMuted.size} " +
      if (prefs.habitSuggestionsMuted.size == 1) "sugerencia." else "sugerencias.")
    OutlinedButton(onClick = { scope.launch { runCatching { repository.clearMutedHabitSuggestions() } } }) {
      Text("Volver a sugerir todo")
    }
  }
}
