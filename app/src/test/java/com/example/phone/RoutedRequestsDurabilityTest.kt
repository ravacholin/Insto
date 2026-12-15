package com.example.phone

import java.io.File
import java.io.IOException
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 2026-12 audit: the activity record is never erased by a read it could not make. A damaged file is set aside and its
 * previous copy recovered; a read that fails leaves the file as it was instead of saving only the change. No Android.
 */
class RoutedRequestsDurabilityTest {
  private val now = 1_000_000L
  private fun entry(id: String) = RoutedRequest.of(id, "Revisá los PR de Insto $id", Destination.DOT,
    DestinationBasis.DECISIONS, now, RouteState.DELIVERED)

  @Test fun `a damaged record comes back from its previous copy and the next request is added to it`() {
    val file = File(Files.createTempDirectory("insto-routed").toFile(), "routed-requests.json")
    val log = RoutedRequests(RoutedRequests.fileStorage(file)) { now }
    log.record(entry("a"))
    log.record(entry("b"))
    // Damage after the last save: «.anterior» still holds the record with «a».
    file.writeText("{\"entries\": [ {\"id\"")

    log.record(entry("c"))

    assertEquals(listOf("a", "c"), log.list().map { it.id })
    assertTrue("the damaged copy is kept aside", file.parentFile!!.listFiles()!!.any { it.name.contains(".ilegible-") })
  }

  @Test fun `a record that cannot be read is not overwritten with only the change`() {
    var stored: String? = null
    var unreadable = false
    val storage = object : RoutedRequests.Storage {
      override fun read(): String? = if (unreadable) null else stored
      override fun readForUpdate(): String? = if (unreadable) throw IOException("lectura fallida") else stored
      override fun write(value: String) { stored = value }
    }
    val log = RoutedRequests(storage) { now }
    log.record(entry("a"))
    log.record(entry("b"))
    val before = stored

    unreadable = true
    log.record(entry("c"))
    assertTrue("nothing was moved", !log.update("a", RouteState.ANSWERED))
    assertEquals(before, stored)

    unreadable = false
    assertEquals(listOf("a", "b"), log.list().map { it.id })
    assertNull(log.get("c"))
  }
}
