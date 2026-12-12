package com.example.ui

import com.example.ui.NowStrip.Kind
import com.example.ui.NowStrip.Source
import java.util.TimeZone
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.73.0: «Ahora» by source. One that fails keeps its last valid rows, marked, and never hides the others. */
@OptIn(ExperimentalCoroutinesApi::class)
class NowSourcesTest {
  private val now = 1_800_000_000_000L
  private val utc = TimeZone.getTimeZone("UTC")
  private val timer = NowStrip.Item("timer:a", Kind.TIMER, "Timer", now + 60_000L, detail = "a")
  private val reminder = NowStrip.Item("rem:1", Kind.STATE_REMINDER, "Comprar pan", now + 3_600_000L, detail = "1")
  private val outbox = NowStrip.Item("outbox:1", Kind.OUTBOX, "«hola» → Dot", now + 120_000L, detail = "1")

  @Test fun `every kind has exactly one source`() {
    Kind.entries.forEach { kind -> assertEquals(kind.name, 1, Source.entries.count { kind in it.kinds }) }
  }

  @Test fun `a full reading replaces everything`() {
    val reading = NowStrip.Reading(listOf(reminder))
    assertEquals(listOf(reminder), NowStrip.merge(listOf(timer, outbox), reading, now))
  }

  @Test fun `a failed source keeps its last live rows as stale and the others are as read`() {
    val reading = NowStrip.Reading(listOf(reminder), failed = setOf(Source.CLOCK, Source.OUTBOX))
    val merged = NowStrip.merge(listOf(timer, outbox, reminder.copy(label = "viejo")), reading, now)
    assertEquals(listOf("timer:a", "outbox:1", "rem:1"), merged.map { it.id })
    assertTrue(merged.first { it.id == "timer:a" }.stale)
    assertTrue(merged.first { it.id == "outbox:1" }.stale)
    // The reminders were read: the new row, not the old one, and not stale.
    assertEquals("Comprar pan", merged.first { it.id == "rem:1" }.label)
    assertFalse(merged.first { it.id == "rem:1" }.stale)
  }

  @Test fun `a stale row that ended goes and a failed source never invents rows`() {
    val reading = NowStrip.Reading(emptyList(), failed = setOf(Source.CLOCK))
    assertEquals(emptyList<NowStrip.Item>(), NowStrip.merge(listOf(timer), reading, now + 61_000L))
    // A failed source's row in the reading itself (never expected) is not trusted over the previous one.
    assertEquals(emptyList<NowStrip.Item>(), NowStrip.merge(emptyList(), NowStrip.Reading(listOf(timer), setOf(Source.CLOCK)), now))
  }

  @Test fun `stale rows say so and unread sources are never said as nothing`() {
    val stale = reminder.copy(stale = true)
    assertEquals("Comprar pan (sin actualizar)", NowStrip.rowText(stale, now, utc))
    assertEquals("Comprar pan", NowStrip.rowText(reminder, now, utc))
    assertEquals(NowStrip.NOTHING, NowStrip.spoken(emptyList(), now, utc))
    assertEquals("No pude leer temporizadores y cronómetro.", NowStrip.spoken(emptyList(), now, utc, setOf(Source.CLOCK)))
    assertEquals("Comprar pan. No pude leer recordatorios, envíos al agente.",
      NowStrip.spoken(listOf(reminder), now, utc, setOf(Source.OUTBOX, Source.REMINDERS)))
    assertEquals("Sin datos de modos, recordatorios.", NowStrip.unavailableLine(setOf(Source.REMINDERS, Source.MODES)))
    assertNull(NowStrip.unavailableLine(emptySet()))
    assertTrue(NowStrip.Reading(emptyList(), Source.entries.toSet()).unavailable)
    assertFalse(NowStrip.Reading(emptyList(), setOf(Source.CLOCK)).unavailable)
  }

  @Test fun `the status line names what failed and the unavailable state its own line`() {
    assertNull(NowPanel.Status(NowPanel.LoadState.READY).notice)
    assertEquals("Sin datos de escenas.", NowPanel.Status(NowPanel.LoadState.PARTIAL, setOf(Source.SCENES)).notice)
    assertEquals("No se pudo actualizar la actividad.", NowPanel.Status(NowPanel.LoadState.UNAVAILABLE, Source.entries.toSet()).notice)
  }

  @Test fun `requests during a pass become one more pass, never one each nor a cancelled read`() = runTest {
    var passes = 0
    var gate = CompletableDeferred<Unit>()
    val refresh = CoalescedRefresh(this) { passes++; gate.await() }
    refresh.request()
    runCurrent()
    assertEquals(1, passes)
    repeat(5) { refresh.request() }
    runCurrent()
    assertEquals("the pass in progress is not cancelled nor doubled", 1, passes)
    gate.complete(Unit).also { gate = CompletableDeferred<Unit>().apply { complete(Unit) } }
    runCurrent()
    assertEquals("five requests became one more pass", 2, passes)
    refresh.request()
    runCurrent()
    assertEquals(3, passes)
  }

  @Test fun `a request during a replacing block is still read once after it`() = runTest {
    var passes = 0
    val answered = CompletableDeferred<Unit>()
    val refresh = CoalescedRefresh(this) { passes++ }
    refresh.replace { answered.await() }
    runCurrent()
    refresh.request()
    refresh.request()
    runCurrent()
    assertEquals(0, passes)
    answered.complete(Unit)
    runCurrent()
    assertEquals(1, passes)
    refresh.cancel()
  }
}
