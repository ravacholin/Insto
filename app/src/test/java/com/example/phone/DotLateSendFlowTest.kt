package com.example.phone

import android.app.NotificationManager
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.ui.NowStrip
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** 1.87.0: requests to the agent made without a network, with a fake clock: sent late once, or kept and sent together. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = android.app.Application::class)
class DotLateSendFlowTest {
  private val app: Context = ApplicationProvider.getApplicationContext()
  private val savedClock = DotOutbox.clock
  private val start = System.currentTimeMillis()
  private var now = start

  @Before fun setUp() { DotOutbox.clock = { now } }
  @After fun tearDown() {
    DotOutbox.clock = savedClock
    PendingRequestStore.of(app).list().forEach { PendingRequestStore.of(app).remove(it.id) }
  }

  private fun ask(text: String) = DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, text)!!.also { now += 1_000 }
  private fun state(id: String) = DotOutbox.items(app).first { it.id == id }.state
  private fun offline(slack: FakeSlack) { slack.errors["post"] = ArrayDeque(listOf(SlackError(SlackError.NETWORK))) }
  private fun sends() = PendingRequestStore.of(app).list().filter { it.send != null }

  /** [count] requests that spent more than two hours without a network. */
  private fun late(count: Int): List<DotOutboxItem> {
    val items = (1..count).map { ask("pedido $it") }
    now += DotOutbox.REQUEST_TTL
    DotOutbox.drain(app)
    return items
  }

  @Test fun `a request 31 minutes without a network is sent once when it comes back`() = withSlackOutbox(app) { slack, _, _ ->
    offline(slack)
    val item = ask("comprá pilas")
    DotOutbox.sendNow(app, item.id)
    assertTrue(slack.channel.isEmpty())
    now += 31 * 60_000L
    DotOutbox.drain(app)
    DotOutbox.drain(app)
    assertEquals(DotOutboxItem.State.SENT, state(item.id))
    assertEquals(1, slack.channel.size)
    assertTrue(sends().isEmpty())
  }

  @Test fun `after two hours it waits for the person and is not sent by itself`() = withSlackOutbox(app) { slack, _, _ ->
    val items = late(5)
    assertEquals(0, slack.count("post"))
    assertEquals(items.map { it.id }, sends().map { it.send!!.id })
    items.forEach { assertEquals(DotOutboxItem.State.EXPIRED, state(it.id)) }
  }

  @Test fun `a doubtful send is searched before it is repeated`() = withSlackOutbox(app) { slack, _, _ ->
    val item = ask("comprá pilas")
    slack.afterPost = { throw IllegalStateException("proceso muerto") }
    runCatching { DotOutbox.sendNow(app, item.id) }
    slack.afterPost = null
    now += 31 * 60_000L
    DotOutbox.drain(app)
    assertEquals(DotOutboxItem.State.SENT, state(item.id))
    assertEquals("found, not posted again", 1, slack.count("post"))
  }

  @Test fun `send all goes in order, leaves what cannot go, and a second tap sends nothing twice`() = withSlackOutbox(app) { slack, config, _ ->
    val items = late(3)
    val store = PendingRequestStore.of(app)
    store.add(null, null, "poné música", "Sin conexión")
    // One was meant for another conversation.
    val other = DotOutboxItem("otro-destino", DotOutboxItem.Kind.REQUEST, "x", createdAt = start, teamId = config.teamId,
      channelId = "C0OTRO", agentId = config.dotUserId)
    store.keepSend(other, null, "x")

    val taps = java.util.Collections.synchronizedList(ArrayList<DotOutbox.ResendAll>())
    (1..2).map { Thread { taps += DotOutbox.resendAll(app) }.apply { start() } }.forEach { it.join() }
    assertEquals(3, taps.sumOf { it.queued })
    assertEquals(listOf(1, 1), taps.map { it.left })
    DotOutbox.drain(app)
    DotOutbox.drain(app)
    assertEquals(items.map { it.id }, slack.channel.map { it.instoId })
    assertEquals(listOf("otro-destino"), sends().map { it.send!!.id })
    assertEquals("the panel's request is not touched", listOf("poné música"), store.list().filter { it.send == null }.map { it.text })
  }

  @Test fun `solving one from the notification still says that others wait`() = withSlackOutbox(app) { _, _, _ ->
    shadowOf(app as android.app.Application).grantPermissions(android.Manifest.permission.POST_NOTIFICATIONS)
    late(3)
    val manager = app.getSystemService(NotificationManager::class.java)
    fun shown() = manager.activeNotifications.firstOrNull { n -> n.notification.actions.orEmpty().any { it.title == "Hacer ahora" } }?.notification
    fun actions() = shown()?.actions?.map { it.title.toString() }
    PendingRequestNotice.check(app, online = true)
    assertEquals(listOf("Mandar todos", "Hacer ahora", "Descartar"), actions())
    PendingRequestStore.of(app).remove(sends().first().id)
    PendingRequestNotice.settled(app, discardable = false)
    assertEquals(listOf("Mandar todos", "Hacer ahora"), actions())
    PendingRequestStore.of(app).remove(sends().first().id)
    PendingRequestNotice.settled(app)
    assertEquals(listOf("Hacer ahora", "Descartar"), actions())
    PendingRequestStore.of(app).remove(sends().first().id)
    PendingRequestNotice.settled(app)
    assertNull(shown())
  }

  @Test fun `a queued send stays visible past its time until the queue moves it`() {
    assertEquals(start + DotOutbox.REQUEST_TTL, NowStrip.queuedUntil(start, start + 31 * 60_000L))
    assertEquals(NowStrip.OPEN_ENDED, NowStrip.queuedUntil(start, start + DotOutbox.REQUEST_TTL))
  }
}
