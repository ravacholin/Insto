package com.example.ui.screens

import android.content.Context
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import com.example.alarmvoice.AlarmVoiceModel
import com.example.alarmvoice.AlarmVoiceSettings
import com.example.speech.LocalSpeechModel
import com.example.ui.components.SettingsDescription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * The one installation of Vosk's Spanish model, shared by «Callar alarma con la voz» and «Transcripción de
 * respaldo». The download is always manual, from these settings, through [AlarmVoiceModel.download].
 */
internal object LocalSpeechModelInfo {
  /** The official ZIP: about 38 MB. */
  val SIZE_MB: Long = AlarmVoiceModel.SIZE_BYTES / (1024 * 1024)

  enum class State(val label: String) { INSTALLED("Instalado"), NOT_INSTALLED("No instalado"), DAMAGED("Dañado") }

  fun state(model: AlarmVoiceModel): State = when {
    model.hasRequiredFiles() -> State.INSTALLED
    model.isInstalled() -> State.DAMAGED
    else -> State.NOT_INSTALLED
  }

  /** The enabled features that need the model now; while one does, the model cannot be deleted. */
  fun users(context: Context, fallbackEnabled: Boolean): List<String> = listOfNotNull(
    "Callar alarma con la voz".takeIf { AlarmVoiceSettings(context).isEnabled() },
    "Transcripción de respaldo".takeIf { fallbackEnabled },
  )
}

/** A download in progress of the shared model; survives recomposition, cancelled with its screen. */
@Stable
internal class LocalSpeechModelDownload(private val scope: CoroutineScope, private val model: AlarmVoiceModel) {
  var progress by mutableStateOf<Float?>(null)
    private set
  var error by mutableStateOf<String?>(null)
    private set
  private var job: Job? = null

  val running: Boolean get() = progress != null

  fun start(onInstalled: () -> Unit) {
    if (running) return
    error = null
    progress = 0f
    job = scope.launch {
      try {
        withContext(Dispatchers.IO) { model.download { p -> progress = p } }
        progress = null
        onInstalled()
      } catch (e: CancellationException) {
        progress = null; throw e
      } catch (e: Throwable) {
        progress = null
        error = e.message ?: "No se pudo descargar el modelo (${e.javaClass.simpleName})."
      }
    }
  }

  fun cancel() { job?.cancel(); progress = null }
}

@Composable
internal fun rememberLocalSpeechModelDownload(): LocalSpeechModelDownload {
  val context = LocalContext.current
  val scope = rememberCoroutineScope()
  return remember { LocalSpeechModelDownload(scope, AlarmVoiceModel(context)) }
}

/** Progress, cancel and the last error of [download]. Nothing while idle without an error. */
@Composable
internal fun LocalSpeechModelDownloadProgress(download: LocalSpeechModelDownload) {
  download.progress?.let { p ->
    Text("Descargando el modelo: ${(p * 100).toInt()} %", style = MaterialTheme.typography.bodyMedium)
    LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth())
    TextButton(onClick = download::cancel) { Text("Cancelar descarga") }
  }
  download.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
}

/** Asks before downloading: size, source, that it stays on the phone. [confirmLabel] says what happens after. */
@Composable
internal fun LocalSpeechModelDownloadDialog(confirmLabel: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
  AlertDialog(
    onDismissRequest = onDismiss,
    title = { Text("Descargar el modelo de voz") },
    text = {
      Text("Para reconocer la voz sin conexión Insto necesita el modelo chico de español de Vosk " +
        "(unos ${LocalSpeechModelInfo.SIZE_MB} MB), desde alphacephei.com. Se verifica su integridad y queda solo en " +
        "este teléfono. Conviene usar Wi-Fi.")
    },
    dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    confirmButton = {
      TextButton(onClick = onConfirm, modifier = Modifier.testTag("alarm_voice_download")) { Text(confirmLabel) }
    },
  )
}

/**
 * «Borrar el modelo»: disabled, saying which, while an enabled feature needs it. Deleting also closes the loaded
 * instance if nothing is using it.
 */
@Composable
internal fun LocalSpeechModelDeleteButton(model: AlarmVoiceModel, users: List<String>, onDeleted: () -> Unit) {
  TextButton(enabled = users.isEmpty(), onClick = { model.delete(); LocalSpeechModel.trim(); onDeleted() }) {
    Text("Borrar el modelo", color = if (users.isEmpty()) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
  }
  if (users.isNotEmpty()) SettingsDescription("Para borrarlo, desactivá antes: " + users.joinToString(" y ") { "«$it»" } + ".")
}
