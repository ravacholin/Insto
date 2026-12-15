package com.example.speech

import java.io.File
import java.nio.file.Files
import java.security.InvalidKeyException
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Keystore is replaced by an injectable software key, so invalidation can be simulated on the JVM. */
class GroqKeyStoreTest {
  private val dir: File = Files.createTempDirectory("keys").toFile()
  private fun aes(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()
  private var key = aes()
  private var invalidated = false
  private val store = GroqKeyStore(dir, "groq") { if (invalidated) throw InvalidKeyException("Key permanently invalidated") else key }
  private val file get() = File(dir, "groq-key.enc")

  @After fun cleanUp() { com.example.phone.DurableFiles.beforeCommit = null; dir.deleteRecursively() }

  @Test fun distinguishesMissingPresentAndUnreadable() {
    assertEquals(StoredKey.Missing, store.read())
    store.save("  gsk_secret-value  ")
    assertEquals(StoredKey.Present("gsk_secret-value"), store.read())
    assertEquals("gsk_secret-value", store.readValue())

    invalidated = true // Android invalidated the Keystore key (lock screen removed, biometric change, restore).
    assertEquals(StoredKey.Unreadable, store.read())
    assertNull("An unreadable key is never usable", store.readValue())
    assertTrue("The ciphertext is kept; only reloading replaces it", file.exists())
  }

  @Test fun aReplacedKeystoreKeyOrDamagedFileIsUnreadableNotMissing() {
    store.save("gsk_one")
    key = aes()
    assertEquals(StoredKey.Unreadable, store.read())
    file.writeBytes(byteArrayOf(1, 2, 3))
    assertEquals(StoredKey.Unreadable, store.read())
    file.writeBytes(ByteArray(64) { it.toByte() })
    assertEquals(StoredKey.Unreadable, store.read())
  }

  @Test fun reloadingAfterUnreadableStoresAValidKeyAtomically() {
    store.save("gsk_old")
    invalidated = true
    assertEquals(StoredKey.Status.UNREADABLE, store.read().status)
    invalidated = false
    key = aes()
    store.save("gsk_new")
    assertEquals(StoredKey.Present("gsk_new"), store.read())
    assertFalse("The temporary file is renamed over the old one", File(dir, "groq-key.enc.tmp").exists())
    store.clear()
    assertEquals(StoredKey.Missing, store.read())
  }

  /** Fase 5: the save goes through DurableFiles (fsync, then rename); a cut save keeps the key that was there. */
  @Test fun aCutSaveKeepsThePreviousKeyAndLeavesNoCopy() {
    store.save("gsk_old")
    com.example.phone.DurableFiles.beforeCommit = { throw java.io.IOException("corte") }
    assertTrue(runCatching { store.save("gsk_new") }.isFailure)
    com.example.phone.DurableFiles.beforeCommit = null
    assertEquals(StoredKey.Present("gsk_old"), store.read())
    assertEquals("Only the key file: no temporary, no previous copy", listOf("groq-key.enc"), dir.list()!!.sorted())
  }

  @Test fun aTemporaryLeftByAnOlderSaveGoesWithTheNextSaveOrClear() {
    val legacy = File(dir, "groq-key.enc.tmp")
    store.save("gsk_one")
    legacy.writeBytes(file.readBytes())
    store.save("gsk_two")
    assertFalse(legacy.exists())
    legacy.writeBytes(file.readBytes())
    store.clear()
    assertFalse("A cleared key leaves no ciphertext behind", legacy.exists())
  }

  /** Fase 6: saves and reads from many threads (and two instances) never see a missing or unreadable key. */
  @Test fun concurrentSavesAndReadsAlwaysSeeAWholeKey() {
    val other = GroqKeyStore(dir, "groq") { key }
    val values = (0 until 8).map { "gsk_value-$it" }.toSet()
    store.save(values.first())
    val pool = java.util.concurrent.Executors.newFixedThreadPool(8)
    try {
      val writers = (0 until 2).map { w ->
        pool.submit { repeat(150) { i -> (if (w == 0) store else other).save(values.elementAt((i + w) % values.size)) } }
      }
      val readers = (0 until 6).map {
        pool.submit<List<StoredKey>> { (0 until 300).map { i -> (if (i % 2 == 0) store else other).read() } }
      }
      writers.forEach { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
      val seen = readers.flatMap { it.get(60, java.util.concurrent.TimeUnit.SECONDS) }
      val wrong = seen.filterNot { it is StoredKey.Present && it.value in values }
      assertTrue("Every read is one of the saved keys; got ${wrong.map { it.status }.distinct()}", wrong.isEmpty())
      assertEquals("Only the key file is left", listOf("groq-key.enc"), dir.list()!!.sorted())
    } finally { pool.shutdownNow() }
  }

  @Test fun theValueNeverAppearsInTextRepresentations() {
    store.save("gsk_do-not-print")
    val present = store.read()
    assertFalse(present.toString().contains("gsk_do-not-print"))
    assertFalse(StoredKey.Unreadable.toString().contains("gsk"))
    assertFalse(file.readText(Charsets.ISO_8859_1).contains("gsk_do-not-print"))
  }

  @Test fun theProcessMemoDecryptsOnceAndFollowsEveryChangeToTheFile() {
    var decryptions = 0
    val memoized = GroqKeyStore(dir, "gemini", memoize = true) { decryptions++; key }
    val other = GroqKeyStore(dir, "gemini", memoize = true) { decryptions++; key }
    val gemini = File(dir, "gemini-key.enc")
    memoized.save("AIza-one")
    decryptions = 0
    assertEquals("AIza-one", memoized.readValue())
    assertEquals("AIza-one", other.readValue())
    assertEquals("AIza-one", memoized.readValue())
    assertEquals("Every instance shares one decryption", 1, decryptions)

    other.save("AIza-two-longer")
    assertEquals("A save replaces the memo, even from another instance", "AIza-two-longer", memoized.readValue())

    gemini.writeBytes(ByteArray(64) { it.toByte() })
    assertEquals("A damaged file is decrypted again, never served from memory", StoredKey.Unreadable, memoized.read())

    memoized.save("AIza-three")
    other.clear()
    assertEquals(StoredKey.Missing, memoized.read())
  }
}
