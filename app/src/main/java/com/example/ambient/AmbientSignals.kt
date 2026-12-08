package com.example.ambient

import android.Manifest
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import android.os.Build
import com.example.phone.CalendarSelection
import com.example.phone.DeviceCalendar
import com.example.phone.HabitSuggestions
import java.util.Calendar
import java.util.TimeZone

/**
 * Reads the circumstances Ambient uses, on demand and off the main thread: no listener, no polling, no new permission.
 * Headphones and music from the [AudioManager]; charge from the [BatteryManager]; home or work only when Ajustes ›
 * Lugares already knows them ([com.example.phone.PlaceTriggers]); the next event only with the calendar permission.
 */
object AmbientSignals {
  /** The cheap part, for the panel's cache key: no calendar and no place. */
  fun quick(context: Context, now: Long, zone: TimeZone = TimeZone.getDefault()): Circumstances {
    val app = context.applicationContext
    val tags = HashSet<Tag>()
    val audio = runCatching { app.getSystemService(AudioManager::class.java) }.getOrNull()
    if (audio != null) {
      if (runCatching { headphones(audio) }.getOrDefault(false)) tags += Tag.HEADPHONES
      if (runCatching { audio.isMusicActive }.getOrDefault(false)) tags += Tag.MEDIA
    }
    runCatching { app.getSystemService(BatteryManager::class.java) }.getOrNull()?.let { battery ->
      val charging = runCatching { battery.isCharging }.getOrDefault(false)
      if (charging) tags += Tag.CHARGING
      val level = runCatching { battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) }.getOrDefault(-1)
      if (!charging && level in 0..LOW_BATTERY) tags += Tag.LOW_BATTERY
    }
    return Circumstances(now, zone, tags)
  }

  /** Everything: [quick] plus the place and the kind of the next event, if it starts soon. */
  fun full(context: Context, now: Long, zone: TimeZone = TimeZone.getDefault(), event: HabitSuggestions.Event? = nextEvent(context, now, zone)): Circumstances {
    val quick = quick(context, now, zone)
    val tags = HashSet(quick.tags)
    place(context, now)?.let(tags::add)
    event?.let { tags += AmbientRules.eventTag(it.title) }
    return quick.copy(tags = tags)
  }

  /** Home or work, only if Ajustes › Lugares has a wifi or a proximity state for it. */
  fun place(context: Context, now: Long): Tag? = runCatching {
    val presence = com.example.phone.PlaceTriggers.presence(context.applicationContext, now)
    when {
      presence[0] == true -> Tag.HOME
      presence[1] == true -> Tag.WORK
      else -> null
    }
  }.getOrNull()

  /** The next timed event that starts within the lead time, if the calendar may be read. */
  fun nextEvent(context: Context, now: Long, zone: TimeZone = TimeZone.getDefault()): HabitSuggestions.Event? {
    val app = context.applicationContext
    if (app.checkSelfPermission(Manifest.permission.READ_CALENDAR) != PackageManager.PERMISSION_GRANTED) return null
    return runCatching {
      val today = Calendar.getInstance(zone).apply { timeInMillis = now }
      val from = CalendarSelection.iso(today)
      val until = CalendarSelection.iso((today.clone() as Calendar).apply { add(Calendar.DAY_OF_MONTH, 1) })
      DeviceCalendar(app.contentResolver, today).find(CalendarSelection(from = from, until = until))
        .filter { !it.allDay && it.begin > now && it.begin - now <= HabitSuggestions.EVENT_LEAD_MINUTES * 60_000L }
        .minByOrNull { it.begin }?.let { HabitSuggestions.Event(it.title, it.begin, it.end) }
    }.getOrNull()
  }

  /** Silence and «No molestar» need Android's access to the notification policy. */
  fun quietAllowed(context: Context): Boolean = runCatching {
    context.applicationContext.getSystemService(NotificationManager::class.java)?.isNotificationPolicyAccessGranted == true
  }.getOrDefault(false)

  private fun headphones(audio: AudioManager): Boolean = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { device ->
    device.type in headphoneTypes || Build.VERSION.SDK_INT >= 31 && device.type == AudioDeviceInfo.TYPE_BLE_HEADSET
  }

  private val headphoneTypes = setOf(AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
    AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_USB_HEADSET)

  private const val LOW_BATTERY = 20
}
