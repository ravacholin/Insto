package com.example

import com.example.data.RetiredPreferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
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
  fun `the retired settings' keys go and every other setting stays`() {
    val pill = stringPreferencesKey("floating_pill_mode")
    val hold = booleanPreferencesKey("confirm_hold")
    val contact = stringPreferencesKey("contact_phone")
    val old = mutablePreferencesOf(
      booleanPreferencesKey("car_bt_auto_voice") to true,
      booleanPreferencesKey("boomerang_return") to true, booleanPreferencesKey("night_window_enabled") to true,
      intPreferencesKey("night_start_hour") to 22, intPreferencesKey("night_end_hour") to 6,
      stringPreferencesKey("activation_mode") to "INSTANT_OPEN_CHAT", stringPreferencesKey("voice_recording_mode") to "AUDIO_FILE_AUTO_SEND",
      stringPreferencesKey("driving_contact_name") to "Ana",
      stringPreferencesKey("driving_contact_phone") to "+5491100000000",
      pill to "CAR_OR_BLUETOOTH_ONLY", hold to false, contact to "+15550001111",
    )
    assertTrue(RetiredPreferences.needed(old))
    val migrated = RetiredPreferences.apply(old)
    assertEquals(setOf("floating_pill_mode", "confirm_hold", "contact_phone"), migrated.asMap().keys.map { it.name }.toSet())
    assertEquals("OFF", migrated[pill])
    assertEquals(false, migrated[hold])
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
