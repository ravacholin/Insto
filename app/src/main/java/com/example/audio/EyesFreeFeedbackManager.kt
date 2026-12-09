package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager

/**
 * Eyes-free audio and haptic cues that temporarily duck media (e.g., car Bluetooth music) and play
 * distinct tones/vibrations for Start Recording, Sent Confirmation, and Error states.
 */
object EyesFreeFeedbackManager {

  private val mainHandler = Handler(Looper.getMainLooper())

  fun playStartCue(context: Context, audioCuesEnabled: Boolean) {
    vibratePattern(context, longArrayOf(0L, 45L, 55L, 65L))
    if (audioCuesEnabled) {
      playToneWithDucking(context, ToneGenerator.TONE_PROP_BEEP2, durationMs = 150)
    }
  }

  fun playSentCue(context: Context, audioCuesEnabled: Boolean) {
    vibratePattern(context, longArrayOf(0L, 90L))
    if (audioCuesEnabled) {
      playToneWithDucking(context, ToneGenerator.TONE_PROP_ACK, durationMs = 180)
    }
  }

  fun playErrorCue(context: Context, audioCuesEnabled: Boolean) {
    vibratePattern(context, longArrayOf(0L, 60L, 60L, 60L, 60L, 90L))
    if (audioCuesEnabled) {
      playToneWithDucking(context, ToneGenerator.TONE_PROP_NACK, durationMs = 240)
    }
  }

  private fun playToneWithDucking(context: Context, toneType: Int, durationMs: Int) {
    val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    var focusRequest: AudioFocusRequest? = null

    // 1.58.0: during a capture the session holds the focus; a cue neither takes nor gives it back.
    if (audioManager != null && !VoiceCaptureAudioFocus.active()) {
      val attrs =
        AudioAttributes.Builder()
          .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
          .build()
      focusRequest =
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
          .setAudioAttributes(attrs)
          .build()
      runCatching { audioManager.requestAudioFocus(focusRequest) }
    }

    // Focus is given back on every path: if the tone cannot play, other audio (the car's music) must not stay ducked.
    val generator = runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80).also { it.startTone(toneType, durationMs) } }.getOrNull()
    mainHandler.postDelayed(
      {
        generator?.let { runCatching { it.release() } }
        if (audioManager != null && focusRequest != null) {
          runCatching { audioManager.abandonAudioFocusRequest(focusRequest) }
        }
      },
      if (generator != null) durationMs.toLong() + 120L else 0L,
    )
  }

  private fun vibratePattern(context: Context, timings: LongArray) {
    runCatching {
      val vibrator =
        (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator ?: return

      if (!vibrator.hasVibrator()) return

      vibrator.vibrate(VibrationEffect.createWaveform(timings, -1))
    }
  }
}
