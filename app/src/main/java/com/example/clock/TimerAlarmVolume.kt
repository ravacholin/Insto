package com.example.clock

import android.app.NotificationManager
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.util.Log
import com.example.phone.DurableFiles
import java.io.File

/**
 * Makes the ring of a timer heard whatever the phone's mode (silent, vibrate, «No molestar»), without changing the
 * ringer mode, and undoes it when the ring ends:
 * - a «No molestar» that blocks alarms is moved to «solo alarmas» (only with access to «No molestar»);
 * - a muted or low alarm stream is unmuted and raised to [floor].
 */
internal object TimerAlarmVolume {
  private const val TAG = "TimerAlarmVolume"
  private const val STREAM = AudioManager.STREAM_ALARM

  private fun savedVolume(context: Context) = File(context.noBackupFilesDir, "timer-alarm-temporary-volume")
  private fun savedFilter(context: Context) = File(context.noBackupFilesDir, "timer-alarm-temporary-interruptions")

  /** The lowest alarm volume a ring plays at: 70 % of the stream, at least 1. */
  fun floor(max: Int): Int = if (max <= 0) 0 else maxOf(1, (max * 7 + 9) / 10)

  /** The volume to raise the alarm stream to for a ring, or null to leave it as it is. */
  fun raisedVolume(current: Int, max: Int, muted: Boolean): Int? {
    val floor = floor(max)
    if (floor <= 0) return null
    return when {
      muted -> maxOf(current, floor)
      current < floor -> floor
      else -> null
    }
  }

  /** Whether an interruption filter of «No molestar» silences alarms. */
  fun blocksAlarms(filter: Int, priorityCategories: Int?): Boolean = when (filter) {
    NotificationManager.INTERRUPTION_FILTER_NONE -> true
    // From API 28 the priority mode can leave alarms out; before it, alarms always passed.
    NotificationManager.INTERRUPTION_FILTER_PRIORITY ->
      priorityCategories != null && priorityCategories and PRIORITY_CATEGORY_ALARMS == 0
    else -> false
  }

  /** NotificationManager.Policy.PRIORITY_CATEGORY_ALARMS (API 28). */
  private const val PRIORITY_CATEGORY_ALARMS = 1 shl 5

  fun ensureAudible(context: Context) {
    // «No molestar» first: while it blocks alarms the alarm stream stays muted whatever its volume.
    allowAlarms(context)
    runCatching {
      val audio = context.getSystemService(AudioManager::class.java) ?: return
      if (audio.isVolumeFixed) return
      val max = audio.getStreamMaxVolume(STREAM)
      val current = audio.getStreamVolume(STREAM)
      val muted = Build.VERSION.SDK_INT >= 23 && audio.isStreamMute(STREAM)
      if (muted) runCatching { audio.adjustStreamVolume(STREAM, AudioManager.ADJUST_UNMUTE, 0) }
      val target = raisedVolume(current, max, muted) ?: return
      // Record the override before changing it, so the next process can undo an interrupted ring.
      val file = savedVolume(context)
      DurableFiles.writeSetting(file, "$target,$current")
      audio.setStreamVolume(STREAM, target, 0)
      if (audio.getStreamVolume(STREAM) != target) DurableFiles.delete(file)
    }.onFailure { Log.w(TAG, "No se pudo subir temporalmente el volumen de alarmas", it) }
  }

  private fun allowAlarms(context: Context) {
    runCatching {
      val manager = context.getSystemService(NotificationManager::class.java) ?: return
      val filter = manager.currentInterruptionFilter
      val categories = if (Build.VERSION.SDK_INT >= 28) manager.notificationPolicy?.priorityCategories else null
      if (!blocksAlarms(filter, categories)) return
      if (!manager.isNotificationPolicyAccessGranted) {
        Log.w(TAG, "«No molestar» silencia las alarmas e Insto no tiene acceso para dejarlas pasar")
        return
      }
      val file = savedFilter(context)
      DurableFiles.writeSetting(file, filter.toString())
      manager.setInterruptionFilter(NotificationManager.INTERRUPTION_FILTER_ALARMS)
      if (manager.currentInterruptionFilter != NotificationManager.INTERRUPTION_FILTER_ALARMS) DurableFiles.delete(file)
    }.onFailure { Log.w(TAG, "No se pudo dejar pasar la alarma por «No molestar»", it) }
  }

  fun restore(context: Context) {
    restoreVolume(context)
    restoreInterruptions(context)
  }

  private fun restoreVolume(context: Context) {
    val file = savedVolume(context)
    // «applied,previous»; an older file holds only «applied», raised from 0.
    val saved = DurableFiles.readSetting<Pair<Int, Int>?>(file, null) { text ->
      val parts = text.trim().split(',').map { it.trim().toInt() }
      parts[0] to (parts.getOrNull(1) ?: 0)
    } ?: return
    val audio = context.getSystemService(AudioManager::class.java) ?: return
    runCatching {
      // Keep any volume change the user made while the timer was ringing.
      if (audio.getStreamVolume(STREAM) == saved.first) audio.setStreamVolume(STREAM, saved.second, 0)
      DurableFiles.delete(file)
    }.onFailure { Log.w(TAG, "No se pudo restaurar el volumen de alarmas", it) }
  }

  private fun restoreInterruptions(context: Context) {
    val file = savedFilter(context)
    val previous = DurableFiles.readSetting<Int?>(file, null) { it.trim().toInt() } ?: return
    runCatching {
      val manager = context.getSystemService(NotificationManager::class.java) ?: return
      // Keep any change of «No molestar» made while the timer was ringing.
      if (manager.isNotificationPolicyAccessGranted &&
        manager.currentInterruptionFilter == NotificationManager.INTERRUPTION_FILTER_ALARMS) {
        manager.setInterruptionFilter(previous)
      }
      DurableFiles.delete(file)
    }.onFailure { Log.w(TAG, "No se pudo restaurar «No molestar»", it) }
  }
}
