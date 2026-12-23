package com.example.phone

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.util.UUID
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * The execution journal (1.20.0): one SQLite database in `noBackupFilesDir` (`instinct-executions.db`), never in
 * backups. It holds the one record of claimed ids (migrated from `instinct-mailbox-seen.json`, which is kept as it
 * was) and one row per accepted order. Claiming an id and recording its orders happen in one transaction: an order is
 * never claimed without its row, and a row never exists without its claim. Every transition is checked by
 * [ExecutionTransitions]; [beginDispatch] is written before touching the phone and, if it cannot be written, nothing
 * runs. See docs/architecture/instinct-execution-journal.md.
 */
class InstinctExecutionJournal private constructor(private val file: File, private val legacySeen: File) {
  private val lock = Any()
  @Volatile private var db: SQLiteDatabase? = null

  sealed interface Admission {
    data class Admitted(val records: List<ExecutionRecord>) : Admission
    /** The id was already claimed (by another transport, an earlier process or 1.19.0). */
    data object Repeated : Admission
    /**
     * 1.76.0: the message's operation id ([RemoteOperation]) was already used with other orders or another identity.
     * The message is claimed (never read again) and nothing of it runs.
     */
    data class Conflict(val operation: String) : Admission
  }

  private fun database(): SQLiteDatabase = synchronized(lock) {
    db?.takeIf { it.isOpen }?.let { return it }
    file.parentFile?.mkdirs()
    val opened = SQLiteDatabase.openOrCreateDatabase(file, null)
    // WAL: each state transition appends instead of rewriting a rollback journal, and readers on the main thread do
    // not wait behind a worker's write. The database is opened only here, by this process.
    runCatching { opened.enableWriteAheadLogging() }
    try {
      if (opened.version < VERSION) {
        opened.beginTransaction()
        try {
          create(opened)
          if (opened.version < 2) opened.execSQL("ALTER TABLE executions ADD COLUMN question_at INTEGER")
          opened.execSQL("""CREATE TABLE IF NOT EXISTS context_rules (
            id TEXT PRIMARY KEY, line TEXT NOT NULL, expires_at INTEGER NOT NULL, enabled INTEGER NOT NULL,
            matched INTEGER NOT NULL, candidate_at INTEGER, last_at INTEGER, status TEXT NOT NULL)""")
          // 1.38.0: who made a rule and whether it fires once. A rule saved before has neither and is Instinct's.
          val ruleColumns = opened.rawQuery("PRAGMA table_info(context_rules)", null).use { columns ->
            val name = columns.getColumnIndexOrThrow("name")
            buildSet { while (columns.moveToNext()) add(columns.getString(name)) }
          }
          if ("origin" !in ruleColumns) opened.execSQL("ALTER TABLE context_rules ADD COLUMN origin TEXT")
          if ("once" !in ruleColumns) opened.execSQL("ALTER TABLE context_rules ADD COLUMN once INTEGER NOT NULL DEFAULT 0")
          if ("completed" !in ruleColumns) opened.execSQL("ALTER TABLE context_rules ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
          createPlans(opened)
          val executionColumns = opened.rawQuery("PRAGMA table_info(executions)", null).use { columns ->
            val name = columns.getColumnIndexOrThrow("name")
            buildSet { while (columns.moveToNext()) add(columns.getString(name)) }
          }
          if ("execution_data" !in executionColumns) opened.execSQL("ALTER TABLE executions ADD COLUMN execution_data TEXT")
          if ("dispatch_baseline" !in executionColumns) opened.execSQL("ALTER TABLE executions ADD COLUMN dispatch_baseline TEXT")
          if ("first_dispatch_at" !in executionColumns) opened.execSQL("ALTER TABLE executions ADD COLUMN first_dispatch_at INTEGER")
          if ("ack_progress" !in executionColumns) opened.execSQL("ALTER TABLE executions ADD COLUMN ack_progress TEXT")
          if ("ack_final" !in executionColumns) opened.execSQL("ALTER TABLE executions ADD COLUMN ack_final TEXT")
          if ("ack_confirmed" !in executionColumns)
            opened.execSQL("ALTER TABLE executions ADD COLUMN ack_confirmed INTEGER NOT NULL DEFAULT 0")
          opened.execSQL("CREATE INDEX IF NOT EXISTS executions_pending_ack ON executions (received_at, message_id, idx) WHERE $PENDING_ACK")

          // 1.76.0 (v9): Protocolo Insto v12's operation ids, shared by Slack and the mailbox. A migration only adds it.
          opened.execSQL("""CREATE TABLE IF NOT EXISTS operations (
            op_id TEXT PRIMARY KEY, digest TEXT NOT NULL, identity TEXT NOT NULL, transport TEXT NOT NULL,
            message_id TEXT NOT NULL, at INTEGER NOT NULL)""")
          opened.execSQL("""CREATE TABLE IF NOT EXISTS instinct_clock (
            id TEXT PRIMARY KEY, at INTEGER NOT NULL, elapsed_at INTEGER, boot INTEGER NOT NULL, label TEXT NOT NULL,
            state TEXT NOT NULL, updated_at INTEGER NOT NULL)""")
          opened.version = VERSION
          opened.setTransactionSuccessful()
        } finally { opened.endTransaction() }
      }
      migrateLegacy(opened)
    } catch (error: Throwable) { runCatching { opened.close() }; throw error }
    db = opened
    opened
  }

  private fun create(db: SQLiteDatabase) {
    db.execSQL("CREATE TABLE IF NOT EXISTS claims (id TEXT PRIMARY KEY, at INTEGER NOT NULL, source TEXT NOT NULL)")
    db.execSQL("""CREATE TABLE IF NOT EXISTS executions (
      execution_id TEXT PRIMARY KEY, message_id TEXT NOT NULL, idx INTEGER NOT NULL, transport TEXT NOT NULL,
      line TEXT NOT NULL, received_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, state TEXT NOT NULL,
      command TEXT, result TEXT, reason TEXT, occurrence TEXT, parent TEXT, attempts INTEGER NOT NULL DEFAULT 0,
      log_message TEXT NOT NULL DEFAULT '', owner TEXT NOT NULL DEFAULT '', deadline INTEGER, reported TEXT,
      attribution TEXT, proposal_id INTEGER)""")
    db.execSQL("CREATE INDEX IF NOT EXISTS executions_message ON executions (message_id)")
    db.execSQL("CREATE INDEX IF NOT EXISTS executions_state ON executions (state)")
    db.execSQL("CREATE INDEX IF NOT EXISTS executions_occurrence ON executions (occurrence)")
    db.execSQL("CREATE TABLE IF NOT EXISTS meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)")
  }

  /** 1.23.0: plans of several steps. A migration from v3 only adds these two tables; every other row stays. */
  private fun createPlans(db: SQLiteDatabase) {
    db.execSQL("""CREATE TABLE IF NOT EXISTS plans (
      id TEXT PRIMARY KEY, root TEXT, line TEXT NOT NULL, source TEXT NOT NULL, message TEXT NOT NULL, fingerprint TEXT NOT NULL,
      state TEXT NOT NULL, block INTEGER NOT NULL, sub INTEGER NOT NULL, branch INTEGER, fallback INTEGER NOT NULL,
      approval TEXT NOT NULL, created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL, deadline INTEGER NOT NULL,
      wake_at INTEGER, trigger TEXT, event TEXT, question TEXT, stash TEXT NOT NULL, result TEXT, reason TEXT,
      owner TEXT NOT NULL, closed INTEGER NOT NULL, restore_on_close INTEGER NOT NULL)""")
    db.execSQL("CREATE INDEX IF NOT EXISTS plans_state ON plans (state)")
    db.execSQL("""CREATE TABLE IF NOT EXISTS plan_steps (
      plan_id TEXT NOT NULL, pos TEXT NOT NULL, text TEXT NOT NULL, status TEXT NOT NULL, detail TEXT NOT NULL,
      execution_id TEXT, updated_at INTEGER NOT NULL, reported INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (plan_id, pos))""")
  }

  /**
   * 1.19.0's `instinct-mailbox-seen.json`, imported once in one transaction. The file is never emptied nor deleted. A
   * file that exists but cannot be read (not a regular file, an I/O error) stops the journal: claiming without it
   * could run an order 1.19.0 already ran. A regular file that is not JSON was already read as empty by 1.19.0; it is
   * renamed aside, kept, and the import goes on, as 1.19.0 would have.
   */
  private fun migrateLegacy(db: SQLiteDatabase) {
    if (meta(db, META_SEEN) != null) return
    val imported: Map<String, Long> = when {
      !legacySeen.exists() -> emptyMap()
      !legacySeen.isFile -> throw IllegalStateException("instinct-mailbox-seen.json no es un archivo")
      else -> {
        val text = legacySeen.readText()
        val parsed = runCatching { JSONObject(text).let { o -> o.keys().asSequence().associateWith { o.getLong(it) } } }.getOrNull()
        if (parsed == null) {
          val aside = File(legacySeen.parentFile, legacySeen.name + ".ilegible-" + clock())
          if (!legacySeen.renameTo(aside)) throw IllegalStateException("no se pudo apartar instinct-mailbox-seen.json")
          setMeta(db, META_LEGACY_CORRUPT, aside.name)
          emptyMap()
        } else parsed
      }
    }
    db.beginTransaction()
    try {
      imported.forEach { (id, at) ->
        db.insertWithOnConflict("claims", null, ContentValues().apply {
          put("id", id.lowercase()); put("at", at); put("source", ExecutionTransport.LEGACY.name)
        }, SQLiteDatabase.CONFLICT_IGNORE)
      }
      setMeta(db, META_SEEN, imported.size.toString())
      db.setTransactionSuccessful()
    } finally { db.endTransaction() }
  }

  private fun meta(db: SQLiteDatabase, key: String): String? =
    db.rawQuery("SELECT value FROM meta WHERE key = ?", arrayOf(key)).use { if (it.moveToFirst()) it.getString(0) else null }

  private fun setMeta(db: SQLiteDatabase, key: String, value: String) {
    db.insertWithOnConflict("meta", null, ContentValues().apply { put("key", key); put("value", value) }, SQLiteDatabase.CONFLICT_REPLACE)
  }

  /** How many ids 1.19.0's file brought, or null before the migration ran. */
  fun migratedClaims(): Int? = runCatching { meta(database(), META_SEEN)?.toIntOrNull() }.getOrNull()

  /** The name the unreadable 1.19.0 file was moved to, if it was. */
  fun legacyCorrupt(): String? = runCatching { meta(database(), META_LEGACY_CORRUPT) }.getOrNull()

  // ---------------------------------------------------------------------------------------------------------------
  // Claims
  // ---------------------------------------------------------------------------------------------------------------

  fun containsClaim(id: String): Boolean {
    val db = database()
    val since = clock() - ExecutionJournalPolicy.CLAIM_RETENTION_MILLIS
    return db.rawQuery("SELECT 1 FROM claims WHERE id = ? AND at >= ?", arrayOf(id.lowercase(), since.toString())).use { it.moveToFirst() }
  }

  /** Claims [ids] without recording any order (an id that carried nothing to run). Throws when it cannot write. */
  fun claimIds(ids: Collection<String>, transport: ExecutionTransport): Set<String> = transaction { db ->
    ids.map { it.lowercase() }.distinct().filterTo(LinkedHashSet()) { claimIn(db, it, transport) }
  }

  private fun claimIn(db: SQLiteDatabase, id: String, transport: ExecutionTransport): Boolean {
    val since = clock() - ExecutionJournalPolicy.CLAIM_RETENTION_MILLIS
    val taken = db.rawQuery("SELECT at FROM claims WHERE id = ?", arrayOf(id)).use { if (it.moveToFirst()) it.getLong(0) else null }
    if (taken != null && taken >= since) return false
    db.insertWithOnConflict("claims", null, ContentValues().apply { put("id", id); put("at", clock()); put("source", transport.name) },
      SQLiteDatabase.CONFLICT_REPLACE)
    return true
  }

  /**
   * Claims [messageId] and records one row per order of [lines], in one transaction. [Admission.Repeated] when the id
   * was claimed before. Throws when the transaction fails: then nothing is claimed and nothing must run.
   */
  fun admit(messageId: String, transport: ExecutionTransport, lines: List<String>, logMessage: String = "",
    deadline: Long? = null, parent: String? = null, occurrence: String? = null, claim: Boolean = true, receivedAt: Long? = null,
    operation: RemoteOperation.Key? = null): Admission = transaction { db ->
    val id = messageId.lowercase()
    if (claim && !claimIn(db, id, transport)) return@transaction Admission.Repeated
    // 1.76.0: the operation id, in the same transaction as the claim: by Slack or by the mailbox, it runs once.
    if (operation != null) {
      when (RemoteOperation.decide(operationIn(db, operation.id), operation)) {
        RemoteOperation.Decision.REPEATED -> return@transaction Admission.Repeated
        RemoteOperation.Decision.CONFLICT -> return@transaction Admission.Conflict(operation.id)
        RemoteOperation.Decision.NEW -> db.insertOrThrow("operations", null, ContentValues().apply {
          put("op_id", operation.id); put("digest", operation.digest); put("identity", operation.identity)
          put("transport", transport.name); put("message_id", id); put("at", clock())
        })
      }
    }
    val now = clock()
    val records = lines.mapIndexed { index, line ->
      ExecutionRecord(ExecutionIds.of(id, index), id, index, transport, line, receivedAt?.coerceAtMost(now) ?: now, now, ExecutionState.RECEIVED,
        logMessage = logMessage, owner = owner, deadline = deadline, parent = parent, occurrence = occurrence)
    }
    for (record in records) {
      val inserted = db.insertWithOnConflict("executions", null, values(record), SQLiteDatabase.CONFLICT_IGNORE)
      // Without a claim (an occurrence), an existing row means it was admitted already: never twice.
      if (inserted == -1L && !claim) return@transaction Admission.Repeated
    }
    Admission.Admitted(records)
  }

  private fun operationIn(db: SQLiteDatabase, id: String): RemoteOperation.Stored? =
    db.rawQuery("SELECT op_id, digest, identity, transport, message_id, at FROM operations WHERE op_id = ?", arrayOf(id.lowercase())).use {
      if (!it.moveToFirst()) null
      else RemoteOperation.Stored(RemoteOperation.Key(it.getString(0), it.getString(1), it.getString(2)),
        ExecutionTransport.of(it.getString(3)) ?: ExecutionTransport.LEGACY, it.getString(4), it.getLong(5))
    }

  /** 1.76.0: an operation and the executions of its message, for «estado de operación <id>»; null when unknown. */
  fun operation(id: String): Pair<RemoteOperation.Stored, List<ExecutionRecord>>? {
    val stored = operationIn(database(), id) ?: return null
    return stored to forMessage(stored.messageId)
  }

  /** One order a doorbell entry of 1.19.0 claimed and nobody recorded: kept as uncertain, never run. */
  internal fun recordLegacyUncertain(messageId: String, lines: List<String>, reason: String, policy: ExecutionAckPolicy) = transaction { db ->
    val id = messageId.lowercase()
    claimIn(db, id, ExecutionTransport.LEGACY)
    val now = clock()
    lines.mapIndexed { index, line ->
      ExecutionRecord(ExecutionIds.of(id, index), id, index, ExecutionTransport.LEGACY, line, now, now, ExecutionState.UNCERTAIN,
        reason = reason, logMessage = id, owner = owner, reported = AckKind.UNCERTAIN.name)
    }.forEach { row ->
      val entry = AckEntry(AckKind.UNCERTAIN, row.line, reason)
      val event = policy.event(row, entry, now, followedProgress = false)
      val values = values(row).apply { event?.let { put("ack_final", it.json().toString()) } }
      db.insertWithOnConflict("executions", null, values, SQLiteDatabase.CONFLICT_IGNORE)
    }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Executions
  // ---------------------------------------------------------------------------------------------------------------

  fun get(executionId: String): ExecutionRecord? =
    database().rawQuery("SELECT * FROM executions WHERE execution_id = ?", arrayOf(executionId)).use { if (it.moveToFirst()) record(it) else null }

  fun forMessage(messageId: String): List<ExecutionRecord> =
    database().rawQuery("SELECT * FROM executions WHERE message_id = ? ORDER BY idx", arrayOf(messageId.lowercase())).use(::records)

  fun byOccurrence(occurrence: String): List<ExecutionRecord> =
    database().rawQuery("SELECT * FROM executions WHERE occurrence = ? ORDER BY received_at", arrayOf(occurrence)).use(::records)

  /** The row whose short id is [shortId] («e» and 8 hex digits). */
  fun byShort(shortId: String): ExecutionRecord? {
    val prefix = ExecutionIds.parseShort(shortId) ?: return null
    return database().rawQuery("SELECT * FROM executions WHERE execution_id LIKE ? ORDER BY updated_at DESC LIMIT 1", arrayOf("$prefix%"))
      .use { if (it.moveToFirst()) record(it) else null }
  }

  /** The latest executions; the panel's own history ([ExecutionTransport.PANEL]) is not Instinct's and is left out. */
  fun recent(limit: Int = ExecutionJournalPolicy.LIST): List<ExecutionRecord> =
    // Neither the panel's history nor the person's reminders (1.38.0): Instinct does not see them.
    database().rawQuery("SELECT * FROM executions WHERE transport != ? AND NOT (transport = 'CONTEXT' AND occurrence LIKE '${ContextRule.USER_PREFIX}%') " +
      "ORDER BY updated_at DESC, received_at DESC LIMIT ?",
      arrayOf(ExecutionTransport.PANEL.name, limit.toString())).use(::records)

  /**
   * A local action that already ended, in one write: its row is terminal from the start, so a crash never leaves it
   * for the recovery. [command] is the structured command ([PhoneCommandCodec]); [line] its short summary. With
   * [messageId], the row's identity is the caller's (one execution, one row: a second write of it is ignored).
   */
  internal fun recordEnded(transport: ExecutionTransport, line: String, command: String, state: ExecutionState,
    result: String?, attribution: ExecutionAttribution? = null, messageId: String? = null, at: Long? = null,
    parent: String? = null): ExecutionRecord? = transaction { db ->
    // The panel's provisional row while its effect is checked ([PanelHistory.recordVerifying]) is the one exception.
    require(state.terminal || transport == ExecutionTransport.PANEL && state == ExecutionState.VERIFYING)
    val now = clock()
    val id = messageId ?: (transport.name.lowercase() + "-" + java.util.UUID.randomUUID())
    val record = ExecutionRecord(ExecutionIds.of(id, 0), id, 0, transport, line, at?.coerceAtMost(now) ?: now, now, state, command = command,
      result = result?.take(MAX_TEXT), owner = owner, attribution = attribution, parent = parent)
    if (db.insertWithOnConflict("executions", null, values(record), SQLiteDatabase.CONFLICT_IGNORE) == -1L) null else record
  }

  internal fun beginPanel(ticket: PanelHistory.Ticket, command: String): Boolean = transaction { db ->
    val now = clock()
    val record = ExecutionRecord(ticket.id, ticket.messageId, 0, ExecutionTransport.PANEL, PanelHistoryPolicy.name(ticket.command),
      ticket.at.coerceAtMost(now), now, ExecutionState.DISPATCHING, command = command, owner = owner, attempts = 1, firstDispatchAt = now,
      parent = ticket.parent)
    db.insertWithOnConflict("executions", null, values(record), SQLiteDatabase.CONFLICT_IGNORE) != -1L
  }

  /**
   * What a later check of the panel's execution [executionId] observed. Only updates its own row: a row deleted by
   * «Borrar historial» is never written again. Only the panel's rows ([ExecutionTransport.PANEL]).
   */
  internal fun settlePanel(executionId: String, state: ExecutionState, result: String?, attribution: ExecutionAttribution?): Boolean =
    transaction { db ->
      require(state.terminal)
      db.update("executions", ContentValues().apply {
        put("state", state.name); put("result", result?.take(MAX_TEXT)); put("attribution", attribution?.name); put("updated_at", clock())
      }, "execution_id = ? AND transport = ?", arrayOf(executionId, ExecutionTransport.PANEL.name)) == 1
    }

  /** The rows of one [transport], newest execution first (by when it ran, not when its check ended). */
  internal fun recentOf(transport: ExecutionTransport, limit: Int): List<ExecutionRecord> =
    database().rawQuery("SELECT * FROM executions WHERE transport = ? ORDER BY received_at DESC, updated_at DESC LIMIT ?",
      arrayOf(transport.name, limit.toString())).use(::records)

  /** Deletes every row of [transport] (only the panel's history uses it). Returns how many went. */
  internal fun deleteTransport(transport: ExecutionTransport): Int = transaction { db ->
    require(transport == ExecutionTransport.PANEL)
    db.delete("executions", "transport = ?", arrayOf(transport.name))
  }

  /** Deletes the panel's rows [ids] (one entry or a group of repeats); never another transport's. */
  internal fun deletePanel(ids: Collection<String>): Int = transaction { db ->
    ids.distinct().sumOf { db.delete("executions", "execution_id = ? AND transport = ?", arrayOf(it, ExecutionTransport.PANEL.name)) }
  }

  /** Rows not terminal: the recovery's input. */
  fun unfinished(states: Collection<ExecutionState> = ExecutionState.entries.filterNot { it.terminal }): List<ExecutionRecord> {
    val names = states.joinToString(",") { "'${it.name}'" }
    return database().rawQuery("SELECT * FROM executions WHERE state IN ($names) ORDER BY received_at", null).use(::records)
  }

  sealed interface QuestionAdmission {
    data object Accepted : QuestionAdmission
    data object Unavailable : QuestionAdmission
    data class Refused(val reason: String) : QuestionAdmission
  }

  /** Reserves one of the question slots in the same journal row, under the transition lock. */
  fun startQuestion(id: String, question: InstinctQuestion, needsPreview: Boolean): QuestionAdmission = transaction { db ->
    val current = getIn(db, id) ?: return@transaction QuestionAdmission.Unavailable
    val state = if (needsPreview) ExecutionState.QUESTION_CONFIRM else ExecutionState.ASKING
    if (current.state != ExecutionState.VALIDATED || !ExecutionTransitions.allowed(current.state, state))
      return@transaction QuestionAdmission.Unavailable
    val now = clock()
    questionLimit(db, now)?.let { return@transaction QuestionAdmission.Refused(it) }
    db.update("executions", ContentValues().apply {
      put("state", state.name); put("updated_at", now); put("owner", owner)
      put("question_at", now); put("deadline", question.expiresAt); put("command", question.encode())
    }, "execution_id = ?", arrayOf(id))
    QuestionAdmission.Accepted
  }

  fun questionLimit(): String? = questionLimit(database(), clock())

  private fun questionLimit(db: SQLiteDatabase, now: Long): String? {
    val states = InstinctQuestion.PENDING.joinToString(",") { "'${it.name}'" }
    return db.rawQuery(
      "SELECT COUNT(CASE WHEN state IN ($states) AND deadline > ? THEN 1 END), " +
        "COUNT(CASE WHEN question_at > ? THEN 1 END) FROM executions WHERE question_at IS NOT NULL",
      arrayOf(now.toString(), (now - InstinctQuestion.HOUR).toString())
    ).use { it.moveToFirst(); InstinctQuestion.limit(it.getInt(0), it.getInt(1)) }
  }

  /** Resolves against the current row and deadline, before any notification or network side effect. */
  internal fun finishQuestion(id: String, choice: Int?): QuestionOutcome? = transaction { db ->
    val current = getIn(db, id) ?: return@transaction null
    val question = InstinctQuestion.decode(current.command, current.deadline) ?: return@transaction null
    val now = clock()
    val outcome = question.outcome(current.state, now, choice) ?: return@transaction null
    if (!ExecutionTransitions.allowed(current.state, outcome.state)) return@transaction null
    db.update("executions", ContentValues().apply {
      put("state", outcome.state.name); put("updated_at", now); put("owner", owner); put("result", outcome.response)
    }, "execution_id = ?", arrayOf(id))
    val action = choice?.takeIf { outcome.state == ExecutionState.ANSWERED }?.let(question.actions::getOrNull)?.let { line ->
      val message = "decision:$id"
      ExecutionRecord(ExecutionIds.of(message, 0), message, 0, ExecutionTransport.DECISION, line, now, now,
        ExecutionState.RECEIVED, parent = id, deadline = question.expiresAt, owner = owner).also {
        db.insertOrThrow("executions", null, values(it))
      }
    }
    outcome.copy(action = action)
  }

  fun pendingQuestionReplies(limit: Int = 1): List<ExecutionRecord> = database().rawQuery(
    "SELECT * FROM executions WHERE reported IS NULL AND ((question_at IS NOT NULL AND state IN ('ANSWERED','EXPIRED','CANCELLED')) OR " +
      "(transport IN ('DECISION','CONTEXT') AND state IN ('VERIFIED','HANDED_OFF','FAILED','CANCELLED','UNCERTAIN','EXPIRED'))) ORDER BY updated_at, execution_id LIMIT ?", arrayOf(limit.toString())
  ).use(::records)

  fun markQuestionReplies(ids: Set<String>) = transaction { db ->
    for (id in ids) db.update("executions", ContentValues().apply { put("reported", InstinctLogEvents.RESPONSE_KIND) },
      "execution_id = ? AND (question_at IS NOT NULL OR transport IN ('DECISION','CONTEXT'))", arrayOf(id))
  }

  /** Preserve the order of the first results in one message, using the journal even when the ledger is gone. */
  fun pendingAcks(limit: Int = 1): List<InstinctLogEvent> = database().rawQuery(
    """SELECT ack_progress, ack_final, ack_confirmed FROM executions AS row WHERE ($PENDING_ACK)
      AND NOT EXISTS (
        SELECT 1 FROM executions AS earlier
        WHERE earlier.message_id = row.message_id AND earlier.idx < row.idx
          AND earlier.ack_progress IS NULL AND earlier.ack_final IS NULL
          AND earlier.state IN ('RECEIVED','VALIDATED','READY','DISPATCHING','VERIFYING')
      ) ORDER BY received_at, message_id, idx LIMIT ?""",
    arrayOf(limit.toString()),
  ).use { cursor ->
    buildList {
      while (cursor.moveToNext()) {
        val confirmed = cursor.getInt(2)
        if (confirmed and 1 == 0 && !cursor.isNull(0)) add(InstinctLogEvent.from(JSONObject(cursor.getString(0))))
        if (confirmed and 2 == 0 && !cursor.isNull(1)) add(InstinctLogEvent.from(JSONObject(cursor.getString(1))))
      }
    }
  }

  internal fun hasAckForMessage(messageId: String): Boolean = database().rawQuery(
    "SELECT 1 FROM executions WHERE message_id = ? AND ack_final IS NOT NULL LIMIT 1", arrayOf(messageId),
  ).use { it.moveToFirst() }

  /** Persist the remote confirmation before removing the event from the outbox. */
  fun confirmAcks(events: List<InstinctLogEvent>) = transaction { db ->
    for (event in events) {
      val progress = event.kind == AckKind.WAITING.code || event.kind == AckKind.SCHEDULED.code
      val column = if (progress) "ack_progress" else "ack_final"
      val bit = if (progress) 1 else 2
      db.execSQL("UPDATE executions SET ack_confirmed = ack_confirmed | $bit WHERE ($PENDING_ACK) AND $column = ?",
        arrayOf(event.json().toString()))
    }
  }

  /** Whether this execution already sent or queued a first update, even if the process no longer has its ledger. */
  private fun hasProgress(db: SQLiteDatabase, id: String): Boolean = db.rawQuery(
    "SELECT 1 FROM executions WHERE execution_id = ? AND ack_progress IS NOT NULL", arrayOf(id),
  ).use { it.moveToFirst() }

  internal fun backfillAcks(policy: ExecutionAckPolicy): Boolean = transaction { db ->
    // Pre-v7 builds could leave a dispatched, terminal row with no acknowledgement at all.
    // The old reported flag is ambiguous, so rows already marked by that build are left alone.
    val rows = db.rawQuery(
      "SELECT * FROM executions WHERE attempts > 0 AND reported IS NULL AND ack_final IS NULL " +
        "AND state IN ('VERIFIED','HANDED_OFF','FAILED','UNCERTAIN') AND transport IN ('PUSH','PUSH_REFERENCE','POLL','WHATSAPP','SLACK','SCHEDULE','TRIGGER','RECURRENCE')",
      null,
    ).use(::records)
    var changed = false
    for (row in rows) {
      val kind = ExecutionRecoveryPolicy.ack(row.state) ?: continue
      val detail = row.result ?: row.reason ?: continue
      val event = policy.event(row, AckEntry(kind, row.line, detail), row.updatedAt,
        followedProgress = hasProgress(db, row.executionId)) ?: continue
      changed = db.update("executions", ContentValues().apply { put("ack_final", event.json().toString()) },
        "execution_id = ?", arrayOf(row.executionId)) == 1 || changed
    }
    changed
  }

  internal fun contextRules(): List<ContextRule> = contextRules(database())

  private fun contextRules(db: SQLiteDatabase): List<ContextRule> =
    db.rawQuery("SELECT line, expires_at, enabled, matched, candidate_at, last_at, status, origin, once, completed FROM context_rules ORDER BY id", null).use { rows ->
      buildList {
        while (rows.moveToNext()) {
          val spec = ContextRuleSpec.parse(rows.getString(0), allowPlace = true) ?: continue
          add(ContextRule(spec, rows.getLong(1), rows.getInt(2) != 0, rows.getInt(3) != 0,
            if (rows.isNull(4)) null else rows.getLong(4), if (rows.isNull(5)) null else rows.getLong(5), rows.getString(6),
            origin = RuleOrigin.of(if (rows.isNull(7)) null else rows.getString(7)), once = rows.getInt(8) != 0,
            completed = rows.getInt(9) != 0))
        }
      }
    }

  /** Saves [rule] unless its origin's cap ([RuleOrigin.cap]) is reached. The same rule again is already saved. */
  internal fun saveContextRule(rule: ContextRule): Boolean = transaction { db ->
    val now = clock()
    db.delete("context_rules", "expires_at <= ?", arrayOf(now.toString()))
    if (rule.expiresAt <= now) return@transaction false
    val rules = contextRules(db)
    if (rules.any { it.id == rule.id && !it.completed }) return@transaction true
    if (!RuleOrigin.admits(rules.filterNot { it.id == rule.id }, rule)) return@transaction false
    writeContextRule(db, rule)
    true
  }

  /**
   * 1.98.0: the person's reminders that Android's backup brought to a new installation, all or none. False, and nothing
   * changes, when this journal already had one of the person's, even fulfilled.
   */
  internal fun restoreUserRules(rules: List<ContextRule>): Boolean = transaction { db ->
    if (contextRules(db).any { it.origin == RuleOrigin.USER }) return@transaction false
    rules.filter { it.origin == RuleOrigin.USER && it.expiresAt > clock() }.take(RuleOrigin.MAX_USER_RULES).forEach { writeContextRule(db, it) }
    true
  }

  /** [origin]: only a rule of that origin (Instinct never changes the person's reminders, nor the panel Instinct's). */
  internal fun changeContextRule(id: String, enabled: Boolean?, origin: RuleOrigin = RuleOrigin.INSTINCT): Boolean = transaction { db ->
    val rule = contextRules(db).filter { it.origin == origin }.singleOrNull { it.shortId == id || it.id == id } ?: return@transaction false
    if (enabled != true) cancelContextExecutions(db, rule.id)
    if (enabled == null) return@transaction db.delete("context_rules", "id = ?", arrayOf(rule.id)) == 1
    if (rule.expiresAt <= clock() || rule.completed) return@transaction false
    if (rule.enabled != enabled) writeContextRule(db, rule.copy(enabled = enabled, matched = false, candidateAt = null,
      status = if (enabled) "esperando condiciones" else "desactivada"))
    true
  }

  /** «Recibir órdenes» went off: Instinct's rules stop; the person's reminders go on. */
  internal fun pauseContextRules() = transaction { db ->
    val instinct = contextRules(db).filter { it.origin == RuleOrigin.INSTINCT }
    instinct.forEach { cancelContextExecutions(db, it.id) }
    instinct.filter { it.matched || it.candidateAt != null }.forEach {
      writeContextRule(db, it.copy(matched = false, candidateAt = null, status = "esperando condiciones"))
    }
  }

  private fun cancelContextExecutions(db: SQLiteDatabase, id: String?) {
    val selector = "transport = 'CONTEXT' AND state IN ('RECEIVED','READY','VALIDATED','WAITING')"
    db.update("executions", ContentValues().apply {
      put("state", ExecutionState.CANCELLED.name); put("updated_at", clock()); put("reason", "regla desactivada")
    }, if (id == null) selector else "$selector AND occurrence = ?", id?.let { arrayOf(it) })
  }

  private fun writeContextRule(db: SQLiteDatabase, rule: ContextRule) {
    db.insertWithOnConflict("context_rules", null, ContentValues().apply {
      put("id", rule.id); put("line", rule.spec.line); put("expires_at", rule.expiresAt)
      put("enabled", if (rule.enabled) 1 else 0); put("matched", if (rule.matched) 1 else 0)
      put("candidate_at", rule.candidateAt); put("last_at", rule.lastAt); put("status", rule.status)
      put("origin", rule.origin.name); put("once", if (rule.once) 1 else 0); put("completed", if (rule.completed) 1 else 0)
    }, SQLiteDatabase.CONFLICT_REPLACE).also { check(it != -1L) }
  }

  /** One transaction owns the edge, its persistent brake and the dispatch row. */
  /**
   * [instinct]: whether Instinct's rules are evaluated («Recibir órdenes» on). [person] (1.98.0): whether the person's
   * reminders are; without notifications they wait, instead of being spent on a notice nobody sees.
   */
  internal fun evaluateContextRules(snapshot: ContextSnapshot, now: Long, instinct: Boolean = true, person: Boolean = true): List<ExecutionRecord> = transaction { db ->
    var recent = db.rawQuery("SELECT COUNT(*) FROM executions WHERE transport = 'CONTEXT' AND received_at > ?",
      arrayOf((now - ContextRuleSpec.WINDOW).toString())).use { it.moveToFirst(); it.getInt(0) }
    buildList {
      for (rule in contextRules(db)) {
        if (!instinct && rule.origin == RuleOrigin.INSTINCT || !person && rule.origin == RuleOrigin.USER) continue
        val evaluation = rule.evaluate(snapshot, now, recent < ContextRuleSpec.MAX_FIRINGS)
        if (evaluation.rule != rule) writeContextRule(db, evaluation.rule)
        if (!evaluation.fire) continue
        val message = "context:${rule.id}:$now"
        val row = ExecutionRecord(ExecutionIds.of(message, 0), message, 0, ExecutionTransport.CONTEXT, rule.spec.action,
          now, now, ExecutionState.RECEIVED, owner = owner, occurrence = rule.id,
          deadline = minOf(rule.expiresAt, now + ExecutionJournalPolicy.WAITING_TTL_MILLIS))
        db.insertOrThrow("executions", null, values(row))
        add(row)
        recent++
      }
    }
  }

  internal fun contextEnabled(row: ExecutionRecord): Boolean = contextEnabled(database(), row, clock())

  private fun contextEnabled(db: SQLiteDatabase, row: ExecutionRecord, now: Long): Boolean {
    if (now >= (row.deadline ?: 0)) return false
    return db.rawQuery("SELECT 1 FROM context_rules WHERE id = ? AND enabled = 1 AND expires_at > ?",
      arrayOf(row.occurrence.orEmpty(), now.toString())).use { it.moveToFirst() }
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Plans (1.23.0)
  // ---------------------------------------------------------------------------------------------------------------

  /** Inserts [plan] unless it exists (the same order twice) or [InstinctPlanSpec.MAX_ACTIVE] plans are active. */
  internal fun insertPlan(plan: PlanRecord, acceptance: String? = null): PlanInsert = transaction { db ->
    if (planIn(db, plan.id) != null) return@transaction PlanInsert.EXISTS
    val active = db.rawQuery("SELECT COUNT(*) FROM plans WHERE state IN (${PlanState.ACTIVE.joinToString(",") { "'${it.name}'" }})", null)
      .use { it.moveToFirst(); it.getInt(0) }
    if (active >= InstinctPlanSpec.MAX_ACTIVE) return@transaction PlanInsert.FULL
    if (acceptance != null) {
      val root = plan.root?.let { getIn(db, it) } ?: return@transaction PlanInsert.UNAVAILABLE
      if (!ExecutionTransitions.allowed(root.state, ExecutionState.DISPATCHING)) return@transaction PlanInsert.UNAVAILABLE
      val now = clock()
      check(db.update("executions", ContentValues().apply {
        put("state", ExecutionState.VERIFIED.name)
        put("owner", owner)
        put("updated_at", now)
        put("first_dispatch_at", root.firstDispatchAt ?: now)
        put("attempts", root.attempts + 1)
        put("result", acceptance.take(MAX_TEXT))
        put("reported", AckKind.OK.name)
      }, "execution_id = ?", arrayOf(root.executionId)) == 1)
    }
    db.insertOrThrow("plans", null, planValues(plan))
    PlanInsert.ADDED
  }

  internal enum class PlanInsert { ADDED, EXISTS, FULL, UNAVAILABLE }

  internal fun plan(id: String): PlanRecord? = planIn(database(), id)

  internal fun planByShort(short: String): PlanRecord? {
    val id = PlanIds.parseShort(short) ?: return null
    return database().rawQuery("SELECT * FROM plans WHERE id LIKE ? ORDER BY created_at DESC LIMIT 1", arrayOf("$id%"))
      .use { if (it.moveToFirst()) plan(it) else null }
  }

  internal fun plans(active: Boolean? = null, limit: Int = 50): List<PlanRecord> {
    val names = PlanState.ACTIVE.joinToString(",") { "'${it.name}'" }
    val where = when (active) { true -> "WHERE state IN ($names)"; false -> "WHERE state NOT IN ($names)"; null -> "" }
    return database().rawQuery("SELECT * FROM plans $where ORDER BY updated_at DESC LIMIT ?", arrayOf(limit.toString())).use { c ->
      buildList { while (c.moveToNext()) plan(c)?.let(::add) }
    }
  }

  /** Terminal plans whose final work (restoration, log, notification) a process death interrupted. */
  internal fun unclosedPlans(): List<PlanRecord> = database().rawQuery("SELECT * FROM plans WHERE closed = 0", null).use { c ->
    buildList { while (c.moveToNext()) plan(c)?.takeIf { it.state.terminal }?.let(::add) }
  }

  /**
   * Compare-and-set on the plan: [change] applies only while its state is one of [from] (any non-terminal one when
   * null). A terminal state is never left. Null when it did not apply.
   */
  internal fun updatePlan(id: String, from: Set<PlanState>? = null, change: (PlanRecord) -> PlanRecord): PlanRecord? = transaction { db ->
    val current = planIn(db, id) ?: return@transaction null
    if (current.state !in (from ?: PlanState.ACTIVE)) return@transaction null
    val next = change(current).copy(id = current.id, updatedAt = clock(), owner = owner)
    if (current.state.terminal && next.state != current.state) return@transaction null
    check(db.update("plans", planValues(next), "id = ?", arrayOf(id)) == 1)
    next
  }

  /** Marks a terminal plan's final work done. */
  /** 1.67.0, «Mudar Insto»: plans signed with [old] get [new], in one transaction. Others are not touched. */
  internal fun resignPlans(old: String, new: String): Int = transaction { db ->
    if (old == new || old.isEmpty()) 0
    else db.update("plans", ContentValues().apply { put("fingerprint", new) }, "fingerprint = ?", arrayOf(old))
  }

  internal fun closePlan(id: String) = transaction { db ->
    db.update("plans", ContentValues().apply { put("closed", 1) }, "id = ? AND state IN (${PlanState.entries.filter { it.terminal }
      .joinToString(",") { "'${it.name}'" }})", arrayOf(id))
  }

  /** Takes over a plan another process left: true for the one that wins. */
  internal fun adoptPlan(plan: PlanRecord): Boolean = runCatching {
    database().update("plans", ContentValues().apply { put("owner", owner) }, "id = ? AND owner = ?", arrayOf(plan.id, plan.owner)) == 1
  }.getOrDefault(false)

  internal fun putPlanStep(step: PlanStepRecord) = transaction { db ->
    db.insertWithOnConflict("plan_steps", null, ContentValues().apply {
      put("plan_id", step.plan); put("pos", step.position); put("text", step.text.take(MAX_TEXT)); put("status", step.status)
      put("detail", step.detail.take(MAX_TEXT)); put("execution_id", step.executionId); put("updated_at", clock())
      put("reported", if (step.reported) 1 else 0)
    }, SQLiteDatabase.CONFLICT_REPLACE)
  }

  internal fun planSteps(plan: String): List<PlanStepRecord> =
    database().rawQuery("SELECT * FROM plan_steps WHERE plan_id = ? ORDER BY updated_at, pos", arrayOf(plan)).use { c ->
      buildList {
        while (c.moveToNext()) add(PlanStepRecord(c.getString(c.getColumnIndexOrThrow("plan_id")), c.getString(c.getColumnIndexOrThrow("pos")),
          c.getString(c.getColumnIndexOrThrow("text")), c.getString(c.getColumnIndexOrThrow("status")),
          c.getString(c.getColumnIndexOrThrow("detail")), c.getColumnIndexOrThrow("execution_id").let { if (c.isNull(it)) null else c.getString(it) },
          c.getLong(c.getColumnIndexOrThrow("updated_at")), c.getInt(c.getColumnIndexOrThrow("reported")) != 0))
      }
    }

  internal fun markPlanStepsReported(plan: String, positions: Collection<String>) = transaction { db ->
    positions.forEach { db.update("plan_steps", ContentValues().apply { put("reported", 1) }, "plan_id = ? AND pos = ?", arrayOf(plan, it)) }
  }

  private fun planIn(db: SQLiteDatabase, id: String): PlanRecord? =
    db.rawQuery("SELECT * FROM plans WHERE id = ?", arrayOf(id)).use { if (it.moveToFirst()) plan(it) else null }

  private fun planValues(p: PlanRecord) = ContentValues().apply {
    put("id", p.id); put("root", p.root); put("line", p.line); put("source", p.source.name); put("message", p.message)
    put("fingerprint", p.fingerprint); put("state", p.state.name); put("block", p.block); put("sub", p.sub); put("branch", p.branch)
    put("fallback", if (p.fallback) 1 else 0); put("approval", p.approval.name); put("created_at", p.createdAt)
    put("updated_at", p.updatedAt); put("deadline", p.deadline); put("wake_at", p.wakeAt); put("trigger", p.trigger?.name)
    put("event", PlanCodec.event(p.event)); put("question", p.question); put("stash", PlanCodec.stash(p.stash))
    put("result", p.result?.take(MAX_TEXT)); put("reason", p.reason?.take(MAX_TEXT)); put("owner", p.owner)
    put("closed", if (p.closed) 1 else 0); put("restore_on_close", if (p.restoreOnClose) 1 else 0)
  }

  private fun plan(c: Cursor): PlanRecord? {
    fun s(name: String) = c.getColumnIndex(name).let { if (it < 0 || c.isNull(it)) null else c.getString(it) }
    fun l(name: String) = c.getColumnIndex(name).let { if (it < 0 || c.isNull(it)) null else c.getLong(it) }
    return PlanRecord(s("id") ?: return null, s("root"), s("line").orEmpty(),
      ProposalSource.of(s("source"), ProposalSource.BUZON), s("message").orEmpty(),
      s("fingerprint").orEmpty(), PlanState.of(s("state")) ?: return null, (l("block") ?: 0).toInt(), (l("sub") ?: 0).toInt(),
      l("branch")?.toInt(), l("fallback") == 1L, PlanApproval.of(s("approval")), l("created_at") ?: 0, l("updated_at") ?: 0,
      l("deadline") ?: 0, l("wake_at"), PlanTrigger.of(s("trigger")), PlanCodec.event(s("event")), s("question"),
      PlanCodec.stash(s("stash")), s("result"), s("reason"), s("owner").orEmpty(), l("closed") == 1L, l("restore_on_close") != 0L)
  }

  /**
   * Moves [executionId] to [to] if [ExecutionTransitions] allows it (and, with [from], only from those states). False
   * when not allowed or not found; throws when it cannot write.
   */
  fun transition(executionId: String, to: ExecutionState, result: String? = null, reason: String? = null,
    command: String? = null, from: Set<ExecutionState>? = null, attribution: ExecutionAttribution? = null,
    proposalId: Long? = null, occurrence: String? = null, reported: AckKind? = null, executionData: String? = null,
    ack: AckEntry? = null, ackPolicy: ExecutionAckPolicy? = null): Boolean = transaction { db ->
    val current = getIn(db, executionId) ?: return@transaction false
    if (from != null && current.state !in from) return@transaction false
    if (!ExecutionTransitions.allowed(current.state, to)) return@transaction false
    if (to == ExecutionState.DISPATCHING && current.transport == ExecutionTransport.DECISION &&
      clock() >= (current.deadline ?: 0)) return@transaction false
    if (to == ExecutionState.DISPATCHING && current.transport == ExecutionTransport.PLAN && !runningPlan(db, current))
      return@transaction false
    if (to == ExecutionState.DISPATCHING && current.transport == ExecutionTransport.CONTEXT &&
      !contextEnabled(db, current, clock())) return@transaction false
    val now = clock()
    val progress = ack != null && hasProgress(db, executionId)
    val event = ack?.takeUnless { !it.kind.final && progress }?.let {
      ackPolicy?.event(current, it, now, followedProgress = progress || current.transport in DEFERRED)
    }
    db.update("executions", ContentValues().apply {
      put("state", to.name); put("updated_at", now); put("owner", owner)
      if (event != null) put(if (ack?.kind?.final == true) "ack_final" else "ack_progress", event.json().toString())
      result?.let { put("result", it.take(MAX_TEXT)) }
      executionData?.let { put("execution_data", it) }
      reason?.let { put("reason", it.take(MAX_TEXT)) }
      command?.let { put("command", it) }
      attribution?.let { put("attribution", it.name) }
      proposalId?.let { put("proposal_id", it) }
      occurrence?.let { put("occurrence", it) }
      if (current.transport !in LOCAL) reported?.let { put("reported", it.name) }
      if (to == ExecutionState.DISPATCHING) {
        put("attempts", current.attempts + 1)
        put("first_dispatch_at", current.firstDispatchAt ?: clock())
      }
    }, "execution_id = ?", arrayOf(executionId)) == 1
  }

  /**
   * Written before touching the phone. False when the row cannot be moved to [ExecutionState.DISPATCHING] (already
   * dispatched, terminal, unknown) or the write fails: then the action must not run.
   */
  fun beginDispatch(executionId: String, command: String?): Boolean =
    runCatching { transition(executionId, ExecutionState.DISPATCHING, command = command) }.getOrDefault(false)

  /** Atomic write-ahead claim of an original dispatch or the single permitted retry of this plan step. */
  internal fun beginPlanDispatch(row: ExecutionRecord, command: String, baseline: String?, retry: Boolean): Boolean = transaction { db ->
    val current = getIn(db, row.executionId) ?: return@transaction false
    if (!runningPlan(db, current) || current.attempts != row.attempts) return@transaction false
    if (retry) {
      if (current.state != ExecutionState.UNCERTAIN || current.attempts != 1 ||
        baseline == null || current.dispatchBaseline != baseline || current.command != command) return@transaction false
    } else if (!ExecutionTransitions.allowed(current.state, ExecutionState.DISPATCHING)) return@transaction false
    db.update("executions", ContentValues().apply {
      val now = clock()
      put("state", ExecutionState.DISPATCHING.name)
      put("owner", owner)
      put("updated_at", now)
      put("attempts", current.attempts + 1)
      put("first_dispatch_at", current.firstDispatchAt ?: now)
      put("command", command)
      put("dispatch_baseline", baseline)
    }, "execution_id = ?", arrayOf(row.executionId)) == 1
  }

  /** Observation may settle an uncertain plan step without reopening any other kind of terminal execution. */
  internal fun verifyPlanDispatch(row: ExecutionRecord, result: String, data: String?): Boolean = transaction { db ->
    val current = getIn(db, row.executionId) ?: return@transaction false
    if (!runningPlan(db, current) || current.state != row.state || current.attempts != row.attempts ||
      current.state !in setOf(ExecutionState.DISPATCHING, ExecutionState.VERIFYING, ExecutionState.UNCERTAIN)) return@transaction false
    db.update("executions", ContentValues().apply {
      put("state", ExecutionState.VERIFIED.name)
      put("owner", owner)
      put("updated_at", clock())
      put("result", result.take(MAX_TEXT))
      putNull("reason")
      put("attribution", ExecutionAttribution.SATISFIED.name)
      data?.let { put("execution_data", it) }
    }, "execution_id = ?", arrayOf(row.executionId)) == 1
  }

  private fun runningPlan(db: SQLiteDatabase, row: ExecutionRecord): Boolean {
    if (row.transport != ExecutionTransport.PLAN) return false
    val plan = row.occurrence?.let { planIn(db, it) } ?: return false
    return plan.state == PlanState.RUNNING && plan.owner == owner && clock() < plan.deadline &&
      row.messageId == PlanIds.step(plan.id, plan.block, plan.sub, plan.fallback)
  }

  /** Takes over a row another process left, so two recoveries never act on it. True for the one that wins. */
  fun adopt(record: ExecutionRecord): Boolean = runCatching {
    database().update("executions", ContentValues().apply { put("owner", owner); put("updated_at", clock()) },
      "execution_id = ? AND owner = ? AND state = ?", arrayOf(record.executionId, record.owner, record.state.name)) == 1
  }.getOrDefault(false)

  /** Terminal rows older than the retention, claims older than theirs and anything beyond [ExecutionJournalPolicy.MAX_ROWS]. */
  fun prune() {
    runCatching {
      transaction { db ->
        val terminal = ExecutionState.TERMINAL.joinToString(",") { "'${it.name}'" }
        val contextWindow = clock() - ContextRuleSpec.WINDOW
        val prunable = "NOT ($PENDING_ACK) AND state IN ($terminal) AND (transport != 'CONTEXT' OR received_at <= $contextWindow) AND ((question_at IS NULL AND transport != 'DECISION') OR (reported IS NOT NULL AND (question_at IS NULL OR question_at <= ${clock() - InstinctQuestion.HOUR})))"
        db.delete("executions", "$prunable AND updated_at < ? AND (transport != 'PANEL' OR updated_at < ?)",
          arrayOf((clock() - ExecutionJournalPolicy.RETENTION_MILLIS).toString(), (clock() - ExecutionJournalPolicy.PANEL_RETENTION_MILLIS).toString()))
        db.delete("instinct_clock", "state NOT IN (?, ?) AND updated_at < ?",
          (InstinctClockState.ACTIVE.map { it.name } + (clock() - ExecutionJournalPolicy.RETENTION_MILLIS).toString()).toTypedArray())
        db.delete("claims", "at < ?", arrayOf((clock() - ExecutionJournalPolicy.CLAIM_RETENTION_MILLIS).toString()))
        val old = (clock() - ExecutionJournalPolicy.RETENTION_MILLIS).toString()
        db.delete("plan_steps", "plan_id IN (SELECT id FROM plans WHERE closed = 1 AND updated_at < ?)", arrayOf(old))
        db.delete("plans", "closed = 1 AND updated_at < ?", arrayOf(old))
        db.execSQL("DELETE FROM executions WHERE $prunable AND execution_id NOT IN " +
          "(SELECT execution_id FROM executions ORDER BY updated_at DESC LIMIT ${ExecutionJournalPolicy.MAX_ROWS})")
      }
    }
  }

  private fun getIn(db: SQLiteDatabase, executionId: String): ExecutionRecord? =
    db.rawQuery("SELECT * FROM executions WHERE execution_id = ?", arrayOf(executionId)).use { if (it.moveToFirst()) record(it) else null }

  private fun <T> transaction(block: (SQLiteDatabase) -> T): T {
    val db = database()
    synchronized(lock) {
      db.beginTransaction()
      val value = try {
        block(db).also { db.setTransactionSuccessful() }
      } finally { db.endTransaction() }
      changes.update { it + 1 }
      return value
    }
  }

  private fun values(r: ExecutionRecord) = ContentValues().apply {
    put("execution_id", r.executionId); put("message_id", r.messageId); put("idx", r.index); put("transport", r.transport.name)
    put("line", if (InstinctStructuredPlan.isWireLine(r.line) || InstinctStructuredPlan.isOrder(r.line)) r.line else r.line.take(MAX_TEXT)); put("received_at", r.receivedAt); put("updated_at", r.updatedAt); put("state", r.state.name)
    put("command", r.command); put("result", r.result); put("reason", r.reason); put("occurrence", r.occurrence); put("parent", r.parent)
    put("attempts", r.attempts); put("log_message", r.logMessage); put("owner", r.owner); r.deadline?.let { put("deadline", it) }
    put("reported", r.reported); put("attribution", r.attribution?.name); r.proposalId?.let { put("proposal_id", it) }
  }

  private fun records(cursor: Cursor): List<ExecutionRecord> = buildList { while (cursor.moveToNext()) record(cursor)?.let(::add) }

  private fun record(c: Cursor): ExecutionRecord? {
    fun s(name: String) = c.getColumnIndex(name).let { if (it < 0 || c.isNull(it)) null else c.getString(it) }
    fun l(name: String) = c.getColumnIndex(name).let { if (it < 0 || c.isNull(it)) null else c.getLong(it) }
    val state = ExecutionState.of(s("state")) ?: return null
    val transport = ExecutionTransport.of(s("transport")) ?: return null
    return ExecutionRecord(s("execution_id") ?: return null, s("message_id").orEmpty(), (l("idx") ?: 0).toInt(), transport,
      s("line").orEmpty(), l("received_at") ?: 0, l("updated_at") ?: 0, state, s("command"), s("result"), s("reason"),
      s("occurrence"), s("parent"), (l("attempts") ?: 0).toInt(), s("log_message").orEmpty(), s("owner").orEmpty(), l("deadline"),
      s("reported"), ExecutionAttribution.of(s("attribution")), l("proposal_id"), s("execution_data"), s("dispatch_baseline"), l("first_dispatch_at"))
  }

  /** The executor returned NEEDS_INPUT before side effects. A killed process cannot take this path. */
  internal fun pausePlanExecution(id: String): Boolean = transaction { db ->
    db.update("executions", ContentValues().apply {
      put("state", ExecutionState.WAITING.name)
      put("updated_at", clock())
    }, "execution_id = ? AND transport = ? AND state = ? AND owner = ?",
      arrayOf(id, ExecutionTransport.PLAN.name, ExecutionState.DISPATCHING.name, owner)) == 1
  }

  internal fun takeCalendarUndo(id: String, expected: String): Boolean = transaction { db ->
    db.update("executions", ContentValues().apply { putNull("execution_data") },
      "execution_id = ? AND state = ? AND execution_data = ?", arrayOf(id, ExecutionState.VERIFIED.name, expected)) == 1
  }

  internal fun insertClock(entry: InstinctClockEntry): Boolean = transaction { db ->
    val active = InstinctClockState.ACTIVE
    val count = db.rawQuery("SELECT COUNT(*) FROM instinct_clock WHERE state IN (?, ?)", active.map { it.name }.toTypedArray())
      .use { it.moveToFirst(); it.getInt(0) }
    if (count >= 12) return@transaction false
    db.insertWithOnConflict("instinct_clock", null, ContentValues().apply {
      put("id", entry.id)
      put("at", entry.at)
      put("elapsed_at", entry.elapsedAt)
      put("boot", entry.boot)
      put("label", entry.label)
      put("state", entry.state.name)
      put("updated_at", clock())
    }, SQLiteDatabase.CONFLICT_IGNORE) != -1L
  }

  internal fun clockEntries(id: String? = null, includeFiring: Boolean = false): List<InstinctClockEntry> {
    val states = (InstinctClockState.ACTIVE + listOfNotNull(InstinctClockState.FIRING.takeIf { includeFiring }))
      .map { it.name }.toTypedArray()
    val where = if (id == null) "state IN (${states.joinToString { "?" }})" else "id = ?"
    return database().rawQuery("SELECT id, at, elapsed_at, boot, label, state FROM instinct_clock WHERE $where",
      if (id == null) states else arrayOf(id)).use { cursor ->
      buildList {
        while (cursor.moveToNext()) add(InstinctClockEntry(cursor.getString(0), cursor.getLong(1),
          if (cursor.isNull(2)) null else cursor.getLong(2), cursor.getInt(3), cursor.getString(4),
          InstinctClockState.valueOf(cursor.getString(5))))
      }
    }
  }

  internal fun moveClock(id: String, from: InstinctClockState, to: InstinctClockState): Boolean = transaction { db ->
    db.update("instinct_clock", ContentValues().apply {
      put("state", to.name)
      put("updated_at", clock())
    }, "id = ? AND state = ?", arrayOf(id, from.name)) == 1
  }

  /** Tests only: closes the database so a new one can be opened on another file. */
  internal fun close() = synchronized(lock) { runCatching { db?.close() }; db = null }

  companion object {
    const val FILE = "instinct-executions.db"
    private val changes = MutableStateFlow(0L)
    internal val updates = changes.asStateFlow()
    private val LOCAL = setOf(ExecutionTransport.DECISION, ExecutionTransport.CONTEXT, ExecutionTransport.UNDO, ExecutionTransport.PANEL)
    private const val VERSION = 9
    private const val PENDING_ACK =
      "(ack_progress IS NOT NULL AND (ack_confirmed & 1) = 0) OR (ack_final IS NOT NULL AND (ack_confirmed & 2) = 0)"
    private val DEFERRED = setOf(ExecutionTransport.SCHEDULE, ExecutionTransport.TRIGGER, ExecutionTransport.RECURRENCE)
    private const val MAX_TEXT = 600
    private const val META_SEEN = "legacy_seen_imported"
    private const val META_LEGACY_CORRUPT = "legacy_seen_unreadable"

    /** This process. A non-terminal row owned by another was left by a process that died. Tests change it. */
    @Volatile internal var owner: String = UUID.randomUUID().toString()
    /** Wall-clock millis; the same clock as the mailbox's window. */
    internal var clock: () -> Long = { InstinctMailbox.clock() }

    private val instances = HashMap<String, InstinctExecutionJournal>()

    fun of(context: Context): InstinctExecutionJournal {
      val dir = context.applicationContext.noBackupFilesDir
      val file = File(dir, FILE)
      return synchronized(instances) {
        instances.getOrPut(file.absolutePath) { InstinctExecutionJournal(file, File(dir, InstinctMailboxSeen.FILE)) }
      }
    }

    /** Tests only. */
    internal fun resetAll() = synchronized(instances) { instances.values.forEach { it.close() }; instances.clear() }
  }
}

/** The journal as the one claim registry every transport shares. */
class JournalClaims(private val journal: InstinctExecutionJournal, private val receivedAt: Long? = null,
  /** 1.76.0: the agent's identity for operation ids ([RemoteOperation.identity]). */
  private val identity: String = RemoteOperation.identity(null),
  /** 1.76.0: an order refused for its operation id: the log hears why (never its orders). */
  private val refused: (String, String) -> Unit = { _, _ -> },
) : InstinctOrderClaims {
  override fun contains(id: String): Boolean = journal.containsClaim(id)
  override fun claimAll(ids: Collection<String>): Set<String> = journal.claimIds(ids, ExecutionTransport.POLL)

  /** Claims each order and records its lines in the same transaction, one order per transaction. */
  override fun claimOrders(orders: List<MailboxOrder>, transport: ExecutionTransport): Set<String> = orders.mapNotNullTo(LinkedHashSet()) { order ->
    val lines = InstinctProposalProtocol.orders(order.lines.joinToString("\n"))
    // 1.76.0: a malformed `#insto-op` line refuses the order: claimed, so it never comes back, and nothing runs.
    if (RemoteOperation.malformed(order.lines)) {
      if (journal.claimIds(listOf(order.id), transport).isNotEmpty()) refused(order.id, RemoteOperation.MALFORMED_DETAIL)
      return@mapNotNullTo null
    }
    val operation = RemoteOperation.id(order.lines)?.let { RemoteOperation.key(it, lines, identity) }
    when (val admission = journal.admit(order.id, transport, lines, order.id.lowercase(),
      deadline = InstinctMailboxSignature.instant(order.at)?.plus(InstinctMailboxSignature.MAX_AGE_MILLIS), receivedAt = receivedAt,
      operation = operation)) {
      is InstinctExecutionJournal.Admission.Admitted -> order.id.lowercase()
      InstinctExecutionJournal.Admission.Repeated -> null
      is InstinctExecutionJournal.Admission.Conflict -> { refused(order.id, RemoteOperation.conflictDetail(admission.operation)); null }
    }
  }
}
