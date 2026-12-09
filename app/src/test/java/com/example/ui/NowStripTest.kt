package com.example.ui

import com.example.phone.DayBriefing
import com.example.phone.PendingRequests
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowStripTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val now = 1_800_000_000_000L - 1_800_000_000_000L % 86_400_000L + 17 * 3_600_000L // 17:00 UTC

  private fun pending(id: String) = PendingRequests.Request(id, now - 60_000L, "offline", text = "poné música")

  @Test fun `ordered by what ends first, in one line`() {
    val items = NowStrip.build(
      running = listOf(DayBriefing.Running("No molestar", now + 90 * 60_000L, timer = false),
        DayBriefing.Running("Timer de 5 minutos", now + 252_000L, timer = true)),
      pending = listOf(pending("a"), pending("b")), reminders = emptyList(), now = now)
    assertEquals(NowStrip.Kind.TIMER, items.first().kind)
    assertEquals("Ahora · Timer 4:12 · No molestar hasta 18:30 · 2 pendientes", NowStrip.line(items, now, utc))
  }

  @Test fun `more than three pieces end in +N, and nothing shows nothing`() {
    val items = NowStrip.build(
      running = listOf(DayBriefing.Running("Timer", now + 60_000L, true), DayBriefing.Running("Timer", now + 120_000L, true),
        DayBriefing.Running("Silencio", now + 600_000L, false)),
      pending = listOf(pending("a")),
      reminders = listOf(NowStrip.Reminder("r", "Regar", now + 86_400_000L, place = true)), now = now)
    assertTrue(NowStrip.line(items, now, utc)!!.endsWith("+2"))
    assertEquals(1, NowStrip.segments(items, now, utc, max = 1).size - 1)
    assertNull(NowStrip.line(emptyList(), now, utc))
    assertTrue(NowStrip.segments(items, now + 365L * 86_400_000L, utc).isEmpty())
  }

  @Test fun `a timer that ended leaves without waiting for the sources`() {
    val items = NowStrip.build(listOf(DayBriefing.Running("Timer", now + 1_000L, true)), emptyList(), emptyList(), now)
    assertEquals(1, NowStrip.live(items, now).size)
    assertTrue(NowStrip.live(items, now + 2_000L).isEmpty())
  }

  @Test fun `spoken, up to three, and the voice question`() {
    val items = NowStrip.build((1..4).map { DayBriefing.Running("Timer $it", now + it * 600_000L, true) }, emptyList(), emptyList(), now)
    val spoken = NowStrip.spoken(items, now, utc)
    assertTrue(spoken, spoken.startsWith("Timer 1, faltan 10 minutos"))
    assertTrue(spoken.endsWith("Y 1 más."))
    assertEquals(NowStrip.NOTHING, NowStrip.spoken(emptyList(), now, utc))
    assertTrue(NowStrip.parseVoice("¿Qué tengo puesto?"))
    assertTrue(NowStrip.parseVoice("¿qué está corriendo?"))
    assertTrue(NowStrip.parseVoice("¿Qué dejé activo?"))
    assertTrue(NowStrip.parseVoice("¿Cuánto le falta al timer?"))
    assertFalse(NowStrip.parseVoice("¿Qué tengo mañana?"))
  }

  @Test fun `a paused timer and the stopwatch show their frozen or running time`() {
    val items = NowStrip.build(listOf(DayBriefing.Running("Temporizador «pasta»", Long.MAX_VALUE, timer = true, id = "a", paused = 200_000L)),
      emptyList(), emptyList(), now) + NowStrip.stopwatch(running = true, elapsed = 65_000L, now = now)
    assertEquals("Ahora · Timer pausado 3:20 · Cronómetro 1:05", NowStrip.line(items, now, utc))
    assertEquals("Ahora · Timer pausado 3:20 · Cronómetro 1:15", NowStrip.line(items, now + 10_000L, utc))
    assertEquals("timer:a", items.first().id)
    assertEquals("a", items.first().detail)
    assertEquals("Temporizador «pasta», pausado con 3 minutos 20 segundos. El cronómetro lleva 1 minuto 5 segundos.",
      NowStrip.spoken(items, now, utc))
    val paused = NowStrip.stopwatch(running = false, elapsed = 65_000L, now = now)
    assertEquals("Ahora · Cronómetro pausado 1:05", NowStrip.line(listOf(paused), now + 60_000L, utc))
    // Nothing frozen goes on the ruler.
    assertNull(NowRuler.horizon(items, now))
  }

  @Test fun `a timer's whole duration gives what is left and its last ten seconds`() {
    val items = NowStrip.build(listOf(DayBriefing.Running("Timer", now + 60_000L, timer = true, id = "a", total = 240_000L)),
      emptyList(), emptyList(), now)
    val timer = items.single()
    assertEquals(240_000L, timer.totalMs)
    assertEquals(0.25f, NowStrip.left(timer, now)!!, 0.0001f)
    assertFalse(NowStrip.final(timer, now))
    assertTrue(NowStrip.final(timer, now + 50_000L))
    val paused = timer.copy(until = NowStrip.OPEN_ENDED, paused = 120_000L)
    assertEquals(0.5f, NowStrip.left(paused, now + 999_000L)!!, 0.0001f)
    assertFalse(NowStrip.final(paused, now))
    assertNull(NowStrip.left(timer.copy(totalMs = null), now))
  }

  @Test fun `a timer's row stays for its flash at zero and the clock wakes for it`() {
    val timer = NowStrip.Item("timer:a", NowStrip.Kind.TIMER, "Timer", now + 400L)
    assertEquals(now + 400L, NowStrip.nextTick(listOf(timer), now, 600L))
    assertEquals(listOf(timer), NowStrip.rows(listOf(timer), now + 500L, 600L))
    assertEquals(now + 1_000L, NowStrip.nextTick(listOf(timer), now + 500L, 600L))
    assertEquals(emptyList<NowStrip.Item>(), NowStrip.rows(listOf(timer), now + 1_000L, 600L))
    // With reduced motion it goes at zero, as before.
    assertEquals(emptyList<NowStrip.Item>(), NowStrip.rows(listOf(timer), now + 500L, 0L))
  }
}
