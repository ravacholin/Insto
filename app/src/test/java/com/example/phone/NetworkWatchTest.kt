package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 1.95.0: reaching and leaving a wifi place, with the process alive and with a registration of Android's. JVM only. */
class NetworkWatchTest {
  @Test fun `already connected says nothing, leaving and coming back each say it once`() {
    val moves = NetworkMoves(wifi = 100, online = true)
    assertNull(moves.seen(100, true))
    assertEquals(NetworkMoves.Move(wifiChanged = true, backOnline = false), moves.seen(null, true))
    assertNull("the mobile network again", moves.seen(null, true))
    assertEquals(NetworkMoves.Move(true, false), moves.seen(101, true))
    assertNull(moves.seen(101, true))
  }

  @Test fun `the first wifi after starting without a network counts`() {
    val moves = NetworkMoves(null, false)
    assertEquals(NetworkMoves.Move(true, false), moves.seen(100, false))
    assertEquals("Internet checked a moment later", NetworkMoves.Move(false, true), moves.seen(100, true))
    assertEquals(NetworkMoves.Move(true, false), moves.lost())
    assertNull(moves.lost())
  }

  @Test fun `Android is asked only for what is not true yet, so nothing fires at once`() {
    assertEquals(NetworkWatch.Plan(arrival = true, departure = false), NetworkWatch.plan(true, onWifi = false, onMobile = true))
    assertEquals(NetworkWatch.Plan(false, true), NetworkWatch.plan(true, onWifi = true, onMobile = false))
    val nothing = NetworkWatch.Plan(false, false)
    assertEquals("on both: either would fire now", nothing, NetworkWatch.plan(true, onWifi = true, onMobile = true))
    assertEquals(nothing, NetworkWatch.plan(true, onWifi = null, onMobile = false))
    assertEquals(nothing, NetworkWatch.plan(false, onWifi = false, onMobile = true))
  }

  /** Android as it behaves: a callback fires only when its network is there, once, and is gone. */
  @Test fun `with Insto closed every arrival and departure is told once, without a loop`() {
    var onWifi = true
    var plan = NetworkWatch.plan(true, onWifi, onMobile = !onWifi)
    var evaluations = 0
    fun settle() {
      while (plan.arrival && onWifi || plan.departure && !onWifi) {
        evaluations++
        check(evaluations < 20) { "loop" }
        plan = NetworkWatch.plan(true, onWifi, onMobile = !onWifi)
      }
    }
    settle()
    assertEquals("already connected", 0, evaluations)
    for (now in listOf(false, true, false, true)) { onWifi = now; settle() }
    assertEquals(4, evaluations)
  }

  @Test fun `the same visit is not suggested again when the evaluation repeats`() {
    val scene = SceneSuggestionRules.Scene("Casa", setOf("casa"), emptyList(), 0)
    val now = 1_800_000_000_000L
    val day = ProactiveState.day(now)
    var state = ProactiveState().forDay(day)
    var shown = 0
    fun evaluate(at: Long, here: Boolean) {
      val located = state.located(mapOf("casa" to here), at)
      val suggestion = SceneSuggestionRules.decide(at, 12 * 60, day, listOf(scene), located.presence, emptyList(), null, located)
      state = suggestion?.let { shown++; located.suggestedNow(it, day, at) } ?: located
    }
    evaluate(now, false)
    repeat(4) { evaluate(now + 5 * 60_000 * (it + 1), true) }
    // A second visit the same day: arriving again is seen, and not suggested again.
    evaluate(now + 30 * 60_000, false)
    repeat(3) { evaluate(now + 5 * 60_000 * (it + 7), true) }
    assertEquals(1, shown)
  }
}
