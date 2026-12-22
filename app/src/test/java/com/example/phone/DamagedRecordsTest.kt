package com.example.phone

import java.io.File
import java.nio.file.Files
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 1.90.0: one record that no longer reads does not take the healthy ones with it. The followed requests
 * (`dot-tracking.json`) and the log's outbox (`instinct-outbox.json`); the sends to the agent, which need Android, are
 * in [DotSlackPersistenceFlowTest].
 */
class DamagedRecordsTest {
  private val dir: File = Files.createTempDirectory("insto-damaged").toFile()
  private val now = 1_800_000_000_000L

  @Before fun setUp() { DataIntegrity.reset() }
  @After fun tearDown() { DataIntegrity.reset(); dir.deleteRecursively() }

  private fun copies(file: File) = file.parentFile!!.listFiles { f -> f.name.startsWith(file.name + ".ilegible-") }!!.toList()

  /** [healthy] with [bad] at the beginning, in the middle and at the end. */
  private fun placed(healthy: List<JSONObject>, bad: Any): Map<String, JSONArray> = listOf("inicio" to 0, "medio" to 1, "final" to healthy.size)
    .associate { (name, at) -> name to JSONArray(healthy.toMutableList<Any>().apply { add(at, bad) }) }

  private fun tracked(id: String) = DotTrackedRequest(id, "pedido $id", now - 1_000, DotOutboxItem.State.SENT)
  private fun event(id: String) = InstinctLogEvent(id, "2026-12-22T10:00:00-03:00", "prueba", "orden", "detalle", "", "")

  @Test fun `a damaged followed request is left out by itself, wherever it is`() {
    val healthy = listOf(tracked("a"), tracked("b"))
    for ((place, array) in placed(healthy.map { it.json() }, tracked("roto").json().put("outbox", "NO_EXISTE"))) {
      val file = File(dir, "$place/dot-tracking.json").apply { parentFile!!.mkdirs(); writeText(array.toString()) }
      val original = file.readBytes()
      val tracker = DotRequestTracker(file) { now }
      repeat(3) { assertEquals(place, listOf("a", "b"), tracker.list().map { it.id }) }
      tracker.archive("a")
      assertEquals(place, listOf(true, false), tracker.list().sortedBy { it.id }.map { it.archived })
      // The original was kept once, before the rewrite, and noted once without any of its content.
      assertArrayEquals(place, original, copies(file).single().readBytes())
      val noted = DataIntegrity.events().filter { it.file == "dot-tracking.json" }
      assertEquals(place, listOf(DataIntegrity.Kind.PARTIAL), noted.map { it.kind })
      assertEquals(place, "Se dejó de lado una parte dañada (el seguimiento de pedidos): lo demás sigue y se guardó una copia",
        DataIntegrity.sentence(noted.single()))
      DataIntegrity.reset()
    }
  }

  @Test fun `a damaged log event is left out by itself, wherever it is`() {
    val healthy = listOf(event("a"), event("b"))
    for ((place, array) in placed(healthy.map { it.json() }, JSONObject().put("id", "roto"))) {
      val file = File(dir, "$place/${InstinctLogOutbox.FILE}").apply {
        parentFile!!.mkdirs(); writeText(JSONObject().put("dropped", 3).put("events", array).toString())
      }
      val original = file.readBytes()
      val box = InstinctLogOutbox(file)
      assertEquals(place, listOf("a", "b"), box.batch().map { it.id })
      assertEquals(place, 3, box.dropped())
      box.add(listOf(event("c")))
      assertEquals(place, listOf("a", "b", "c"), InstinctLogOutbox(file).batch().map { it.id })
      assertArrayEquals(place, original, copies(file).single().readBytes())
    }
  }

  @Test fun `a list that cannot be read at all is set aside and its previous copy recovered, as before`() {
    val file = File(dir, "dot-tracking.json")
    val tracker = DotRequestTracker(file) { now }
    DurableFiles.writeAtomically(file, JSONArray(listOf(tracked("a").json())).toString())
    DurableFiles.writeAtomically(file, JSONArray(listOf(tracked("a").json(), tracked("b").json())).toString())
    file.writeText("[{\"id\":")
    assertEquals(listOf("a"), tracker.list().map { it.id })
    assertEquals("[{\"id\":", copies(file).single().readText())
  }

  @Test fun `a read error throws before a change and never reads as an empty list`() {
    // A directory in the file's place: it exists and cannot be read.
    val tracking = File(dir, "dot-tracking.json").apply { mkdirs() }
    assertTrue(runCatching { DotRequestTracker(tracking) { now }.archive("a") }.isFailure)
    val log = File(dir, InstinctLogOutbox.FILE).apply { mkdirs() }
    val error = runCatching { InstinctLogOutbox(log).add(listOf(event("a"))) }.exceptionOrNull()
    assertTrue("$error", error is java.io.IOException)
    assertTrue(tracking.isDirectory && log.isDirectory)
    assertFalse(dir.list()!!.any { ".ilegible-" in it })
  }
}
