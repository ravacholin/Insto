package com.example.clock

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.R
import com.example.alarmvoice.AlarmVoiceSettings
import com.example.alarmvoice.AlarmVoiceStopService
import com.example.alarmvoice.AlarmVoiceUiState
import com.example.assist.AssistantRoleHelper
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlinx.coroutines.flow.MutableStateFlow

/**
 * Rings while an Insto timer has ended (1.51.0): the alarm sound in a loop and vibration, a notification that opens
 * [TimerRingingActivity] over the lock screen, and «Detener» / «+1 min». It stops by itself after [TIMEOUT].
 */
class TimerRingingService : Service() {
  private var player: MediaPlayer? = null
  private var vibrating = false
  private val handler = Handler(Looper.getMainLooper())
  private val timeout = Runnable { stop() }
  private var session: RingSession? = null
  /** 1.54.0: the audio focus of the ring (an [AudioFocusRequest] from API 26), held from a new session to its end. */
  private var focus: Any? = null
  /** A loss of focus never silences the ring: a timer that ended keeps sounding until it is stopped. */
  private val focusListener = AudioManager.OnAudioFocusChangeListener { }

  internal inner class RingSession(val id: Long) {
    val voiceState = MutableStateFlow(AlarmVoiceUiState())
    /** 1.55.0: the microphone's level while the voice listens, 0..1, for the ringing screen's wave only. */
    @Volatile var level = 0f
    var listeningStarted = false
    private var fullVolumeUntil = 0L
    private var gain = 1f
    private val applyGain = Runnable {
      if (isCurrent()) runCatching { player?.setVolume(gain, gain) }
    }

    fun isCurrent() = activeSession === this

    fun soundStarted() {
      fullVolumeUntil = SystemClock.uptimeMillis() + FIRST_ALERT_MS
      scheduleGain()
    }

    /** The recognition worker can lower this player independently of the system alarm volume. */
    fun setListeningVolume(percent: Int?) {
      handler.post {
        if (!isCurrent()) return@post
        gain = percent?.let { sqrt(it.coerceIn(10, 100) / 100f) } ?: 1f
        scheduleGain()
      }
    }

    private fun scheduleGain() {
      handler.removeCallbacks(applyGain)
      if (gain >= 1f) applyGain.run() else handler.postAtTime(applyGain, fullVolumeUntil)
    }

    fun cancelVolumeChanges() {
      handler.removeCallbacks(applyGain)
    }

    /** Called by the voice worker. Only the ring it listened to can be stopped. */
    fun dismiss(): Boolean {
      val dismiss = FutureTask {
        if (!isCurrent() || !AlarmVoiceSettings(this@TimerRingingService).isEnabled()) return@FutureTask false
        if (LocalClockController.ringing(this@TimerRingingService).isEmpty()) return@FutureTask false
        stop()
        true
      }
      if (!handler.post(dismiss)) return false
      return runCatching { dismiss.get(2_500L, TimeUnit.MILLISECONDS) }
        .onFailure { dismiss.cancel(false) }
        .getOrDefault(false)
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int =
    // 1.54.0: the wake lock taken when the timer ended is released once this start is handled (in foreground, ringing).
    try { handle(intent) } finally { TimerWakeLock.release() }

  private fun handle(intent: Intent?): Int {
    // Android requires startForeground soon after every start, even one that only stops.
    // It also replaces the fallback notification, which has the same id.
    val ringing = LocalClockController.ringing(this)
    startForeground(NOTIFICATION_ID, notification(this, ringing))
    when (intent?.action) {
      STOP -> { stop(); return START_NOT_STICKY }
      SNOOZE -> { LocalClockController.snoozeRinging(this); stop(); return START_NOT_STICKY }
    }
    if (ringing.isEmpty()) { stop(); return START_NOT_STICKY }
    val newSession = session == null
    if (newSession) {
      session = RingSession(sessionIds.incrementAndGet()).also { activeSession = it }
      TimerAlarmVolume.ensureAudible(this)
      requestFocus()
    }
    ring()
    handler.removeCallbacks(timeout)
    handler.postDelayed(timeout, TIMEOUT)
    if (newSession) {
      session?.let(::startVoice)
      // 1.54.0: a ringing screen opened before the service (fallback notification) picks up the voice session.
      sendBroadcast(Intent(CHANGED).setPackage(packageName))
    }
    return START_NOT_STICKY
  }

  /**
   * 1.54.0: music (Spotify…) pauses while the timer rings, and does not cover the sound nor the voice recognition. It
   * comes back by itself when the focus is abandoned in [endSession].
   */
  private fun requestFocus() {
    val audio = getSystemService(AudioManager::class.java) ?: return
    runCatching {
      if (Build.VERSION.SDK_INT >= 26) {
        val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT).setAudioAttributes(ALARM_AUDIO)
          .setOnAudioFocusChangeListener(focusListener, handler).build()
        focus = request
        audio.requestAudioFocus(request)
      } else {
        focus = focusListener
        @Suppress("DEPRECATION") audio.requestAudioFocus(focusListener, AudioManager.STREAM_ALARM, AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
      }
    }.onFailure { Log.w(TAG, "No se pudo pedir el foco de audio del temporizador", it) }
  }

  private fun abandonFocus() {
    val held = focus ?: return
    focus = null
    val audio = getSystemService(AudioManager::class.java) ?: return
    runCatching {
      if (Build.VERSION.SDK_INT >= 26) (held as? AudioFocusRequest)?.let(audio::abandonAudioFocusRequest)
      else @Suppress("DEPRECATION") audio.abandonAudioFocus(focusListener)
    }
  }

  private fun startVoice(ring: RingSession) {
    AlarmVoiceStopService.startForTimer(this, ring)
    if (ring.listeningStarted || AlarmVoiceStopService.isRunning || !AlarmVoiceSettings(this).isEnabled() ||
      !AssistantRoleHelper.isDefaultAssistant(this)) return
    // If Android refused to start the microphone service, the assistant can try to bring up the ring screen.
    handler.postDelayed({
      if (ring.isCurrent() && !ring.listeningStarted && !AlarmVoiceStopService.isRunning) {
        runCatching { startActivity(screenIntent(this)) }
      }
    }, 1_200L)
  }

  private fun playAlarm(bundled: Boolean = true) {
    val next = runCatching { MediaPlayer() }.getOrElse {
      Log.w(TAG, "No se pudo crear el reproductor del temporizador", it)
      return
    }
    val started = runCatching {
      next.apply {
        setAudioAttributes(ALARM_AUDIO)
        setWakeMode(this@TimerRingingService, PowerManager.PARTIAL_WAKE_LOCK)
        if (bundled) {
          checkNotNull(resources.openRawResourceFd(R.raw.insto_timer_alarm)).use { setDataSource(it) }
        } else {
          val uri = RingtoneManager.getActualDefaultRingtoneUri(this@TimerRingingService, RingtoneManager.TYPE_ALARM)
          setDataSource(this@TimerRingingService, checkNotNull(uri))
        }
        setOnErrorListener { failed, what, extra ->
          if (player === failed) {
            Log.w(TAG, "Error de reproducción del temporizador ($what, $extra)")
            releasePlayer()
            if (bundled && session != null) playAlarm(bundled = false)
          }
          true
        }
        isLooping = true
        prepare()
        start()
      }
    }.onFailure { Log.w(TAG, "No se pudo reproducir el sonido del temporizador", it) }.isSuccess
    if (started) {
      player = next
      session?.soundStarted()
    } else {
      next.release()
      if (bundled) playAlarm(bundled = false)
    }
  }

  private fun releasePlayer() {
    val current = player
    player = null
    current?.release()
  }

  private fun ring() {
    if (player == null) playAlarm()
    if (!vibrating) vibrator()?.let { vibrator ->
      vibrating = true
      runCatching {
        when {
          Build.VERSION.SDK_INT >= 33 -> vibrator.vibrate(
            VibrationEffect.createWaveform(PATTERN, 0),
            VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM),
          )
          Build.VERSION.SDK_INT >= 26 -> @Suppress("DEPRECATION")
            vibrator.vibrate(VibrationEffect.createWaveform(PATTERN, 0), ALARM_AUDIO)
          else -> @Suppress("DEPRECATION") vibrator.vibrate(PATTERN, 0, ALARM_AUDIO)
        }
      }
    }
  }

  private fun vibrator(): Vibrator? = if (Build.VERSION.SDK_INT >= 31)
    getSystemService(VibratorManager::class.java)?.defaultVibrator
    else @Suppress("DEPRECATION") getSystemService(Vibrator::class.java)

  /** Silence; timers that were still ringing when it timed out are left as ended (dropped). */
  private fun stop() {
    if (LocalClockController.ringing(this).isNotEmpty()) LocalClockController.stopRinging(this)
    handler.removeCallbacks(timeout)
    releasePlayer()
    if (vibrating) runCatching { vibrator()?.cancel() }
    vibrating = false
    endSession()
    stopForeground(STOP_FOREGROUND_REMOVE)
    stopSelf()
    sendBroadcast(Intent(CHANGED).setPackage(packageName))
    // 1.52.0: a timer that «+1 min» put back to run shows its Live Update again.
    com.example.phone.LiveUpdates.refresh(this)
  }

  override fun onDestroy() {
    handler.removeCallbacks(timeout)
    releasePlayer()
    endSession()
    if (vibrating) runCatching { vibrator()?.cancel() }
    super.onDestroy()
  }

  private fun endSession() {
    abandonFocus()
    session?.cancelVolumeChanges()
    if (session != null && activeSession === session) {
      activeSession = null
      TimerAlarmVolume.restore(this)
    }
    session = null
  }

  companion object {
    private const val TAG = "TimerRingingService"
    private const val NOTIFICATION_ID = 51
    private const val CHANNEL = "insto_timer_ring"
    private const val FALLBACK_CHANNEL = "insto_timer_ring_fallback"
    internal const val STOP = "com.example.clock.TIMER_STOP"
    internal const val SNOOZE = "com.example.clock.TIMER_SNOOZE"
    /** Told to the ringing screen so it closes when the ringing ends elsewhere. */
    internal const val CHANGED = "com.example.clock.TIMER_RING_CHANGED"
    private const val TIMEOUT = 10 * 60_000L
    private const val FIRST_ALERT_MS = 1_200L
    private val ALARM_AUDIO = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
      .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build()
    private val PATTERN = longArrayOf(0, 600, 400)

    /**
     * Starts ringing when a timer rings, or stops when none does any more. 1.54.0: false when a timer rings and Android
     * refused to start the service; the caller then posts [fallback].
     */
    fun update(context: Context): Boolean {
      val app = context.applicationContext
      return if (LocalClockController.ringing(app).isEmpty()) {
        // Only a running service receives this; nothing is started just to stop.
        if (activeSession != null) LocalClockController.startService(app, Intent(app, TimerRingingService::class.java).setAction(STOP))
        // Without a service, a fallback notification may be what is left of the ring.
        else runCatching { app.getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID) }
        app.sendBroadcast(Intent(CHANGED).setPackage(app.packageName))
        true
      } else LocalClockController.startService(app, Intent(app, TimerRingingService::class.java))
    }

    /**
     * 1.54.0: the ring when the service could not start. A notification of its own channel that sounds the alarm
     * (insistent, until it is answered or [TIMEOUT]) and vibrates, opens [TimerRingingActivity] over the lock screen
     * (which then starts the service) and has the same «Detener» and «+1 min». Same id as the service's: never two.
     */
    internal fun fallback(context: Context) {
      val app = context.applicationContext
      val ringing = LocalClockController.ringing(app)
      if (ringing.isEmpty()) return
      runCatching {
        val manager = app.getSystemService(NotificationManager::class.java) ?: return
        val sound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
          ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
          NotificationChannel(FALLBACK_CHANNEL, "Insto · temporizador (respaldo)", NotificationManager.IMPORTANCE_HIGH).apply {
            setSound(sound, ALARM_AUDIO)
            enableVibration(true)
            vibrationPattern = PATTERN
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
          })
        val builder = builder(app, FALLBACK_CHANNEL, ringing).setTimeoutAfter(TIMEOUT)
        if (Build.VERSION.SDK_INT < 26) @Suppress("DEPRECATION") builder.setSound(sound, AudioManager.STREAM_ALARM).setVibrate(PATTERN)
        val notification = builder.build().apply { flags = flags or Notification.FLAG_INSISTENT }
        manager.notify(NOTIFICATION_ID, notification)
      }.onFailure { Log.w(TAG, "No se pudo publicar el aviso de respaldo del temporizador", it) }
    }

    private val sessionIds = AtomicLong()
    @Volatile internal var activeSession: RingSession? = null
      private set

    fun action(context: Context, action: String): PendingIntent {
      val intent = Intent(context, TimerRingingService::class.java).setAction(action)
      return if (Build.VERSION.SDK_INT >= 26) PendingIntent.getForegroundService(context, action.hashCode(), intent,
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        else PendingIntent.getService(context, action.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
    }

    private fun screenIntent(context: Context) = Intent(context, TimerRingingActivity::class.java)
      .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_USER_ACTION)

    internal fun notification(context: Context, ringing: List<LocalTimer>): Notification {
      val manager = context.getSystemService(NotificationManager::class.java)
      if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "Insto · temporizadores que suenan", NotificationManager.IMPORTANCE_HIGH).apply {
          // The service plays the sound itself, in a loop.
          setSound(null, null)
          enableVibration(false)
        })
      return builder(context, CHANNEL, ringing).build()
    }

    /** The ring's notification, of the service or of the fallback: the same title, screen and actions. */
    private fun builder(context: Context, channel: String, ringing: List<LocalTimer>): NotificationCompat.Builder {
      val screen = PendingIntent.getActivity(context, 0, screenIntent(context),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      val title = ringing.singleOrNull()?.let { "Terminó el temporizador ${it.label.ifBlank { null }?.let { l -> "«$l»" } ?: "de ${ClockSpeech.duration(it.durationMs)}"}" }
        ?: if (ringing.isEmpty()) "Temporizador de Insto" else "Terminaron ${ringing.size} temporizadores"
      return NotificationCompat.Builder(context, channel).setSmallIcon(com.example.R.drawable.ic_insto_live)
        .setContentTitle(title).setContentText("Tocá Detener o sumá un minuto.")
        .setCategory(NotificationCompat.CATEGORY_ALARM).setPriority(NotificationCompat.PRIORITY_MAX)
        .setVisibility(NotificationCompat.VISIBILITY_PUBLIC).setOngoing(true)
        .setContentIntent(screen).setFullScreenIntent(screen, true)
        .addAction(0, "Detener", action(context, STOP))
        .addAction(0, "+1 min", action(context, SNOOZE))
    }
  }
}

/** Alarms of [LocalClockController], and the moments their alarms must be armed again. */
class LocalClockReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    val pending = goAsync()
    Thread({
      try { runCatching { LocalClockController.receive(context.applicationContext, intent) } }
      finally { pending.finish() }
    }, "insto-temporizador").start()
  }
}
