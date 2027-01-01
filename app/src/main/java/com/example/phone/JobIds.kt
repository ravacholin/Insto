package com.example.phone

import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context

/**
 * Every id Insto gives to [JobScheduler], in one place (1.87.0). The ids are unique per app, not per service: two
 * jobs with the same one replace and cancel each other, whatever service they name. A new job takes a new number here;
 * a number that was ever published is not reused for something else.
 */
internal object JobIds {
  const val LOG = 7_315
  const val STATE_HEARTBEAT = 7_316
  const val MAILBOX = 7_317
  const val DOORBELL_RING = 7_318
  const val DOORBELL_INFORM = 7_319
  const val DOORBELL_FOLLOW_UP = 7_320
  const val DOORBELL_DRAIN = 7_321
  const val DOORBELL_TAKE = 7_322
  const val CATALOG = 7_323
  /** Until 1.86 the outbox used [STATE_HEARTBEAT]'s id and its late read [DOORBELL_RING]'s. */
  const val OUTBOX = 7_324
  const val OUTBOX_INBOX_CHECK = 7_325
  const val PENDING_EXPIRY = 7_326
  const val PROACTIVE_NETWORK = 7_327
  const val EVENT_REMINDERS = 7_328
  const val RAIN_NOWCAST_NETWORK = 7_329

  /**
   * Whether [id] is pending for [service]. After an update a job of an older version may still hold the id for another
   * service ([DotOutboxJobService] did): that one does not count, and scheduling replaces it.
   */
  fun pending(context: Context, scheduler: JobScheduler, id: Int, service: Class<*>): Boolean =
    runCatching { scheduler.getPendingJob(id) }.getOrNull()?.service == ComponentName(context, service)
}
