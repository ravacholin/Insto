package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import androidx.core.content.edit

/**
 * Audio focus while Insto listens (1.58.0): other audio (music, a video, a podcast) pauses while the microphone is open
 * and stays paused through the whole interaction (capture → spoken answer → follow-up listening), instead of being
 * released and asked for again between each step. [AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE][AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE]
 * with assistant speech attributes.
 *
 * Owners: the capture ([Owner.CAPTURE]) starts a session; while it is active the panel ([Owner.INTERACTION]) and the
 * spoken answer ([Owner.ANSWER]) can only extend it. The focus is given back a moment after the last owner leaves
 * ([LINGER_MILLIS]), so a chained step keeps it. A denied focus still records, with no visible error. A watchdog
 * ([Controller.watchdogMillis]) gives it back if an exit was missed and counts that in the Centro de salud.
 *
 * Not used by the alarm and timer screens: they keep their own focus.
 */
object VoiceCaptureAudioFocus {
  enum class Owner { CAPTURE, INTERACTION, ANSWER }

  /** The platform side: [request] returns whether the focus was granted. */
  interface Focus {
    fun request(): Boolean
    fun abandon()
  }

  /** Delayed tasks; [cancel] takes what [schedule] returned. */
  interface Timer {
    fun schedule(delayMillis: Long, task: () -> Unit): Any
    fun cancel(token: Any)
  }

  /** Grace after the last owner leaves: the next step of the same interaction keeps the focus. */
  const val LINGER_MILLIS = 700L
  /** The longest a session may hold the focus with the microphone open. */
  const val CAPTURE_LIMIT_MILLIS = 5 * 60_000L
  /** The longest it may hold it without the microphone (waiting for the answer, speaking it). */
  const val IDLE_LIMIT_MILLIS = 2 * 60_000L
  const val PREFS = "voice_capture_focus"
  const val KEY_PAUSE_AUDIO = "pause_audio"

  class Controller(
    private val focus: Focus,
    private val timer: Timer,
    private val enabled: () -> Boolean,
    private val onSafetyNet: () -> Unit,
  ) {
    private val lock = Any()
    private val owners = mutableSetOf<Owner>()
    private var active = false
    private var granted = false
    private var pendingRelease: Any? = null
    private var watchdog: Any? = null
    /** Bumped on every change: a timer task of an older state does nothing. */
    private var generation = 0L

    /** Starts or joins a session; false when the setting is off (nothing was asked for). */
    fun acquire(owner: Owner): Boolean = synchronized(lock) {
      if (!active && !enabled()) return false
      cancelPending()
      owners += owner
      if (!active) {
        active = true
        granted = runCatching { focus.request() }.getOrDefault(false)
      }
      armWatchdog()
      true
    }

    /** Joins an active session only. Returns whether the focus is held for [owner] (false: ask for your own). */
    fun extend(owner: Owner): Boolean = synchronized(lock) {
      if (!active || !granted) return false
      cancelPending()
      owners += owner
      armWatchdog()
      true
    }

    /** [owner] leaves; the focus is given back [lingerMillis] after the last one does (0: now). */
    fun release(owner: Owner, lingerMillis: Long = LINGER_MILLIS) = synchronized(lock) {
      if (!owners.remove(owner)) return@synchronized
      if (owners.isNotEmpty()) { armWatchdog(); return@synchronized }
      cancelPending()
      if (lingerMillis <= 0) finish()
      else {
        val expected = ++generation
        pendingRelease = timer.schedule(lingerMillis) {
          synchronized(lock) { if (generation == expected && owners.isEmpty()) finish() }
        }
      }
    }

    /** Ends the session now, whoever holds it (the panel closed, typing instead of speaking). */
    fun releaseAll() = synchronized(lock) { owners.clear(); finish() }

    /** Like [releaseAll], counted as the safety net when a session was still held. */
    fun rescue() = synchronized(lock) {
      if (!active) return@synchronized
      owners.clear()
      finish()
      runCatching { onSafetyNet() }
    }

    /** A session is active (granted or not): other short sounds must not take or give back focus meanwhile. */
    fun active(): Boolean = synchronized(lock) { active }

    /** The focus is granted and held. */
    fun holding(): Boolean = synchronized(lock) { active && granted }

    internal fun watchdogMillis(): Long = synchronized(lock) {
      if (Owner.CAPTURE in owners) CAPTURE_LIMIT_MILLIS else IDLE_LIMIT_MILLIS
    }

    private fun armWatchdog() {
      watchdog?.let(timer::cancel)
      val expected = ++generation
      watchdog = timer.schedule(watchdogMillis()) {
        synchronized(lock) {
          if (generation != expected || !active) return@synchronized
          owners.clear()
          finish()
          runCatching { onSafetyNet() }
        }
      }
    }

    private fun cancelPending() {
      pendingRelease?.let(timer::cancel)
      pendingRelease = null
    }

    private fun finish() {
      cancelPending()
      watchdog?.let(timer::cancel)
      watchdog = null
      generation++
      if (!active) return
      active = false
      if (granted) runCatching { focus.abandon() }
      granted = false
    }
  }

  @Volatile private var controller: Controller? = null

  /** Once, from the application: without it every call is a no-op (JVM tests, other processes). */
  fun install(context: Context) {
    if (controller != null) return
    val app = context.applicationContext
    synchronized(this) {
      if (controller != null) return
      controller = Controller(AndroidFocus(app), MainTimer(), enabled = { enabled(app) },
        onSafetyNet = { com.example.phone.LocalCounters.add(com.example.phone.LocalCounters.Key.AUDIO_FOCUS_SAFETY_NET) })
    }
  }

  @androidx.annotation.VisibleForTesting internal fun installForTest(value: Controller?) { controller = value }

  fun acquire(owner: Owner): Boolean = controller?.acquire(owner) ?: false
  fun extend(owner: Owner): Boolean = controller?.extend(owner) ?: false
  fun release(owner: Owner, lingerMillis: Long = LINGER_MILLIS) { controller?.release(owner, lingerMillis) }
  fun releaseAll() { controller?.releaseAll() }
  fun rescue() { controller?.rescue() }
  fun active(): Boolean = controller?.active() ?: false
  fun holding(): Boolean = controller?.holding() ?: false

  /** «Pausar el audio mientras escucho», on by default. */
  fun enabled(context: Context): Boolean =
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_PAUSE_AUDIO, true)

  fun setEnabled(context: Context, value: Boolean) {
    context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit { putBoolean(KEY_PAUSE_AUDIO, value) }
    if (!value) releaseAll()
  }

  private class AndroidFocus(context: Context) : Focus {
    private val audio = context.getSystemService(AudioManager::class.java)
    private val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
      .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
      .setOnAudioFocusChangeListener { }
      .build()

    override fun request(): Boolean = audio?.requestAudioFocus(request) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
    override fun abandon() { audio?.abandonAudioFocusRequest(request) }
  }

  private class MainTimer : Timer {
    private val handler = Handler(Looper.getMainLooper())
    override fun schedule(delayMillis: Long, task: () -> Unit): Any = Runnable(task).also { handler.postDelayed(it, delayMillis) }
    override fun cancel(token: Any) { (token as? Runnable)?.let(handler::removeCallbacks) }
  }
}
