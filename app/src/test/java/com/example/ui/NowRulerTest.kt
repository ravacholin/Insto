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

  @Test fun theHorizonIsAtLeastFiveMinutesAndAtMostTwelveHours() {
    val now = at(10, 7)
    assertEquals(NowRuler.MIN_HORIZON, NowRuler.horizon(listOf(item("t", NowStrip.Kind.TIMER, now + 5 * min)), now))
    assertEquals(NowRuler.HOUR_HORIZON, NowRuler.horizon(listOf(item("t", NowStrip.Kind.TIMER, now + 31 * min)), now))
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
    // Without an end, at least an hour: no short scale.
    assertEquals(NowRuler.HOUR_HORIZON, ruler.horizonMillis)
    assertEquals(NowRuler.Mark("s", NowRuler.Kind.OPEN, 0f, 1f, dashed = false, arrow = true), ruler.marks.single())
  }

  @Test fun untilIsDottedToItsCap() {
    val now = at(10, 0)
    val mark = NowRuler.build(listOf(item("m", NowStrip.Kind.MODE, now + 45 * min, condition = "llegues a casa")), now, zone)!!
      .marks.single()
    assertTrue(mark.dashed)
    assertEquals(0.75f, mark.endX, 0.0001f)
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

  @Test fun shortTimersZoomToFifteenAndThirtyMinutes() {
    val now = at(10, 3)
    assertEquals(5 * min, NowRuler.horizon(listOf(item("t", NowStrip.Kind.TIMER, now + 3 * min)), now))
    assertEquals(15 * min, NowRuler.horizon(listOf(item("t", NowStrip.Kind.TIMER, now + 12 * min)), now))
    assertEquals(30 * min, NowRuler.horizon(listOf(item("t", NowStrip.Kind.TIMER, now + 20 * min)), now))
    // The farthest end sets the scale.
    assertEquals(30 * min, NowRuler.horizon(listOf(item("a", NowStrip.Kind.TIMER, now + 2 * min), item("b", NowStrip.Kind.MODE, now + 25 * min)), now))
    val ruler = NowRuler.build(listOf(item("t", NowStrip.Kind.TIMER, now + 3 * min)), now, zone)!!
    assertEquals(0.6f, ruler.marks.single().endX, 0.0001f)
  }

  @Test fun shortScalesTickInMinutesFromNow() {
    val now = at(10, 3)
    val five = NowRuler.build(listOf(item("t", NowStrip.Kind.TIMER, now + 3 * min)), now, zone)!!.ticks
    assertEquals(listOf("1′", "2′", "3′", "4′", "5′"), five.map { it.label })
    assertEquals(0.2f, five.first().x, 0.0001f)
    val fifteen = NowRuler.build(listOf(item("t", NowStrip.Kind.TIMER, now + 12 * min)), now, zone)!!.ticks
    assertEquals(15, fifteen.size)
    assertEquals(listOf(5, 10, 15), fifteen.withIndex().filter { it.value.hour }.map { it.index + 1 })
    assertEquals(listOf("5′", "10′", "15′"), fifteen.mapNotNull { it.label })
    val thirty = NowRuler.build(listOf(item("t", NowStrip.Kind.TIMER, now + 20 * min)), now, zone)!!.ticks
    assertEquals(6, thirty.size)
    assertEquals(listOf("15′", "30′"), thirty.mapNotNull { it.label })
    assertEquals(listOf(false, false, true, false, false, true), thirty.map { it.hour })
  }

  @Test fun theScaleGoesDownOnlyPastItsMargin() {
    val now = at(10, 0)
    fun scaleAt(left: Long, current: Long?) = NowRuler.horizon(listOf(item("t", NowStrip.Kind.TIMER, now + left)), now, current)
    // At 4:59 of a timer shown on 15 minutes, it stays: the end is not yet well inside 5.
    assertEquals(15 * min, scaleAt(4 * min + 59_000, 15 * min))
    assertEquals(15 * min, scaleAt(4 * min + 31_000, 15 * min))
    assertEquals(5 * min, scaleAt(4 * min + 29_000, 15 * min))
    // Up at once: «+1 min» past the edge.
    assertEquals(15 * min, scaleAt(5 * min + 30_000, 5 * min))
    // From hours, down to the hour only once inside it.
    assertEquals(90 * min, scaleAt(58 * min, 90 * min))
    assertEquals(60 * min, scaleAt(50 * min, 90 * min))
    // Never larger than what is shown when going down.
    assertEquals(30 * min, scaleAt(14 * min, 30 * min))
  }
}
