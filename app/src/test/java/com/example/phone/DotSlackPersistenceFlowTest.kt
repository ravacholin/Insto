package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * 1.70.0: what 1.67–1.69 saved keeps working. The inbox's legacy cursor becomes the state of the current
 * conversation; the outbox's old items (without a destination) still load; a full outbox refuses a new send instead
 * of dropping an old one; a new send is bound to the configured conversation and read back before «En cola».
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class DotSlackPersistenceFlowTest {
  private val app: Context = ApplicationProvider.getApplicationContext()
  private val config = DotSlackConfig("T0TEAM", "U0ME", "U0DOT", null, "D0DM", "Dot", 0L, agentChannelId = "C0CANAL")
  private val scheduled = ArrayList<Long>()
  private lateinit var schedule: (Context, Long) -> Unit

  @Before fun setUp() {
    schedule = DotOutbox.schedule
    DotOutbox.schedule = { _, delay -> scheduled += delay }
    wipe(app.noBackupFilesDir)
  }

  @After fun tearDown() {
    DotOutbox.schedule = schedule
    wipe(app.noBackupFilesDir)
  }

  /**
   * Empties [dir] without [File.deleteRecursively]: the app's own background work can replace a file atomically
   * (write a temporary one, rename it) while this runs, and a file that vanishes between the walk's checks tripped
   * its assertion in CI. A file already gone is the state wanted.
   */
  private fun wipe(dir: File) {
    dir.listFiles()?.forEach { if (it.isDirectory) wipe(it); it.delete() }
  }

  @Test fun `the legacy cursor becomes the state of the current conversation, and the state writes it back`() {
    val settings = DotSlackSettings(app)
    File(app.noBackupFilesDir, DotSlackSettings.CONFIG).writeText(config.json().toString())
    File(app.noBackupFilesDir, DotSlackSettings.CURSOR).writeText("1800000000.000100")
    val state = settings.readState("C0CANAL")
    assertEquals(DotReadState("C0CANAL", "1800000000.000100"), state)
    val moved = state.copy(cursor = "1800000009.000100", gap = null, threads = mapOf("1800000001.000100" to "1800000002.000100"))
    settings.writeState(moved)
    assertEquals(moved, settings.readState("C0CANAL"))
    assertEquals("1800000009.000100", settings.cursor())
    // Another conversation never inherits it.
    assertEquals("C0OTRO", settings.readState("C0OTRO").channel)
    assertTrue(settings.readState("C0OTRO").threads.isEmpty())
  }

  @Test fun `changing the conversation restarts the cursor and forgets the old state`() {
    val settings = DotSlackSettings(app)
    settings.saveConfig(config, now = 1_800_000_000_000L)
    settings.writeState(DotReadState("C0CANAL", "1800000005.000100", threads = mapOf("1800000001.000100" to "1800000002.000100")))
    settings.saveConfig(config.copy(agentChannelId = null), now = 1_800_000_100_000L)
    val state = settings.readState("D0DM")
    assertEquals(SlackText.ts(1_800_000_100_000L), state.cursor)
    assertTrue(state.threads.isEmpty())
  }

  @Test fun `an outbox file of 1_69 still loads and its items go to the configured conversation`() {
    val old = JSONArray().put(JSONObject().put("id", "viejo").put("kind", "REQUEST").put("text", "hola").put("file", JSONObject.NULL)
      .put("file_name", JSONObject.NULL).put("mime", JSONObject.NULL).put("thread_ts", JSONObject.NULL).put("created_at", 1L)
      .put("attempts", 0).put("state", "PENDING").put("next_at", 1L).put("uncertain", false).put("sent_parts", 0)
      .put("error", JSONObject.NULL).put("ts", JSONObject.NULL).put("log_message", JSONObject.NULL))
    File(app.noBackupFilesDir, "dot-outbox.json").writeText(old.toString())
    val item = DotOutbox.items(app).single()
    assertEquals("viejo", item.id)
    assertNull(item.channelId)
    assertEquals("C0CANAL", DotOutboxPolicy.destination(item, config))
  }

  @Test fun `a new send is bound to the configured destination, a reply to its thread's conversation`() {
    DotSlackSettings(app).saveConfig(config)
    val request = DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, "prendé la luz")
    assertNotNull(request)
    assertEquals(Triple("T0TEAM", "C0CANAL", "U0DOT"), Triple(request!!.teamId, request.channelId, request.agentId))
    val ack = DotOutbox.enqueue(app, DotOutboxItem.Kind.ACK, "listo", threadTs = "1800000000.000100", channel = "C0CANAL")
    assertEquals("C0CANAL", ack?.channelId)
    assertEquals(listOf(request.id, ack!!.id), DotOutbox.pending(app).map { it.id })
  }

  @Test fun `a full outbox refuses the new send and keeps every pending one`() {
    DotSlackSettings(app).saveConfig(config)
    val ids = (0 until 100).map { DotOutbox.enqueue(app, DotOutboxItem.Kind.INFO, "aviso $it")!!.id }
    assertNull(DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, "uno más"))
    assertEquals(ids, DotOutbox.pending(app).map { it.id })
  }

  /** Fase 6: sends from many threads at once lose none and never pass the limit; each refused one is told so. */
  @Test fun `concurrent sends keep every accepted one and the limit holds`() {
    DotSlackSettings(app).saveConfig(config)
    val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
    try {
      val barrier = java.util.concurrent.CyclicBarrier(8)
      val results = (0 until 8).map { t ->
        pool.submit<List<String?>> {
          barrier.await(10, java.util.concurrent.TimeUnit.SECONDS)
          (0 until 20).map { i -> DotOutbox.enqueue(app, DotOutboxItem.Kind.INFO, "aviso $t-$i")?.id }
        }
      }.flatMap { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
      val accepted = results.filterNotNull()
      assertEquals(100, accepted.size)
      assertEquals(60, results.count { it == null })
      assertEquals(accepted.toSet(), DotOutbox.pending(app).map { it.id }.toSet())
    } finally { pool.shutdownNow() }
  }

  /** 2026-12 audit: a read that fails (not a damaged file) refuses the new send instead of keeping only it. */
  @Test fun `an outbox that cannot be read refuses the new send and keeps the pending ones with their files`() {
    DotSlackSettings(app).saveConfig(config)
    val source = File(app.cacheDir, "captura.png").apply { writeText("png") }
    val kept = DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, "revisá esto", source, mimeType = "image/png")!!
    val record = File(app.noBackupFilesDir, "dot-outbox.json")
    val saved = File(app.cacheDir, "dot-outbox.json")
    assertTrue(record.renameTo(saved))
    assertTrue(record.mkdir()) // exists but cannot be read as a file

    assertNull(DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, "otro pedido"))
    assertTrue(File(kept.file!!).isFile)

    assertTrue(record.delete())
    assertTrue(saved.renameTo(record))
    assertEquals(listOf(kept.id), DotOutbox.pending(app).map { it.id })
  }

  @Test fun `a damaged send keeps its attachment and never takes the healthy ones with it`() {
    val file = File(app.noBackupFilesDir, "dot-outbox.json")
    val folder = File(app.noBackupFilesDir, "dot-outbox")
    fun attachment(name: String) = File(folder, name).apply { folder.mkdirs(); writeText(name) }
    fun item(id: String) = DotOutboxItem(id, DotOutboxItem.Kind.FILE, "mirá $id", attachment("$id.jpg").absolutePath, "$id.jpg", "image/jpeg",
      null, System.currentTimeMillis())
    // One damaged record whose id reads, at the beginning, in the middle and at the end; then one without an id.
    for ((case, at) in listOf("inicio" to 0, "medio" to 1, "final" to 2, "sin id" to 1)) {
      wipe(app.noBackupFilesDir)
      val healthy = listOf(item("sano1"), item("sano2"))
      val broken = item("roto").json().put("state", "NO_EXISTE").apply { if (case == "sin id") remove("id") }
      attachment("roto-comentario.txt")
      file.writeText(JSONArray(healthy.map { it.json() }.toMutableList().apply { add(at, broken) }).toString())
      val original = file.readText()
      assertEquals(case, listOf("sano1", "sano2"), DotOutbox.items(app).map { it.id })
      val sent = DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, "otro pedido")!!
      // Each healthy send is there once, and the damaged one is not sent again.
      assertEquals(case, listOf("sano1", "sano2", sent.id), DotOutbox.items(app).map { it.id })
      // Later writes keep the attachment too.
      DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, "y otro")
      assertEquals(case, setOf("sano1.jpg", "sano2.jpg", "roto.jpg", "roto-comentario.txt"), folder.list()!!.toSet())
      val copy = app.noBackupFilesDir.listFiles()!!.single { it.name.startsWith("dot-outbox.json.ilegible-") }
      assertEquals(case, original, copy.readText())
    }
  }

  @Test fun `an outbox that cannot be read refuses the change and deletes no attachment`() {
    File(app.noBackupFilesDir, "dot-outbox.json").mkdirs()
    val kept = File(app.noBackupFilesDir, "dot-outbox/sano.jpg").apply { parentFile!!.mkdirs(); writeText("foto") }
    assertNull(DotOutbox.enqueue(app, DotOutboxItem.Kind.REQUEST, "hola"))
    assertTrue(kept.exists())
  }
}
