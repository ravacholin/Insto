package com.example.speech

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.example.alarmvoice.AlarmVoiceModel
import com.example.audio.FloatingVoiceCapture
import com.example.audio.VoiceSessionPolicy
import com.example.data.AssistantPreferences
import com.example.data.AssistantPreferencesRepository
import com.example.ui.components.SettingsDescription
import com.example.ui.components.SettingsSection
import com.example.ui.components.SettingsSwitch
import com.example.ui.screens.LocalSpeechModelDeleteButton
import com.example.ui.screens.LocalSpeechModelDownloadDialog
import com.example.ui.screens.LocalSpeechModelDownloadProgress
import com.example.ui.screens.LocalSpeechModelInfo
import com.example.ui.screens.rememberLocalSpeechModelDownload
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Voz e IA → Transcripción → «Transcripción de respaldo»: the switch, the shared model's state, its manual download
 * and deletion, and a local test that only shows the text on screen (nothing is saved or sent).
 */
@Composable
internal fun LocalTranscriptionSettingsSection(
  prefs: AssistantPreferences?,
  preferences: AssistantPreferencesRepository,
  onMessage: (String) -> Unit,
) {
  val context = LocalContext.current
  val model = remember { AlarmVoiceModel(context) }
  val scope = rememberCoroutineScope()
  var revision by remember { mutableIntStateOf(0) }
  LifecycleResumeEffect(Unit) { revision++; onPauseOrDispose { } }
  val state = remember(revision) { LocalSpeechModelInfo.state(model) }
  val download = rememberLocalSpeechModelDownload()
  var askDownload by remember { mutableStateOf(false) }
  val enabled = prefs?.localTranscriptionFallbackEnabled == true
  var testJob by remember { mutableStateOf<Job?>(null) }
  var testStatus by remember { mutableStateOf<String?>(null) }
  DisposableEffect(Unit) { onDispose { testJob?.cancel() } }

  fun runTest() {
    testJob?.cancel()
    testJob = scope.launch {
      val capture = FloatingVoiceCapture(context)
      try {
        capture.start().getOrElse { throw IOException(it.message ?: "No se pudo abrir el micrófono.") }
        testStatus = "Escuchando… decí un pedido, por ejemplo «prendé la linterna»."
        val started = System.currentTimeMillis()
        while (capture.snapshot.state != VoiceSessionPolicy.State.SEND && capture.snapshot.state != VoiceSessionPolicy.State.IDLE &&
          capture.snapshot.error == null && System.currentTimeMillis() - started < TEST_MAX_MILLIS) delay(100)
        capture.snapshot.error?.let { throw IOException(it) }
        val audio = withContext(Dispatchers.IO) { capture.finish() } ?: throw IOException("No se escuchó ningún pedido.")
        try {
          testStatus = "Reconociendo en el teléfono…"
          val result = withContext(Dispatchers.Default) { VoskLocalTranscriber(context).transcribe(audio.file) }
          val confidence = result.confidence.mean?.let { " · confianza media ${(it * 100).toInt()} %" } ?: ""
          testStatus = "Reconocido: «${result.text}»$confidence"
        } finally {
          withContext(Dispatchers.IO) { audio.file.delete() }
        }
      } catch (e: CancellationException) {
        capture.cancel(); throw e
      } catch (e: Exception) {
        capture.cancel()
        testStatus = e.message ?: "No se pudo probar el reconocimiento local."
      }
    }
  }
  val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) runTest() else onMessage("Sin permiso de micrófono no se puede probar.")
  }

  SettingsSection("Transcripción de respaldo") {
    SettingsSwitch(
      "Usar reconocimiento local si Groq falla",
      checked = enabled,
      enabled = prefs != null,
      description = "Si Groq o Internet no responden, Insto transcribe el mismo audio en el teléfono y sigue con los " +
        "comandos que se resuelven sin red. Con Groq disponible no cambia nada. Sin el modelo no hace nada.",
      onCheckedChange = { value ->
        scope.launch {
          try { preferences.setLocalTranscriptionFallbackEnabled(value); revision++ }
          catch (_: IOException) { onMessage("No se pudo guardar el ajuste de transcripción de respaldo.") }
        }
      },
    )
    HorizontalDivider()
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
      Text("Modelo de voz", style = MaterialTheme.typography.bodyLarge)
      val colors = MaterialTheme.colorScheme
      val ok = state == LocalSpeechModelInfo.State.INSTALLED
      Surface(shape = MaterialTheme.shapes.small, color = if (ok) colors.primaryContainer else colors.surfaceVariant,
        contentColor = if (ok) colors.onPrimaryContainer else colors.onSurfaceVariant) {
        Text(state.label, Modifier.padding(horizontal = 10.dp, vertical = 5.dp), style = MaterialTheme.typography.labelLarge)
      }
    }
    SettingsDescription("Modelo chico de español de Vosk, el mismo de «Callar alarma con la voz». Su precisión es " +
      "limitada con nombres propios, números y ruido de fondo: los pedidos dudosos piden confirmación.")
    if (state == LocalSpeechModelInfo.State.DAMAGED)
      SettingsDescription("Faltan archivos del modelo. Descargalo de nuevo para repararlo.")
    if (state != LocalSpeechModelInfo.State.INSTALLED) OutlinedButton(enabled = !download.running, onClick = { askDownload = true }) {
      Text("Descargar modelo (unos ${LocalSpeechModelInfo.SIZE_MB} MB)")
    }
    LocalSpeechModelDownloadProgress(download)
    if (state == LocalSpeechModelInfo.State.INSTALLED) {
      OutlinedButton(enabled = testJob?.isActive != true, onClick = {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) runTest()
        else mic.launch(Manifest.permission.RECORD_AUDIO)
      }) { Text(if (testJob?.isActive == true) "Probando…" else "Probar reconocimiento local") }
      testStatus?.let { SettingsDescription(it) }
      SettingsDescription("La prueba solo muestra el texto: no se guarda ni se envía nada.")
    }
    if (state != LocalSpeechModelInfo.State.NOT_INSTALLED)
      LocalSpeechModelDeleteButton(model, remember(revision, enabled) { LocalSpeechModelInfo.users(context, enabled) },
        onDeleted = { revision++; onMessage("Modelo borrado.") })
  }

  if (askDownload) LocalSpeechModelDownloadDialog("Descargar",
    onConfirm = { askDownload = false; download.start { revision++; onMessage("Modelo instalado.") } },
    onDismiss = { askDownload = false })
}

private const val TEST_MAX_MILLIS = 15_000L
