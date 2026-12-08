package com.example.phone

import android.content.ComponentName
import android.content.Context
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.SystemClock
import android.provider.Settings
import android.view.KeyEvent

class MediaControllerAdapter(private val context: Context) {
  fun execute(command: PhoneCommand.Media, preferredPackage: String? = null): PhoneActionResult {
    val sessions = activeSessions()
    if (sessions == null) {
      // 1.45.0: without notification access, play, pause, next and previous still go as media keys (no permission).
      fallback(command)?.let { return it }
      return PhoneActionResult(NEEDS_ACCESS, accessSettingsAction = Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS,
        outcome = PhoneActionOutcome.REJECTED)
    }
    sessions.firstOrNull()?.let { LastMediaStore.remember(context, it) }
    if (command.operation == MediaOp.RESUME_LAST) return resumeLast(sessions)
    val options = sessions.map { session ->
      val state = session.playbackState
      val actions = state?.actions ?: 0L
      val operations = MediaOp.entries.filter { it == MediaOp.STATUS || actions and action(it) != 0L }.toSet()
      MediaSessionOption(session.packageName, operations, state?.state == PlaybackState.STATE_PLAYING)
    }
    // A seek or a question goes to what is playing when exactly one session plays.
    val playingPackage = if (command.packageName == null && command.operation in setOf(MediaOp.STATUS, MediaOp.SEEK_FORWARD,
        MediaOp.SEEK_BACK, MediaOp.PAUSE)) options.filter { it.playing }.map { it.packageName }.distinct().singleOrNull() else null
    val resolution = MediaSessionPolicy.resolve(options, command.operation, command.packageName ?: playingPackage, preferredPackage)
    val target = when (resolution) {
      MediaResolution.Choose -> return PhoneActionResult("¿Qué aplicación querés controlar?", appOptions = sessions.map {
        AppOption(appLabel(it.packageName), it.packageName)
      }.distinctBy { it.packageName }, outcome = PhoneActionOutcome.NEEDS_INPUT)
      // An app named («reanudá Spotify») is never resumed through another app's session or the last app used.
      MediaResolution.Missing -> return if (command.operation == MediaOp.PLAY && command.packageName != null)
        PhoneActionResult("No encontré una reproducción de ${appLabel(command.packageName)} para reanudar.", outcome = PhoneActionOutcome.REJECTED)
        else if (command.operation == MediaOp.PLAY) resumeLast(sessions)
        else PhoneActionResult("No encontré una sesión multimedia compatible activa. Abrí tu aplicación de música y volvé a intentar.", outcome = PhoneActionOutcome.REJECTED)
      MediaResolution.Ambiguous -> return PhoneActionResult("Hay varias sesiones de una misma app. Seleccioná la reproducción desde esa app antes de continuar.", outcome = PhoneActionOutcome.REJECTED)
      MediaResolution.Unsupported -> return PhoneActionResult("Esa sesión no permite esta operación.", outcome = PhoneActionOutcome.REJECTED)
      is MediaResolution.Ready -> sessions.first { it.packageName == resolution.packageName }
    }
    LastMediaStore.remember(context, target)
    if (command.operation == MediaOp.STATUS) {
      val snapshot = snapshot(target)
      val status = if (snapshot.playing) "Sonando" else "En pausa"
      return PhoneActionResult("$status en ${snapshot.app}: ${snapshot.line}.", executionData = MediaNow.data(target.packageName))
    }
    val controls = target.transportControls
    if (command.operation == MediaOp.SEEK_FORWARD || command.operation == MediaOp.SEEK_BACK) {
      val state = target.playbackState
      val now = MediaCommandParser.position(state?.position ?: 0L, state?.lastPositionUpdateTime ?: 0L,
        state?.playbackSpeed ?: 1f, state?.state == PlaybackState.STATE_PLAYING, SystemClock.elapsedRealtime())
      val duration = target.metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
      val to = MediaCommandParser.target(now, duration, command.operation, command.seconds)
      val verb = if (command.operation == MediaOp.SEEK_FORWARD) "Adelanté" else "Atrasé"
      return dispatch("$verb ${command.seconds} s en ${appLabel(target.packageName)}.", target.packageName) { controls.seekTo(to) }
    }
    val verb = when (resolution.fallbackOperation ?: command.operation) {
      MediaOp.PLAY -> "reanudación" to controls::play
      MediaOp.PAUSE -> "pausa" to controls::pause
      MediaOp.STOP -> "detención" to controls::stop
      MediaOp.NEXT -> "siguiente tema" to controls::skipToNext
      MediaOp.PREVIOUS -> "tema anterior" to controls::skipToPrevious
      MediaOp.STATUS, MediaOp.SEEK_FORWARD, MediaOp.SEEK_BACK, MediaOp.RESUME_LAST -> error("Handled above")
    }
    return dispatch("Orden de ${verb.first} enviada a ${appLabel(target.packageName)}.", target.packageName, verb.second)
  }

  /**
   * «Poné lo que estaba escuchando»: the last known session, even paused (the one Insto saw last, or the first one
   * Android lists); without any, the last music app used is opened.
   */
  private fun resumeLast(sessions: List<MediaController>): PhoneActionResult {
    val last = LastMediaStore.read(context)
    val target = sessions.firstOrNull { it.packageName == last?.packageName } ?: sessions.firstOrNull()
    if (target != null) {
      LastMediaStore.remember(context, target)
      val snapshot = snapshot(target)
      return dispatch("Sigue ${snapshot.line} en ${snapshot.app}.", target.packageName) { target.transportControls.play() }
    }
    val pkg = last?.packageName ?: return PhoneActionResult("No sé qué estabas escuchando: no vi ninguna reproducción todavía. Abrí tu app de música.",
      outcome = PhoneActionOutcome.REJECTED)
    val launch = context.packageManager.getLaunchIntentForPackage(pkg)
      ?: return PhoneActionResult("La última app de música (${appLabel(pkg)}) ya no se puede abrir.", outcome = PhoneActionOutcome.REJECTED)
    context.startActivity(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
    return PhoneActionResult("Abrí ${appLabel(pkg)}, la última app de música que usaste${last.title?.let { " («$it»)" }.orEmpty()}.",
      outcome = PhoneActionOutcome.HANDOFF, launchedAppPackage = pkg)
  }

  /** The media keys, through [AudioManager.dispatchMediaKeyEvent]: no notification access needed, no state to read. */
  private fun fallback(command: PhoneCommand.Media): PhoneActionResult? {
    if (command.packageName != null) return null
    val code = MediaCommandParser.keyCode(command.operation) ?: return null
    if (command.operation == MediaOp.RESUME_LAST && LastMediaStore.read(context) == null) return null
    val audio = context.getSystemService(AudioManager::class.java) ?: return null
    return try {
      val now = SystemClock.uptimeMillis()
      audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0))
      audio.dispatchMediaKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_UP, code, 0))
      val what = when (command.operation) {
        MediaOp.PAUSE, MediaOp.STOP -> "Pausa"
        MediaOp.NEXT -> "Siguiente tema"
        MediaOp.PREVIOUS -> "Tema anterior"
        else -> "Play"
      }
      PhoneActionResult("$what: se lo pasé a la app que suena. $WITHOUT_ACCESS", outcome = PhoneActionOutcome.HANDOFF)
    } catch (_: Exception) {
      null
    }
  }

  private fun activeSessions(): List<MediaController>? = MediaNow.sessions(context)

  private fun snapshot(controller: MediaController) = MediaNow.snapshot(context, controller)

  private fun action(op: MediaOp): Long = when (op) {
    MediaOp.PLAY, MediaOp.RESUME_LAST -> PlaybackState.ACTION_PLAY
    MediaOp.PAUSE -> PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
    MediaOp.STOP -> PlaybackState.ACTION_STOP
    MediaOp.NEXT -> PlaybackState.ACTION_SKIP_TO_NEXT
    MediaOp.PREVIOUS -> PlaybackState.ACTION_SKIP_TO_PREVIOUS
    MediaOp.SEEK_FORWARD, MediaOp.SEEK_BACK -> PlaybackState.ACTION_SEEK_TO
    MediaOp.STATUS -> 0L
  }

  private fun appLabel(packageName: String): String = MediaNow.appLabel(context, packageName)

  // Transport callbacks are asynchronous: report delivery, not verified playback.
  private fun dispatch(message: String, packageName: String?, send: () -> Unit): PhoneActionResult = try {
    send()
    PhoneActionResult(message, outcome = PhoneActionOutcome.HANDOFF, executionData = packageName?.let(MediaNow::data))
  } catch (_: Exception) {
    PhoneActionResult("El control pudo haberse entregado. Revisá la reproducción antes de continuar; no se repetirá automáticamente.", outcome = PhoneActionOutcome.UNCERTAIN)
  }

  companion object {
    const val NEEDS_ACCESS = "Habilitá el acceso a notificaciones para controlar sesiones multimedia. Insto no lee mensajes para esta función."
    const val WITHOUT_ACCESS = "Sin acceso a notificaciones no puedo ver qué suena."
  }
}

/**
 * What is playing now, for the live media card (1.45.0): the active sessions (with notification access), a snapshot
 * of one, a watch while the card is on screen and its three buttons. Reads only; the buttons use the session's own
 * transport controls.
 */
object MediaNow {
  /** The session a media result touched, as its `executionData` (`{"media":"<package>"}`). */
  fun data(packageName: String): String = org.json.JSONObject().put("media", packageName).toString()

  fun packageOf(executionData: String?): String? = executionData?.let {
    runCatching { org.json.JSONObject(it).optString("media").takeIf(String::isNotBlank) }.getOrNull()
  }

  fun sessions(context: Context): List<MediaController>? = try {
    val manager = context.getSystemService(MediaSessionManager::class.java)
    manager?.getActiveSessions(ComponentName(context, MediaAccessService::class.java))
  } catch (_: SecurityException) {
    null
  }

  fun appLabel(context: Context, packageName: String): String = runCatching {
    context.packageManager.getApplicationLabel(context.packageManager.getApplicationInfo(packageName, 0)).toString()
  }.getOrDefault(packageName)

  fun snapshot(context: Context, controller: MediaController): MediaSnapshot {
    val metadata = controller.metadata
    val state = controller.playbackState
    val actions = state?.actions ?: 0L
    return MediaSnapshot(controller.packageName, appLabel(context, controller.packageName),
      metadata?.getString(MediaMetadata.METADATA_KEY_TITLE),
      metadata?.getString(MediaMetadata.METADATA_KEY_ARTIST) ?: metadata?.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST),
      state?.state == PlaybackState.STATE_PLAYING,
      canPrevious = state == null || actions and PlaybackState.ACTION_SKIP_TO_PREVIOUS != 0L,
      canNext = state == null || actions and PlaybackState.ACTION_SKIP_TO_NEXT != 0L)
  }

  /** The session of [packageName] (or the playing one, or the first) as a snapshot; null without access or session. */
  fun snapshot(context: Context, packageName: String?): MediaSnapshot? {
    val sessions = sessions(context) ?: return null
    val target = sessions.firstOrNull { it.packageName == packageName }
      ?: sessions.firstOrNull { it.playbackState?.state == PlaybackState.STATE_PLAYING } ?: sessions.firstOrNull() ?: return null
    return snapshot(context, target)
  }

  /**
   * Calls [onChange] with a new snapshot whenever the session of [packageName] changes its state or its track, on the
   * main thread. Closed when the card goes away.
   */
  fun watch(context: Context, packageName: String, onChange: (MediaSnapshot?) -> Unit): AutoCloseable? = runCatching {
    val controller = sessions(context)?.firstOrNull { it.packageName == packageName } ?: return null
    val callback = object : MediaController.Callback() {
      override fun onPlaybackStateChanged(state: PlaybackState?) = onChange(snapshot(context, controller))
      override fun onMetadataChanged(metadata: MediaMetadata?) = onChange(snapshot(context, controller))
      override fun onSessionDestroyed() = onChange(null)
    }
    controller.registerCallback(callback, android.os.Handler(android.os.Looper.getMainLooper()))
    AutoCloseable { runCatching { controller.unregisterCallback(callback) } }
  }.getOrNull()

  /** A button of the live card: previous, play or pause, next. False when the session is gone. */
  fun control(context: Context, packageName: String, op: MediaOp): Boolean = runCatching {
    // A tap on the card is a new media order: a playback request still being checked stops acting.
    MediaPlaybackGate.supersede("control de la tarjeta")
    val controller = sessions(context)?.firstOrNull { it.packageName == packageName } ?: return false
    val controls = controller.transportControls
    when (op) {
      MediaOp.PREVIOUS -> controls.skipToPrevious()
      MediaOp.NEXT -> controls.skipToNext()
      MediaOp.PLAY -> controls.play()
      MediaOp.PAUSE -> controls.pause()
      else -> return false
    }
    LastMediaStore.remember(context, controller)
    true
  }.getOrDefault(false)
}

/**
 * The last media session Insto saw (1.45.0): its app and track, for «poné lo que estaba escuchando» when nothing is
 * active anymore. Kept on the phone only; never in backups.
 */
object LastMediaStore {
  data class Last(val packageName: String, val title: String?, val at: Long)

  private fun prefs(context: Context) = context.applicationContext.getSharedPreferences("media_last", Context.MODE_PRIVATE)

  fun read(context: Context): Last? = runCatching {
    val p = prefs(context)
    val pkg = p.getString("package", null) ?: return null
    Last(pkg, p.getString("title", null), p.getLong("at", 0))
  }.getOrNull()

  fun remember(context: Context, controller: MediaController) {
    if (controller.packageName == context.packageName) return
    runCatching {
      prefs(context).edit().putString("package", controller.packageName)
        .putString("title", controller.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE))
        .putLong("at", System.currentTimeMillis()).apply()
    }
  }
}
