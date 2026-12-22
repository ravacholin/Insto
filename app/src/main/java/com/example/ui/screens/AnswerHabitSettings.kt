package com.example.ui.screens

import com.example.runCatchingCancellable
import com.example.ui.theme.HorizontalDivider
import com.example.ui.theme.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.example.data.AssistantPreferences
import com.example.data.FloatingPillMode
import com.example.data.VolumeKeyTrigger
import com.example.data.AssistantPreferencesRepository
import com.example.speech.AnswerSpeechMode
import com.example.ui.components.SettingsChoices
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsGroupHeader
import com.example.ui.components.SettingsSwitch
import kotlinx.coroutines.launch

/** Voz e IA → «Respuestas en voz alta» (1.39.0): reading answers, listening again after one and pausing the audio. */
@Composable
internal fun AnswerSettingsSection(prefs: AssistantPreferences) {
  val context = LocalContext.current
  val repository = remember { AssistantPreferencesRepository(context.applicationContext) }
  val scope = rememberCoroutineScope()
  SettingsGroupHeader("Leer respuestas en voz alta")
  SettingsChoices(
    options = AnswerSpeechMode.entries,
    selected = prefs.answerSpeech,
    onSelect = { mode -> scope.launch { runCatchingCancellable { repository.setAnswerSpeech(mode) } } },
    label = { it.label },
    description = {
      when (it) {
        AnswerSpeechMode.NEVER -> null
        AnswerSpeechMode.PRIVATE -> "Lee el clima, la agenda y los resultados cortos si tenés auriculares o la pantalla bloqueada."
        AnswerSpeechMode.ALWAYS -> "Siempre en voz alta, salvo en silencio o No molestar sin auriculares."
      }
    },
  )
  SettingsDescription("Nunca lee mensajes, notificaciones ni lo que va a ${com.example.phone.AgentIdentity.current}. Tocá la tarjeta para callarlo.")
  HorizontalDivider()
  SettingsGroupHeader("Seguir escuchando después de responder")
  SettingsChoices(
    options = com.example.phone.FollowUpMode.entries,
    selected = prefs.followUpListening,
    onSelect = { mode -> scope.launch { runCatchingCancellable { repository.setFollowUpListening(mode) } } },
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
    "algo de ${com.example.phone.AgentIdentity.current} o un error, ni mientras suena una alarma. Tocá la pantalla para cortarlo.")
  HorizontalDivider()
  // 1.58.0: audio focus while listening ([com.example.audio.VoiceCaptureAudioFocus]), on by default.
  var pauseAudio by remember { androidx.compose.runtime.mutableStateOf<Boolean?>(null) }
  androidx.compose.runtime.LaunchedEffect(Unit) {
    pauseAudio = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
      com.example.audio.VoiceCaptureAudioFocus.enabled(context)
    }
  }
  pauseAudio?.let { current ->
    SettingsSwitch("Pausar el audio mientras escucho", current,
      onCheckedChange = { value ->
        pauseAudio = value
        scope.launch(kotlinx.coroutines.Dispatchers.IO) { com.example.audio.VoiceCaptureAudioFocus.setEnabled(context, value) }
      },
      description = "La música o un video se pausan mientras Insto escucha y responde, y siguen al terminar. Apagado, " +
        "solo bajan el volumen mientras lee la respuesta.")
  }
}

/** Automatización → «Atajos según tus hábitos» (1.39.0, docs/AMBIENT-CONTEXT.md): the chips the panel suggests. */
@Composable
internal fun HabitSettingsSection(prefs: AssistantPreferences) {
  val context = LocalContext.current
  val repository = remember { AssistantPreferencesRepository(context.applicationContext) }
  val scope = rememberCoroutineScope()
  SettingsSwitch("Sugerencias según tus hábitos", prefs.habitSuggestions,
    onCheckedChange = { value -> scope.launch { runCatchingCancellable { repository.setHabitSuggestions(value) } } },
    description = "Insto Ambient: hasta 3 atajos según lo que solés pedir a esta hora y en estas circunstancias (auriculares, " +
      "casa o trabajo, un evento por empezar). Aprende en el teléfono, no sale de él ni va en las copias, y nunca ejecuta nada solo. " +
      "Mantené apretado un atajo para ver por qué aparece, «Ahora no» o «No sugerir esto».")
  if (prefs.habitSuggestions) {
    var learned by androidx.compose.runtime.remember { androidx.compose.runtime.mutableStateOf<Int?>(null) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
      learned = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.example.ambient.AmbientStore.learnedCount(context) }
    }
    learned?.takeIf { it > 0 }?.let { count ->
      SettingsDescription("Aprendió de $count " + if (count == 1) "acción." else "acciones.")
      OutlinedButton(onClick = {
        scope.launch {
          kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { com.example.ambient.AmbientStore.reset(context) }
          learned = 0
        }
      }) { Text("Reiniciar aprendizaje") }
    }
  }
  if (prefs.habitSuggestionsMuted.isNotEmpty()) {
    SettingsDescription("Silenciaste ${prefs.habitSuggestionsMuted.size} " +
      if (prefs.habitSuggestionsMuted.size == 1) "sugerencia." else "sugerencias.")
    OutlinedButton(onClick = { scope.launch { runCatchingCancellable { repository.clearMutedHabitSuggestions() } } }) {
      Text("Volver a sugerir todo")
    }
  }
}

/**
 * Asistente y panel → «Panel y formas de abrirlo»: the floating button and the volume key (both through Insto's
 * accessibility service), the keyboard, and «Mantener para confirmar» (1.49.0).
 */
@Composable
internal fun PanelSettingsSection(prefs: AssistantPreferences, accessibilityOn: Boolean) {
  val context = LocalContext.current
  val repository = remember { AssistantPreferencesRepository(context.applicationContext) }
  val scope = rememberCoroutineScope()
  fun save(block: suspend () -> Unit) { scope.launch { runCatchingCancellable { block() } } }
  if (!accessibilityOn) {
    SettingsDescription("El botón flotante y la tecla de volumen necesitan la Accesibilidad de Insto, que está desactivada.")
    OutlinedButton(onClick = { com.example.ui.AccessibilitySetup.open(context) }) { Text("Abrir Accesibilidad") }
  }
  SettingsGroupHeader("Botón flotante")
  SettingsChoices(
    options = FloatingPillMode.entries,
    selected = prefs.floatingPillMode,
    onSelect = { mode -> save { repository.setFloatingPillMode(mode) } },
    label = { it.label },
    itemModifier = { Modifier.testTag("pill_mode_${it.name}") },
  )
  SettingsGroupHeader("Abrir con la tecla de volumen")
  SettingsChoices(
    options = VolumeKeyTrigger.entries,
    selected = prefs.volumeKeyTrigger,
    onSelect = { trigger -> save { repository.setVolumeKeyTrigger(trigger) } },
    label = { it.label },
    itemModifier = { Modifier.testTag("volume_key_${it.name}") },
  )
  SettingsDescription("Un toque corto sigue cambiando el volumen.")
  HorizontalDivider()
  SettingsSwitch("Abrir teclado con el asistente", prefs.openKeyboardWithAssistant,
    onCheckedChange = { value -> save { repository.setOpenKeyboardWithAssistant(value) } },
    description = "Muestra el teclado al abrir el panel, mientras Insto escucha.")
  SettingsSwitch("Mantener para confirmar llamadas, mensajes y borrados", prefs.confirmHold,
    onCheckedChange = { value -> save { repository.setConfirmHold(value) } },
    description = "Lo que sale del teléfono o no se puede deshacer (una llamada, un mensaje, borrar o mover un archivo, " +
      "borrar un evento) se confirma manteniendo apretado el botón. Desactivado, alcanza con tocarlo.")
}
