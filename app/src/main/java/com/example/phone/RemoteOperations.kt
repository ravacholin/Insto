package com.example.phone

/**
 * Protocolo Insto v12 (1.74.0): a logical operation id shared by Slack and the signed mailbox. The agent may add one
 * line `#insto-op <id>` to a message (Slack) or to the signed lines of an order (mailbox, so it is signed too). Insto
 * records the id with a digest of the orders, the authenticated identity of the agent, the transport and the message
 * it came in, in the same transaction that claims the message ([InstinctExecutionJournal.admit]):
 *
 * - the same id with the same orders and identity, by either transport, is the same operation: it never runs twice
 *   (a retry by the mailbox of what came by Slack, or the other way round);
 * - the same id with other orders or another identity is refused: an id is never reused for something else;
 * - «estado de operación <id>» tells the agent what happened before it retries.
 *
 * The id never replaces anything: a Slack message is still accepted only from the Dot's ids, an order of the mailbox
 * only with its signature, and every order goes through the same validation, autonomy, confirmation and brake. An
 * operation whose execution is uncertain is never repeated: a retry with its id is only ever a duplicate. A message
 * without the line works as in v11. Pure.
 */
object RemoteOperation {
  const val PREFIX = "#insto-op"
  private val LINE = Regex("^${Regex.escape(PREFIX)}[ \\t]+([A-Za-z0-9][A-Za-z0-9_-]{7,63})[ \\t]*$")
  private val ID = Regex("^[A-Za-z0-9][A-Za-z0-9_-]{7,63}$")

  /** What the journal keeps of an operation: its id (lowercase), the orders' digest and the agent's identity. */
  data class Key(val id: String, val digest: String, val identity: String)

  /** A stored operation, as the journal reads it back. */
  data class Stored(val key: Key, val transport: ExecutionTransport, val messageId: String, val at: Long)

  enum class Decision {
    /** First time: recorded with the message's orders. */
    NEW,
    /** Seen with the same orders and identity: a duplicate, never run again. */
    REPEATED,
    /** Seen with other orders or another identity: refused. */
    CONFLICT,
  }

  fun validId(id: String?): Boolean = id != null && ID.matches(id)

  /** True for a line that only carries the operation id: it is never an order. */
  fun isLine(line: String): Boolean = line.trim().startsWith("$PREFIX ") || line.trim().startsWith("$PREFIX\t") || line.trim() == PREFIX

  /**
   * The id of the first `#insto-op` line of [lines], lowercase; null without one. A malformed line (no id, a bad id,
   * two different ids) makes the whole message carry no valid id: [malformed] says so, and the message is refused.
   */
  fun id(lines: List<String>): String? = ids(lines).singleOrNull()

  fun malformed(lines: List<String>): Boolean {
    val marked = lines.filter(::isLine)
    return marked.isNotEmpty() && (ids(lines).size != 1 || marked.any { LINE.matchEntire(it.trim()) == null })
  }

  private fun ids(lines: List<String>): Set<String> =
    lines.mapNotNull { LINE.matchEntire(it.trim())?.groupValues?.get(1)?.lowercase() }.toSet()

  fun idOf(text: String): String? = id(text.lines())

  fun malformed(text: String): Boolean = malformed(text.lines())

  /** The digest of the orders as Insto reads them ([InstinctProposalProtocol.orders]): the same by either transport. */
  fun digest(orders: List<String>): String = sha256("insto-op-v1\n" + orders.joinToString("\n") { it.trim() })

  fun key(id: String, orders: List<String>, identity: String): Key = Key(id.lowercase(), digest(orders), identity)

  /**
   * The agent's authenticated identity, the same for both transports: the Dot (workspace/user) Insto is configured
   * with. A Slack message was already checked to be from that user; an order of the mailbox was signed with the key
   * the person gave that agent. Without Slack, the mailbox's own agent.
   */
  fun identity(config: DotSlackConfig?): String = config?.address?.let { "dot:$it" } ?: "agente"

  fun decide(stored: Stored?, key: Key): Decision = when {
    stored == null -> Decision.NEW
    stored.key.digest == key.digest && stored.key.identity == key.identity -> Decision.REPEATED
    else -> Decision.CONFLICT
  }

  /** What the agent reads in the log for a refused reuse. Never the orders. */
  fun conflictDetail(id: String): String = "operación $id ya usada con otras órdenes u otra identidad: rechazada, no se ejecutó nada"

  const val MALFORMED_DETAIL = "línea #insto-op mal formada: el mensaje se rechazó sin ejecutar nada"
}
