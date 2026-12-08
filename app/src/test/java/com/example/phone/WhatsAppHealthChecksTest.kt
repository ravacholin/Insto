package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.assist.ScreenshotSettings
import com.example.data.AssistantPreferencesRepository
import com.example.testsupport.awaitCachedPreferences
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** WhatsApp and the screen capture to Instinct (1.35.0) are part of the general diagnosis. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppHealthChecksTest {
  private val app = ApplicationProvider.getApplicationContext<Context>()
  private val checks = WhatsAppHealthChecks(app).checks().associateBy { it.id }

  private fun code(id: String) = runBlocking { checks.getValue(id).probe().code }

  @Test fun `the general diagnosis covers WhatsApp and the screen capture`() {
    assertEquals(setOf("whatsapp.installed", "whatsapp.contact", "whatsapp.autosend", "screen.capture"), checks.keys)
    assertTrue(checks.values.all { it.effect == HealthEffect.READ_ONLY && it.label != it.id })
  }

  @Test fun `without WhatsApp, contact or accessibility each check says what is missing`() {
    runBlocking { AssistantPreferencesRepository(app).clearPinnedContact() }
    awaitCachedPreferences(app) { it.pinnedContact == null }
    assertEquals(HealthCode.CONFIG, code("whatsapp.installed"))
    assertEquals(HealthCode.CONFIG, code("whatsapp.contact"))
    assertEquals(HealthCode.PERMISSION, code("whatsapp.autosend"))
    assertEquals(HealthCode.PERMISSION, code("screen.capture"))
  }

  @Test fun `a configured contact is enough for the contact check`() {
    runBlocking { AssistantPreferencesRepository(app).savePinnedContact("Instinct", "+447700900123") }
    awaitCachedPreferences(app) { it.pinnedContact != null }
    assertEquals(HealthCode.PREFLIGHT, code("whatsapp.contact"))
  }

  // 1.53.0: «Desactivada por vos», neither a fault nor a notice.
  @Test fun `turning the automatic capture off reads as turned off, not as a fault`() {
    ScreenshotSettings(app).setEnabled(false)
    assertEquals(HealthCode.DISABLED, code("screen.capture"))
    assertFalse(HealthCode.DISABLED.state.isProblem)
  }

  @Config(sdk = [28])
  @Test fun `before Android 11 the capture is a device limit`() {
    assertEquals(HealthCode.UNSUPPORTED, code("screen.capture"))
  }
}
