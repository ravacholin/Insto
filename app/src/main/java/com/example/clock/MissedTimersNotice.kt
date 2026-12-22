package com.example.clock

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationCompat
import com.example.MainActivity
import com.example.R
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * Timers that ended too long ago to ring now (the phone was off, or Insto stopped): one quiet notification for all of
 * them, without sound or full screen. Without the notification permission nothing is shown and nothing fails.
 */
internal object MissedTimersNotice {
  const val CHANNEL = "insto_timer_missed"
  const val NOTIFICATION_ID = 54

  fun title(count: Int): String =
    if (count == 1) "Un temporizador terminó mientras el teléfono no podía avisarte"
    else "$count temporizadores terminaron mientras el teléfono no podía avisarte"

  /** «pasta», a las 14:05; one line per timer, in the order they ended. */
  fun text(missed: List<LocalTimers.Missed>, nowWall: Long, zone: ZoneId = ZoneId.systemDefault()): String {
    val today = Instant.ofEpochMilli(nowWall).atZone(zone).toLocalDate()
    return missed.sortedBy { it.endedAt }.joinToString("\n") {
      val end = Instant.ofEpochMilli(it.endedAt).atZone(zone)
      val day = if (end.toLocalDate() == today) "" else " del ${end.format(DAY)}"
      "${it.timer.name.replaceFirstChar(Char::uppercase)}, a las ${end.format(HOUR)}$day"
    }
  }

  fun show(context: Context, missed: List<LocalTimers.Missed>, nowWall: Long) {
    val app = context.applicationContext
    runCatching {
      val manager = app.getSystemService(NotificationManager::class.java) ?: return
      if (!manager.areNotificationsEnabled()) return
      manager.createNotificationChannel(
        NotificationChannel(CHANNEL, "Insto · temporizadores sin avisar", NotificationManager.IMPORTANCE_LOW).apply {
          setSound(null, null)
          enableVibration(false)
        })
      val text = text(missed, nowWall)
      val open = PendingIntent.getActivity(app, NOTIFICATION_ID,
        Intent(app, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
      manager.notify(NOTIFICATION_ID, NotificationCompat.Builder(app, CHANNEL).setSmallIcon(R.drawable.ic_insto_live)
        .setContentTitle(title(missed.size)).setContentText(text.lineSequence().first())
        .setStyle(NotificationCompat.BigTextStyle().bigText(text))
        .setPriority(NotificationCompat.PRIORITY_LOW).setOnlyAlertOnce(true).setAutoCancel(true)
        .setContentIntent(open).build())
    }.onFailure { Log.w("MissedTimersNotice", "No se pudo avisar de un temporizador vencido", it) }
  }

  private val HOUR = DateTimeFormatter.ofPattern("HH:mm")
  private val DAY = DateTimeFormatter.ofPattern("d/M")
}
