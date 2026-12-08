package com.example.clock

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.util.Log
import com.example.phone.DurableFiles
import java.io.File

/** Raise a silent alarm stream for the ring, without changing the phone's ringer mode. */
internal object TimerAlarmVolume {
  private const val TAG = "TimerAlarmVolume"
  private const val STREAM = AudioManager.STREAM_ALARM

  private fun savedVolume(context: Context) = File(context.noBackupFilesDir, "timer-alarm-temporary-volume")

  fun ensureAudible(context: Context) {
    runCatching {
      val audio = context.getSystemService(AudioManager::class.java) ?: return
      if (audio.isVolumeFixed || audio.getStreamVolume(STREAM) != 0) return
      val interruptions = context.getSystemService(NotificationManager::class.java)?.currentInterruptionFilter
      if (interruptions == NotificationManager.INTERRUPTION_FILTER_NONE) return
      val max = audio.getStreamMaxVolume(STREAM)
      if (max <= 0) return
      val audible = (max + 1) / 2
      // Record the override before changing it, so the next process can undo an interrupted ring.
      val file = savedVolume(context)
      DurableFiles.writeSetting(file, audible.toString())
      audio.setStreamVolume(STREAM, audible, 0)
      if (audio.getStreamVolume(STREAM) != audible) DurableFiles.delete(file)
    }.onFailure { Log.w(TAG, "No se pudo subir temporalmente el volumen de alarmas", it) }
  }

  fun restore(context: Context) {
    val file = savedVolume(context)
    val applied = DurableFiles.readSetting<Int?>(file, null) { it.trim().toInt() } ?: return
    val audio = context.getSystemService(AudioManager::class.java) ?: return
    runCatching {
      // Keep any volume change the user made while the timer was ringing.
      if (audio.getStreamVolume(STREAM) == applied) audio.setStreamVolume(STREAM, 0, 0)
      DurableFiles.delete(file)
    }.onFailure { Log.w(TAG, "No se pudo restaurar el volumen de alarmas", it) }
  }
}
