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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.style.TextOverflow
import com.example.ui.components.VoiceWave
import com.example.ui.components.rememberVoiceWaveClock
import com.example.ui.theme.Ash
import com.example.ui.theme.Ink
import com.example.ui.theme.InstoMotion
import com.example.ui.theme.Paper
import com.example.ui.theme.RollingDigits
import com.example.ui.theme.rememberReducedMotion
import kotlinx.coroutines.delay

/**
 * Over the lock screen while an Insto timer rings (1.51.0): what ended, «Detener» and «+1 min». 1.55.0: what ended,
 * small at the top; how long ago it ended, large in the middle; the voice's wave while it listens; and a background
 * that breathes with the vibration.
 */
class TimerRingingActivity : ComponentActivity() {
  private val title = mutableStateOf("")
  /** 1.55.0: when the first of the ringing timers ended (wall clock); 0 before the first read. */
  private val endedAt = mutableLongStateOf(0L)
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
        val session = voiceSession.value
        val voice = session?.voiceState?.collectAsStateWithLifecycle()?.value
        RingingScreen(
          title = title.value,
          endedAt = endedAt.longValue,
          voice = voice,
          words = remember(session) { if (session == null) "" else settings.keywords().joinToString(" · ") { "«$it»" } },
          level = { session?.level ?: 0f },
          onStop = { send(TimerRingingService.STOP) },
          onSnooze = { send(TimerRingingService.SNOOZE) },
        )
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
        else endedAt.longValue = ringing.minOf { it.endsAtWall }
        if (ringing.isNotEmpty()) title.value = ringing.singleOrNull()?.let { t ->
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

/** The pulse's cycle: the ringing service's vibration (600 ms on, 400 ms off), one breath a second. */
private const val PULSE_MILLIS = 1_000
private const val PULSE_ON_MILLIS = 600
/** At its brightest, the background is Ink with this much Paper over it: a breath, never a flash. */
private const val PULSE_ALPHA = 0.08f

/**
 * 1.55.0: the ringing screen. «+0:07» counts since the first timer ended ([endedAt]), rolling; TalkBack hears one stable
 * sentence («Terminó a las 18:40»), never the seconds. The background rises over the vibration's 600 ms and settles over
 * its 400 ms pause (1 Hz, at most [PULSE_ALPHA] of Paper over Ink), read only while drawing; with reduced motion, Ink
 * and nothing moves. «Detener» is one plain touch at the bottom, under the thumb; «+1 min» is secondary, above it.
 */
@Composable
private fun RingingScreen(
  title: String,
  endedAt: Long,
  voice: AlarmVoiceUiState?,
  words: String,
  level: () -> Float,
  onStop: () -> Unit,
  onSnooze: () -> Unit,
) {
  val reduced = rememberReducedMotion()
  val pulse = if (reduced) null else rememberInfiniteTransition(label = "ringing_pulse").animateFloat(
    initialValue = 0f, targetValue = 0f,
    animationSpec = infiniteRepeatable(keyframes {
      durationMillis = PULSE_MILLIS
      0f at 0 using InstoMotion.Emphasized
      PULSE_ALPHA at PULSE_ON_MILLIS using InstoMotion.Emphasized
      0f at PULSE_MILLIS
    }),
    label = "ringing_pulse_alpha",
  )
  var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
  LaunchedEffect(endedAt) {
    while (true) {
      now = System.currentTimeMillis()
      delay(1_000L - (now - endedAt).mod(1_000L))
    }
  }
  val since = if (endedAt > 0L) "+" + ClockSpeech.clock(now - endedAt, up = true) else ""
  val spoken = remember(endedAt) {
    if (endedAt <= 0L) "" else java.util.Calendar.getInstance().apply { timeInMillis = endedAt }
      .let { "Terminó a las %d:%02d".format(it.get(java.util.Calendar.HOUR_OF_DAY), it.get(java.util.Calendar.MINUTE)) }
  }
  Box(Modifier.fillMaxSize().background(Ink).drawBehind {
    pulse?.value?.takeIf { it > 0f }?.let { drawRect(Paper.copy(alpha = it)) }
  }) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 24.dp),
      horizontalAlignment = Alignment.CenterHorizontally) {
      Text(title, style = MaterialTheme.typography.titleSmall, color = Ash, textAlign = TextAlign.Center,
        maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.fillMaxWidth().testTag("timer_ringing_title"))
      Spacer(Modifier.weight(1f))
      Box(Modifier.clearAndSetSemantics { contentDescription = spoken }.testTag("timer_ringing_since")) {
        RollingDigits(since, MaterialTheme.typography.displayLarge, Paper)
      }
      if (voice != null) {
        val clock = rememberVoiceWaveClock(capturing = voice.listening, reduced = reduced, level = level)
        Spacer(Modifier.height(24.dp))
        if (voice.listening) VoiceWave(clock, level, Paper, Modifier.fillMaxWidth().height(32.dp))
        Spacer(Modifier.height(12.dp))
        Text(voice.remainingSeconds?.let { "${voice.status} $it s" } ?: voice.status, style = MaterialTheme.typography.bodyMedium,
          color = Ash, textAlign = TextAlign.Center)
        if (!voice.finished && words.isNotEmpty()) {
          Text("Decí: $words", style = MaterialTheme.typography.bodyMedium, color = Ash, textAlign = TextAlign.Center)
        }
      }
      Spacer(Modifier.weight(1f))
      OutlinedButton(onClick = onSnooze, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text("+1 min") }
      Spacer(Modifier.height(12.dp))
      Button(onClick = onStop, modifier = Modifier.fillMaxWidth().height(80.dp).testTag("timer_ringing_stop")) {
        Text("Detener", style = MaterialTheme.typography.titleLarge)
      }
    }
  }
}
