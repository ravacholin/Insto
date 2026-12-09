package com.example

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import com.example.phone.GeminiSettings
import com.example.ui.MainViewModel
import java.io.File
import kotlinx.coroutines.Dispatchers
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The panel shows the same Gemini state whether the process cache was computed yet or not. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [33])
class GeminiPanelCacheTest {
  private val app: Application get() = ApplicationProvider.getApplicationContext()

  @After fun reset() { GeminiSettings.Cache.reset() }

  private fun panelGemini(): Pair<Boolean, Boolean> {
    val vm = MainViewModel(app, audioDispatcher = Dispatchers.Unconfined)
    try {
      vm.prepareFloatingAssistant()
      return vm.floatingAssistant.value.let { it.geminiConfigured to it.geminiEnabled }
    } finally { vm.dismissFloatingAssistant() }
  }

  private fun bothWays(): Pair<Boolean, Boolean> {
    GeminiSettings.Cache.reset()
    val uncomputed = panelGemini()
    GeminiSettings(app).warmCache()
    assertEquals("Uncomputed and computed cache agree", uncomputed, panelGemini())
    return uncomputed
  }

  @Test fun theSwitchAloneNeverShowsGeminiAsConfigured() {
    assertEquals(false to false, bothWays())
    GeminiSettings(app).setEnabled(true)
    assertEquals(false to false, bothWays())
    File(app.noBackupFilesDir, "gemini-key.enc").writeBytes(byteArrayOf(9, 9, 9)) // Unreadable key.
    assertEquals(false to false, bothWays())
    GeminiSettings(app).clear()
    assertEquals(false to false, bothWays())
  }
}
