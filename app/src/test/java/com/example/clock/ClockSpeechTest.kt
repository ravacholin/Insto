package com.example.clock

import org.junit.Assert.assertEquals
import org.junit.Test

class ClockSpeechTest {
  private val now = ClockNow(0L, 1_800_000_000_000L, 1)

  @Test fun `durations read as a person says them`() {
    assertEquals("4 minutos 12 segundos", ClockSpeech.duration(252_000L))
    assertEquals("1 minuto", ClockSpeech.duration(60_000L))
    assertEquals("1 hora 2 minutos", ClockSpeech.duration(3_725_000L))
    assertEquals("1 segundo", ClockSpeech.duration(400L))
    assertEquals("menos de un segundo", ClockSpeech.duration(0L))
  }

  @Test fun `clock faces count down rounding up and count up rounding down`() {
    assertEquals("4:12", ClockSpeech.clock(251_100L))
    assertEquals("4:11", ClockSpeech.clock(251_900L, up = true))
    assertEquals("1:02:05", ClockSpeech.clock(3_725_000L))
  }

  @Test fun `status and the question for several timers`() {
    val pasta = LocalTimer("a", "pasta", 600_000L, LocalTimerState.RUNNING, 240_000L, now.wall + 240_000L, 0L, 1)
    val plain = LocalTimer("b", "", 600_000L, LocalTimerState.PAUSED, 0L, 0L, 120_000L, 1)
    assertEquals("Al temporizador «pasta» le faltan 4 minutos.", ClockSpeech.status(pasta, now))
    assertEquals("El temporizador de 10 minutos está pausado; le faltan 2 minutos.", ClockSpeech.status(plain, now))
    assertEquals("Hay 2 temporizadores. ¿Cuál? «pasta» o el de 10 minutos.", ClockSpeech.which(listOf(pasta, plain)))
    assertEquals("No hay temporizadores.", ClockSpeech.timers(emptyList(), now))
  }
}
