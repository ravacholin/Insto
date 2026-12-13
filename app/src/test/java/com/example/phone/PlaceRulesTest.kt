package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Recordame … cuando llegue a casa» (1.39.0): the phrases and arriving or leaving by wifi, with an injected clock. */
class PlaceRulesTest {
  private fun create(text: String) = UserReminderParser.parse(text) as? UserReminderRequest.Create

  @Test fun `arrive, leave and be at a place`() {
    assertEquals(listOf(PlaceRules.arrive(Place.HOME)), create("Recordame sacar la ropa cuando llegue a casa")?.draft?.conditions)
    assertEquals(listOf(PlaceRules.leave(Place.WORK)), create("Recordame comprar pan cuando salga del trabajo")?.draft?.conditions)
    assertEquals(listOf(PlaceRules.presence(Place.HOME)), create("Recordame regar las plantas cuando esté en casa")?.draft?.conditions)
    assertEquals(listOf(PlaceRules.leave(Place.HOME)), create("Avisame cuando salga de casa")?.draft?.conditions)
  }

  @Test fun `places combine with y, three conditions at most`() {
    val draft = create("Recordame cargar el auto cuando llegue a casa y la batería baje del 20")!!.draft
    assertEquals(2, draft.conditions.size)
    assertTrue(UserReminderParser.parse("Recordame algo cuando llegue a casa y desbloquee el teléfono y me ponga los auriculares y tenga wifi")
      is UserReminderRequest.Unclear)
  }

  @Test fun `the rule's line reads back only for the person, never for Instinct`() {
    val draft = create("Recordame sacar la ropa cuando llegue a casa")!!.draft
    val spec = draft.spec()!!
    assertTrue(spec.line, spec.line.contains("llegada a casa"))
    assertEquals(spec, ContextRuleSpec.parse(spec.line, allowPlace = true))
    assertNull(ContextRuleSpec.parse(spec.line))
    assertNull(ContextRuleSpec.parse("cuando en casa: avisarme hola"))
  }

  @Test fun `the confirmation names how it will be known`() {
    val draft = create("Recordame sacar la ropa cuando llegue a casa")!!.draft
      .copy(placeSources = mapOf(Place.HOME.code to PlaceRules.source(Place.HOME, wifi = true)))
    assertTrue(draft.confirmation(0L).contains("llegues a casa (wifi de casa)"))
  }

  @Test fun `arriving is at once, leaving after three minutes without the wifi`() {
    val t0 = 1_000_000_000L
    var state = PlaceRules.step(null, connected = false, now = t0)
    assertFalse(PlaceRules.present(state, t0))
    state = PlaceRules.step(state, connected = true, now = t0 + 60_000)
    assertTrue(PlaceRules.present(state, t0 + 60_000))
    state = PlaceRules.step(state, connected = false, now = t0 + 600_000)
    assertTrue(PlaceRules.present(state, t0 + 600_000 + 2 * 60_000))
    assertEquals(t0 + 600_000 + PlaceRules.LEAVE_MARGIN_MILLIS, PlaceRules.nextCheck(state, t0 + 600_000 + 60_000))
    assertFalse(PlaceRules.present(state, t0 + 600_000 + PlaceRules.LEAVE_MARGIN_MILLIS))
    assertNull(PlaceRules.nextCheck(state, t0 + 600_000 + PlaceRules.LEAVE_MARGIN_MILLIS))
  }

  @Test fun `a wifi name Android hides is unknown, never a departure`() {
    assertEquals(true, PlaceRules.onSavedWifi(onWifi = true, ssid = "Casa", saved = "Casa"))
    assertEquals(false, PlaceRules.onSavedWifi(onWifi = true, ssid = "Bar", saved = "Casa"))
    assertEquals(false, PlaceRules.onSavedWifi(onWifi = false, ssid = null, saved = "Casa"))
    assertNull(PlaceRules.onSavedWifi(onWifi = true, ssid = null, saved = "Casa"))
    assertNull(PlaceRules.onSavedWifi(onWifi = null, ssid = null, saved = "Casa"))
  }

  @Test fun `a short drop of the wifi is not leaving`() {
    val t0 = 1_000_000_000L
    var state = PlaceRules.step(PlaceRules.WifiState(true, t0), connected = false, now = t0 + 1_000)
    state = PlaceRules.step(state, connected = true, now = t0 + 61_000)
    assertTrue(PlaceRules.present(state, t0 + 10 * 60_000))
  }

  @Test fun `conditions match the snapshot of places`() {
    val home = ContextSnapshot(places = mapOf(Place.HOME.code to true))
    assertEquals(true, PlaceRules.arrive(Place.HOME).matches(home))
    assertEquals(false, PlaceRules.leave(Place.HOME).matches(home))
    assertEquals(true, PlaceRules.presence(Place.HOME).matches(home))
    assertNull(PlaceRules.arrive(Place.WORK).matches(home))
    assertEquals("Wifi Casa", PlaceRules.ssid("\"Wifi Casa\""))
    assertNull(PlaceRules.ssid("<unknown ssid>"))
  }
}
