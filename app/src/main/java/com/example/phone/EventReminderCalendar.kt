package com.example.phone

import android.Manifest
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.ContentResolver
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Events
import android.provider.CalendarContract.Instances
import java.time.ZoneId

/** The phone's calendar for [EventLocator]. A query without an answer throws: it is a failed read, never «no event». */
internal class AndroidCalendarRows(private val resolver: ContentResolver) : CalendarRows {
  override fun event(id: Long): CalendarRows.Event? = one(DeviceCalendar.eventUri(id), null, null)

  override fun exception(series: Long, original: Long): CalendarRows.Event? = one(Events.CONTENT_URI,
    "${Events.ORIGINAL_ID} = ? AND ${Events.ORIGINAL_INSTANCE_TIME} = ? AND ${Events.DELETED} = 0", arrayOf(series.toString(), original.toString()))

  private fun one(uri: Uri, where: String?, args: Array<String>?): CalendarRows.Event? =
    checkNotNull(resolver.query(uri, COLUMNS, where, args, null)).use { if (it.moveToFirst()) event(it) else null }

  private fun event(row: Cursor): CalendarRows.Event {
    fun number(index: Int) = if (row.isNull(index)) null else row.getLong(index)
    val begin = row.getLong(2)
    return CalendarRows.Event(row.getLong(0), row.getString(1).orEmpty(), begin, number(3) ?: begin, row.getInt(4) != 0,
      !row.getString(5).isNullOrEmpty() || !row.getString(6).isNullOrEmpty(),
      row.getInt(7) != 0 || !row.isNull(8) && row.getInt(8) == Events.STATUS_CANCELED, number(9), number(10))
  }

  override fun instances(from: Long, until: Long): List<CalendarRows.Instance> {
    val uri = Instances.CONTENT_URI.buildUpon().apply { ContentUris.appendId(this, from); ContentUris.appendId(this, until) }.build()
    return checkNotNull(resolver.query(uri, arrayOf(Instances.EVENT_ID, Events.TITLE, Instances.BEGIN, Instances.END, Events.ALL_DAY),
      "${Events.STATUS} IS NULL OR ${Events.STATUS} != ?", arrayOf(Events.STATUS_CANCELED.toString()), "${Instances.BEGIN} ASC")).use {
      buildList { while (it.moveToNext()) add(CalendarRows.Instance(it.getLong(0), it.getString(1).orEmpty(), it.getLong(2), it.getLong(3), it.getInt(4) != 0)) }
    }.filter { it.begin in from until until }
  }

  companion object {
    private val COLUMNS = arrayOf(Events._ID, Events.TITLE, Events.DTSTART, Events.DTEND, Events.ALL_DAY, Events.RRULE, Events.RDATE,
      Events.DELETED, Events.STATUS, Events.ORIGINAL_ID, Events.ORIGINAL_INSTANCE_TIME)
  }
}

internal object EventReminderCalendar {
  fun permitted(app: Context) = app.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

  fun locate(app: Context, anchor: EventAnchor): EventPlace =
    if (!permitted(app)) EventPlace.Unknown else EventLocator.locate(anchor, AndroidCalendarRows(app.contentResolver), ZoneId.systemDefault())

  /**
   * While a reminder hangs from an event, Android tells Insto of a change in the calendar even with Insto closed: a job
   * that waits for the calendar's address. It is used up each time and does not survive a restart: [TimeReminders.refresh]
   * leaves it waiting again.
   */
  fun watch(app: Context, wanted: Boolean) {
    val jobs = app.getSystemService(JobScheduler::class.java) ?: return
    val waiting = JobIds.pending(app, jobs, JobIds.EVENT_REMINDERS, EventReminderJobService::class.java)
    if (!wanted || !permitted(app)) { if (waiting) jobs.cancel(JobIds.EVENT_REMINDERS); return }
    if (waiting) return
    jobs.schedule(JobInfo.Builder(JobIds.EVENT_REMINDERS, ComponentName(app, EventReminderJobService::class.java))
      .addTriggerContentUri(JobInfo.TriggerContentUri(CalendarContract.CONTENT_URI, JobInfo.TriggerContentUri.FLAG_NOTIFY_FOR_DESCENDANTS))
      .setTriggerContentUpdateDelay(1_000).setTriggerContentMaxDelay(10_000).build())
  }
}

/** The calendar changed: the reminders that hang from an event follow it. */
class EventReminderJobService : JobService() {
  override fun onStartJob(params: JobParameters): Boolean {
    com.example.BackgroundScope.submit(com.example.WorkPriority.CRITICAL) {
      // Ended first: [TimeReminders.refresh] schedules this same job again, and that must not stop the one running.
      jobFinished(params, false)
      TimeReminders.refresh(applicationContext)
    }
    return true
  }

  override fun onStopJob(params: JobParameters): Boolean = false
}
