package com.example.alarmvoice

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.NoiseSuppressor
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.example.assist.AssistantRoleHelper
import com.example.audio.EyesFreeFeedbackManager
import com.example.clock.LocalClockController
import com.example.clock.LocalTimerState
import com.example.clock.TimerRingingService
import org.vosk.Recognizer
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Listens for the configured words while an alarm rings. Local timers can promote the microphone foreground service
 * while Insto is visible, then open the microphone only when a timer actually rings.
 * Audio is read into memory, handed to Vosk on the phone and dropped; nothing is recorded, saved or sent.
 */
class AlarmVoiceStopService : Service() {
  private val main = Handler(Looper.getMainLooper())
  private var worker: Thread? = null
  @Volatile private var foreground = false

  private class ListeningSession(val id: Long, val test: Boolean, val timer: TimerRingingService.RingSession?) {
    val ui = timer?.voiceState ?: AlarmVoiceCoordinator.state
    val ringing = if (timer == null) "La alarma" else "El temporizador"

    fun isCurrent() = test || (timer?.isCurrent() ?: AlarmVoiceCoordinator.isCurrent(id))

    fun finish(message: String) {
      ui.value = ui.value.copy(status = message, listening = false, remainingSeconds = null, finished = true)
    }
  }

  override fun onBind(intent: Intent?): IBinder? = null

  override fun onCreate() {
    super.onCreate()
    instance = this
  }

  override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
    if (intent?.action == ACTION_PREPARE_TIMERS) {
      if (TimerRingingService.activeSession?.let(::startTimer) != true) settle()
      return START_NOT_STICKY
    }
    if (intent?.action == ACTION_STOP) {
      requestStop("dejé de escuchar")
      if (worker == null) settle()
      return START_NOT_STICKY
    }
    if (worker != null) return START_NOT_STICKY
    val id = intent?.getLongExtra(AlarmVoiceCoordinator.EXTRA_ALARM_ID, -1L) ?: -1L
    val test = intent?.getBooleanExtra(AlarmVoiceCoordinator.EXTRA_TEST, false) == true
    val timerId = intent?.getLongExtra(EXTRA_TIMER_RING_ID, -1L) ?: -1L
    val timer = TimerRingingService.activeSession?.takeIf { it.id == timerId }
    if (timerId >= 0) {
      if (timer == null || !startTimer(timer)) settle()
    } else {
      if (!startListening(ListeningSession(id, test, null))) settle()
    }
    return START_NOT_STICKY
  }

  private fun startTimer(timer: TimerRingingService.RingSession): Boolean {
    if (worker != null || timer.listeningStarted || !timer.isCurrent() || !AlarmVoiceSettings(this).isEnabled() ||
      checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return false
    return startListening(ListeningSession(-1L, false, timer))
  }

  private fun startListening(session: ListeningSession): Boolean {
    if (!showForeground(listeningNotification(session.timer != null))) {
      session.finish("No se pudo abrir el micrófono.")
      return false
    }
    session.timer?.listeningStarted = true
    listeningTimerId = session.timer?.id ?: -1L
    stopReason.set(null)
    runningState.value = true
    worker = thread(name = "alarm-voice-listen") {
      try { listen(session) } finally {
        if (session.timer == null) AlarmVolumeDucker.restore(this)
        else session.timer.setListeningVolume(null)
        AlarmVoiceEngine.release()
        main.post {
          if (instance !== this && instance?.worker != null) return@post
          listeningTimerId = -1L
          worker = null
          runningState.value = false
          settle()
        }
      }
    }
    return true
  }

  private fun settle() {
    if (instance !== this || worker != null) return
    // An alarm or recognition test may have been using the microphone when the local timer rang.
    if (foreground && TimerRingingService.activeSession?.let(::startTimer) == true) return
    if (needsTimerStandby(this) && showForeground(standbyNotification())) return
    foreground = false
    ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
    stopSelf()
  }

  private fun showForeground(notification: Notification): Boolean = runCatching<Unit> {
    if (foreground) {
      if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) {
        getSystemService(NotificationManager::class.java)?.notify(AlarmVoiceCoordinator.NOTIFICATION_LISTENING, notification)
      }
    } else {
      AlarmVoiceCoordinator.ensureChannels(this)
      val type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
      ServiceCompat.startForeground(this, AlarmVoiceCoordinator.NOTIFICATION_LISTENING, notification, type)
      foreground = true
    }
  }.onFailure { AlarmVoiceLog.add(this, "Android no dejó preparar la escucha: ${it.javaClass.simpleName}") }.isSuccess

  private fun standbyNotification() = NotificationCompat.Builder(this, AlarmVoiceCoordinator.CHANNEL_LISTENING)
    .setSmallIcon(com.example.R.drawable.ic_mic_pulse)
    .setContentTitle("Parada por voz preparada")
    .setContentText("El micrófono se abrirá cuando suene un temporizador.")
    .setOngoing(true)
    .setSilent(true)
    .setCategory(NotificationCompat.CATEGORY_SERVICE)
    .build()

  override fun onDestroy() {
    if (instance === this) instance = null
    foreground = false
    requestStop("servicio destruido")
    // The worker restores it too; this covers a worker that never ran.
    if (worker == null) AlarmVolumeDucker.restore(this)
    super.onDestroy()
  }

  private fun listeningNotification(timer: Boolean) = NotificationCompat.Builder(this, AlarmVoiceCoordinator.CHANNEL_LISTENING)
    .setSmallIcon(com.example.R.drawable.ic_mic_pulse)
    .setContentTitle(if (timer) "Escuchando para detener el temporizador" else "Escuchando para apagar la alarma")
    .setContentText("Nada se graba ni se envía.")
    .setOngoing(true)
    .setSilent(true)
    .setCategory(NotificationCompat.CATEGORY_SERVICE)
    .addAction(0, "Dejar de escuchar", PendingIntent.getService(this, 3,
      Intent(this, AlarmVoiceStopService::class.java).setAction(ACTION_STOP),
      PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE))
    .build()

  @SuppressLint("MissingPermission") // Checked right before creating the AudioRecord.
  private fun listen(session: ListeningSession) {
    val settings = AlarmVoiceSettings(this)
    val keywords = settings.keywords()
    val windowMs = settings.windowSeconds() * 1000L
    val ui = session.ui
    if (!session.isCurrent()) { session.finish("${session.ringing} ya no está sonando."); return }
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
      session.finish("Falta el permiso de micrófono."); return
    }
    ui.value = AlarmVoiceUiState(status = "Preparando el reconocimiento…")
    val health = com.example.phone.CapabilityHealthRuntime.current()
    val lease = AlarmVoiceEngine.obtain(this)
    health?.report("vosk.load", if (lease == null) com.example.phone.HealthCode.MODEL_LOAD else com.example.phone.HealthCode.VERIFIED)
    if (lease == null) {
      AlarmVoiceLog.add(this, "No se pudo cargar el modelo de voz")
      session.finish("No se pudo cargar el modelo de voz."); return
    }
    // The lease keeps the model open under the recognizer, whatever else releases it meanwhile.
    try { listen(session, settings, keywords, windowMs, lease.model) } finally { lease.close() }
  }

  @SuppressLint("MissingPermission") // Checked by listen(session) right before.
  private fun listen(session: ListeningSession, settings: AlarmVoiceSettings, keywords: List<String>, windowMs: Long,
    model: org.vosk.Model) {
    val ui = session.ui
    val test = session.test
    val health = com.example.phone.CapabilityHealthRuntime.current()
    if (!test) waitBeforeListening(session, settings.delaySeconds())?.let { reason ->
      AlarmVoiceLog.add(this, "Fin de la espera previa: $reason")
      session.finish(if (reason == "fin del aviso") "${session.ringing} ya no está sonando." else "Dejé de escuchar.")
      return
    }
    val rate = SAMPLE_RATE
    val minBuffer = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
    val frame = ShortArray(rate / 10) // 100 ms
    var record: AudioRecord? = null
    var recognizer: Recognizer? = null
    val effects = mutableListOf<AudioEffect>()
    var outcome = "tiempo agotado"
    try {
      recognizer = Recognizer(model, rate.toFloat(), KeywordMatcher.grammarJson(keywords)).apply { setWords(true) }
      record = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT, maxOf(minBuffer, frame.size * 2 * 4))
      if (record.state != AudioRecord.STATE_INITIALIZED) throw IllegalStateException("AudioRecord sin inicializar")
      if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(record.audioSessionId)?.let { it.enabled = true; effects += it }
      if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(record.audioSessionId)?.let { it.enabled = true; effects += it }
      record.startRecording()
      if (!test && settings.duckEnabled()) {
        val percent = settings.duckPercent()
        if (session.timer == null) AlarmVolumeDucker.duck(this, percent)
        else session.timer.setListeningVolume(percent)
      }
      health?.report("system.foreground", com.example.phone.HealthCode.VERIFIED)
      var captured = false
      AlarmVoiceLog.add(this, "Escuchando ${windowMs / 1000} s" + (if (test) " (prueba)" else "") +
        "; eco: ${if (effects.any { it is AcousticEchoCanceler }) "sí" else "no"}, ruido: ${if (effects.any { it is NoiseSuppressor }) "sí" else "no"}")
      val confirm = PartialConfirmation(keywords)
      val deadline = System.currentTimeMillis() + windowMs
      var heard: String? = null
      var lastSecond = -1
      while (true) {
        val now = System.currentTimeMillis()
        if (now >= deadline) break
        stopReason.get()?.let { outcome = it; break }
        if (!session.isCurrent()) { outcome = "fin del aviso"; break }
        val remaining = ((deadline - now + 999) / 1000).toInt()
        if (remaining != lastSecond) {
          lastSecond = remaining
          ui.value = AlarmVoiceUiState(status = "Escuchando…", listening = true, remainingSeconds = remaining)
        }
        val n = record.read(frame, 0, frame.size)
        // A negative value is an AudioRecord error (dead object, invalid operation): it would repeat at once, spinning
        // the CPU until the deadline. Stop listening instead.
        if (n < 0) { outcome = "error del micrófono ($n)"; break }
        if (n == 0) continue
        session.timer?.let { timer -> timer.level = peakLevel(frame, n) }
        if (!captured && (0 until n).any { frame[it] != 0.toShort() }) {
          captured = true
          if (!test) health?.report("alarm.listening", com.example.phone.HealthCode.VERIFIED)
        }
        heard = if (recognizer.acceptWaveForm(frame, n)) {
          confirm.reset()
          KeywordMatcher.matchWords(AlarmVoiceEngine.words(recognizer.result), keywords)
        } else confirm.onPartial(AlarmVoiceEngine.partial(recognizer.partialResult))
        if (heard != null) break
      }
      if (heard != null && stopReason.get() == null && session.isCurrent()) {
        runCatching { record.stop() }
        outcome = if (test) {
          ui.value = AlarmVoiceUiState(status = "Te escuché: «$heard»", detail = "Era una prueba: no se apagó nada.")
          "prueba: reconoció «$heard»"
        } else if (session.timer != null) {
          if (session.timer.dismiss()) {
            health?.report("alarm.stop_voice", com.example.phone.HealthCode.VERIFIED)
            "temporizador detenido por voz («$heard»)"
          } else "no se pudo detener el temporizador"
        } else {
          ui.value = AlarmVoiceUiState(status = "Apagando…", detail = "Escuché «$heard».")
          val method = AlarmVoiceCoordinator.dismiss(this, expectedId = session.id)
          "apagada por voz («$heard») con $method"
        }
        EyesFreeFeedbackManager.playSentCue(this, false)
      }
    } catch (e: Throwable) {
      health?.report("alarm.listening", com.example.phone.HealthCode.MICROPHONE,
        stage = com.example.phone.HealthStage.CAPTURE)
      outcome = "error: ${e.javaClass.simpleName}"
    } finally {
      runCatching { record?.stop() }
      runCatching { record?.release() }
      effects.forEach { runCatching { it.release() } }
      runCatching { recognizer?.close() }
      session.timer?.level = 0f
      AlarmVoiceLog.add(this, "Fin de la escucha: $outcome")
      session.finish(when {
        outcome.startsWith("temporizador detenido") -> "Temporizador detenido."
        outcome == "no se pudo detener el temporizador" -> "No se pudo detener el temporizador."
        outcome.startsWith("apagada") -> "Alarma apagada."
        outcome.startsWith("prueba") -> ui.value.status
        outcome == "tiempo agotado" -> "Se terminó el tiempo de escucha. ${session.ringing} sigue sonando."
        outcome.startsWith("error") -> "No se pudo escuchar ($outcome)."
        else -> "Dejé de escuchar."
      })
    }
  }

  /**
   * Lets the alarm ring at its own volume for [seconds] before ducking and opening the microphone. Returns why the
   * wait ended early (stop requested, alarm turned off), or null once it ran out and listening should start.
   */
  private fun waitBeforeListening(session: ListeningSession, seconds: Int): String? {
    if (seconds > 0) AlarmVoiceLog.add(this, "Espero $seconds s antes de escuchar")
    val ui = session.ui
    val deadline = System.currentTimeMillis() + seconds * 1000L
    var lastSecond = -1
    while (true) {
      val now = System.currentTimeMillis()
      stopReason.get()?.let { return it }
      if (!session.isCurrent()) return "fin del aviso"
      if (now >= deadline) return null
      val remaining = ((deadline - now + 999) / 1000).toInt()
      if (remaining != lastSecond) {
        lastSecond = remaining
        ui.value = AlarmVoiceUiState(status = "Empiezo a escuchar en…", remainingSeconds = remaining)
      }
      // 1.58.0: once per second, when the number changes; a stop request or the alarm going away wakes it at once.
      val untilNextSecond = ((deadline - now - 1) % 1000L) + 1
      synchronized(wakeSignal) { if (stopReason.get() == null) wakeSignal.wait(untilNextSecond) }
    }
  }

  /** 1.55.0: the frame's peak as the wave draws it, 0..1, on the scale of the panel's recorder. */
  private fun peakLevel(frame: ShortArray, n: Int): Float {
    var peak = 0
    for (i in 0 until n) { val v = kotlin.math.abs(frame[i].toInt()); if (v > peak) peak = v }
    return (peak / 22_000f).coerceIn(0f, 1f)
  }

  companion object {
    const val SAMPLE_RATE = 16_000
    const val ACTION_STOP = "com.example.alarmvoice.STOP_LISTENING"
    private const val ACTION_PREPARE_TIMERS = "com.example.alarmvoice.PREPARE_TIMERS"
    private const val EXTRA_TIMER_RING_ID = "com.example.alarmvoice.TIMER_RING_ID"
    private val runningState = MutableStateFlow(false)
    internal val running = runningState.asStateFlow()
    val isRunning get() = runningState.value
    private val stopReason = AtomicReference<String?>(null)
    private val wakeSignal = Object()
    @Volatile private var listeningTimerId = -1L
    @Volatile private var instance: AlarmVoiceStopService? = null

    private fun needsTimerStandby(context: Context): Boolean =
      AlarmVoiceSettings(context).isEnabled() &&
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED &&
        LocalClockController.timers(context).any { it.state == LocalTimerState.RUNNING }

    /** Stops the listening loop, if any, with [reason] for the log. Never touches the alarm. */
    fun requestStop(reason: String) { if (isRunning && stopReason.compareAndSet(null, reason)) wake() }

    /** Wakes the wait before listening (a stop request, or the alarm's state changed) so it checks at once. */
    internal fun wake() = synchronized(wakeSignal) { wakeSignal.notifyAll() }

    internal fun requestAlarmStop(reason: String) {
      if (listeningTimerId < 0) requestStop(reason)
    }

    internal fun refreshTimerStandby(context: Context, mayStart: Boolean = true) {
      val current = instance?.takeIf { it.foreground }
      if (current != null) {
        current.main.post { current.settle() }
      } else if (mayStart && needsTimerStandby(context)) {
        startService(context, Intent(context, AlarmVoiceStopService::class.java).setAction(ACTION_PREPARE_TIMERS))
      }
    }

    /** Called on the main thread, first by the ring service and again if Android opens the ringing screen. */
    internal fun startForTimer(context: Context, timer: TimerRingingService.RingSession, screenVisible: Boolean = false) {
      if (timer.listeningStarted || !timer.isCurrent() || !AlarmVoiceSettings(context).isEnabled() ||
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return
      val current = instance?.takeIf { it.foreground }
      if (current != null) {
        current.startTimer(timer)
      } else if ((screenVisible || AssistantRoleHelper.isDefaultAssistant(context)) &&
        !startService(context, Intent(context, AlarmVoiceStopService::class.java).putExtra(EXTRA_TIMER_RING_ID, timer.id))) {
        timer.voiceState.value = AlarmVoiceUiState(status = "No se pudo abrir el micrófono.", finished = true)
      }
    }

    /** Only from the visible [AlarmVoiceStopActivity]. */
    fun start(context: Context, id: Long, test: Boolean) {
      val intent = Intent(context, AlarmVoiceStopService::class.java)
        .putExtra(AlarmVoiceCoordinator.EXTRA_ALARM_ID, id).putExtra(AlarmVoiceCoordinator.EXTRA_TEST, test)
      startService(context, intent)
    }

    private fun startService(context: Context, intent: Intent): Boolean =
      runCatching { androidx.core.content.ContextCompat.startForegroundService(context, intent) }
        .onFailure { AlarmVoiceLog.add(context, "No pude iniciar el servicio de escucha: ${it.javaClass.simpleName}") }
        .getOrNull() != null
  }
}
