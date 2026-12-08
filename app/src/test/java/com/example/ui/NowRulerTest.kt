package com.example.ui

import java.util.Calendar
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowRulerTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private val min = 60_000L

  private fun at(hour: Int, minute: Int, day: Int = 8): Long = Calendar.getInstance(zone).apply {
    clear(); set(2026, Calendar.DECEMBER, day, hour, minute)
  }.timeInMillis

  private fun item(id: String, kind: NowStrip.Kind, until: Long, condition: String? = null) =
    NowStrip.Item(id, kind, id, until, condition = condition)

  @Test fun theHorizonIsAtLeastOneHourAndAtMostTwelve() {
    val now = at(10, 7)
    assertEquals(NowRuler.MIN_HORIZON, NowRuler.horizon(listOf(item("t", NowStrip.Kind.TIMER, now + 5 * min)), now))
    // Rounded up to 30 minutes.
    assertEquals(150 * min, NowRuler.horizon(listOf(item("m", NowStrip.Kind.MODE, now + 131 * min)), now))
    assertEquals(NowRuler.MAX_HORIZON, NowRuler.horizon(listOf(item("m", NowStrip.Kind.MODE, now + 20 * 60 * min)), now))
    val far = NowRuler.build(listOf(item("m", NowStrip.Kind.MODE, now + 20 * 60 * min)), now, zone)!!.marks.single()
    assertEquals(1f, far.endX, 0f)
    assertTrue(far.arrow)
  }

  @Test fun anOpenEndedSceneRunsToTheEdgeWithAnArrow() {
    val now = at(10, 0)
    val ruler = NowRuler.build(listOf(item("s", NowStrip.Kind.SCENE, NowStrip.OPEN_ENDED)), now, zone)!!
    assertEquals(NowRuler.MIN_HORIZON, ruler.horizonMillis)
    assertEquals(NowRuler.Mark("s", NowRuler.Kind.OPEN, 0f, 1f, dashed = false, arrow = true), ruler.marks.single())
  }

  @Test fun untilIsDottedToItsCap() {
    val now = at(10, 0)
    val mark = NowRuler.build(listOf(item("m", NowStrip.Kind.MODE, now + 30 * min, condition = "llegues a casa")), now, zone)!!
      .marks.single()
    assertTrue(mark.dashed)
    assertEquals(0.5f, mark.endX, 0.0001f)
    assertEquals(NowRuler.Kind.SPAN, mark.kind)
  }

  @Test fun remindersAndPendingRequestsAreNotOnIt() {
    val now = at(10, 0)
    val items = listOf(item("r", NowStrip.Kind.PLACE_REMINDER, now + 60 * min), item("s", NowStrip.Kind.STATE_REMINDER, now + 60 * min),
      item("p", NowStrip.Kind.PENDING, now + 60 * min))
    assertNull(NowRuler.build(items, now, zone))
    val withTimer = NowRuler.build(items + item("t", NowStrip.Kind.TIMER, now + 10 * min), now, zone)!!
    assertEquals(listOf("t"), withTimer.marks.map { it.id })
  }

  @Test fun ticksCrossMidnight() {
    val now = at(23, 40)
    val ruler = NowRuler.build(listOf(item("t", NowStrip.Kind.TIMER, now + 50 * min)), now, zone)!!
    // 23:45, 0:00, 0:15, 0:30 within the hour.
    assertEquals(4, ruler.ticks.size)
    val midnight = ruler.ticks.single { it.hour }
    assertEquals("0", midnight.label)
    assertEquals(20f / 60f, midnight.x, 0.0001f)
    assertEquals(50f / 60f, ruler.marks.single().endX, 0.0001f)
  }

  @Test fun theNearestMarkWithinTheRadius() {
    val now = at(10, 0)
    val ruler = NowRuler.build(listOf(item("a", NowStrip.Kind.TIMER, now + 15 * min), item("b", NowStrip.Kind.TIMER, now + 45 * min)), now, zone)!!
    assertEquals("b", NowRuler.nearest(ruler, 0.7f, 0.1f)?.id)
    assertNull(NowRuler.nearest(ruler, 0.5f, 0.1f))
  }
}
