package com.example.ui

import com.example.ui.NowStrip.Kind
import com.example.ui.NowStrip.Source
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * «Ahora» in Pill and Main leaves out the requests followed in Slack ([Kind.DOT_REQUEST]). The panel keeps every row it
 * read ([NowPanel]'s previous rows for [NowStrip.merge] and what «¿qué tengo puesto?» says) and draws
 * [NowStrip.visible] of them: both surfaces read that same state. Each test follows that path: merge, then visible.
 */
class NowStripSlackHiddenTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val now = 1_800_000_000_000L - 1_800_000_000_000L % 86_400_000L + 17 * 3_600_000L // 17:00 UTC
  private val timer = NowStrip.Item("timer:a", Kind.TIMER, "Timer", now + 252_000L, detail = "a", totalMs = 300_000L)
  private val outbox = NowStrip.Item("outbox:1", Kind.OUTBOX, "«hola» → Dot", now + 120_000L, detail = "1")

  private fun request(i: Int) = NowStrip.Item("dot:$i", Kind.DOT_REQUEST, "«pedido $i» → Dot. Sin respuesta todavía",
    now + 3_600_000L + i, detail = "$i", link = "https://slack.example/$i")

  /** One pass of the panel: what it keeps ([NowStrip.merge]) and what Pill and Main draw. */
  private fun pass(previous: List<NowStrip.Item>, reading: NowStrip.Reading, at: Long = now) =
    NowStrip.merge(previous, reading, at).let { it to NowStrip.visible(it) }

  @Test fun `eighteen followed requests draw nothing and the section goes`() {
    val requests = (1..18).map(::request)
    val (read, shown) = pass(emptyList(), NowStrip.Reading(requests))
    assertEquals(18, read.size)
    assertTrue(shown.isEmpty())
    // The pill draws the strip only with rows, and Main's AHORA only with rows once read: neither appears.
    assertTrue(NowStrip.segments(shown, now, utc).isEmpty())
    assertNull(NowStrip.line(shown, now, utc))
  }

  @Test fun `with a timer only the timer is drawn and counted`() {
    val (_, shown) = pass(emptyList(), NowStrip.Reading((1..3).map(::request) + timer))
    assertEquals(listOf(timer), shown)
    assertEquals("Ahora · Timer 4:12", NowStrip.line(shown, now, utc))
    assertEquals(1, NowStrip.segments(shown, now, utc).size)
  }

  @Test fun `new requests in a later pass do not bring the rows back`() {
    var (read, shown) = pass(emptyList(), NowStrip.Reading(listOf(timer)))
    assertEquals(listOf(timer), shown)
    for (n in 1..5) {
      val next = pass(read, NowStrip.Reading(listOf(timer) + (1..n).map(::request)))
      read = next.first
      shown = next.second
      assertEquals(listOf(timer), shown)
    }
    assertEquals(6, read.size)
  }

  @Test fun `rows kept from an earlier pass when the source fails stay hidden`() {
    val (read, _) = pass(emptyList(), NowStrip.Reading((1..4).map(::request) + outbox))
    // The agent's source cannot be read now: its last rows are kept, marked stale; the requests among them stay hidden.
    val (kept, shown) = pass(read, NowStrip.Reading(listOf(timer), failed = setOf(Source.OUTBOX)))
    assertEquals(4, kept.count { it.kind == Kind.DOT_REQUEST && it.stale })
    assertEquals(listOf("outbox:1", "timer:a"), shown.map { it.id })
    assertTrue(shown.first { it.id == "outbox:1" }.stale)
    assertTrue(shown.none { it.kind == Kind.DOT_REQUEST })
    // And a state that already held them (an earlier version's rows) is drawn without them.
    assertEquals(listOf(timer), NowStrip.visible(listOf(request(1), timer, request(2))))
  }

  @Test fun `counts and +N count only what is drawn, and the queue keeps its line`() {
    val outbox2 = outbox.copy(id = "outbox:2", detail = "2")
    val (_, shown) = pass(emptyList(), NowStrip.Reading((1..5).map(::request) + listOf(timer, outbox, outbox2)))
    assertEquals(3, shown.size)
    assertEquals("Ahora · Timer 4:12 · 2 en cola", NowStrip.line(shown, now, utc))
    assertFalse(NowStrip.line(shown, now, utc)!!.contains("seguimiento"))
    assertEquals("Ahora · Timer 4:12 · +2", NowStrip.line(shown, now, utc, max = 1))
    assertEquals("En cola: «hola» → Dot", NowStrip.rowText(shown.first { it.kind == Kind.OUTBOX }, now, utc))
  }

  @Test fun `the rest of Ahora is drawn as before`() {
    val others = listOf(
      timer,
      NowStrip.stopwatch(running = true, elapsed = 65_000L, now = now),
      NowStrip.Item("mode:1", Kind.MODE, "No molestar", now + 90 * 60_000L),
      NowStrip.Item("scene:1", Kind.SCENE, "Lectura", NowStrip.OPEN_ENDED, detail = "lectura"),
      NowStrip.Item("pending:1", Kind.PENDING, "«poné música»", now + 600_000L, detail = "1"),
      NowStrip.Item("reminder:1", Kind.PLACE_REMINDER, "Comprar pan", now + 3_600_000L, detail = "1"),
      NowStrip.Item("reminder:2", Kind.STATE_REMINDER, "Cargar el teléfono", now + 7_200_000L, detail = "2"),
      outbox,
    )
    assertEquals(others, NowStrip.visible(others))
    val mixed = (others + (1..3).map(::request)).shuffled(java.util.Random(7))
    assertEquals(mixed.filter { it.kind != Kind.DOT_REQUEST }, NowStrip.visible(mixed))
  }

  @Test fun `tracking itself is untouched - its source and what is said aloud`() {
    // Requests are still read with the agent's sends: a failure there is still said, never taken as «nothing».
    assertEquals(Source.OUTBOX, Source.of(Kind.DOT_REQUEST))
    // «¿Qué tengo puesto?» is said from every row read, requests included, as before.
    val (read, shown) = pass(emptyList(), NowStrip.Reading(listOf(timer, request(1))))
    assertTrue(NowStrip.spoken(read, now, utc).contains("«pedido 1» → Dot"))
    assertFalse(NowStrip.spoken(shown, now, utc).contains("pedido"))
  }
}
