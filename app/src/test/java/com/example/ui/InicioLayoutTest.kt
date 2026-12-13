package com.example.ui

import com.example.phone.DayBriefing
import com.example.ui.screens.InicioTab
import com.example.ui.screens.InicioTabs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ajustes › Inicio y Mi día: what is stored, what each switch hides and that Hoy always stays. JVM only. */
class InicioLayoutTest {
  @Test fun `everything is shown by default`() {
    val settings = InicioLayout.Settings()
    assertTrue(InicioLayout.Part.entries.all(settings::shows))
    assertEquals(DayBriefing.Part.entries.toSet(), settings.briefing)
    assertEquals(InicioTab.entries, InicioTabs.visible(settings))
    assertEquals("Se muestra todo", InicioLayout.summary(settings))
  }

  @Test fun `hidden parts round trip and unknown keys are ignored`() {
    val hidden = setOf(InicioLayout.Part.LOG, InicioLayout.Part.TAB_NOTES, InicioLayout.Part.COVER_RAIN)
    assertEquals(hidden, InicioLayout.decode(InicioLayout.encode(hidden)))
    assertEquals(setOf(InicioLayout.Part.LOG), InicioLayout.decode("log,algo_nuevo,,"))
    assertEquals(emptySet<InicioLayout.Part>(), InicioLayout.decode(null))
    val briefing = setOf(DayBriefing.Part.ALARM, DayBriefing.Part.TOMORROW)
    assertEquals(briefing, InicioLayout.decodeBriefing(InicioLayout.encodeBriefing(briefing)))
  }

  @Test fun `a hidden tab leaves the bar and Hoy stays first`() {
    val settings = InicioLayout.Settings(hidden = setOf(InicioLayout.Part.TAB_NOTES, InicioLayout.Part.TAB_AGENT))
    assertEquals(listOf(InicioTab.INICIO, InicioTab.RUTINAS, InicioTab.APRENDER), InicioTabs.visible(settings))
    val all = InicioLayout.Settings(hidden = InicioLayout.Part.entries.toSet())
    assertEquals(listOf(InicioTab.INICIO), InicioTabs.visible(all))
  }

  @Test fun `a hidden section hides its own rows only`() {
    val settings = InicioLayout.Settings(hidden = setOf(InicioLayout.Part.LOG, InicioLayout.Part.DECISIONS))
    assertTrue("log-action" in settings.hiddenTypes)
    assertTrue("decide" in settings.hiddenTypes)
    assertFalse("now" in settings.hiddenTypes)
    // No two switches hide the same row.
    val types = InicioLayout.Part.entries.flatMap { it.types }
    assertEquals(types.size, types.toSet().size)
    assertEquals("2 elementos ocultos", InicioLayout.summary(settings))
  }

  @Test fun `every part of Mi dia has its switch`() {
    assertEquals(DayBriefing.Part.entries.toSet(), InicioLayout.briefingLabels.keys)
    assertEquals(InicioLayout.Part.entries.size, InicioLayout.Part.entries.map { it.key }.toSet().size)
  }
}
