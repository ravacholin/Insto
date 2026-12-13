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

/** WhatsApp and the screen capture to the agent (1.35.0) are part of the general diagnosis; since 1.67.0 without the agent's
 * contact; since 1.80.0 with «Responder WhatsApp desde Insto». */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WhatsAppHealthChecksTest {
  private val app = ApplicationProvider.getApplicationContext<Context>()
  private val checks = WhatsAppHealthChecks(app).checks().associateBy { it.id }

  private fun code(id: String) = runBlocking { checks.getValue(id).probe().code }

  @Test fun `the general diagnosis covers WhatsApp and the screen capture`() {
    assertEquals(setOf("whatsapp.installed", "whatsapp.autosend", "whatsapp.reply", "screen.capture"), checks.keys)
    assertTrue(checks.values.all { it.effect == HealthEffect.READ_ONLY && it.label != it.id })
  }

  @Test fun `without WhatsApp or accessibility each check says what is missing`() {
    runBlocking { AssistantPreferencesRepository(app).clearPinnedContact() }
    awaitCachedPreferences(app) { it.pinnedContact == null }
    assertEquals(HealthCode.CONFIG, code("whatsapp.installed"))
    assertEquals(HealthCode.PERMISSION, code("whatsapp.autosend"))
    assertEquals(HealthCode.PERMISSION, code("screen.capture"))
  }

  // 1.53.0: «Desactivada por vos», neither a fault nor a notice.
  @Test fun `turning the automatic capture off reads as turned off, not as a fault`() {
    ScreenshotSettings(app).setEnabled(false)
    assertEquals(HealthCode.DISABLED, code("screen.capture"))
    assertFalse(HealthCode.DISABLED.state.isProblem)
  }

  // 1.58.0 raised minSdk to 33: every phone that runs Insto can capture the screen, so the oldest supported Android
  // reports what is missing (the permission), never a device limit. The Android 10 case no longer exists.
  @Config(sdk = [33])
  @Test fun `on the oldest supported Android the capture is never a device limit`() {
    assertEquals(HealthCode.PERMISSION, code("screen.capture"))
  }
}
