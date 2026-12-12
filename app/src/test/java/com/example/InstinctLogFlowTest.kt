package com.example

import android.Manifest
import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import com.example.data.AssistantPreferencesRepository
import com.example.phone.*
import com.example.testsupport.awaitCachedPreferences
import java.io.File
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Routing of acknowledgements to Slack and the log, with credential privacy. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class InstinctLogFlowTest {
  private val app get() = ApplicationProvider.getApplicationContext<Application>()
  private var fakeNow = 5_000_000L
  private val sent = mutableListOf<String>()
  private var scheduled = 0
  private val url = "https://script.google.com/macros/s/AKfycbxTestDeployment123/exec"
  private val token = "token-de-prueba-4321"

  /** Restored in @After; the background work runs inline so each test sees its result without depending on run order. */

  private val savedPublisherBackground = InstinctStatePublisher.background


  @Before fun setUp() {

    InstinctStatePublisher.background = { it.run() }
    InstinctProposalCenter.clock = { fakeNow }
    InstinctProposalCenter.budget.reset()
    InstinctProposalCenter.acks.clear()
    InstinctProposalCenter.accessibilityConnected = { false }
    InstinctProposalCenter.keyguardLocked = { false }
    InstinctProposalCenter.replySender = { _, _, text, _ -> sent += text; true }
    InstinctProposalIntake.log = {}
    InstinctLog.schedule = { scheduled++ }
    InstinctLog.outbox(app).remove(InstinctLog.outbox(app).batch(500).map { it.id }.toSet())
    shadowOf(app).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
    shadowOf(app.packageManager).installPackage(PackageInfo().apply {
      packageName = "com.whatsapp"; applicationInfo = ApplicationInfo().apply { packageName = "com.whatsapp" }
    })
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+54 9 11 2233-4455") }
    awaitCachedPreferences(app) { it.pinnedContact?.displayName == "Instinct" }
    InstinctProposalSettings(app).setEnabled(true)
    InstinctProposalSettings(app).setReplyMode(InstinctReplyMode.ALWAYS)
  }

  @After fun tearDown() {

    InstinctStatePublisher.background = savedPublisherBackground
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.SLACK)
    InstinctAutonomySettings(app).setAll(InstinctAutonomy.SOLO)
    InstinctProposalSettings(app).setReplyMode(InstinctReplyMode.NEVER)
    InstinctProposalSettings(app).setEnabled(false)
    InstinctLogSettings(app).clear()
    InstinctProposalCenter.book.discardAll()
    InstinctProposalCenter.replySender = InstinctProposalCenter.outboxReplySender
    InstinctProposalCenter.accessibilityConnected = { com.example.assist.PingAutoSendAccessibilityService.isConnected() }
    InstinctProposalCenter.clock = android.os.SystemClock::elapsedRealtime
    InstinctLog.client = { InstinctLogClient() }
  }

  private fun post(text: String) { SlackFlow.post(app, text) }

  private fun pending() = InstinctLog.outbox(app).batch(500)

  @Test fun `the channel is WhatsApp by default and lives in noBackupFilesDir`() {
    assertEquals(InstinctAckChannel.SLACK, InstinctProposalSettings(app).channel())
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.BITACORA)
    assertEquals("BITACORA", File(app.noBackupFilesDir, "instinct-proposals-ack-channel").readText())
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.SLACK)
    assertFalse(File(app.noBackupFilesDir, "instinct-proposals-ack-channel").exists())
  }

  @Test fun `with Bitácora the events go to the log and no reply goes to Slack`() {
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.BITACORA)
    post("Te ajusto el teléfono.\n#insto poner el volumen al 30 por ciento\n#insto llamar a Ana")
    assertTrue(sent.isEmpty())
    assertNull(InstinctProposalCenter.acks.latestHandle())
    val events = pending()
    assertEquals(listOf("ok", "error"), events.map { it.kind })
    assertEquals("poner el volumen al 30 por ciento", events[0].order)
    assertEquals("esa acción no está permitida por este canal.", events[1].detail)
    assertTrue(events.all { it.message.matches(Regex("[0-9a-f]{12}")) && it.message == events[0].message })
    assertTrue(events.all { it.protocol == "Protocolo Insto v12" })
    assertEquals(0, scheduled)
    assertTrue(InstinctLogSettings(app).save(url, token))
    assertTrue(scheduled > 0)
    assertFalse(InstinctProposalCenter.sendCatalog(app))
    assertTrue(sent.isEmpty())
  }

  @Test fun `with Ambos the chat gets the reply and the log gets the events`() {
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.AMBOS)
    post("#insto poner el volumen al 35 por ciento")
    assertTrue(sent.single(), sent.single().startsWith("#insto-ok poner el volumen al 35 por ciento → "))
    assertEquals(listOf("ok"), pending().map { it.kind })
  }

  @Test fun `with Slack alone nothing is written to the log`() {
    post("#insto poner el volumen al 25 por ciento")
    assertEquals(1, sent.size)
    assertTrue(pending().isEmpty())
  }

  @Test fun `a waiting order is closed in the log when it lapses`() {
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.BITACORA)
    InstinctAutonomySettings(app).setAll(InstinctAutonomy.CONFIRMAR)
    post("#insto prender la linterna")
    assertEquals(listOf("espera"), pending().map { it.kind })
    fakeNow += ProposalBook.TTL_MILLIS - 1_000L
    InstinctProposalCenter.sweepLog(app)
    assertEquals(listOf("espera", "vencida"), pending().map { it.kind })
  }

  @Test fun `the configuration validates the URL and never shows the token whole`() {
    val log = InstinctLogSettings(app)
    assertFalse(log.save("https://script.google.com/macros/s/AKfycbxTestDeployment123/dev", token))
    assertFalse(log.save(url, "corto"))
    assertFalse(log.configured())
    assertTrue(log.save(url, token))
    assertEquals("••••4321", log.maskedToken())
    assertEquals(url, log.url())
    assertTrue(File(app.noBackupFilesDir, "instinct-log-token").exists())
    // A blank token keeps the saved one.
    assertTrue(log.save(url, ""))
    assertTrue(log.configured())
  }

  @Test fun `the prompt includes local log credentials but the Slack catalog and acknowledgements omit secrets`() {
    val mailboxKey = "fixture-mailbox-key-0123456789-abcdef"
    assertTrue(InstinctLogSettings(app).save(url, token))
    assertTrue(InstinctMailboxSettings(app).saveKey(mailboxKey))
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.AMBOS)
    assertTrue(InstinctProposalCenter.catalog(app).contains("GET $url?token=$token&since=<ISO>&limit=50"))

    withSlackOutbox(app) { slack, config, slackToken ->
      InstinctProposalCenter.replySender = InstinctProposalCenter.outboxReplySender
      assertTrue(InstinctProposalCenter.sendCatalog(app))
      val catalog = DotOutbox.pending(app).single()
      assertEquals(DotOutboxItem.Kind.INFO, catalog.kind)
      assertEquals(config.channelId, catalog.channelId)
      assertEquals(DotOutbox.Attempt.Sent, DotOutbox.sendNow(app, catalog.id))
      val chat = slack.channel.single().text
      assertTrue(chat.contains(InstinctCatalogLog.ASK))

      // The real reply sender must also keep credentials out of the thread.
      val order = "#insto poner el volumen al 16 por ciento"
      val parent = slack.say(order)
      SlackFlow.post(app, order, ts = parent.ts)
      val ack = DotOutbox.pending(app).single()
      assertEquals(DotOutboxItem.Kind.ACK, ack.kind)
      assertEquals(parent.ts, ack.threadTs)
      assertEquals(DotOutbox.Attempt.Sent, DotOutbox.sendNow(app, ack.id))
      val reply = slack.threads.getValue(parent.ts).single().text
      assertTrue(reply.startsWith("#insto-ok poner el volumen al 16 por ciento"))
      for (message in listOf(chat, reply)) {
        for (secret in listOf(url, token, mailboxKey, slackToken)) assertFalse(message.contains(secret))
      }
    }
  }

  @Test fun `draining removes only what the script accepted and records the result without content`() {
    InstinctLogSettings(app).save(url, token)
    InstinctProposalSettings(app).setChannel(InstinctAckChannel.BITACORA)
    post("#insto poner el volumen al 20 por ciento\n#insto llamar a Ana")
    val ids = pending().map { it.id }
    val bodies = mutableListOf<String>()
    InstinctLog.client = {
      InstinctLogClient(OkHttpClient.Builder().addInterceptor(FakeHttp { ex ->
        if (ex.request.method == "POST") {
          bodies += ex.bodyText()
          FakeHttp.Reply(302, "", mapOf("Location" to "https://script.googleusercontent.com/macros/echo?user_content_key=k"))
        } else FakeHttp.Reply(200, """{"ok":true,"accepted":["${ids[0]}"]}""")
      }).build())
    }
    // Only the first was accepted: the second stays, and the job asks for a retry once it fails to make progress.
    assertTrue(InstinctLog.drain(app))
    assertEquals(listOf(ids[1]), pending().map { it.id })
    assertEquals(token, JSONObject(bodies.first()).getString("token"))
    InstinctLog.client = { InstinctLogClient(OkHttpClient.Builder().addInterceptor(FakeHttp { FakeHttp.Reply(403) }).build()) }
    assertFalse("a rejected token waits for the user", InstinctLog.drain(app))
    assertTrue(InstinctLog.diagnosis(app), InstinctLog.diagnosis(app).startsWith("Bitácora: no se pudo escribir (motivo: token rechazado)"))
    assertTrue(InstinctLog.diagnosis(app).contains("pendientes 1"))
    assertFalse(InstinctLog.diagnosis(app).contains(token))
  }
}
