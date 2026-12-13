package com.example.phone

import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** «Seguimiento de pedidos» (1.80.0): states only from evidence, replies only by thread and agent id. */
class DotRequestTrackingTest {
  private val config = DotSlackConfig("T1", "U_ME", "U_DOT", "B_DOT", "D1", "Dot", 0L)
  private val base = 1_700_000_000_000L
  private val ts = "1700000000.000100"
  private var now = base
  private lateinit var dir: java.io.File

  @Before fun setUp() {
    dir = Files.createTempDirectory("dot-tracking").toFile()
    DotRequestTracker.inFlight.clear()
  }

  @After fun tearDown() {
    DotRequestTracker.inFlight.clear()
    dir.deleteRecursively()
  }

  private fun item(id: String = "op-1", state: DotOutboxItem.State = DotOutboxItem.State.PENDING, ts: String? = null,
    uncertain: Boolean = false, kind: DotOutboxItem.Kind = DotOutboxItem.Kind.REQUEST, createdAt: Long = base) =
    DotOutboxItem(id, kind, "Revisar mi planificación de mañana\ncon detalle", createdAt = createdAt, state = state, ts = ts,
      uncertain = uncertain, teamId = "T1", channelId = "D1", agentId = "U_DOT")

  private fun tracker() = DotRequestTracker(java.io.File(dir, "dot-tracking.json")) { now }

  private fun sent(id: String = "op-1", at: String = ts) =
    DotTracking.merge(null, item(id, DotOutboxItem.State.SENT, at), base)

  private fun dot(ts: String, user: String? = "U_DOT", edited: Boolean = false, subtype: String? = null) =
    SlackMessage(ts, user, null, subtype, "texto que no se guarda", edited)

  @Test fun statesComeFromTheOutboxOnly() {
    val queued = DotTracking.merge(null, item(), base)
    assertEquals("Revisar mi planificación de mañana", queued.title)
    assertEquals(DotTrackState.QUEUED, DotTracking.state(queued, base, inFlight = false, readingReplies = true))
    assertEquals(DotTrackState.SENDING, DotTracking.state(queued, base, inFlight = true, readingReplies = true))
    val doubtful = DotTracking.merge(null, item(uncertain = true), base)
    assertEquals(DotTrackState.UNCERTAIN, DotTracking.state(doubtful, base, false, true))
    val failed = DotTracking.merge(null, item(state = DotOutboxItem.State.FAILED), base)
    assertEquals(DotTrackState.FAILED, DotTracking.state(failed, base, false, true))
    val expiredMaybeThere = DotTracking.merge(null, item(state = DotOutboxItem.State.EXPIRED, uncertain = true), base)
    assertEquals(DotTrackState.UNCERTAIN, DotTracking.state(expiredMaybeThere, base, false, true))
    val delivered = sent()
    assertEquals(base, delivered.sentAt)
    assertEquals(DotTrackState.AWAITING_REPLY, DotTracking.state(delivered, base, false, readingReplies = true))
    // Without reading the thread, nothing can be said about an answer.
    assertEquals(DotTrackState.DELIVERED, DotTracking.state(delivered, base, false, readingReplies = false))
    assertEquals(DotTrackState.DELIVERED,
      DotTracking.state(delivered, base + DotTracking.THREAD_WINDOW_MILLIS, false, readingReplies = true))
    DotTrackState.entries.forEach { state ->
      listOf("Trabajando", "Leído", "Completado").forEach { assertFalse(state.label.contains(it)) }
    }
  }

  @Test fun theCardSaysOnlyWhatWasVerifiedAndTheDelayOnlyAfterTheChosenTime() {
    val delivered = sent()
    val delay = 10 * 60_000L
    val early = DotTracking.lines(delivered, DotTrackState.AWAITING_REPLY, base + 60_000L, delay) { "14:32" }
    assertEquals(listOf("Guardado localmente.", "Entregado a Slack · 14:32.", "Pendiente de respuesta verificable."), early)
    val late = DotTracking.lines(delivered, DotTrackState.AWAITING_REPLY, base + 12 * 60_000L, delay) { "14:32" }
    assertEquals("Entregado a Slack hace 12 minutos. Todavía no hay una respuesta verificada.", late.last())
    assertFalse(DotTracking.delayed(delivered, DotTrackState.AWAITING_REPLY, base + 9 * 60_000L, delay))
    assertTrue(DotTracking.delayed(delivered, DotTrackState.AWAITING_REPLY, base + 10 * 60_000L, delay))
    assertFalse(DotTracking.delayed(delivered, DotTrackState.REPLIED, base + 60 * 60_000L, delay))
  }

  @Test fun actionsNeverResendByThemselves() {
    val delivered = sent()
    assertEquals(listOf(DotTracking.Action.OPEN_SLACK, DotTracking.Action.REFRESH, DotTracking.Action.ARCHIVE),
      DotTracking.actions(delivered, DotTrackState.AWAITING_REPLY))
    val queued = DotTracking.merge(null, item(), base)
    assertEquals(listOf(DotTracking.Action.REFRESH, DotTracking.Action.DISCARD), DotTracking.actions(queued, DotTrackState.QUEUED))
    assertTrue(DotTracking.Action.RETRY !in DotTracking.actions(queued, DotTrackState.UNCERTAIN))
    assertTrue(DotTracking.Action.REVIEW in DotTracking.actions(queued, DotTrackState.UNCERTAIN))
    assertTrue(DotTracking.Action.RETRY in DotTracking.actions(queued, DotTrackState.FAILED))
    assertTrue(DotTracking.actions(queued, DotTrackState.SENDING).isEmpty())
  }

  @Test fun aReplyIsTheAgentsAnswerInThatRequestsOwnThread() {
    val first = sent("op-1", "1700000000.000100")
    val second = sent("op-2", "1700000060.000100")
    val read = listOf(
      // In time, but in another thread: not an answer to op-1.
      dot("1700000010.000100") to "1700000099.000000",
      // In op-1's thread, by someone else.
      dot("1700000011.000100", user = "U_OTHER") to "1700000000.000100",
      // Edited: not taken.
      dot("1700000012.000100", edited = true) to "1700000000.000100",
      // The agent, in op-2's thread.
      dot("1700000070.000100") to "1700000060.000100",
    )
    val after = DotTracking.replies(listOf(first, second), "D1", read, config, base)
    assertNull(after[0].replyAt)
    assertEquals("1700000070.000100", after[1].replyTs)
    assertEquals(1_700_000_070_000L, after[1].replyAt)
    assertEquals(DotTrackState.REPLIED, DotTracking.state(after[1], base, false, true))
    // Another conversation with the same thread ts is not this one.
    assertNull(DotTracking.replies(listOf(first), "C_OTHER", listOf(dot("1700000013.000100") to first.thread), config, base)[0].replyAt)
    // The request itself, or something before it, is never its answer.
    assertNull(DotTracking.replies(listOf(first), "D1", listOf(dot(first.ts!!) to first.thread), config, base)[0].replyAt)
  }

  @Test fun theTrackerFollowsOnlyRequestsAndKeepsTheReplyAcrossSyncs() {
    val tracker = tracker()
    tracker.sync(listOf(item("op-1"), item("ack-1", kind = DotOutboxItem.Kind.ACK)))
    assertEquals(listOf("op-1"), tracker.list().map { it.id })
    now = base + 5_000
    tracker.sync(listOf(item("op-1", DotOutboxItem.State.SENT, ts)))
    assertEquals(base + 5_000, tracker.list().single().sentAt)
    tracker.replies("D1", listOf(dot("1700000030.000100") to ts), listOf(ts), config)
    now = base + 60_000
    // A later write of the same send (the same id) does not forget the answer nor the delivery time.
    tracker.sync(listOf(item("op-1", DotOutboxItem.State.SENT, ts)))
    val entry = DotRequestTracker(java.io.File(dir, "dot-tracking.json")).list().single()
    assertEquals("1700000030.000100", entry.replyTs)
    assertEquals(base + 5_000, entry.sentAt)
    assertEquals(base + 5_000, entry.checkedAt)
    assertFalse(java.io.File(dir, "dot-tracking.json").readText().contains("texto que no se guarda"))
    tracker.archive("op-1")
    assertTrue(tracker.visible().isEmpty())
    assertEquals(1, tracker.list().size)
  }

  @Test fun retentionDropsOldAndExtraButNeverAQueuedSend() {
    val old = sent("old").copy(createdAt = base - DotTracking.RETENTION_MILLIS - 1)
    val queued = DotTracking.merge(null, item("queued", createdAt = base - DotTracking.RETENTION_MILLIS - 1), base)
    val many = (1..40).map { sent("n$it").copy(createdAt = base + it) }
    val kept = DotTracking.retain(listOf(old, queued) + many, base + 100)
    assertEquals(DotTracking.MAX_ENTRIES, kept.size)
    assertTrue(kept.any { it.id == "queued" })
    assertFalse(kept.any { it.id == "old" })
    assertTrue(kept.any { it.id == "n40" })
    assertFalse(kept.any { it.id == "n1" })
  }

  @Test fun discardingForgetsAndTheJsonRoundTrips() {
    val tracker = tracker()
    tracker.sync(listOf(item("op-1"), item("op-2")))
    tracker.discard("op-1")
    assertEquals(listOf("op-2"), tracker.list().map { it.id })
    val entry = sent().copy(replyAt = 5L, replyTs = "1.2", checkedAt = 7L, archived = true, error = "x")
    assertEquals(entry, DotTrackedRequest.from(entry.json()))
  }
}
