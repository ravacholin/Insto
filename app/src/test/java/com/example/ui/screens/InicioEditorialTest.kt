package com.example.ui.screens

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Inicio Editorial and Carbon Interaction (1.78.0): density, a row's swipe and a sheet's drag. */
class InicioEditorialTest {
  @Test fun `the air closes as the page fills`() {
    assertEquals(40f, InicioDensity.sectionGap(4))
    assertEquals(40f, InicioDensity.sectionGap(InicioDensity.ROOMY))
    assertEquals(32f, InicioDensity.sectionGap(InicioDensity.ROOMY + 1))
    assertEquals(24f, InicioDensity.sectionGap(InicioDensity.DENSE + 1))
    assertEquals(12f, InicioDensity.rowGap(InicioDensity.DENSE))
    assertEquals(8f, InicioDensity.rowGap(InicioDensity.DENSE + 1))
  }

  @Test fun `a swipe follows the finger, then resists, and never passes the row`() {
    val width = 1000f
    assertEquals(-200f, swipeResist(0f, -200f, width))
    // From the free part into the held part: the rest counts a third and a bit.
    val crossing = swipeResist(-500f, -100f, width)
    assertEquals(-550f - 50f * SWIPE_RESIST, crossing, 1e-3f)
    // Already held: each pixel counts the resistance.
    assertEquals(-600f - 100f * SWIPE_RESIST, swipeResist(-600f, -100f, width), 1e-3f)
    assertEquals(-width, swipeResist(-990f, -5000f, width))
    // Never to the right of its place; nothing without a width.
    assertEquals(0f, swipeResist(-10f, 50f, width))
    assertEquals(0f, swipeResist(0f, -50f, 0f))
    // The discard line is inside the free part: reaching it never fights the finger.
    assertTrue(SWIPE_DISCARD < SWIPE_FREE)
  }

  @Test fun `a sheet goes down with the finger and resists going up`() {
    assertEquals(120f, PanelMotion.sheetDrag(100f, 20f, 30f))
    assertEquals(-10f * PanelMotion.SHEET_RESIST, PanelMotion.sheetDrag(0f, -10f, 30f), 1e-4f)
    // From below its rest, past it: only the part above the rest is resisted.
    assertEquals(-20f * PanelMotion.SHEET_RESIST, PanelMotion.sheetDrag(10f, -30f, 30f), 1e-4f)
    assertEquals(-30f, PanelMotion.sheetDrag(-29f, -400f, 30f))
    // Back down from above its rest, it follows the finger again.
    assertEquals(5f, PanelMotion.sheetDrag(-5f, 10f, 30f))
  }
}
