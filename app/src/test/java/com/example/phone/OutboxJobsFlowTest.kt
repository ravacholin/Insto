package com.example.phone

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** 1.87.0: the outbox's jobs and the state's heartbeat no longer replace nor cancel each other. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class OutboxJobsFlowTest {
  private val app: Context = ApplicationProvider.getApplicationContext()
  private val scheduler = app.getSystemService(JobScheduler::class.java)

  @Before fun setUp() = scheduler.cancelAll()
  @After fun tearDown() = scheduler.cancelAll()

  private fun service(id: Int) = scheduler.getPendingJob(id)?.service?.className
  private val outbox = DotOutboxJobService::class.java.name
  private val state = InstinctStateJobService::class.java.name

  @Test fun `scheduling or cancelling the state leaves the outbox alone, and the other way round`() {
    DotOutbox.scheduleJob(app, 60_000)
    DotOutbox.scheduleInboxCheck(app, 60_000)
    InstinctStatePublisher.scheduleHeartbeat(app, true)
    assertEquals(outbox, service(JobIds.OUTBOX))
    assertEquals(outbox, service(JobIds.OUTBOX_INBOX_CHECK))
    assertEquals(state, service(JobIds.STATE_HEARTBEAT))

    DotOutbox.scheduleJob(app, 0)
    assertEquals(state, service(JobIds.STATE_HEARTBEAT))

    InstinctStatePublisher.scheduleHeartbeat(app, false)
    assertNull(service(JobIds.STATE_HEARTBEAT))
    assertEquals(outbox, service(JobIds.OUTBOX))
    assertEquals(outbox, service(JobIds.OUTBOX_INBOX_CHECK))
  }

  @Test fun `an outbox job left by an older version under the heartbeat's id is not taken for the heartbeat`() {
    scheduler.schedule(JobInfo.Builder(JobIds.STATE_HEARTBEAT, ComponentName(app, DotOutboxJobService::class.java))
      .setMinimumLatency(60_000).build())
    InstinctStatePublisher.scheduleHeartbeat(app, true)
    val job = scheduler.getPendingJob(JobIds.STATE_HEARTBEAT)!!
    assertEquals(state, job.service.className)
    assertEquals(true, job.isPeriodic)
  }
}
