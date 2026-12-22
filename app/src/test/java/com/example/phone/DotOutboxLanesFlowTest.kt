package com.example.phone

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.88.0: the real queue with a fake clock and Slack: a text during an upload, a pause without a token, one notice. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class DotOutboxLanesFlowTest {
  private val app: Context = ApplicationProvider.getApplicationContext()
  private val savedClock = DotOutbox.clock
  private var now = System.currentTimeMillis()
  private val armed = java.util.Collections.synchronizedList(ArrayList<Long>())

  @Before fun setUp() { DotOutbox.clock = { now } }
  @After fun tearDown() {
    DotOutbox.clock = savedClock
    PendingRequestStore.of(app).clear()
  }

  private fun queue(block: (FakeSlack, DotSlackConfig, String) -> Unit) = withSlackOutbox(app) { slack, config, token ->
    DotOutbox.schedule = { _, delay -> armed += delay }
    block(slack, config, token)
  }
  private fun ask(text: String) = DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, text)!!
  private fun state(id: String) = DotOutbox.items(app).first { it.id == id }.state

  @Test fun `a text goes out while a file uploads, and each goes once`() = queue { slack, _, _ ->
    val source = File(app.cacheDir, "foto.png").apply { writeText("png") }
    val file = DotOutbox.enqueue(app, DotOutboxItem.Kind.FILE, "mirá", source, mimeType = "image/png")!!
    val uploading = CountDownLatch(1)
    val release = CountDownLatch(1)
    slack.duringUpload = { uploading.countDown(); release.await(20, TimeUnit.SECONDS) }
    val job = Thread { DotOutbox.drain(app) }.apply { start() }
    try {
      assertTrue(uploading.await(10, TimeUnit.SECONDS))
      val text = ask("comprá pilas")
      assertEquals(DotOutbox.Attempt.Sent, DotOutbox.sendNow(app, text.id))
      assertEquals(DotOutboxItem.State.PENDING, state(file.id))
      // Another round neither waits for the upload nor starts it again.
      DotOutbox.drain(app)
      assertEquals(1, slack.count("uploadUrl"))
      assertTrue("the upload's own copy is not swept", File(file.file!!).isFile)
    } finally { release.countDown(); job.join(10_000) }
    assertEquals(DotOutboxItem.State.SENT, state(file.id))
    assertEquals(1, slack.count("completeUpload"))
    assertEquals(1, slack.count("post"))
  }

  @Test fun `without a token the queue waits for the expiry and goes on when one is saved`() = queue { slack, _, token ->
    val settings = DotSlackSettings(app)
    settings.clearToken()
    val item = ask("comprá pilas")
    DotOutbox.drain(app)
    DotOutbox.reschedule(app)
    assertEquals(DotOutbox.REQUEST_TTL, armed.last())
    assertEquals(0, DotOutbox.items(app).single { it.id == item.id }.attempts)
    assertTrue(slack.calls.isEmpty())
    settings.saveToken(token)
    assertEquals(0L, armed.last())
    DotOutbox.drain(app)
    assertEquals(DotOutboxItem.State.SENT, state(item.id))
  }

  @Test fun `an expired send is told once, with its actions, also without a token`() = queue { _, _, _ ->
    shadowOf(app as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    val manager = app.getSystemService(NotificationManager::class.java)
    manager.cancelAll()
    DotSlackSettings(app).clearToken()
    ask("comprá pilas")
    now += DotOutbox.REQUEST_TTL
    DotOutbox.drain(app)
    PendingRequestNotice.check(app, online = true)
    val shown = manager.activeNotifications.single().notification
    assertEquals(listOf("Hacer ahora", "Descartar"), shown.actions.map { it.title.toString() })
    assertTrue("no se manda solo" in shown.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString())
  }
}
