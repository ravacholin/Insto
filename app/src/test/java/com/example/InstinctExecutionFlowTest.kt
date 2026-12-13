package com.example

import android.Manifest
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import com.example.data.AssistantPreferencesRepository
import com.example.phone.*
import com.example.testsupport.awaitCachedPreferences
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/**
 * The execution journal (1.20.0) on the real paths: push, poll, WhatsApp, deferred orders, the claim and the rows in
 * one transaction, the migration of 1.19.0's record and the interruptions recovery must survive.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InstinctExecutionFlowTest {
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private var wall = 1_790_000_000_000L
  private val url = "https://script.google.com/macros/s/AKfycbx-ejemplo_123456/exec"
  private val token = "token-largo-de-prueba"
  private val key = "clave-del-buzon-de-prueba-0123456789-abcdef"
  private val sheet = mutableListOf<MailboxOrder>()
  private val taken = mutableListOf<String>()
  private val audio get() = app.getSystemService(AudioManager::class.java)
  private val box get() = InstinctMailboxSettings(app)
  private val journal get() = InstinctExecutions.journal(app)
  private val live = InstinctExecutionJournal.owner

  /** Restored in @After: a background hook left behind made other test classes pass or fail by run order. */
  private val savedPublisherBackground = InstinctStatePublisher.background

  @Before fun setUp() {
    InstinctExecutionJournal.resetAll()
    InstinctExecutions.reset()
    InstinctExecutionJournal.owner = live
    InstinctProposalCenter.clock = { 1_000_000L }
    InstinctScheduler.wallClock = { wall }
    InstinctScheduler.alarms = { _, _, _ -> }
    InstinctProposalCenter.budget.reset()
    InstinctProposalCenter.acks.clear()
    InstinctProposalCenter.accessibilityConnected = { false }
    InstinctProposalCenter.keyguardLocked = { false }
    InstinctProposalCenter.replySender = { _, _, _, _ -> true }
    InstinctProposalIntake.log = {}
    InstinctLog.schedule = {}
    InstinctStatePublisher.background = { it.run() }
    InstinctStatePublisher.heartbeat = { _, _ -> }
    InstinctMailbox.schedule = { _, _ -> }
    InstinctMailbox.background = { it.run() }
    InstinctMailbox.lastPollAt = 0L
    InstinctMailbox.gate.reset()
    InstinctPushIntake.execute = { it.run() }
    InstinctPushDispatcher.execute = { it.run() }
    InstinctPushDispatcher.reset()
    InstinctDoorbell.schedule = { _, _, _ -> }
    InstinctDoorbell.cancel = { _, _ -> }
    val fake = FakeHttp { ex ->
      if (ex.request.method == "GET") FakeHttp.Reply(200, JSONObject().put("ok", true).put("ordenes", JSONArray(sheet.filter { it.id !in taken }.map {
        JSONObject().put("orden_id", it.id).put("at", it.at).put("lineas", JSONArray(it.lines)).put("firma", it.sig)
      })).toString())
      else {
        val ids = JSONObject(ex.bodyText()).optJSONArray("ids") ?: JSONArray()
        (0 until ids.length()).forEach { taken += ids.getString(it) }
        FakeHttp.Reply(200, """{"ok":true}""")
      }
    }
    InstinctMailbox.client = { InstinctMailboxClient(InstinctLogClient(OkHttpClient.Builder().addInterceptor(fake).build())) }
    InstinctLog.outbox(app).remove(InstinctLog.outbox(app).batch(500).map { it.id }.toSet())
    File(app.noBackupFilesDir, InstinctMailboxSeen.FILE).delete()
    File(app.noBackupFilesDir, InstinctExecutionJournal.FILE).delete()
    File(app.noBackupFilesDir, InstinctPushInbox.FILE).delete()
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(true)
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+54 9 11 2233-4455") }
    awaitCachedPreferences(app) { it.pinnedContact?.displayName == "Instinct" }
    InstinctProposalSettings(app).setEnabled(true)
    InstinctProposalSettings(app).setReplyMode(InstinctReplyMode.ALWAYS)
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.BITACORA)
    assertTrue(InstinctLogSettings(app).save(url, token))
    assertTrue(box.saveKey(key))
    box.setEnabled(true)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
  }

  @After fun tearDown() {
    // A reservation held by a failed run (a temporary volume mode, say) would answer «busy» to other classes.
    ActionResources.forgetForTest()
    InstinctStatePublisher.background = savedPublisherBackground
    InstinctExecutionJournal.owner = live
    box.setEnabled(false)
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.SLACK)
    InstinctProposalSettings(app).setReplyMode(InstinctReplyMode.NEVER)
    InstinctProposalSettings(app).setEnabled(false)
    InstinctLogSettings(app).clear()
    InstinctProposalCenter.book.discardAll()
    InstinctProposalCenter.replySender = InstinctProposalCenter.outboxReplySender
    InstinctProposalCenter.accessibilityConnected = { com.example.assist.PingAutoSendAccessibilityService.isConnected() }
    InstinctProposalCenter.clock = android.os.SystemClock::elapsedRealtime
    InstinctScheduler.wallClock = System::currentTimeMillis
    InstinctMailbox.clock = { InstinctScheduler.wallClock() }
    InstinctProposalCenter.outcomeVerifier = { AndroidActionOutcomeVerifier(it) }
    InstinctExecutionJournal.resetAll()
  }

  private fun order(vararg lines: String, id: String = UUID.randomUUID().toString(), at: Long = wall): MailboxOrder {
    val iso = InstinctLogEvents.iso(at)
    return MailboxOrder(id, iso, lines.toList(), InstinctMailboxSignature.sign(key, InstinctMailboxSignature.canonical(id, iso, lines.toList())))
  }

  private fun volume() = audio.getStreamVolume(AudioManager.STREAM_MUSIC)
  private fun max() = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
  private fun events() = InstinctLog.outbox(app).batch(500).filter { it.kind != "estado" }
  private fun push(order: MailboxOrder) {
    InstinctPushDispatcher.inbox(app).add(PushEntry.Kind.ORDER, order, encrypted = true)
    InstinctPushDispatcher.drain(app)
  }

  /** Rows of [order] made by a process that died: as if it was claimed there and nothing else happened. */
  private fun claimedByDeadProcess(order: MailboxOrder, transport: ExecutionTransport = ExecutionTransport.PUSH) {
    InstinctExecutionJournal.owner = "proceso-muerto"
    assertEquals(setOf(order.id.lowercase()), InstinctMailbox.seen(app).claimOrders(listOf(order), transport))
    InstinctExecutionJournal.owner = live
  }

  @Test fun `a decision runs the selected action once while locked and asks no second confirmation`() {
    InstinctProposalCenter.keyguardLocked = { true }
    InstinctAutonomySettings(app).set(InstinctCategory.VOLUMEN, InstinctAutonomy.CONFIRMAR)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 8, 0)
    val incoming = order("#insto decidir ¿Qué volumen? | Más => subir el volumen | Menos => bajar el volumen")
    push(incoming)
    val parent = journal.forMessage(incoming.id).single()
    assertEquals(ExecutionState.ASKING, parent.state)
    val manager = app.getSystemService(android.app.NotificationManager::class.java)
    val question = manager.activeNotifications.single { it.tag == parent.executionId }.notification
    assertEquals(android.app.Notification.VISIBILITY_SECRET, question.visibility)
    assertNotNull(question.publicVersion)
    assertFalse(question.publicVersion.extras.getCharSequence(android.app.Notification.EXTRA_TEXT).toString().contains("volumen"))
    assertTrue(question.publicVersion.actions.isNullOrEmpty())

    val button = shadowOf(question.actions[1].actionIntent).savedIntent
    InstinctQuestionNotifications.handle(app, button)
    InstinctQuestionNotifications.handle(app, button)
    assertEquals(7, volume())
    assertEquals(ExecutionState.ANSWERED, journal.get(parent.executionId)?.state)
    val child = journal.forMessage("decision:${parent.executionId}").single()
    assertEquals(1, child.attempts)
    assertTrue(child.state.terminal)
    assertNotEquals(ExecutionState.FAILED, child.state)
    assertEquals(setOf(parent.executionId, child.executionId), journal.pendingQuestionReplies(10).map { it.executionId }.toSet())
  }

  @Test fun `decision recovery resumes a recorded choice and respects a revoked category`() {
    val incoming = order("#insto decidir ¿Qué volumen? | Más => subir el volumen | Menos => bajar el volumen")
    push(incoming)
    val parent = journal.forMessage(incoming.id).single()
    InstinctExecutionJournal.owner = "proceso anterior"
    val choice = requireNotNull(journal.finishQuestion(parent.executionId, 0)?.action)
    InstinctExecutionJournal.owner = live
    assertNotNull(journal.get(choice.executionId))
    InstinctAutonomySettings(app).set(InstinctCategory.VOLUMEN, InstinctAutonomy.NUNCA)
    assertEquals(0, volume())
    assertTrue(InstinctExecutionRecoveryManager.recover(app) >= 1)
    assertEquals(ExecutionState.FAILED, journal.get(choice.executionId)?.state)
    assertEquals(0, journal.get(choice.executionId)?.attempts)
    assertEquals(0, volume())
  }

  @Test fun `an expired decision creates no dispatch row and lockscreen visibility can be opted in`() {
    InstinctAutonomySettings(app).setShowQuestionsOnLockScreen(true)
    shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(true)
    val incoming = order("#insto decidir ¿Qué volumen? | Más => subir el volumen | Menos => bajar el volumen en 1 hora")
    push(incoming)
    val manager = app.getSystemService(android.app.NotificationManager::class.java)
    val parent = journal.forMessage(incoming.id).single()
    assertEquals(android.app.Notification.VISIBILITY_PUBLIC, manager.activeNotifications.single { it.tag == parent.executionId }.notification.visibility)
    InstinctAutonomySettings(app).setShowQuestionsOnLockScreen(false)
    val redacted = manager.activeNotifications.single { it.tag == parent.executionId }.notification
    assertEquals("Tenés una pregunta pendiente.", redacted.extras.getCharSequence(android.app.Notification.EXTRA_TEXT))
    assertTrue(redacted.actions.isNullOrEmpty())
    shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(false)
    InstinctQuestionNotifications.refresh(app)
    assertEquals(android.app.Notification.VISIBILITY_SECRET, manager.activeNotifications.single { it.tag == parent.executionId }.notification.visibility)
    wall += 3_600_000
    assertEquals(ExecutionState.EXPIRED, journal.finishQuestion(parent.executionId, 0)?.state)
    assertTrue(journal.forMessage("decision:${parent.executionId}").isEmpty())
  }

  @Test fun `a decision fails without reoffering when Android permission is revoked`() {
    val manager = app.getSystemService(android.app.NotificationManager::class.java)
    shadowOf(manager).setNotificationPolicyAccessGranted(true)
    val incoming = order("#insto decidir ¿Qué modo? | Silencio => silenciar el teléfono | No molestar => activar no molestar")
    push(incoming)
    val parent = journal.forMessage(incoming.id).single()
    val notification = manager.activeNotifications.single { it.tag == parent.executionId }.notification
    shadowOf(manager).setNotificationPolicyAccessGranted(false)
    InstinctQuestionNotifications.handle(app, shadowOf(notification.actions[1].actionIntent).savedIntent)
    val child = journal.forMessage("decision:${parent.executionId}").single()
    assertEquals(ExecutionState.FAILED, child.state)
    assertFalse(InstinctProposalCenter.book.pending().any { it.executionId == child.executionId })
  }

  @Test fun `signed rules can be managed without a WhatsApp package`() {
    shadowOf(app.packageManager).removePackage("com.whatsapp")
    val definition = "cuando al desbloquear: bajar el volumen"
    val incoming = order("#insto $definition", "#insto desactivar regla ffffff")
    push(incoming)
    assertEquals(listOf(definition), journal.contextRules().map { it.spec.line })
    val rows = journal.forMessage(incoming.id)
    assertEquals(ExecutionState.VERIFIED, rows[0].state)
    assertEquals(ExecutionState.FAILED, rows[1].state)
  }

  @Test fun `local rule edge survives reopening SQLite and dispatches offline with the screen off`() {
    shadowOf(app.getSystemService(android.os.PowerManager::class.java)).setIsInteractive(false)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 8, 0)
    val spec = requireNotNull(ContextRuleSpec.parse("cuando al desbloquear: bajar el volumen"))
    assertTrue(journal.saveContextRule(ContextRule(spec, wall + 300_000)))
    val snapshot = ContextSnapshot(unlock = true)
    InstinctExecutionJournal.owner = "proceso anterior"
    val child = journal.evaluateContextRules(snapshot, wall).single()
    InstinctExecutionJournal.resetAll()
    InstinctExecutionJournal.owner = live
    box.setEnabled(false)
    assertTrue(InstinctExecutionRecoveryManager.recover(app) >= 1)
    assertEquals(7, volume())
    assertEquals(1, journal.get(child.executionId)?.attempts)
    assertTrue(journal.evaluateContextRules(snapshot, wall).isEmpty())
    assertEquals(1, journal.byOccurrence(spec.id).size)
  }

  @Test fun `pausing a rule cancels a pending occurrence even if enabled again before dispatch`() {
    val spec = requireNotNull(ContextRuleSpec.parse("cuando al desbloquear: subir el volumen"))
    assertTrue(journal.saveContextRule(ContextRule(spec, wall + 300_000)))
    val occurrence = journal.evaluateContextRules(ContextSnapshot(unlock = true), wall).single()
    assertTrue(journal.changeContextRule(spec.id, false))
    assertTrue(journal.changeContextRule(spec.id, true))
    InstinctProposalCenter.dispatchContext(app, occurrence)
    assertEquals(ExecutionState.CANCELLED, journal.get(occurrence.executionId)?.state)
    assertEquals(0, volume())
  }

  @Test fun `schema two migrates without dropping saved questions`() {
    val incoming = order("#insto preguntar ¿Café? | Sí | No")
    push(incoming)
    val saved = journal.forMessage(incoming.id).single()
    InstinctExecutionJournal.resetAll()
    android.database.sqlite.SQLiteDatabase.openDatabase(File(app.noBackupFilesDir, InstinctExecutionJournal.FILE).path,
      null, android.database.sqlite.SQLiteDatabase.OPEN_READWRITE).use { db ->
      db.execSQL("DROP TABLE context_rules")
      db.version = 2
    }
    // A background worker from the push above may have reopened the journal (at version 6) while the schema was being
    // rolled back; close it again so the next access opens the file afresh and runs the migration.
    InstinctExecutionJournal.resetAll()
    assertTrue(journal.contextRules().isEmpty())
    assertEquals(saved, journal.get(saved.executionId))
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Identity
  // ---------------------------------------------------------------------------------------------------------------

  @Test fun `the three orders of one message get independent rows and run independently`() {
    val o = order("#insto poner el volumen al 40 por ciento", "#insto ver programadas", "#insto qué hora es")
    push(o)
    val rows = journal.forMessage(o.id)
    assertEquals(3, rows.size)
    assertEquals(3, rows.map { it.executionId }.distinct().size)
    assertEquals(listOf(0, 1, 2), rows.map { it.index })
    assertTrue(rows.all { it.state.terminal })
    assertEquals(ExecutionState.FAILED, rows[2].state)
    assertNotEquals(ExecutionState.FAILED, rows[0].state)
    assertEquals(max() * 40 / 100, volume())
  }

  @Test fun `two legitimate orders with the same text and different ids both run`() {
    val first = order("#insto bajar el volumen")
    val second = order("#insto bajar el volumen")
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 10, 0)
    // Both arrive before the first one runs: offered together, as a push and a poll can.
    InstinctPushDispatcher.inbox(app).add(PushEntry.Kind.ORDER, first, encrypted = true)
    InstinctPushDispatcher.inbox(app).add(PushEntry.Kind.ORDER, second, encrypted = true)
    InstinctPushDispatcher.drain(app)
    val a = journal.forMessage(first.id).single()
    val b = journal.forMessage(second.id).single()
    assertNotEquals(a.executionId, b.executionId)
    assertTrue("$a", a.state == ExecutionState.VERIFIED || a.state == ExecutionState.HANDED_OFF)
    assertTrue("$b", b.state == ExecutionState.VERIFIED || b.state == ExecutionState.HANDED_OFF)
    assertEquals(8, volume())
  }

  @Test fun `the same message by push and by poll runs once and has one row per order`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    sheet += o
    push(o)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
    InstinctMailbox.poll(app)
    assertEquals(0, volume())
    assertEquals(1, journal.forMessage(o.id).size)
    assertTrue(o.id in taken)
  }

  @Test fun `a push and a poll racing on real threads claim the id once`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    val claims = InstinctMailbox.seen(app)
    val pool = Executors.newFixedThreadPool(8)
    val start = CountDownLatch(1)
    val won = java.util.concurrent.ConcurrentLinkedQueue<String>()
    repeat(16) { i ->
      pool.execute { start.await(); won += claims.claimOrders(listOf(o), if (i % 2 == 0) ExecutionTransport.PUSH else ExecutionTransport.POLL) }
    }
    start.countDown(); pool.shutdown(); assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS))
    assertEquals(listOf(o.id.lowercase()), won.toList())
    assertEquals(1, journal.forMessage(o.id).size)
  }

  @Test fun `an order from WhatsApp has its row too, with its own message identity`() {
    val records = (journal.admit(ExecutionIds.whatsapp("abc123abc123", wall, "n1"), ExecutionTransport.WHATSAPP, listOf("subir el volumen")) as
      InstinctExecutionJournal.Admission.Admitted).records
    val again = (journal.admit(ExecutionIds.whatsapp("abc123abc123", wall, "n2"), ExecutionTransport.WHATSAPP, listOf("subir el volumen")) as
      InstinctExecutionJournal.Admission.Admitted).records
    assertNotEquals(records.single().executionId, again.single().executionId)
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Transactions and storage
  // ---------------------------------------------------------------------------------------------------------------

  @Test fun `claiming without the journal runs nothing and tells the sheet nothing`() {
    // 1.19.0's record unreadable (a directory where the file was): the journal refuses to start without it.
    File(app.noBackupFilesDir, InstinctMailboxSeen.FILE).apply { delete(); mkdirs() }
    val o = order("#insto poner el volumen al 40 por ciento")
    sheet += o
    assertEquals(InstinctMailbox.Result.Failed(InstinctMailbox.STORAGE_FAILURE), InstinctMailbox.poll(app))
    assertEquals(0, volume())
    assertFalse(o.id in taken)
    File(app.noBackupFilesDir, InstinctMailboxSeen.FILE).deleteRecursively()
    InstinctExecutionJournal.resetAll()
    InstinctMailbox.poll(app)
    assertEquals(max() * 40 / 100, volume())
  }

  @Test fun `a terminal row is never left and a row is dispatched at most once`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    claimedByDeadProcess(o)
    val id = journal.forMessage(o.id).single().executionId
    assertTrue(journal.beginDispatch(id, null))
    assertFalse("dispatched twice", journal.beginDispatch(id, null))
    assertTrue(journal.transition(id, ExecutionState.UNCERTAIN, reason = "x"))
    assertFalse(journal.transition(id, ExecutionState.VERIFIED))
    assertFalse(journal.beginDispatch(id, null))
    assertEquals(ExecutionState.UNCERTAIN, journal.get(id)!!.state)
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Migration from 1.19.0
  // ---------------------------------------------------------------------------------------------------------------

  @Test fun `ids 1_19_0 saw are migrated, never repeated, and its file is kept as it was`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    val text = JSONObject().put(o.id.lowercase(), wall - 60_000).put("otro-id", wall - 120_000).toString()
    File(app.noBackupFilesDir, InstinctMailboxSeen.FILE).writeText(text)
    sheet += o
    InstinctMailbox.poll(app)
    assertEquals("already seen by 1.19.0: not run again", 0, volume())
    assertEquals(2, journal.migratedClaims())
    assertEquals(text, File(app.noBackupFilesDir, InstinctMailboxSeen.FILE).readText())
    assertTrue(journal.forMessage(o.id).isEmpty())
  }

  @Test fun `an unreadable 1_19_0 record is set aside, kept, and read as empty as 1_19_0 did`() {
    File(app.noBackupFilesDir, InstinctMailboxSeen.FILE).writeText("{no es json")
    val o = order("#insto poner el volumen al 40 por ciento")
    sheet += o
    InstinctMailbox.poll(app)
    assertEquals(max() * 40 / 100, volume())
    val aside = journal.legacyCorrupt()!!
    assertEquals("{no es json", File(app.noBackupFilesDir, aside).readText())
  }

  @Test fun `a doorbell entry 1_19_0 claimed without a row stays uncertain, is said once and never runs`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    val inbox = InstinctPushDispatcher.inbox(app)
    val entry = (inbox.add(PushEntry.Kind.ORDER, o, encrypted = true) as InstinctPushInbox.Added.Queued).entry
    // 1.19.0 wrote the claim in its file and marked the entry; the journal never heard of it.
    File(app.noBackupFilesDir, InstinctMailboxSeen.FILE).writeText(JSONObject().put(o.id.lowercase(), wall).toString())
    assertTrue(inbox.markClaimed(entry.seq))
    InstinctPushDispatcher.drain(app)
    InstinctPushDispatcher.drain(app)
    assertEquals(0, volume())
    val row = journal.forMessage(o.id).single()
    assertEquals(ExecutionState.UNCERTAIN, row.state)
    assertEquals(ExecutionTransport.LEGACY, row.transport)
    assertEquals(1, events().count { it.kind == "incierto" })
    assertEquals(0, inbox.size())
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Interruptions
  // ---------------------------------------------------------------------------------------------------------------

  @Test fun `interrupted after receiving it in the push queue, before claiming - the next drain runs it once`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    InstinctPushDispatcher.inbox(app).add(PushEntry.Kind.ORDER, o, encrypted = true)
    // The process dies here; a new one drains.
    InstinctPushDispatcher.drain(app)
    InstinctPushDispatcher.drain(app)
    assertEquals(max() * 40 / 100, volume())
    assertEquals(1, journal.forMessage(o.id).size)
  }

  @Test fun `interrupted after claiming, before the proposal - recovery runs it once, as long as it is in time`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    claimedByDeadProcess(o)
    assertEquals(1, InstinctExecutionRecoveryManager.recover(app))
    assertEquals(max() * 40 / 100, volume())
    assertTrue(journal.forMessage(o.id).single().state.terminal)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
    assertEquals(0, InstinctExecutionRecoveryManager.recover(app))
    assertEquals(0, volume())
  }

  @Test fun `interrupted after claiming, found too late - expired, said once, never run`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    claimedByDeadProcess(o)
    wall += InstinctMailboxSignature.MAX_AGE_MILLIS + 60_000
    InstinctExecutionRecoveryManager.recover(app)
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(0, volume())
    assertEquals(ExecutionState.EXPIRED, journal.forMessage(o.id).single().state)
    assertEquals(1, events().count { it.kind == "vencida" })
  }

  @Test fun `interrupted after the proposal, before dispatch - recovery offers it again once`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    claimedByDeadProcess(o)
    val row = journal.forMessage(o.id).single()
    InstinctExecutionJournal.owner = "proceso-muerto"
    assertTrue(journal.transition(row.executionId, ExecutionState.VALIDATED))
    assertTrue(journal.transition(row.executionId, ExecutionState.READY, proposalId = 1))
    InstinctExecutionJournal.owner = live
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(max() * 40 / 100, volume())
  }

  @Test fun `interrupted during dispatch - uncertain, never repeated, said once`() {
    val o = order("#insto subir el volumen")
    claimedByDeadProcess(o)
    val row = journal.forMessage(o.id).single()
    InstinctExecutionJournal.owner = "proceso-muerto"
    assertTrue(journal.beginDispatch(row.executionId, null))
    InstinctExecutionJournal.owner = live
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 5, 0)
    InstinctExecutionRecoveryManager.recover(app)
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals("a relative step is never repeated", 5, volume())
    assertEquals(ExecutionState.UNCERTAIN, journal.get(row.executionId)!!.state)
    assertEquals(1, events().count { it.kind == "incierto" })
  }

  @Test fun `with the switch turned off meanwhile, a recovered order is cancelled, not run`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    claimedByDeadProcess(o)
    box.setEnabled(false)
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(0, volume())
    assertEquals(ExecutionState.CANCELLED, journal.forMessage(o.id).single().state)
  }

  @Test fun `a refused line never becomes executable through the journal`() {
    InstinctAutonomySettings(app).set(InstinctCategory.VOLUMEN, InstinctAutonomy.NUNCA)
    val o = order("#insto poner el volumen al 40 por ciento", "#insto mandá un whatsapp a Juan")
    push(o)
    val rows = journal.forMessage(o.id)
    assertEquals(ExecutionState.CANCELLED, rows[0].state)
    assertEquals(ExecutionState.FAILED, rows[1].state)
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(0, volume())
    InstinctAutonomySettings(app).set(InstinctCategory.VOLUMEN, InstinctAutonomy.SOLO)
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Verification (fase 2)
  // ---------------------------------------------------------------------------------------------------------------

  @Test fun `a volume order is read back - verified, changed by it, and said so to Instinct`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    push(o)
    val row = journal.forMessage(o.id).single()
    assertEquals(ExecutionState.VERIFIED, row.state)
    assertEquals(ExecutionAttribution.CAUSED, row.attribution)
    val ok = events().single { it.kind == "ok" }
    assertTrue(ok.detail, ok.detail.contains("Verificado: quedó en ${max() * 40 / 100} de ${max()}"))
  }

  @Test fun `a terminal receipt survives an evicted outbox and a lost server response`() {
    val incoming = order("#insto poner el volumen al 40 por ciento",
      id = "88360a43-ddf0-4302-b576-b3717641c64e")
    push(incoming)
    val receipt = events().single { it.kind == "ok" }
    assertEquals(incoming.id, receipt.message)
    assertEquals(ExecutionState.VERIFIED, journal.forMessage(incoming.id).single().state)
    val outbox = InstinctLog.outbox(app)
    outbox.add((1..InstinctLogOutbox.CAPACITY).map { InstinctLogEvents.test(wall, id = "test-$it") })
    assertFalse(outbox.batch(InstinctLogOutbox.CAPACITY).any { it.id == receipt.id })

    InstinctExecutionJournal.resetAll()
    InstinctExecutions.reset()
    InstinctProposalCenter.acks.clear()
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 1, 0)
    val sent = mutableListOf<String>()
    val savedClient = InstinctLog.client
    try {
      InstinctLog.client = { InstinctLogClient(OkHttpClient.Builder().addInterceptor(FakeHttp { request ->
        val batch = JSONObject(request.bodyText()).getJSONArray("events")
        val ids = (0 until batch.length()).map { batch.getJSONObject(it).getString("id") }
        if (receipt.id in ids) {
          sent += receipt.id
          if (sent.size == 1) throw java.io.IOException("response lost")
        }
        FakeHttp.Reply(200, JSONObject().put("ok", true).put("accepted", JSONArray(ids)).toString())
      }).build()) }
      InstinctExecutionRecoveryManager.recover(app)
      assertTrue(InstinctLog.drain(app))
      assertFalse(InstinctLog.drain(app))
      assertFalse(InstinctLog.drain(app))
      assertEquals(listOf(receipt.id, receipt.id), sent)
      assertEquals(1, volume())
      assertEquals(1, journal.forMessage(incoming.id).single().attempts)
    } finally {
      InstinctLog.client = savedClient
    }
  }

  @Test fun `an old terminal execution without a report is recovered from its stored result`() {
    val incoming = order("#insto poner el volumen al 40 por ciento")
    claimedByDeadProcess(incoming)
    val row = journal.forMessage(incoming.id).single()
    val command = PhoneCommand.Volume(VolumeOp.SET, 40)
    assertTrue(journal.beginDispatch(row.executionId, PhoneCommandCodec.encode(command).toString()))
    assertTrue(journal.transition(row.executionId, ExecutionState.VERIFIED, result = "Volumen verificado al 40 %."))
    assertTrue(events().isEmpty())

    repeat(2) { InstinctExecutionRecoveryManager.recover(app) }
    val receipt = events().single { it.kind == "ok" }
    assertEquals(incoming.id, receipt.message)
    assertEquals("Volumen verificado al 40 %.", receipt.detail)
    assertEquals(0, volume())
    assertEquals(1, journal.get(row.executionId)?.attempts)
  }

  @Test fun `discarding a waiting order records one final receipt without dispatch`() {
    InstinctAutonomySettings(app).set(InstinctCategory.VOLUMEN, InstinctAutonomy.CONFIRMAR)
    val incoming = order("#insto poner el volumen al 40 por ciento")
    push(incoming)
    val row = journal.forMessage(incoming.id).single()
    val id = InstinctProposalCenter.book.pending().single { it.executionId == row.executionId }.id
    InstinctProposalCenter.discard(app, id)
    InstinctProposalCenter.discard(app, id)
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(listOf("espera", "descartada"), events().filter { it.message == incoming.id }.map { it.kind })
    assertEquals(ExecutionState.CANCELLED, journal.get(row.executionId)?.state)
    assertEquals(0, journal.get(row.executionId)?.attempts)
    assertEquals(0, volume())
  }

  @Test fun `mailbox reply modes preserve silence and close an earlier wait`() {
    val settings = InstinctProposalSettings(app)
    settings.setChannel(InstinctAckChannel.SLACK)
    settings.setReplyMode(InstinctReplyMode.NEVER)
    val silent = order("#insto poner el volumen al 40 por ciento")
    push(silent)
    assertEquals(ExecutionState.VERIFIED, journal.forMessage(silent.id).single().state)
    assertFalse(events().any { it.message == silent.id })

    settings.setReplyMode(InstinctReplyMode.PROBLEMS)
    val quiet = order("#insto poner el volumen al 60 por ciento")
    push(quiet)
    assertFalse(events().any { it.message == quiet.id })

    InstinctAutonomySettings(app).set(InstinctCategory.VOLUMEN, InstinctAutonomy.CONFIRMAR)
    val waiting = order("#insto poner el volumen al 30 por ciento")
    push(waiting)
    val proposal = InstinctProposalCenter.book.pending().single { it.executionId == journal.forMessage(waiting.id).single().executionId }
    assertTrue(InstinctProposalCenter.claim(app, proposal.id, proposal.token, fromNotification = true) is ProposalBook.Claim.Granted)
    InstinctProposalCenter.report(app, proposal, PhoneActionExecutor(app).execute(proposal.command, confirmed = true,
      executionId = proposal.executionId))
    val receipts = events().filter { it.message == waiting.id }
    assertEquals(listOf("espera", "ok"), receipts.map { it.kind })
    assertEquals(2, receipts.map { it.id }.toSet().size)
  }

  @Test fun `a volume already at the level is verified as already so, not as caused`() {
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, max() * 40 / 100, 0)
    val o = order("#insto poner el volumen al 40 por ciento")
    push(o)
    assertEquals(ExecutionAttribution.ALREADY, journal.forMessage(o.id).single().attribution)
  }

  @Test fun `Do not disturb is verified by the effective filter`() {
    shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationPolicyAccessGranted(true)
    val o = order("#insto activar no molestar")
    push(o)
    val row = journal.forMessage(o.id).single()
    assertEquals("$row ${row.reason} ${row.result}", ExecutionState.VERIFIED, row.state)
  }

  @Test fun `when the phone does not reach the requested state it is reported as not done`() {
    // Android accepted the call but the reading says otherwise (a cap, a policy, another app).
    InstinctProposalCenter.outcomeVerifier = { object : ActionOutcomeVerifier {
      override fun read(command: PhoneCommand) = DeviceReading(volume = 2, volumeMax = 15)
    } }
    val o = order("#insto poner el volumen al 40 por ciento")
    push(o)
    val row = journal.forMessage(o.id).single()
    assertEquals(ExecutionState.FAILED, row.state)
    val error = events().single { it.kind == "error" }
    assertTrue(error.detail, error.detail.startsWith("No se logró"))
    assertEquals(0, events().count { it.kind == "ok" })
  }

  @Test fun `the torch without a camera report is handed off, never verified`() {
    shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
    InstinctProposalCenter.outcomeVerifier = { object : ActionOutcomeVerifier {
      override fun read(command: PhoneCommand) = DeviceReading(torch = null)
    } }
    val o = order("#insto prender la linterna")
    push(o)
    val row = journal.forMessage(o.id).single()
    assertTrue("$row ${row.reason}", row.state == ExecutionState.HANDED_OFF || row.state == ExecutionState.FAILED)
    assertNotEquals(ExecutionState.VERIFIED, row.state)
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Recovery (fase 3)
  // ---------------------------------------------------------------------------------------------------------------

  /** A row a dead process left in [state], with its command stored as a dispatch would. */
  private fun leftBy(line: String, state: ExecutionState, command: PhoneCommand? = null): ExecutionRecord {
    val o = order("#insto $line")
    claimedByDeadProcess(o)
    val row = journal.forMessage(o.id).single()
    InstinctExecutionJournal.owner = "proceso-muerto"
    if (state == ExecutionState.DISPATCHING || state == ExecutionState.VERIFYING) {
      assertTrue(journal.beginDispatch(row.executionId, command?.let { PhoneCommandCodec.encode(it).toString() }))
      if (state == ExecutionState.VERIFYING) assertTrue(journal.transition(row.executionId, ExecutionState.VERIFYING))
    } else assertTrue(journal.transition(row.executionId, state, reason = "la persona pide confirmación para volumen"))
    InstinctExecutionJournal.owner = live
    return journal.get(row.executionId)!!
  }

  @Test fun `a confirmation a dead process left is offered again, still waiting, and never runs by itself`() {
    val row = leftBy("poner el volumen al 40 por ciento", ExecutionState.WAITING)
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(0, volume())
    val proposal = InstinctProposalCenter.book.pending().single()
    assertEquals(row.executionId, proposal.executionId)
    assertEquals(ExecutionState.WAITING, journal.get(row.executionId)!!.state)
    // The person confirms it: it runs once and the log hears the outcome.
    InstinctProposalCenter.claim(app, proposal.id, proposal.token, fromNotification = true).let { claim ->
      assertTrue(claim is ProposalBook.Claim.Granted)
      val result = PhoneActionExecutor(app).execute(proposal.command)
      InstinctProposalCenter.report(app, proposal, result)
    }
    assertEquals(max() * 40 / 100, volume())
    assertEquals(ExecutionState.VERIFIED, journal.get(row.executionId)!!.state)
    assertEquals(ExecutionAttribution.SATISFIED, journal.get(row.executionId)!!.attribution)
    assertTrue(events().any { it.kind == "ok" })
  }

  @Test fun `a confirmation past its time expires, is said once and is not offered`() {
    val row = leftBy("poner el volumen al 40 por ciento", ExecutionState.WAITING)
    wall += ProposalBook.TTL_MILLIS + 1
    InstinctExecutionRecoveryManager.recover(app)
    InstinctExecutionRecoveryManager.recover(app)
    assertTrue(InstinctProposalCenter.book.pending().isEmpty())
    assertEquals(ExecutionState.EXPIRED, journal.get(row.executionId)!!.state)
    assertEquals(1, events().count { it.kind == "vencida" })
  }

  @Test fun `an interrupted volume set whose level holds is verified as satisfied, never caused, and not run again`() {
    val command = PhoneCommand.Volume(VolumeOp.SET, 40)
    val row = leftBy("poner el volumen al 40 por ciento", ExecutionState.DISPATCHING, command)
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, max() * 40 / 100, 0)
    InstinctExecutionRecoveryManager.recover(app)
    val after = journal.get(row.executionId)!!
    assertEquals(ExecutionState.VERIFIED, after.state)
    assertEquals(ExecutionAttribution.SATISFIED, after.attribution)
    assertEquals(1, events().count { it.kind == "ok" && it.detail.contains("recuperada") })
  }

  @Test fun `an interrupted volume set whose level does not hold stays uncertain and is not run again`() {
    val row = leftBy("poner el volumen al 40 por ciento", ExecutionState.DISPATCHING, PhoneCommand.Volume(VolumeOp.SET, 40))
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(0, volume())
    assertEquals(ExecutionState.UNCERTAIN, journal.get(row.executionId)!!.state)
  }

  @Test fun `interrupted during verification - only the read is repeated`() {
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, max() * 40 / 100, 0)
    val row = leftBy("poner el volumen al 40 por ciento", ExecutionState.VERIFYING, PhoneCommand.Volume(VolumeOp.SET, 40))
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(ExecutionState.VERIFIED, journal.get(row.executionId)!!.state)
    val alarm = leftBy("poner una alarma a las 7", ExecutionState.VERIFYING, PhoneCommand.Alarm(7, 0))
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(ExecutionState.HANDED_OFF, journal.get(alarm.executionId)!!.state)
  }

  @Test fun `a scheduled row whose series the scheduler no longer holds is cancelled without a second message`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    claimedByDeadProcess(o)
    val row = journal.forMessage(o.id).single()
    assertTrue(journal.transition(row.executionId, ExecutionState.SCHEDULED, occurrence = "serie-que-ya-no-existe"))
    InstinctExecutionRecoveryManager.recover(app)
    assertEquals(ExecutionState.CANCELLED, journal.get(row.executionId)!!.state)
    assertTrue(events().isEmpty())
  }

  @Test fun `a doorbell entry a dead process claimed with its rows is left to the journal - one outcome, not two`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    val inbox = InstinctPushDispatcher.inbox(app)
    val entry = (inbox.add(PushEntry.Kind.ORDER, o, encrypted = true) as InstinctPushInbox.Added.Queued).entry
    claimedByDeadProcess(o)
    assertTrue(inbox.markClaimed(entry.seq))
    InstinctPushDispatcher.drain(app)
    // Only received: nothing touched the phone, so it is resumed in time and runs once.
    assertEquals(max() * 40 / 100, volume())
    assertEquals(0, events().count { it.kind == "incierto" })
    assertEquals(1, events().count { it.kind == "ok" })
    assertEquals(0, inbox.size())
  }

  @Test fun `a temporary mode's restoration is an execution of its own, verified against the original value`() {
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
    val manager = TemporaryModeManager(app)
    val applied = manager.execute(PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 60, percent = 80, approximate = true), confirmed = true)
    assertEquals(applied.message, PhoneActionOutcome.COMPLETED, applied.outcome)
    val lease = manager.read()!!
    TemporaryModeRestorations.restore(app, manager, lease)
    assertEquals(3, volume())
    val row = journal.forMessage("restore:${lease.id}").single()
    assertEquals(ExecutionState.VERIFIED, row.state)
    assertEquals(ExecutionTransport.RESTORE, row.transport)
  }

  @Test fun `a manual change during a temporary mode is kept and recorded as not restored`() {
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
    val manager = TemporaryModeManager(app)
    manager.execute(PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 60, percent = 80, approximate = true), confirmed = true)
    val lease = manager.read()!!
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 9, 0)
    manager.observeManualChange()
    TemporaryModeRestorations.restore(app, manager, manager.read()!!)
    assertEquals(9, volume())
    assertEquals(ExecutionState.CANCELLED, journal.forMessage("restore:${lease.id}").single().state)
  }

  @Test fun `a new process keeps a temporary mode it can still restore, and drops one that was changed by hand`() {
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 3, 0)
    val command = PhoneCommand.TemporaryMode(ModeKind.MEDIA_VOLUME, 60, percent = 80, approximate = true)
    val oldProcess = TemporaryModeManager(app, TemporaryModeProcessState())
    val applied = oldProcess.execute(command, confirmed = true)
    assertEquals(applied.message, PhoneActionOutcome.COMPLETED, applied.outcome)
    val lease = checkNotNull(oldProcess.read())

    val unchangedProcess = TemporaryModeManager(app, TemporaryModeProcessState())
    unchangedProcess.markUnobserved()
    assertEquals(lease, unchangedProcess.read())
    assertEquals(lease.applied, volume())
    TemporaryModeRestorations.restore(app, unchangedProcess, lease)
    assertEquals(3, volume())

    assertEquals(PhoneActionOutcome.COMPLETED, unchangedProcess.execute(command, confirmed = true).outcome)
    val changedLease = checkNotNull(unchangedProcess.read())
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 9, 0)
    val afterManualChange = TemporaryModeManager(app, TemporaryModeProcessState())
    afterManualChange.markUnobserved()
    assertEquals(changedLease.copy(owned = false), afterManualChange.read())
    TemporaryModeRestorations.restore(app, afterManualChange, checkNotNull(afterManualChange.read()))
    assertEquals(9, volume())
    assertNull(afterManualChange.read())
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Locked phone and authorized orders (fase 4)
  // ---------------------------------------------------------------------------------------------------------------

  private fun lockScreen(locked: Boolean) {
    shadowOf(app.getSystemService(android.app.KeyguardManager::class.java)).setKeyguardLocked(locked)
    InstinctProposalCenter.keyguardLocked = { locked }
  }

  @Test fun `with the phone locked and Insto in the background a volume order runs alone and is verified`() {
    lockScreen(true)
    try {
      val o = order("#insto poner el volumen al 40 por ciento")
      push(o)
      assertEquals(max() * 40 / 100, volume())
      assertEquals(ExecutionState.VERIFIED, journal.forMessage(o.id).single().state)
      assertNull("no screen is opened", shadowOf(app).nextStartedActivity)
    } finally { lockScreen(false) }
  }

  @Test fun `with the phone locked Do not disturb is switched alone and verified`() {
    shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationPolicyAccessGranted(true)
    lockScreen(true)
    try {
      val o = order("#insto activar no molestar")
      push(o)
      assertEquals(ExecutionState.VERIFIED, journal.forMessage(o.id).single().state)
    } finally { lockScreen(false) }
  }

  @Test fun `with the phone locked what opens a screen waits, and the executor refuses it too`() {
    lockScreen(true)
    try {
      InstinctProposalCenter.accessibilityConnected = { true }
      // Insto's own timer runs locked (LockScreenPolicy.runsLocked); an alarm still opens the clock's screen.
      val o = order("#insto poner una alarma a las 07:00")
      push(o)
      assertEquals(ExecutionState.WAITING, journal.forMessage(o.id).single().state)
      assertEquals(PhoneActionExecutor.LOCKED, PhoneActionExecutor(app).execute(PhoneCommand.Alarm(7, 0)).message)
      assertEquals(PhoneActionOutcome.COMPLETED, PhoneActionExecutor(app).execute(PhoneCommand.Volume(VolumeOp.SET, 20)).outcome)
    } finally { lockScreen(false); InstinctProposalCenter.accessibilityConnected = { false } }
  }

  @Test fun `silencing for an hour under Solo runs without a second confirmation, and restores later`() {
    shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationPolicyAccessGranted(true)
    org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(true)
    lockScreen(true)
    try {
      audio.ringerMode = AudioManager.RINGER_MODE_NORMAL
      val o = order("#insto silenciá el teléfono durante una hora")
      push(o)
      val row = journal.forMessage(o.id).single()
      assertEquals("${row.reason} ${row.result}", ExecutionState.VERIFIED, row.state)
      assertEquals(AudioManager.RINGER_MODE_SILENT, audio.ringerMode)
      assertTrue(InstinctProposalCenter.book.pending().isEmpty())
      val manager = TemporaryModeManager(app)
      TemporaryModeRestorations.restore(app, manager, manager.read()!!)
      assertEquals(AudioManager.RINGER_MODE_NORMAL, audio.ringerMode)
    } finally { lockScreen(false); org.robolectric.shadows.ShadowAlarmManager.setCanScheduleExactAlarms(false) }
  }

  @Test fun `a temporary mode under Confirmar still waits, and Nunca still refuses`() {
    shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationPolicyAccessGranted(true)
    InstinctAutonomySettings(app).set(InstinctCategory.SILENCIO, InstinctAutonomy.CONFIRMAR)
    try {
      val waits = order("#insto silenciá el teléfono durante una hora")
      push(waits)
      assertEquals(ExecutionState.WAITING, journal.forMessage(waits.id).single().state)
      InstinctProposalCenter.book.discardAll()
      InstinctAutonomySettings(app).set(InstinctCategory.SILENCIO, InstinctAutonomy.NUNCA)
      val refused = order("#insto silenciá el teléfono durante una hora")
      push(refused)
      assertEquals(ExecutionState.CANCELLED, journal.forMessage(refused.id).single().state)
      assertNull(TemporaryModeManager(app).read())
    } finally { InstinctAutonomySettings(app).set(InstinctCategory.SILENCIO, InstinctAutonomy.SOLO) }
  }

  @Test fun `a missing permission is noted for Settings, never asked in the background`() {
    // No Do not disturb access: the order cannot run and nothing is opened.
    shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationPolicyAccessGranted(false)
    val o = order("#insto activar no molestar")
    push(o)
    assertNull(shadowOf(app).nextStartedActivity)
    assertTrue(InstinctReadiness.missing(app).any { it.capability == InstinctReadiness.Capability.DND_ACCESS && it.neededAt != null })
    shadowOf(app.getSystemService(android.app.NotificationManager::class.java)).setNotificationPolicyAccessGranted(true)
    InstinctReadiness.forgetGranted(app)
    assertTrue("granted is never asked again", InstinctReadiness.missing(app).none { it.capability == InstinctReadiness.Capability.DND_ACCESS })
  }

  // ---------------------------------------------------------------------------------------------------------------
  // Observability (fase 7)
  // ---------------------------------------------------------------------------------------------------------------

  @Test fun `Instinct can list the executions and ask for one by its short id, read-only`() {
    val o = order("#insto poner el volumen al 40 por ciento")
    push(o)
    val row = journal.forMessage(o.id).single()
    audio.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
    val q = order("#insto ver ejecuciones", "#insto estado de ejecución ${row.shortId}", "#insto estado de ejecución e00000000")
    push(q)
    assertEquals("a query changes nothing", 0, volume())
    val answers = events().filter { it.kind == "ok" && it.message == q.id.lowercase() }
    assertEquals(3, answers.size)
    assertTrue(answers[0].detail, answers[0].detail.contains("${row.shortId} verificada"))
    assertTrue(answers[1].detail, answers[1].detail.startsWith("${row.shortId} verificada"))
    assertTrue(answers[1].detail, answers[1].detail.contains("poner el volumen al 40 por ciento"))
    assertTrue(answers[2].detail, answers[2].detail.contains("No hay ninguna ejecución e00000000"))
    assertTrue(answers.all { InstinctLogEvents.safe(it) })
  }
}
