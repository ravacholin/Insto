package com.example.speech

import com.example.phone.GeminiSettings
import java.io.File
import java.nio.file.Files
import java.security.InvalidKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * The process cache of [GeminiSettings] (a usable key, the switch): every write invalidates it, and an uncomputed
 * cache answers exactly like the computed one. The Keystore is a software key, so decryptions can be counted.
 */
class GeminiSettingsCacheTest {
  private val dir: File = Files.createTempDirectory("gemini").toFile()
  private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private var decryptions = 0
  private var invalidated = false
  private val keys = GroqKeyStore(dir, "gemini") {
    decryptions++
    if (invalidated) throw InvalidKeyException("invalidated") else key
  }
  private val settings = GeminiSettings(dir, keys)

  @Before fun reset() { GeminiSettings.Cache.reset() }
  @After fun cleanUp() { GeminiSettings.Cache.reset(); dir.deleteRecursively() }

  private fun answers() = listOf(settings.hasUsableKey(), settings.isEnabled(), settings.enabledFlag(), settings.shouldPromptSetup())

  @Test fun theWarmCacheAnswersWithoutTheKeystore() {
    settings.saveKey("AIza-secret")
    settings.warmCache()
    decryptions = 0
    repeat(3) { assertEquals(listOf(true, true, true, false), answers()) }
    assertEquals("Opening the panel three times decrypts nothing", 0, decryptions)
    assertEquals("The key itself is still decrypted when a request needs it", "AIza-secret", settings.readKey())
    assertEquals(1, decryptions)
  }

  @Test fun anUncomputedCacheGivesTheSameAnswersAsTheComputedOne() {
    val states = listOf<() -> Unit>(
      {}, { settings.saveKey("AIza-one") }, { settings.setEnabled(false) }, { settings.clear() },
      { settings.setEnabled(true) }, { settings.continueLocally() }, { settings.restoreKey("AIza-two") },
      { settings.setLocalChoice(false) }, { invalidated = true },
    )
    for (change in states) {
      change()
      GeminiSettings.Cache.reset()
      val synchronous = answers()
      settings.warmCache()
      // The damaged-Keystore case is read before warming: a cached «usable» never hides a key that broke before it.
      assertEquals(synchronous, answers())
    }
  }

  @Test fun everyWriteInvalidatesTheCache() {
    val writes = linkedMapOf<String, () -> Unit>(
      "saveKey" to { settings.saveKey("AIza-new") },
      "clear" to { settings.clear() },
      "restoreKey" to { settings.restoreKey("AIza-restored") },
      "setEnabled(false)" to { settings.setEnabled(false) },
      "setEnabled(true)" to { settings.setEnabled(true) },
      "setLocalChoice(true)" to { settings.setLocalChoice(true) },
      "setLocalChoice(false)" to { settings.setLocalChoice(false) },
      "continueLocally" to { settings.continueLocally() },
    )
    for ((name, write) in writes) {
      settings.warmCache()
      write()
      val afterWrite = answers()
      GeminiSettings.Cache.reset()
      assertEquals("$name must leave no stale cached answer", answers(), afterWrite)
    }
  }

  @Test fun saveAndClearAreSeenAtOnce() {
    settings.warmCache()
    assertTrue(settings.shouldPromptSetup())
    settings.saveKey("AIza-secret")
    assertTrue(settings.isEnabled())
    assertFalse(settings.shouldPromptSetup())
    settings.warmCache()
    settings.clear()
    assertFalse(settings.hasUsableKey())
    assertFalse(settings.isEnabled())
    assertTrue(settings.shouldPromptSetup())
  }

  @Test fun aComputationThatStartedBeforeAWriteIsDropped() {
    settings.saveKey("AIza-old")
    // The warm-up decrypts the old key, the user clears it meanwhile, then the warm-up would store «usable».
    val racing = GeminiSettings(dir, GroqKeyStore(dir, "gemini") { settings.clear(); key })
    GeminiSettings.Cache.reset()
    racing.warmCache()
    assertFalse("The stale result is discarded", settings.hasUsableKey())
    assertFalse(settings.isEnabled())
    assertTrue(settings.shouldPromptSetup())
  }

  @Test fun aFailedWriteStillInvalidates() {
    settings.warmCache()
    invalidated = true // Keystore unusable: saving fails.
    runCatching { settings.saveKey("AIza-x") }
    invalidated = false
    val afterFailure = answers()
    GeminiSettings.Cache.reset()
    assertEquals(answers(), afterFailure)
  }

  @Test fun existingInstallationsMoveToTheRecommendedModeKeepingKeyAndSwitch() {
    settings.saveKey("AIza-secret")
    settings.setEnabled(false)
    // An installation from before Decision 2 has no model file: it reads the recommended mode, nothing to re-enter.
    assertFalse(File(dir, "gemini-decisions-model").exists())
    assertEquals(com.example.phone.DecisionsModelMode.AUTO, settings.decisionsMode())
    assertEquals("AIza-secret", settings.readKey())
    assertFalse(settings.enabledFlag())
  }

  @Test fun theManualRollbackIsCachedInvalidatedAndSurvivesTheKeyBeingCleared() {
    settings.saveKey("AIza-secret")
    settings.warmCache()
    settings.setDecisionsMode(com.example.phone.DecisionsModelMode.DECISION_1)
    // The write invalidated the cache: the next request reads the new mode, no restart.
    assertEquals(com.example.phone.DecisionsModelMode.DECISION_1, settings.decisionsMode())
    settings.warmCache()
    decryptions = 0
    assertEquals(com.example.phone.DecisionsModelMode.DECISION_1, settings.decisionsMode())
    assertEquals(0, decryptions)
    settings.clear()
    assertEquals(com.example.phone.DecisionsModelMode.DECISION_1, settings.decisionsMode())
    settings.setDecisionsMode(com.example.phone.DecisionsModelMode.AUTO)
    assertFalse("Automático is the absence of the file", File(dir, "gemini-decisions-model").exists())
    // A damaged file is the recommended mode, never a crash.
    File(dir, "gemini-decisions-model").writeText("gemini-decision-9")
    GeminiSettings.Cache.reset()
    assertEquals(com.example.phone.DecisionsModelMode.AUTO, settings.decisionsMode())
  }
}
