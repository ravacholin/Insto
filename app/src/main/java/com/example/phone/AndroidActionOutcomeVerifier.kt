package com.example.phone

import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.session.MediaController
import android.media.session.MediaSession
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.core.content.ContextCompat

/**
 * Reads back what [ActionOutcomeRules] judges (1.20.0): the music stream, the ringer mode and the effective
 * interruption filter (not what the setter returned), the torch through the camera's callback, the playback of the
 * active media session, and Insto's own temporary mode. Reads only: it never changes anything. Never waits on the main
 * thread: there, what Android has not reported yet reads as unknown, and the panel finishes the check with [settle].
 */
class AndroidActionOutcomeVerifier(private val context: Context) : ActionOutcomeVerifier {
  override fun read(command: PhoneCommand): DeviceReading? = when (command) {
    is PhoneCommand.Volume -> context.getSystemService(AudioManager::class.java)?.let {
      DeviceReading(volume = it.getStreamVolume(AudioManager.STREAM_MUSIC), volumeMax = it.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
        audioRoute = if (command.operation == VolumeOp.SET) volumeRoute(it) else null)
    }
    is PhoneCommand.Torch -> DeviceReading(torch = TorchState.read(context))
    is PhoneCommand.Platform -> when (command.action) {
      PlatformAction.SILENT_ON, PlatformAction.SILENT_OFF, PlatformAction.VIBRATE_ON ->
        DeviceReading(ringerMode = context.getSystemService(AudioManager::class.java)?.ringerMode)
      PlatformAction.DND_ON, PlatformAction.DND_OFF ->
        DeviceReading(interruptionFilter = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter)
      else -> null
    }
    is PhoneCommand.TemporaryMode, PhoneCommand.EndMode -> {
      val manager = TemporaryModeManager(context)
      val lease = manager.read()
      val target = (command as? PhoneCommand.TemporaryMode)?.let {
        when (it.kind) {
          ModeKind.MEDIA_VOLUME -> context.getSystemService(AudioManager::class.java)?.let { audio ->
            ActionOutcomeRules.volumeIndex(audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC), it.percent)
          }
          ModeKind.SILENT -> AudioManager.RINGER_MODE_SILENT
          ModeKind.DND -> NotificationManager.INTERRUPTION_FILTER_PRIORITY
        }
      }
      val kind = (command as? PhoneCommand.TemporaryMode)?.kind
      val current = kind?.let(manager::current)
      DeviceReading(temporaryActive = lease != null, temporaryLease = lease, temporaryTarget = target,
        temporaryCurrent = current,
        temporaryHeld = lease != null && lease.kind == kind && lease.owned &&
          !TemporaryModePolicy.expired(lease, System.currentTimeMillis()) && current == lease.applied)
    }
    is PhoneCommand.Media -> DeviceReading(playing = playing(command.packageName))
    // 1.50.0: what the sessions play, to judge a playback request ([PlaybackVerification]).
    is PhoneCommand.MusicSearch -> DeviceReading(playback = AndroidMediaPlaybackPort(context).read())
    else -> null
  }

  private fun volumeRoute(audio: AudioManager): String? {
    if (Build.VERSION.SDK_INT < 33 || audio.isVolumeFixed) return null
    return runCatching {
      val outputs = audio.getAudioDevicesForAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build())
      val speaker = outputs.singleOrNull()?.takeIf { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
      speaker?.let { sha256("${it.type}:${it.id}:${it.address}") }
    }.getOrNull()
  }

  /** The active session's playback (the named app's, else the first one); null without notification access. */
  private fun playing(packageName: String?): Boolean? = runCatching {
    val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
    val sessions = manager.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
    val session = (if (packageName != null) sessions.firstOrNull { it.packageName == packageName } else sessions.firstOrNull()) ?: return null
    when (session.playbackState?.state) {
      PlaybackState.STATE_PLAYING, PlaybackState.STATE_BUFFERING -> true
      PlaybackState.STATE_PAUSED, PlaybackState.STATE_STOPPED, PlaybackState.STATE_NONE -> false
      else -> null
    }
  }.getOrNull()

  /**
   * After the action, media sessions, the torch, the ringer and Do not disturb report asynchronously. Off the main
   * thread this waits for Android's change signal ([watch]), up to [OutcomeSettling.timeoutMillis]; on the main thread
   * it reads once (the panel waits with [settle] instead, off the main thread).
   */
  override fun verify(command: PhoneCommand, before: DeviceReading?, result: PhoneActionResult): Observation {
    val first = reread(command, before, result)
    if (Looper.myLooper() == Looper.getMainLooper()) return first
    // A playback request has its own follow-up (one other mechanism at most): Instinct's worker thread waits for it.
    if (spotify(result)) return kotlinx.coroutines.runBlocking { MediaPlaybackCoordinator.android(context).followSpotify(result) }
    if (playback(command, result)) return kotlinx.coroutines.runBlocking {
      MediaPlaybackCoordinator.android(context).follow(command as PhoneCommand.MusicSearch, result)
    }
    return OutcomeSettling.settleBlocking(first, OutcomeSettling.timeoutMillis(command, result), watch(command)) {
      reread(command, before, result)
    }
  }

  /** The panel's wait: suspends (off the main thread) until [first] settles; cancelling stops listening. */
  suspend fun settle(command: PhoneCommand, before: DeviceReading?, result: PhoneActionResult, first: Observation): Observation =
    if (spotify(result)) MediaPlaybackCoordinator.android(context).followSpotify(result)
    else if (playback(command, result)) MediaPlaybackCoordinator.android(context).follow(command as PhoneCommand.MusicSearch, result)
    else OutcomeSettling.settle(first, OutcomeSettling.timeoutMillis(command, result), watch(command)) {
      reread(command, before, result)
    }

  private fun spotify(result: PhoneActionResult) = result.outcome == PhoneActionOutcome.HANDOFF &&
    PlaybackDispatch.of(result.executionData)?.mechanism == PlaybackMechanism.SPOTIFY_API

  /** A playback request that was sent and can still be confirmed by its session. */
  private fun playback(command: PhoneCommand, result: PhoneActionResult): Boolean = command is PhoneCommand.MusicSearch &&
    result.outcome == PhoneActionOutcome.HANDOFF && PlaybackDispatch.of(result.executionData)?.awaits == true

  /** One more reading of the real state, judged; never runs anything. For a check that cannot wait any longer. */
  fun reread(command: PhoneCommand, before: DeviceReading?, result: PhoneActionResult): Observation {
    val after = runCatching { read(command) }.getOrNull()
    val observation = ActionOutcomeRules.judge(command, before, after, result)
    return if (observation.verdict == OutcomeVerdict.VERIFIED) observation.copy(reading = after) else observation
  }

  /** Android's change signal for what [command] is judged on: callbacks and broadcasts, never polling. */
  fun watch(command: PhoneCommand): OutcomeSettling.Watch = OutcomeSettling.Watch { onChange ->
    when (command) {
      is PhoneCommand.Torch -> TorchState.listen(context, onChange)
      is PhoneCommand.Media -> watchMedia(command.packageName, onChange)
      is PhoneCommand.MusicSearch -> watchMedia(command.app?.packageName, onChange)
      is PhoneCommand.Platform -> watchBroadcasts(onChange)
      is PhoneCommand.TemporaryMode -> if (command.kind == ModeKind.MEDIA_VOLUME) null else watchBroadcasts(onChange)
      else -> null
    }
  }

  private fun watchBroadcasts(onChange: () -> Unit): AutoCloseable? {
    val receiver = object : BroadcastReceiver() {
      override fun onReceive(context: Context, intent: Intent) = onChange()
    }
    val filter = IntentFilter().apply {
      addAction(AudioManager.RINGER_MODE_CHANGED_ACTION)
      addAction(NotificationManager.ACTION_INTERRUPTION_FILTER_CHANGED)
    }
    // Protected system broadcasts: delivered to a receiver that is not exported.
    ContextCompat.registerReceiver(context, receiver, filter, null, Handler(signalThread.looper), ContextCompat.RECEIVER_NOT_EXPORTED)
    return AutoCloseable { runCatching { context.unregisterReceiver(receiver) } }
  }

  /**
   * The active session's playback and track callbacks, and the list of sessions (the app may start its session late).
   * Also the playback coordinator's signal ([AndroidMediaPlaybackPort.watch]).
   */
  internal fun watchMedia(packageName: String?, onChange: () -> Unit): AutoCloseable? = runCatching {
    val manager = context.getSystemService(MediaSessionManager::class.java) ?: return null
    val component = ComponentName(context, MediaAccessService::class.java)
    val handler = Handler(signalThread.looper)
    val callback = object : MediaController.Callback() {
      override fun onPlaybackStateChanged(state: PlaybackState?) = onChange()
      override fun onMetadataChanged(metadata: android.media.MediaMetadata?) = onChange()
      override fun onSessionDestroyed() = onChange()
    }
    val lock = Any()
    val watched = mutableMapOf<MediaSession.Token, MediaController>()
    var closed = false
    fun follow(sessions: List<MediaController>?) {
      val next = sessions.orEmpty().filter { packageName == null || it.packageName == packageName }.associateBy { it.sessionToken }
      (watched.keys - next.keys).forEach { token ->
        watched.getValue(token).unregisterCallback(callback)
        watched.remove(token)
      }
      (next.keys - watched.keys).forEach { token ->
        val controller = next.getValue(token)
        try {
          controller.registerCallback(callback, handler)
          watched[token] = controller
        } catch (error: Exception) {
          runCatching { controller.unregisterCallback(callback) }
          throw error
        }
      }
    }
    val sessionsChanged = MediaSessionManager.OnActiveSessionsChangedListener { sessions ->
      synchronized(lock) {
        if (!closed) {
          runCatching { follow(sessions) }
          onChange()
        }
      }
    }
    val close = AutoCloseable {
      synchronized(lock) {
        if (!closed) {
          closed = true
          runCatching { manager.removeOnActiveSessionsChangedListener(sessionsChanged) }
          watched.values.forEach { runCatching { it.unregisterCallback(callback) } }
          watched.clear()
        }
      }
    }
    try {
      synchronized(lock) {
        manager.addOnActiveSessionsChangedListener(sessionsChanged, component, handler)
        follow(manager.getActiveSessions(component))
      }
      close
    } catch (error: Exception) {
      close.close()
      throw error
    }
  }.getOrNull()

  companion object {
    /** Where Android's change callbacks for a verification arrive: one thread for the whole process. */
    private val signalThread by lazy { HandlerThread("insto-outcome").apply { start() } }
  }
}

/**
 * The torch, as the camera reports it: Android has no getter, only [CameraManager.TorchCallback], which says the
 * current state right after registering and every change after. Registered once per process, on its own thread.
 */
object TorchState {
  @Volatile private var known: Boolean? = null
  @Volatile private var registered = false
  private val listeners = java.util.concurrent.CopyOnWriteArraySet<() -> Unit>()
  private val thread by lazy { HandlerThread("insto-torch").apply { start() } }

  fun read(context: Context): Boolean? {
    if (!registered) register(context.applicationContext)
    return known
  }

  /**
   * Registers the callback ahead of time (opening the panel), so the state before an order is already known: the
   * first report comes asynchronously, a moment after registering.
   */
  fun prime(context: Context) { if (!registered) register(context.applicationContext) }

  /**
   * The state, waiting up to [timeoutMillis] for the camera's first report when it is not known yet. Off the main
   * thread only; on it, the same as [read].
   */
  fun await(context: Context, timeoutMillis: Long): Boolean? {
    known?.let { return it }
    if (Looper.myLooper() == Looper.getMainLooper()) return read(context)
    val reported = java.util.concurrent.CountDownLatch(1)
    listen(context) { reported.countDown() }.use { if (known == null) reported.await(timeoutMillis, java.util.concurrent.TimeUnit.MILLISECONDS) }
    return known
  }

  /** Calls [onChange] on every report from the camera until the handle is closed. */
  fun listen(context: Context, onChange: () -> Unit): AutoCloseable {
    listeners += onChange
    try {
      if (!registered) register(context.applicationContext)
      return AutoCloseable { listeners -= onChange }
    } catch (error: Exception) {
      listeners -= onChange
      throw error
    }
  }

  private fun report(state: Boolean?) {
    known = state
    listeners.forEach { runCatching { it() } }
  }

  @Synchronized private fun register(context: Context) {
    if (registered) return
    val manager = context.getSystemService(CameraManager::class.java) ?: return
    val id = runCatching {
      manager.cameraIdList.firstOrNull { manager.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
    }.getOrNull() ?: return
    runCatching {
      manager.registerTorchCallback(object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) { if (cameraId == id) report(enabled) }
        override fun onTorchModeUnavailable(cameraId: String) { if (cameraId == id) report(null) }
      }, Handler(thread.looper))
      registered = true
    }
  }
}
