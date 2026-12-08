package com.example.clock

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.example.alarmvoice.AlarmVoiceSettings
import com.example.alarmvoice.AlarmVoiceStopService
import com.example.alarmvoice.AlarmVoiceUiState
import com.example.ui.theme.Button
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.PingAssistTheme
import kotlin.concurrent.thread
import kotlinx.coroutines.launch

/** Over the lock screen while an Insto timer rings (1.51.0): what ended, «Detener» and «+1 min». */
class TimerRingingActivity : ComponentActivity() {
  private val title = mutableStateOf("")
  private val voiceSession = mutableStateOf<TimerRingingService.RingSession?>(null)
  private val settings by lazy { AlarmVoiceSettings(this) }
  private var askedForMic = false
  private val micPermission = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
    if (granted) startListening()
    else voiceSession.value?.voiceState?.value = AlarmVoiceUiState(
      status = "Falta el permiso de micrófono.", finished = true,
    )
  }
  private val changed = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = refresh()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    volumeControlStream = AudioManager.STREAM_ALARM
    if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
    else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
      WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    ContextCompat.registerReceiver(this, changed, IntentFilter(TimerRingingService.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    lifecycleScope.launch {
      repeatOnLifecycle(Lifecycle.State.RESUMED) {
        AlarmVoiceStopService.running.collect { running -> if (!running) startListening() }
      }
    }
    setContent {
      PingAssistTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title.value, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            voiceSession.value?.let { session ->
              val voice by session.voiceState.collectAsStateWithLifecycle()
              val words = remember(session) { settings.keywords().joinToString(" · ") { "«$it»" } }
              Spacer(Modifier.height(16.dp))
              Text(voice.remainingSeconds?.let { "${voice.status} $it s" } ?: voice.status, textAlign = TextAlign.Center)
              if (!voice.finished) {
                Text("Decí: $words", textAlign = TextAlign.Center)
              }
            }
            Spacer(Modifier.height(32.dp))
            Button(onClick = { send(TimerRingingService.STOP) }, modifier = Modifier.fillMaxWidth().height(64.dp)) { Text("Detener") }
            Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { send(TimerRingingService.SNOOZE) }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("+1 min") }
          }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    refresh(recover = true)
    voiceSession.value = TimerRingingService.activeSession?.takeIf { settings.isEnabled() }
  }

  override fun onDestroy() {
    unregisterReceiver(changed)
    super.onDestroy()
  }

  private fun startListening() {
    val session = voiceSession.value ?: return
    if (isFinishing || !session.isCurrent() || session.listeningStarted || !settings.isEnabled()) return
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
      AlarmVoiceStopService.startForTimer(this, session, screenVisible = true)
    } else if (!askedForMic) {
      askedForMic = true
      micPermission.launch(Manifest.permission.RECORD_AUDIO)
    }
  }

  /**
   * [recover] (1.54.0, on resume): a timer rings but its service is not running (Android refused it from the
   * background; this screen came from the fallback notification). With the screen visible Android allows it, so the
   * looping sound and the voice come back now.
   */
  private fun refresh(recover: Boolean = false) {
    thread(name = "insto-temporizador-pantalla") {
      val ringing = LocalClockController.ringing(applicationContext)
      if (recover && ringing.isNotEmpty() && TimerRingingService.activeSession == null)
        LocalClockController.startService(applicationContext, Intent(applicationContext, TimerRingingService::class.java))
      runOnUiThread {
        // The service tells CHANGED when its session starts: the voice state shows up here.
        if (voiceSession.value == null) voiceSession.value = TimerRingingService.activeSession?.takeIf { settings.isEnabled() }
        if (ringing.isEmpty()) finish()
        else title.value = ringing.singleOrNull()?.let { t ->
          t.label.ifBlank { null }?.let { "Terminó «$it»" } ?: "Terminó el temporizador de ${ClockSpeech.duration(t.durationMs)}"
        } ?: "Terminaron ${ringing.size} temporizadores"
      }
    }
  }

  private fun send(action: String) {
    LocalClockController.startService(this, Intent(this, TimerRingingService::class.java).setAction(action))
    finish()
  }
}
