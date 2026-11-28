package com.example.phone

import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The shared per-file lock and the setting aside of unreadable files. No Android. */
class DurableFilesTest {
  private fun dir(): File = Files.createTempDirectory("insto-durable").toFile()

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
}
