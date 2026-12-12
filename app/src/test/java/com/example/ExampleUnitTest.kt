package com.example

import com.example.context.ContextRoutingEngine
import com.example.data.AssistantActivationMode
import com.example.data.AssistantPreferences
import com.example.data.ContextRuleConfig
import com.example.data.PinnedContact
import com.example.data.RetiredPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import com.example.whatsapp.PhoneNumberUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

  @Test
  fun `phone number normalization strips punctuation and 00 prefix`() {
    assertEquals("15550192834", PhoneNumberUtils.normalizeDigits("+1 (555) 019-2834"))
    assertEquals("393401234567", PhoneNumberUtils.normalizeDigits("0039 340 123 4567"))
  }

  @Test
  fun `whatsapp jid and direct scheme url validation`() {
    assertEquals("15550192834@s.whatsapp.net", PhoneNumberUtils.toWhatsAppJid("+1 555 019 2834"))
    assertEquals(
      "whatsapp://send?phone=15550192834",
      PhoneNumberUtils.toWhatsAppDirectSchemeUrl("+1 555 019 2834"),
    )
    assertEquals(
      "https://wa.me/15550192834",
      PhoneNumberUtils.toWhatsAppChatUrl("+1 555 019 2834"),
    )
    assertTrue(PhoneNumberUtils.isValidPhoneNumber("+15550192834"))
    assertFalse(PhoneNumberUtils.isValidPhoneNumber("123"))
    assertNull(PhoneNumberUtils.toWhatsAppJid("123"))
  }

  @Test
  fun `hour window handles overnight and daytime spans`() {
    assertTrue(ContextRoutingEngine.isWithinHourWindow(hour = 22, startHour = 21, endHour = 7))
    assertTrue(ContextRoutingEngine.isWithinHourWindow(hour = 3, startHour = 21, endHour = 7))
    assertFalse(ContextRoutingEngine.isWithinHourWindow(hour = 12, startHour = 21, endHour = 7))
    assertTrue(ContextRoutingEngine.isWithinHourWindow(hour = 10, startHour = 9, endHour = 17))
    assertFalse(ContextRoutingEngine.isWithinHourWindow(hour = 17, startHour = 9, endHour = 17))
  }

  @Test
  fun `the route follows only the night window, never a car or Bluetooth device`() {
    val prefs = AssistantPreferences(
      pinnedContact = PinnedContact("Alex", "+15550001111"),
      activationMode = AssistantActivationMode.INSTANT_OPEN_CHAT,
      contextRule = ContextRuleConfig(nightWindowEnabled = true, nightStartHour = 21, nightEndHour = 7),
    )
    val night = ContextRoutingEngine.resolveRoute(prefs, hourOfDay = 23)
    assertEquals(AssistantActivationMode.INSTANT_RECORD_AUDIO, night.activationMode)
    assertEquals("Night Window · Voice", night.activeContextLabel)
    val day = ContextRoutingEngine.resolveRoute(prefs, hourOfDay = 14)
    assertEquals(AssistantActivationMode.INSTANT_OPEN_CHAT, day.activationMode)
    assertNull(day.activeContextLabel)
    val off = ContextRoutingEngine.resolveRoute(prefs.copy(contextRule = ContextRuleConfig()), hourOfDay = 23)
    assertEquals(AssistantActivationMode.INSTANT_OPEN_CHAT, off.activationMode)
  }

  @Test
  fun `the driving mode's keys go and every other setting stays`() {
    val pill = stringPreferencesKey("floating_pill_mode")
    val night = booleanPreferencesKey("night_window_enabled")
    val contact = stringPreferencesKey("contact_phone")
    val old = mutablePreferencesOf(
      booleanPreferencesKey("car_bt_auto_voice") to true,
      stringPreferencesKey("driving_contact_name") to "Ana",
      stringPreferencesKey("driving_contact_phone") to "+5491100000000",
      pill to "CAR_OR_BLUETOOTH_ONLY", night to true, contact to "+15550001111",
    )
    assertTrue(RetiredPreferences.needed(old))
    val migrated = RetiredPreferences.apply(old)
    assertEquals(setOf("floating_pill_mode", "night_window_enabled", "contact_phone"), migrated.asMap().keys.map { it.name }.toSet())
    assertEquals("OFF", migrated[pill])
    assertEquals(true, migrated[night])
    assertEquals("+15550001111", migrated[contact])
    // Idempotent: a second pass changes nothing and is not even needed.
    assertFalse(RetiredPreferences.needed(migrated))
    assertEquals(migrated, RetiredPreferences.apply(migrated))
    // Another pill mode is never touched.
    val always = mutablePreferencesOf(pill to "ALWAYS_ON")
    assertFalse(RetiredPreferences.needed(always))
    assertEquals("ALWAYS_ON", RetiredPreferences.apply(always)[pill])
  }
}
