package com.example.phone

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.After
import org.junit.Test

/** The shared per-file lock and the setting aside of unreadable files. No Android. */
class DurableFilesTest {
  private fun dir(): File = Files.createTempDirectory("insto-durable").toFile()

  @After fun restore() { DurableFiles.beforeCommit = null }

  @Test fun `a cut write leaves the previous content and a damaged file comes back from its previous copy`() {
    val file = File(dir(), "contact-memory.json")
    DurableFiles.writeAtomically(file, "[1]")
    DurableFiles.writeAtomically(file, "[1,2]")
    assertEquals("[1]", DurableFiles.previousOf(file).readText())
    // The power goes out after the bytes and before the commit: AtomicFile's failWrite keeps the file as it was.
    DurableFiles.beforeCommit = { throw java.io.IOException("corte") }
    assertTrue(runCatching { DurableFiles.writeAtomically(file, "[1,2,3]") }.isFailure)
    DurableFiles.beforeCommit = null
    assertEquals("[1,2]", file.readText())
    assertFalse(File(file.path + ".new").exists())
    // Now the file itself is damaged: it is set aside and the previous copy is read and put back.
    file.writeText("[1,2")
    val read = DurableFiles.readOrSetAside(file, emptyList<Int>()) { text -> org.json.JSONArray(text).let { a -> (0 until a.length()).map(a::getInt) } }
    assertEquals(listOf(1), read)
    assertEquals("[1]", file.readText())
    assertTrue(file.parentFile!!.list()!!.any { it.startsWith("contact-memory.json.ilegible-") })
    // A setting deleted on purpose does not come back from its copy.
    val flag = File(file.parentFile, "gemini-enabled")
    DurableFiles.writeSetting(flag, "true")
    DurableFiles.writeSetting(flag, "false")
    DurableFiles.writeSetting(flag, null)
    assertEquals(false, DurableFiles.readSetting(flag, false, DurableFiles::flag))
    assertFalse(flag.exists())
  }

  @Test fun `an unreadable file is set aside, not erased, and reads as empty`() {
    val file = File(dir(), "s.json").apply { writeText("{cortado") }
    val read = DurableFiles.readOrSetAside(file, emptyList<String>()) { error("no decodifica") }
    assertEquals(emptyList<String>(), read)
    assertFalse(file.exists())
    val aside = file.parentFile!!.listFiles()!!.single()
    assertTrue(aside.name.startsWith("s.json.ilegible-"))
    assertEquals("{cortado", aside.readText())
  }

  @Test fun `only the last two unreadable copies are kept`() {
    val d = dir()
    val file = File(d, "s.json")
    listOf(1L, 2L, 3L).forEach { t -> file.writeText("x$t"); DurableFiles.setAside(file, now = t) }
    assertEquals(setOf("s.json.ilegible-2", "s.json.ilegible-3"), d.list()!!.toSet())
  }

  @Test fun `a missing file is empty and nothing is created`() {
    val d = dir()
    assertEquals(7, DurableFiles.readOrSetAside(File(d, "nada.json"), 7) { 0 })
    assertEquals(0, d.list()!!.size)
  }

  @Test fun `the schedule store keeps an unreadable file aside`() {
    val file = File(dir(), "instinct-scheduled.json").apply { writeText("[{\"id\":") }
    assertEquals(0, InstinctScheduleStore(file).read().size)
    assertTrue(file.parentFile!!.list()!!.any { it.startsWith("instinct-scheduled.json.ilegible-") })
  }

  @Test fun `stores built fresh at each call share one lock and lose no order`() {
    val now = 1_800_000_000_000L
    val file = File(dir(), "instinct-scheduled.json")
    val count = InstinctDeferral.MAX_SCHEDULED
    val pool = Executors.newFixedThreadPool(count)
    val start = CountDownLatch(1)
    repeat(count) { i ->
      pool.execute {
        start.await()
        // A new store per call, as InstinctScheduler.store(context) does.
        InstinctScheduleStore(file) { now }.add(ScheduledOrder("o$i", "en 5 minutos: x", "x", now + 300_000, "f$i", null, "l", now))
      }
    }
    start.countDown()
    pool.shutdown()
    assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
    assertEquals((0 until count).map { "o$it" }.toSet(), InstinctScheduleStore(file) { now }.pending().map { it.id }.toSet())
  }

  /** 2026-12 audit: the read before a write never turns a read error into «empty». */
  @Test fun `a read for update throws on a read error and recovers a damaged file`() {
    val d = dir()
    val folder = File(d, "carpeta.json").apply { mkdir() } // exists, cannot be read as a file
    assertTrue(runCatching { DurableFiles.readForUpdate(folder, 0) { it.length } }.exceptionOrNull() is java.io.IOException)
    assertTrue("nothing set aside for a read error", d.list()!!.none { it.contains(".ilegible-") })

    val file = File(d, "datos.json")
    DurableFiles.writeAtomically(file, "uno")
    DurableFiles.writeAtomically(file, "dos")
    file.writeText("dañado")
    assertEquals("uno", DurableFiles.readForUpdate(file, "") { require(it != "dañado"); it })
    assertEquals(9, DurableFiles.readForUpdate(File(d, "nada.json"), 9) { 0 })
  }

  @Test fun `an order added while the schedule cannot be read is refused and keeps the others`() {
    val now = 1_800_000_000_000L
    val d = dir()
    val file = File(d, "instinct-scheduled.json")
    val store = InstinctScheduleStore(file) { now }
    store.add(ScheduledOrder("a", "en 5 minutos: x", "x", now + 300_000, "f", null, "l", now))
    val saved = File(d, "guardado.json")
    assertTrue(file.renameTo(saved))
    assertTrue(file.mkdir())

    assertTrue(runCatching { store.add(ScheduledOrder("b", "en 5 minutos: y", "y", now + 300_000, "f", null, "l", now)) }.isFailure)

    assertTrue(file.delete())
    assertTrue(saved.renameTo(file))
    assertEquals(listOf("a"), store.pending().map { it.id })
  }
}
