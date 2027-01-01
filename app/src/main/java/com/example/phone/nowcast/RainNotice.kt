package com.example.phone.nowcast

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.media.AudioAttributes
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.example.R
import com.example.phone.weather.HourlyRain.Intensity

/** The channel of the notice (1.115.0), with the sound of rain. Android never changes the sound of an existing one, so it is a new one. */
internal object RainNoticeChannel {
  const val ID = "insto_rain_nowcast_sound"
  /** Up to 1.114.1, with the phone's own sound. */
  const val OLD_ID = "insto_rain_nowcast"
  const val NAME = "Insto · lluvia inminente (prueba)"

  /** High, so that the notice drops down on arrival, unless the person had silenced or blocked the old channel. */
  fun importance(old: Int?): Int =
    old?.takeIf { it in NotificationManager.IMPORTANCE_NONE until NotificationManager.IMPORTANCE_DEFAULT } ?: NotificationManager.IMPORTANCE_HIGH

  /** Creates it with what the old one says and deletes that one. As many times as wanted. */
  @Synchronized fun ensure(app: Context, manager: NotificationManager) {
    val old = manager.getNotificationChannel(OLD_ID)
    if (manager.getNotificationChannel(ID) == null) {
      manager.createNotificationChannel(NotificationChannel(ID, NAME, importance(old?.importance)).apply {
        description = "Unos minutos antes de que empiece a llover donde está el teléfono, según Rainbow Weather."
        setSound(sound(app), AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_NOTIFICATION)
          .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
      })
    }
    if (old != null) manager.deleteNotificationChannel(OLD_ID)
  }

  /** After an update. Whoever never had a notice gets no channel until the first one. */
  fun migrate(context: Context) {
    val app = context.applicationContext
    val manager = app.getSystemService(NotificationManager::class.java) ?: return
    if (manager.getNotificationChannel(OLD_ID) != null) ensure(app, manager)
  }

  /** By name: the numeric id changes between versions and the channel keeps the address. */
  private fun sound(app: Context): Uri = Uri.Builder().scheme(ContentResolver.SCHEME_ANDROID_RESOURCE).authority(app.packageName)
    .appendPath("raw").appendPath(app.resources.getResourceEntryName(R.raw.insto_rain)).build()
}

/** The channel of «Avisar cuando esté por parar» (1.120.0), with the phone's own sound: the one of rain would say the opposite. */
internal object RainStopChannel {
  const val ID = "insto_rain_stop"
  const val NAME = "Insto · cuándo para la lluvia (prueba)"
  fun ensure(manager: NotificationManager) = manager.createNotificationChannel(NotificationChannel(ID, NAME, NotificationManager.IMPORTANCE_DEFAULT).apply {
    description = "Una vez por lluvia, cuando está por parar y después queda media hora seca o más, según Rainbow Weather."
  })
}

/** The two layouts of the notice (1.115.0): an animated drawing of the rain expected, and its words. */
internal object RainNoticeViews {
  fun drawing(intensity: Intensity): Int = when (intensity) {
    Intensity.LIGHT -> R.id.notification_rain_light
    Intensity.MODERATE -> R.id.notification_rain_moderate
    Intensity.HEAVY -> R.id.notification_rain_heavy
  }

  /** [intensity]: null when it does not rain: the cloud alone. */
  fun collapsed(app: Context, intensity: Intensity?, title: String, detail: String) =
    views(app, R.layout.notification_rain, intensity, title, detail)

  /** [strip]: how the rain goes; [more]: when it is heaviest and how much it can be counted on; [sources]: who says it (1.118.0). */
  fun open(app: Context, intensity: Intensity?, title: String, detail: String, alert: String?, strip: RainStrip? = null, more: String? = null, sources: String? = null) =
    views(app, R.layout.notification_rain_big, intensity, title, detail).apply {
      fun line(id: Int, text: String?) {
        if (text == null) return
        setTextViewText(id, text)
        setViewVisibility(id, View.VISIBLE)
      }
      line(R.id.notification_rain_alert, alert)
      line(R.id.notification_rain_more, more)
      line(R.id.notification_rain_sources, sources)
      if (strip != null) {
        setImageViewBitmap(R.id.notification_rain_strip, strip.bitmap(STRIP_WIDTH, STRIP_HEIGHT))
        setContentDescription(R.id.notification_rain_strip, strip.spoken)
        setTextViewText(R.id.notification_rain_from, strip.from)
        setTextViewText(R.id.notification_rain_until, strip.until)
        setViewVisibility(R.id.notification_rain_phases, View.VISIBLE)
      }
    }
  /** In pixels: the view stretches it to its own width. A small one: it travels inside the notification. */
  private const val STRIP_WIDTH = 720
  private const val STRIP_HEIGHT = 48

  private fun views(app: Context, layout: Int, intensity: Intensity?, title: String, detail: String) = RemoteViews(app.packageName, layout).apply {
    Intensity.entries.forEach { setViewVisibility(drawing(it), if (it == intensity) View.VISIBLE else View.GONE) }
    setViewVisibility(R.id.notification_rain_none, if (intensity == null) View.VISIBLE else View.GONE)
    setTextViewText(R.id.notification_rain_title, title)
    setTextViewText(R.id.notification_rain_detail, detail)
  }
}
