package com.example.clock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.example.ui.theme.Button
import com.example.ui.theme.OutlinedButton
import com.example.ui.theme.PingAssistTheme
import kotlin.concurrent.thread

/** Over the lock screen while an Insto timer rings (1.51.0): what ended, «Detener» and «+1 min». */
class TimerRingingActivity : ComponentActivity() {
  private val title = mutableStateOf("")
  private val changed = object : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = refresh()
  }

  override fun onCreate(savedInstanceState: Bundle?) {
    super.onCreate(savedInstanceState)
    if (Build.VERSION.SDK_INT >= 27) { setShowWhenLocked(true); setTurnScreenOn(true) }
    else @Suppress("DEPRECATION") window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
      WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    ContextCompat.registerReceiver(this, changed, IntentFilter(TimerRingingService.CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
    setContent {
      PingAssistTheme {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
          Column(Modifier.fillMaxSize().padding(32.dp), verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally) {
            Text(title.value, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            androidx.compose.foundation.layout.Spacer(Modifier.height(48.dp))
            Button(onClick = { send(TimerRingingService.STOP) }, modifier = Modifier.fillMaxWidth().height(64.dp)) { Text("Detener") }
            androidx.compose.foundation.layout.Spacer(Modifier.height(16.dp))
            OutlinedButton(onClick = { send(TimerRingingService.SNOOZE) }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("+1 min") }
          }
        }
      }
    }
  }

  override fun onResume() {
    super.onResume()
    refresh()
  }

  override fun onDestroy() {
    unregisterReceiver(changed)
    super.onDestroy()
  }

  private fun refresh() {
    thread(name = "insto-temporizador-pantalla") {
      val ringing = LocalClockController.ringing(applicationContext)
      runOnUiThread {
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
