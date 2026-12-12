package com.example.phone

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.76.0 (Protocolo Insto v12): the operation id in the real journal (SQLite): an order that came by Slack and is
 * retried by the mailbox (and the other way round) runs once; another content under the same id is refused; two
 * transports racing on one id admit it once; a restart keeps it; «estado de operación» reads it back.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class RemoteOperationJournalFlowTest {
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private val identity = "dot:T0TEAM/U0DOT"
  private val orders = listOf("poner el volumen al 30 por ciento")
  private val savedClock = InstinctMailbox.clock

  @Before fun setUp() {
    InstinctExecutionJournal.resetAll()
    app.noBackupFilesDir.listFiles().orEmpty().filter { it.name.startsWith("instinct-executions") }.forEach { it.delete() }
    InstinctMailbox.clock = { 1_800_000_000_000L }
  }

  @After fun tearDown() {
    InstinctMailbox.clock = savedClock
    InstinctExecutionJournal.resetAll()
  }

  private fun journal() = InstinctExecutionJournal.of(app)
  private fun slack(ts: String, op: String = "op-retry-1", lines: List<String> = orders) =
    journal().admit("slack:c0canal:$ts", ExecutionTransport.SLACK, lines, operation = RemoteOperation.key(op, lines, identity))

  private fun mailbox(id: String, op: String = "op-retry-1", lines: List<String> = orders): Set<String> {
    val refused = ArrayList<String>()
    val order = MailboxOrder(id, "2027-01-15T08:00:00Z", listOf("${RemoteOperation.PREFIX} $op") + lines.map { "#insto $it" }, "")
    return JournalClaims(journal(), identity = identity, refused = { _, detail -> refused += detail })
      .claimOrders(listOf(order), ExecutionTransport.POLL).also { lastRefused = refused }
  }
  private var lastRefused: List<String> = emptyList()

  @Test fun `an operation that came by Slack is not run again when the mailbox retries it`() {
    assertTrue(slack("1800000000.000100") is InstinctExecutionJournal.Admission.Admitted)
    assertTrue(mailbox("0b0c6a6e-7d38-4a59-9a3e-1f9b8b2b7a01").isEmpty())
    assertTrue("a duplicate is not a refusal", lastRefused.isEmpty())
    assertEquals(1, journal().recent(10).size)
  }

  @Test fun `an operation that came by the mailbox is not run again when Slack retries it`() {
    assertEquals(1, mailbox("0b0c6a6e-7d38-4a59-9a3e-1f9b8b2b7a02").size)
    assertEquals(InstinctExecutionJournal.Admission.Repeated, slack("1800000000.000200"))
    assertEquals(1, journal().recent(10).size)
  }

  @Test fun `the same id with other orders is refused and nothing runs`() {
    assertTrue(slack("1800000000.000300") is InstinctExecutionJournal.Admission.Admitted)
    assertTrue(slack("1800000000.000301", lines = listOf("poner el volumen al 90 por ciento")) is InstinctExecutionJournal.Admission.Conflict)
    assertTrue(mailbox("0b0c6a6e-7d38-4a59-9a3e-1f9b8b2b7a03", lines = listOf("ver estado")).isEmpty())
    assertEquals(1, lastRefused.size)
    assertEquals(1, journal().recent(10).size)
  }

  @Test fun `a malformed op line in the mailbox refuses the order and claims it`() {
    val order = MailboxOrder("0b0c6a6e-7d38-4a59-9a3e-1f9b8b2b7a04", "2027-01-15T08:00:00Z", listOf("#insto-op x", "#insto ver estado"), "")
    val refused = ArrayList<String>()
    assertTrue(JournalClaims(journal(), identity = identity, refused = { _, d -> refused += d }).claimOrders(listOf(order), ExecutionTransport.POLL).isEmpty())
    assertEquals(listOf(RemoteOperation.MALFORMED_DETAIL), refused)
    assertTrue(journal().containsClaim(order.id))
    assertTrue(journal().recent(10).isEmpty())
  }

  @Test fun `two transports racing on one id admit it once`() {
    val pool = Executors.newFixedThreadPool(2)
    try {
      val results = listOf(
        Callable { slack("1800000000.000400") is InstinctExecutionJournal.Admission.Admitted },
        Callable { mailbox("0b0c6a6e-7d38-4a59-9a3e-1f9b8b2b7a05").isNotEmpty() },
      ).map(pool::submit).map { it.get() }
      assertEquals(1, results.count { it })
    } finally { pool.shutdown() }
    assertEquals(1, journal().recent(10).size)
  }

  @Test fun `the operation survives a restart and its status is read back`() {
    assertNull(journal().operation("op-retry-1"))
    slack("1800000000.000500")
    InstinctExecutionJournal.resetAll()
    val (stored, rows) = journal().operation("OP-RETRY-1")!!
    assertEquals(ExecutionTransport.SLACK, stored.transport)
    assertEquals(1, rows.size)
    assertEquals(InstinctExecutionJournal.Admission.Repeated, slack("1800000000.000501"))
  }

  @Test fun `messages without an op id keep working as in v11`() {
    assertTrue(journal().admit("slack:c0canal:1800000000.000600", ExecutionTransport.SLACK, orders) is InstinctExecutionJournal.Admission.Admitted)
    assertTrue(journal().admit("slack:c0canal:1800000000.000601", ExecutionTransport.SLACK, orders) is InstinctExecutionJournal.Admission.Admitted)
    assertEquals(InstinctExecutionJournal.Admission.Repeated, journal().admit("slack:c0canal:1800000000.000600", ExecutionTransport.SLACK, orders))
  }
}
