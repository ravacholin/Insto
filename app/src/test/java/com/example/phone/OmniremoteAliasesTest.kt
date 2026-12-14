package com.example.phone

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import java.io.File
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Alias exclusivity against the devices Omniremote lists, and no loss of aliases when the file cannot be read. */
@RunWith(RobolectricTestRunner::class)
class OmniremoteAliasesTest {
  private val context: Context get() = ApplicationProvider.getApplicationContext()

  @Test fun anAliasLeftUnderAnIdOmniremoteNoLongerListsMovesToTheDeviceThatAsksForIt() {
    val aliases = OmniremoteAliases(context)
    // The iMac had id 7; removed and added again in Omniremote, it is now id 9 and id 7 no longer exists.
    aliases.save("omniremote:7", "iMac, compu")
    aliases.save("omniremote:5", "tele")
    val registered = mapOf("omniremote:9" to "iMac · Escritorio", "omniremote:5" to "TV · Living")

    assertEquals(listOf("iMac"), aliases.save("omniremote:9", "iMac", registered))

    val stored = OmniremoteAliases(context).read()
    assertEquals(listOf("iMac"), stored["omniremote:9"])
    // Only the colliding alias leaves the stale id; the rest and the registered devices are untouched.
    assertEquals(listOf("compu"), stored["omniremote:7"])
    assertEquals(listOf("tele"), stored["omniremote:5"])
  }

  @Test fun aRegisteredDeviceKeepsItsAliasAndTheRefusalNamesIt() {
    val aliases = OmniremoteAliases(context)
    aliases.save("omniremote:5", "tele")
    val registered = mapOf("omniremote:9" to "iMac", "omniremote:5" to "TV · Living")

    val refused = assertThrows(IllegalArgumentException::class.java) { aliases.save("omniremote:9", "Tele", registered) }
    assertTrue(refused.message.orEmpty(), refused.message.orEmpty().contains("«TV · Living»"))
    // Its own aliases never collide with themselves when it is edited.
    assertEquals(listOf("tele", "televisor"), aliases.save("omniremote:5", "tele, televisor", registered))
  }

  @Test fun withoutTheListEveryStoredIdStillCounts() {
    val aliases = OmniremoteAliases(context)
    aliases.save("omniremote:7", "iMac")
    assertThrows(IllegalArgumentException::class.java) { aliases.save("omniremote:9", "imac") }
    assertEquals(listOf("iMac"), aliases.read()["omniremote:7"])
  }

  @Test fun anUnreadableFileIsNeverReplacedBySavingOneDevice() {
    val file = File(context.noBackupFilesDir, "omniremote-aliases.json")
    file.writeText("{not json")

    assertThrows(IOException::class.java) { OmniremoteAliases(context).save("omniremote:9", "iMac") }
    assertEquals("{not json", file.readText())
  }
}
