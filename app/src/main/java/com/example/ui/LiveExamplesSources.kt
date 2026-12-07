package com.example.ui

import android.app.AlarmManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.example.phone.NotesStore
import com.example.phone.SavedPlacesRepository
import java.io.File
import java.util.Calendar

/**
 * The Android side of [LiveExamples] (1.44.0): what the examples may use, read off the main thread, each source on its
 * own (one that fails is left out). Only nicknames and the choices the person saved, never other contacts. Nothing
 * read here leaves the phone.
 */
internal object LiveExamplesSources {
  fun read(context: Context, learned: List<String>, timerRunning: Boolean, now: Long = System.currentTimeMillis()): LiveExamples.Sources {
    val app = context.applicationContext
    val audio = app.getSystemService(AudioManager::class.java)
    val calendar = Calendar.getInstance().apply { timeInMillis = now }
    val nicknames = runCatching {
      com.example.phone.AndroidContactMemoryAccess(app).read().nicknames.map { it.label }
    }.getOrDefault(emptyList())
    val lists = runCatching { NotesStore.of(app).read().lists.map { it.name } }.getOrDefault(emptyList())
    val places = runCatching { SavedPlacesRepository(app).aliases() }.getOrDefault(emptyList())
    val weather = runCatching { File(app.noBackupFilesDir, "weather-location.json").takeIf { it.length() > 2 }?.let { "local" } }.getOrNull()
    val music = runCatching { audio?.isMusicActive == true }.getOrDefault(false)
    val headphones = runCatching {
      audio?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)?.any {
        it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
          it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
      } == true
    }.getOrDefault(false)
    val alarmTomorrow = runCatching {
      val next = app.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime ?: return@runCatching false
      val tomorrow = (calendar.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, 1) }
      val at = Calendar.getInstance().apply { timeInMillis = next }
      at.get(Calendar.YEAR) == tomorrow.get(Calendar.YEAR) && at.get(Calendar.DAY_OF_YEAR) == tomorrow.get(Calendar.DAY_OF_YEAR)
    }.getOrDefault(false)
    return LiveExamples.Sources(
      nicknames = nicknames, lists = lists, places = places, weatherLocality = weather, learned = learned,
      musicPlaying = music, headphones = headphones, alarmTomorrow = alarmTomorrow,
      hour = calendar.get(Calendar.HOUR_OF_DAY), timerRunning = timerRunning,
      missing = PhoneReadiness.missing(app),
      scenes = runCatching { com.example.phone.SceneStore(app).read().map { it.name } }.getOrDefault(emptyList()),
      lastMusicApp = runCatching { com.example.phone.LastMediaStore.read(app)?.packageName?.let { com.example.phone.MediaNow.appLabel(app, it) } }.getOrNull(),
      day = "%04d-%02d-%02d".format(calendar.get(Calendar.YEAR), calendar.get(Calendar.MONTH) + 1, calendar.get(Calendar.DAY_OF_MONTH)),
    )
  }
}
