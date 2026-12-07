package com.example.ui

import com.example.phone.GeminiCoordinator
import com.example.speech.TranscriptionException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class PanelErrorsTest {
  @Test fun `every known error maps to its fix`() {
    PanelErrors.known.forEach { (text, fix) -> assertEquals(text, fix, PanelErrors.fixFor(text)) }
    assertEquals(PanelFix.Permission(PanelErrors.CALENDAR, "calendario"),
      PanelErrors.fixFor("No pude consultar el calendario. Revisá el permiso y volvé a intentarlo."))
    assertEquals(PanelFix.Network, PanelErrors.fixFor(GeminiCoordinator.OFFLINE_MESSAGE))
    assertEquals(PanelFix.Network, PanelErrors.fixFor(TranscriptionException.OFFLINE_MESSAGE))
    assertEquals(PanelFix.ProviderKey(PanelFix.Provider.GROQ), PanelErrors.fixFor("Configurá tu clave de Groq. El pedido se conserva."))
    assertEquals(PanelFix.Accessibility, PanelErrors.fixFor(
      "Activá la Accesibilidad de Insto («Insto · accesibilidad») para enviar con un solo toque. El texto se conserva."))
    // A reminder's blocker comes after its summary.
    assertEquals(PanelFix.NotificationAccess, PanelErrors.fixFor("Te aviso «regar». Falta el acceso a notificaciones de Insto: con él…"))
    // Unknown or without a fix: shown as before.
    assertNull(PanelErrors.fixFor("Desbloqueá el teléfono para consultar tu calendario."))
    assertNull(PanelErrors.fixFor("Algo que nadie previó."))
  }

  @Test fun `the button says the fix`() {
    assertEquals("Dar permiso de calendario", PanelErrors.label(PanelFix.Permission(PanelErrors.CALENDAR, "calendario")))
    assertEquals("Activar Accesibilidad", PanelErrors.label(PanelFix.Accessibility))
    assertEquals("Configurar Groq", PanelErrors.label(PanelFix.ProviderKey(PanelFix.Provider.GROQ)))
    assertEquals("Reintentar", PanelErrors.label(PanelFix.Retry))
    assertEquals("Mandarlo cuando haya conexión", PanelErrors.label(PanelFix.Network, canWait = true))
  }

  @Test fun `resuming keeps to the same request, within its time`() {
    var clock = 0L
    val resume = FixThenResume({ clock })
    assertNotNull(resume.hold(PanelFix.Accessibility, "mandale a Ana que llego", generation = 3, error = "x"))
    // Another request started meanwhile: nothing resumes.
    assertNull(resume.take(generation = 4))
    resume.hold(PanelFix.Accessibility, "mandale a Ana que llego", generation = 3, error = "x")
    clock = FixThenResume.TTL_MILLIS + 1
    assertNull(resume.take(generation = 3))
    clock = 0
    resume.hold(PanelFix.Retry, "poné un timer", generation = 5, error = "x")
    assertEquals("poné un timer", resume.take(generation = 5)?.text)
    // Taken once.
    assertNull(resume.take(generation = 5))
    // Never without text (the audio is never kept).
    assertNull(resume.hold(PanelFix.Retry, " ", generation = 5, error = "x"))
  }
}
