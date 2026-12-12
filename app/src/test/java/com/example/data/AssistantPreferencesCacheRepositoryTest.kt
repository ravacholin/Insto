package com.example.data

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.InstoApplication
import com.example.testsupport.awaitCachedPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class AssistantPreferencesCacheRepositoryTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  @Test fun applicationOwnsTheCacheAndItIsLoadedAtStartup() {
    val cache = AssistantPreferencesCache.of(app)
    assertSame((app as InstoApplication).preferencesCache, cache)
    assertTrue(cache.current != null)
  }

  @Test fun repositoryWritesReachTheCacheWithoutReadingDataStoreAgain() {
    val repository = AssistantPreferencesRepository(app)
    runBlocking(Dispatchers.IO) { repository.savePinnedContact("Instinct", "+447700900123") }
    assertEquals("Instinct", awaitCachedPreferences(app) { it.pinnedContact != null }.pinnedContact!!.displayName)
    runBlocking(Dispatchers.IO) { repository.setPreferredFlavor(WhatsAppFlavor.WHATSAPP_BUSINESS) }
    assertEquals(WhatsAppFlavor.WHATSAPP_BUSINESS,
      awaitCachedPreferences(app) { it.preferredFlavor == WhatsAppFlavor.WHATSAPP_BUSINESS }.preferredFlavor)
    runBlocking(Dispatchers.IO) { repository.clearPinnedContact(); repository.setPreferredFlavor(WhatsAppFlavor.AUTO) }
    awaitCachedPreferences(app) { it.pinnedContact == null && it.preferredFlavor == WhatsAppFlavor.AUTO }
  }
}
