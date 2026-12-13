package com.example.phone

import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PendingRequestStoreTest {
  @get:Rule val temporary = TemporaryFolder()

  @Test fun twoSurfacesCanClaimAnOfflineRequestOnlyOnce() = runBlocking {
    val stored = temporary.newFolder()
    val working = temporary.newFolder()
    val first = PendingRequestStore(stored)
    val second = PendingRequestStore(stored)
    val audio = File(temporary.root, "clip.m4a").apply { writeText("clip") }
    val request = requireNotNull(first.add(audio, "audio/mp4", null, "Sin conexión"))
    val claims = listOf(first, second).map { store ->
      async(Dispatchers.IO) { store.takeForRun(request.id, working) }
    }.awaitAll()
    val (_, copy) = claims.filterNotNull().single()
    assertEquals("clip", copy?.readText())
    assertTrue(first.list().isEmpty())
  }

  @Test fun invalidatedRequestKeepsItsStoredAudioAndDiscardsTheStagingCopy() {
    val store = PendingRequestStore(temporary.newFolder())
    val working = temporary.newFolder()
    val audio = File(temporary.root, "invalidated.m4a").apply { writeText("retained") }
    val request = requireNotNull(store.add(audio, "audio/mp4", null, "Sin conexión"))

    assertNull(store.takeForRun(request.id, working) { false })
    assertEquals(request, store.list().single())
    assertEquals("retained", store.audioOf(request)?.readText())
    assertTrue(working.listFiles().orEmpty().isEmpty())
  }

  @Test fun aClaimReturnedAfterClosingKeepsItsOriginalIdentityAndBytes() {
    val store = PendingRequestStore(temporary.newFolder())
    val working = temporary.newFolder()
    val audio = File(temporary.root, "returned.m4a").apply { writeText("retained") }
    val request = requireNotNull(store.add(audio, "audio/mp4", null, "Sin conexión"))
    val (claimed, copy) = requireNotNull(store.takeForRun(request.id, working))
    assertTrue(store.list().isEmpty())

    assertTrue(store.restoreForRun(claimed, copy))
    assertTrue(store.restoreForRun(claimed, copy))
    assertEquals(request, store.list().single())
    assertEquals("retained", store.audioOf(request)?.readText())
  }
}
