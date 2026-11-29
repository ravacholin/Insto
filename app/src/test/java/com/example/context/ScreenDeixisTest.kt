package com.example.context

import com.example.context.ScreenDeixis.Intent
import org.junit.Assert.*
import org.junit.Test

class ScreenDeixisTest {
  private val screen = ScreenContext("Chrome", "com.android.chrome", "Nota", null, "Texto de la nota", emptyList(), false, 0)

  @Test fun withoutAReferenceTheScreenIsNeverUsed() {
    listOf("Poné un timer de 5 minutos", "¿Cómo está el clima?", "como esta el clima", "Llamá a mamá",
      "Agendá reunión mañana a las 17", "Traducí hola al inglés", "¿Qué dice el pronóstico?", "Abrí Spotify",
      "Esta noche poné una alarma a las 7").forEach {
      assertNull(it, ScreenDeixis.resolve(it, screen))
    }
  }

  @Test fun withoutAScreenNothingResolves() {
    assertNull(ScreenDeixis.resolve("Resumime esto", null))
    assertTrue(ScreenDeixis.refersToScreen("Resumime esto"))
  }

  @Test fun queriesAboutTheScreen() {
    listOf("Resumime esto", "resumime", "Traducilo al inglés", "Traducí esto", "¿Qué dice acá?", "qué dice",
      "¿De qué trata?", "¿Qué es esto?", "Explicame lo que dice la pantalla", "Lo que dice esta nota").forEach {
      assertEquals(it, Intent.Query, ScreenDeixis.resolve(it, screen))
    }
  }

  @Test fun actionsOnWhatIsOnScreen() {
    assertEquals(Intent.Call, ScreenDeixis.resolve("Llamá a ese", screen))
    assertEquals(Intent.Call, ScreenDeixis.resolve("Llamá a este número", screen))
    assertEquals(Intent.Schedule, ScreenDeixis.resolve("Agendá esa fecha", screen))
    assertEquals(Intent.Schedule, ScreenDeixis.resolve("agendalo, es lo que dice acá", screen))
    assertEquals(Intent.Open, ScreenDeixis.resolve("Abrí ese link", screen))
    assertEquals(Intent.Copy, ScreenDeixis.resolve("Copiá este alias", screen))
    assertEquals(Intent.Call, ScreenDeixis.resolve("Llamá al número que dice acá", screen))
  }

  @Test fun onlyNamingInstinctForwardsTheScreen() {
    listOf("Mandale esto a Instinct", "Preguntale a Instinct qué dice esto", "pasale esto a instinct",
      "Resumime esto y mandáselo a Instinct").forEach {
      assertEquals(it, Intent.Forward, ScreenDeixis.resolve(it, screen))
    }
    listOf("Resumime esto", "Traducilo al inglés", "¿Qué dice acá?").forEach {
      assertEquals(it, Intent.Query, ScreenDeixis.resolve(it, screen))
    }
    // Without a reference to the screen, naming Instinct is an ordinary request, not a screen one.
    assertNull(ScreenDeixis.resolve("Preguntale a Instinct cómo sigue el proyecto", screen))
  }

  @Test fun withoutAScreenOnlyUnmistakableRequestsAskForIt() {
    listOf("Resumime esto", "traducilo", "¿Qué dice acá?", "¿De qué trata esto?", "Explicame lo que aparece en pantalla").forEach {
      assertTrue(it, ScreenDeixis.needsScreen(it))
    }
    listOf("Recordame esto mañana", "Mandale esto a Instinct", "Llamá a ese número", "Traducí hola al inglés",
      "¿Qué dice el pronóstico?", "Poné un timer", "Esto es importante, anotalo").forEach {
      assertFalse(it, ScreenDeixis.needsScreen(it))
    }
  }

  @Test fun followUpsAreShortQuestions() {
    listOf("¿Y cuánto sale?", "y el horario", "¿Quién lo firma?", "¿Hay descuento?", "Cuándo vence").forEach {
      assertTrue(it, ScreenDeixis.isFollowUp(it))
    }
    listOf("Poné un timer de 5 minutos", "Prendé la linterna", "Preguntale a Instinct cuánto sale", "").forEach {
      assertFalse(it, ScreenDeixis.isFollowUp(it))
    }
  }

  @Test fun actionKindsMatchEntities() {
    assertEquals(setOf(ScreenEntity.Kind.PHONE), ScreenDeixis.kinds(Intent.Call))
    assertEquals(setOf(ScreenEntity.Kind.DATE), ScreenDeixis.kinds(Intent.Schedule))
    assertTrue(ScreenDeixis.kinds(Intent.Query).isEmpty())
    assertTrue(ScreenDeixis.kinds(Intent.Forward).isEmpty())
  }

  @Test fun bridgeAcceptsOnlyItsInvocationWithinFifteenSeconds() {
    val read = ScreenContextBridge.Capture.Read(screen.copy(capturedAt = 1_000))
    val delivery = ScreenContextBridge.Delivery("a", read, 1_000)
    assertTrue(ScreenContextBridge.accepts(delivery, "a", 1_000 + ScreenContextBridge.MAX_AGE_MS))
    assertFalse(ScreenContextBridge.accepts(delivery, "b", 1_000))
    assertFalse(ScreenContextBridge.accepts(delivery, null, 1_000))
    assertFalse(ScreenContextBridge.accepts(delivery, "a", 1_001 + ScreenContextBridge.MAX_AGE_MS))
    val staleCapture = ScreenContextBridge.Delivery("a", ScreenContextBridge.Capture.Read(screen.copy(capturedAt = 0)), 20_000)
    assertFalse(ScreenContextBridge.accepts(staleCapture, "a", 20_000))
  }
}
