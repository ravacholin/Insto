package com.example.ui.theme

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** Carbon 3.0 (1.81.0): one source for geometry, inks and spacing; the pill, Inicio and Material read from it. */
class CarbonFoundationTest {
  @Test fun `Material's shapes are Carbon's roles`() {
    assertSame(InstoCarbon.control, AppShapes.extraSmall)
    assertSame(InstoCarbon.control, AppShapes.small)
    assertSame(InstoCarbon.choice, AppShapes.medium)
    assertSame(InstoCarbon.card, AppShapes.large)
    assertSame(InstoCarbon.slab, AppShapes.extraLarge)
  }

  @Test fun `radii nest from what floats to what acts`() {
    val r = InstoCarbon.Radius
    val order = listOf(r.SURFACE, r.PLATE, r.FIELD, r.CHOICE, r.COMPACT, r.CONTROL)
    assertEquals(order.sortedDescending(), order)
    // A plate inside the slab, 16 dp in, takes a choice's corner.
    assertEquals(r.CHOICE, r.SURFACE - 16f)
    assertEquals(r.CHOICE, InstoCarbon.CHOICE_RADIUS)
  }

  @Test fun `the pill and Inicio take Carbon's tokens, not copies`() {
    assertEquals(InstoCarbon.Radius.SURFACE, com.example.ui.screens.PillMetrics.CORNER)
    assertEquals(InstoCarbon.Radius.FIELD, com.example.ui.screens.PillMetrics.FIELD_CORNER)
    assertSame(InstoCarbon.control, com.example.ui.screens.InicioShape.hair)
    assertSame(InstoCarbon.compact, com.example.ui.screens.InicioShape.soft)
    assertEquals(InstoCarbon.Content.tertiary, com.example.ui.screens.InicioInk.meta)
    assertEquals(InstoCarbon.Space.section, com.example.ui.screens.InicioSpacing.section)
  }

  @Test fun `Signal is the only hue`() {
    val greys = listOf(Ink, Carbon, Graphite, Iron, Steel, Slate, Ash, Fog, Bone, Paper,
      InstoCarbon.Content.primary, InstoCarbon.Content.secondary, InstoCarbon.Content.tertiary, InstoCarbon.Content.disabled)
    greys.forEach { assertTrue("$it is not grey", it.red == it.green && it.green == it.blue) }
    assertTrue(InstoCarbon.Space.section > InstoCarbon.Space.xl && InstoCarbon.Space.hair == 2.dp)
  }
}
