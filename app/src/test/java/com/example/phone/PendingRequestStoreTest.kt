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

  /** 2026-12 audit: a read that fails (not a damaged file) neither drops the other requests nor deletes their audio. */
  @Test fun aRecordThatCannotBeReadKeepsItsRequestsAndTheirAudio() {
    val dir = temporary.newFolder()
    val store = PendingRequestStore(dir)
    val audio = File(temporary.root, "kept.m4a").apply { writeText("kept") }
    val request = requireNotNull(store.add(audio, "audio/mp4", null, "Sin conexión"))
    val record = File(dir, PendingRequestStore.FILE)
    val saved = File(temporary.root, "saved.json")
    assertTrue(record.renameTo(saved))
    assertTrue(record.mkdir()) // exists but cannot be read as a file

    assertTrue(store.list().isEmpty())
    assertNull(store.add(null, null, "Mandale a Dot el resumen", "Sin conexión"))
    assertEquals("kept", store.audioOf(request)?.readText())

    assertTrue(record.delete())
    assertTrue(saved.renameTo(record))
    assertEquals(request, store.list().single())
  }
}
