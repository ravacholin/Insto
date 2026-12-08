package com.example.ui

import com.example.phone.HealthCode
import com.example.phone.InstinctCapabilities
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HealthFixesTest {
  private fun fix(id: String, code: HealthCode = HealthCode.PERMISSION, repairable: Boolean = false, sdk: Int = 36) =
    HealthFixes.fixFor(id, code, repairable, sdk)

  @Test fun permissionsAreAskedInPlace() {
    assertEquals(HealthFix.Permissions(listOf("android.permission.RECORD_AUDIO"), "el micrófono"), fix("microphone.permission"))
    assertEquals(HealthFix.Permissions(listOf(PanelErrors.CAMERA), "la cámara"), fix("torch"))
    assertEquals(listOf("android.permission.READ_CALENDAR", "android.permission.WRITE_CALENDAR"),
      (fix("calendar_create") as HealthFix.Permissions).permissions)
    assertTrue(fix("notifications.post", sdk = 33) is HealthFix.Permissions)
    // Before Android 13 notifications are not a runtime permission: their own page of Android.
    assertEquals(HealthFix.Android("notifications.post"), fix("notifications.post", sdk = 32))
  }

  @Test fun eachSpecialAccessOpensItsOwnScreen() {
    listOf("dnd_on", "dnd_off", "silent_on", "system.dnd").forEach { assertEquals(HealthFix.Panel(PanelFix.DndAccess), fix(it)) }
    listOf("insto_timer", "insto_alarm", "clock.insto", "system.exact_alarms").forEach {
      assertEquals("system.exact_alarms", (fix(it) as HealthFix.Android).target)
    }
    assertEquals(HealthFix.Panel(PanelFix.Accessibility), fix("whatsapp.autosend"))
    assertEquals(HealthFix.Panel(PanelFix.LocationAlways), fix("location.background", HealthCode.LIMITED))
  }

  @Test fun eachProviderOpensItsOwnKey() {
    assertEquals(HealthFix.Panel(PanelFix.ProviderKey(PanelFix.Provider.GEMINI)), fix("ai.gemini", HealthCode.CREDENTIAL_REJECTED))
    assertEquals(HealthFix.Panel(PanelFix.ProviderKey(PanelFix.Provider.GROQ)), fix("ai.transcription", HealthCode.CREDENTIAL_MISSING))
    assertEquals(HealthFix.Section("spotify", "Revisar en Ajustes"), fix("spotify.account", HealthCode.SCOPES))
    assertEquals("network", (fix("ai.gemini", HealthCode.OFFLINE) as HealthFix.Android).target)
  }

  @Test fun turnedOffLeadsToItsSectionAndPassingFailuresAreRepaired() {
    assertEquals(HealthFix.Section("proposals", "Activar en Ajustes"), fix("instinct.channel", HealthCode.DISABLED))
    assertEquals(HealthFix.Section("alarmvoice", "Activar en Ajustes"), fix("alarm.listening", HealthCode.DISABLED))
    assertEquals(HealthFix.Repair, fix("clock.insto", HealthCode.JOB_MISSING, repairable = true))
    assertNull(fix("microphone", HealthCode.VERIFIED))
    assertNull(fix("open_app", HealthCode.UNLOCK))
  }

  /** Every capability Instinct can order has a fix when Android denies it a permission. */
  @Test fun everyCapabilityHasAFixForAMissingPermission() {
    InstinctCapabilities.specs.keys.forEach { id -> assertTrue("Sin arreglo: $id", fix(id) != null) }
  }
}
