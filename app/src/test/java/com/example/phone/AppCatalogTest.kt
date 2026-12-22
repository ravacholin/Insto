package com.example.phone

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The one list of installed apps of the process. */
class AppCatalogTest {
  private val spotify = AppOption("Spotify", "com.spotify.music")
  private val maps = AppOption("Maps", "com.google.android.apps.maps")

  @Test fun twoConsumersShareOneReading() = runTest {
    val reads = AtomicInteger()
    val catalog = AppCatalog { reads.incrementAndGet(); listOf(spotify) }
    val io = StandardTestDispatcher(testScheduler)
    assertNull(catalog.ready())
    val interpretation = async { catalog.await(io) }
    val execution = async { catalog.await(io) }
    assertEquals(listOf(spotify), interpretation.await())
    assertEquals(listOf(spotify), execution.await())
    assertEquals(listOf(spotify), catalog.load())
    assertEquals(1, reads.get())
  }

  @Test fun aChangeMakesItReadAgainOnce() {
    var installed = listOf(spotify)
    val reads = AtomicInteger()
    val catalog = AppCatalog { reads.incrementAndGet(); installed }
    catalog.load()
    installed = listOf(spotify, maps)
    catalog.invalidate()
    assertNull(catalog.ready())
    // Whoever cannot wait still has the previous list.
    assertEquals(listOf(spotify), catalog.latest())
    assertEquals(installed, catalog.load())
    assertEquals(installed, catalog.ready())
    assertEquals(2, reads.get())
  }

  @Test fun aChangeDuringAReadingDiscardsIt() {
    val reading = CountDownLatch(1)
    val changed = CountDownLatch(1)
    val reads = AtomicInteger()
    val catalog = AppCatalog {
      if (reads.incrementAndGet() == 1) {
        reading.countDown()
        check(changed.await(10, TimeUnit.SECONDS))
        listOf(spotify)
      } else listOf(spotify, maps)
    }
    var loaded: List<AppOption>? = null
    val worker = thread { loaded = catalog.load() }
    assertTrue(reading.await(10, TimeUnit.SECONDS))
    // Not blocked by the reading under way: this runs on the main thread.
    catalog.invalidate()
    changed.countDown()
    worker.join(10_000)
    assertEquals(listOf(spotify, maps), loaded)
    assertEquals(listOf(spotify, maps), catalog.ready())
    assertEquals(2, reads.get())
  }

  @Test fun aFailedReadingLeavesNothingAsReady() {
    val catalog = AppCatalog { error("package manager died") }
    assertTrue(runCatching { catalog.load() }.isFailure)
    assertNull(catalog.ready())
  }
}
