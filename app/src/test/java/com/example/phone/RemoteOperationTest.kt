package com.example.phone

import java.util.Calendar
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 1.74.0 (Protocolo Insto v12): the operation id shared by Slack and the mailbox ([RemoteOperation]), pure: the line,
 * a malformed one, the digest (the same orders by either transport), the decision and the query. JVM only; the
 * journal's transaction is [RemoteOperationJournalFlowTest].
 */
class RemoteOperationTest {
  private val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", null, "D0DM", "Dot", 0L)

  @Test fun `the op line is read, never taken for an order, and lowercased`() {
    val text = "Listo, lo hago.\n#insto-op OP-2026-12-12_a1\n#insto poner el volumen al 30 por ciento"
    assertEquals("op-2026-12-12_a1", RemoteOperation.idOf(text))
    assertEquals(listOf("poner el volumen al 30 por ciento"), SlackText.orders(text))
    assertFalse(RemoteOperation.malformed(text))
    assertNull("v11: no line, no id", RemoteOperation.idOf("#insto ver estado"))
    assertFalse(RemoteOperation.malformed("#insto ver estado"))
  }

  @Test fun `a malformed op line or two different ids refuse the message`() {
    assertTrue(RemoteOperation.malformed("#insto-op corto\n#insto ver estado"))
    assertTrue(RemoteOperation.malformed("#insto-op\n#insto ver estado"))
    assertTrue(RemoteOperation.malformed("#insto-op abcdefgh1\n#insto-op abcdefgh2\n#insto ver estado"))
    assertTrue(RemoteOperation.malformed("#insto-op abcdefgh1 extra\n#insto ver estado"))
    assertFalse("the same id twice is one id", RemoteOperation.malformed("#insto-op abcdefgh1\n#insto-op ABCDEFGH1"))
  }

  @Test fun `the same orders give the same digest by Slack and by the mailbox`() {
    val slack = SlackText.orders("`#insto-op abcdefgh1`\n#insto poner el volumen al 30 por ciento\n#insto ver estado")
    val mailbox = InstinctProposalProtocol.orders(listOf("#insto-op abcdefgh1", "#insto poner el volumen al 30 por ciento", "#insto ver estado")
      .joinToString("\n"))
    assertEquals(RemoteOperation.digest(slack), RemoteOperation.digest(mailbox))
    assertFalse(RemoteOperation.digest(slack) == RemoteOperation.digest(slack.reversed()))
  }

  @Test fun `same id and content is a duplicate, other content or identity a conflict`() {
    val identity = RemoteOperation.identity(config)
    assertEquals("dot:T0TEAM/U0DOT", identity)
    val key = RemoteOperation.key("ABCDEFGH1", listOf("ver estado"), identity)
    assertEquals("abcdefgh1", key.id)
    val stored = RemoteOperation.Stored(key, ExecutionTransport.SLACK, "slack:c0canal:1.1", 0L)
    assertEquals(RemoteOperation.Decision.NEW, RemoteOperation.decide(null, key))
    assertEquals(RemoteOperation.Decision.REPEATED, RemoteOperation.decide(stored, key.copy()))
    assertEquals(RemoteOperation.Decision.CONFLICT, RemoteOperation.decide(stored, RemoteOperation.key("abcdefgh1", listOf("ver programadas"), identity)))
    assertEquals(RemoteOperation.Decision.CONFLICT, RemoteOperation.decide(stored, RemoteOperation.key("abcdefgh1", listOf("ver estado"), "dot:T0TEAM/U0OTRO")))
    assertFalse("the reason never carries the orders", RemoteOperation.conflictDetail("abcdefgh1").contains("ver estado"))
  }

  @Test fun `estado de operacion is a read-only query, with or without the accent`() {
    for (order in listOf("estado de operación op-2026_a1", "Estado de operacion OP-2026_A1.")) {
      val check = InstinctProposalValidator.check(order, PhoneCommandParser(), Calendar.getInstance())
      assertTrue(check is ProposalCheck.Query)
      check as ProposalCheck.Query
      assertEquals(ProposalCheck.QueryKind.OPERATION_STATUS, check.kind)
      assertEquals("op-2026_a1", check.argument)
      assertTrue(check.kind.readOnly)
    }
  }

  @Test fun `the operation's answer tells unknown, done and uncertain apart`() {
    val clock = { _: Long -> "10:00" }
    assertTrue(ExecutionText.operation("abcdefgh1", null, emptyList(), 0, true, clock).contains("no la recibió"))
    val key = RemoteOperation.key("abcdefgh1", listOf("ver estado"), "agente")
    val stored = RemoteOperation.Stored(key, ExecutionTransport.POLL, "m", 0L)
    val row = ExecutionRecord("e1", "m", 0, ExecutionTransport.POLL, "ver estado", 0L, 0L, ExecutionState.UNCERTAIN)
    val answer = ExecutionText.operation("abcdefgh1", stored, listOf(row), 0, true, clock)
    assertTrue(answer.contains("buzón"))
    assertTrue(answer.contains("no se repite"))
  }

  @Test fun `the catalog is v12 and explains the line`() {
    assertEquals(12, InstinctProtocolCatalog.VERSION)
    assertTrue(InstinctProtocolCatalog.OPERATION_LINE.contains(RemoteOperation.PREFIX))
    assertTrue(InstinctProtocolCatalog.text(emptyList()).contains("estado de operación <id>"))
  }
}
