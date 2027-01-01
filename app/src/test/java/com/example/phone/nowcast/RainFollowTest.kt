package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.RainFollow.Stage
import com.example.phone.weather.WeatherPoint
import java.time.LocalDateTime
import java.time.ZoneId
import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The stages of a rain after its notice (1.120.0), check by check with the real rule. JVM only. */
class RainFollowTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(zone).toInstant().toEpochMilli()
  private val here = NowcastPlace.of(WeatherPoint(-34.60372, -58.38159), home = false)

  private class Checked(val decision: NowcastRules.Decision, val step: RainFollow.Step) {
    val state get() = decision.state.copy(follow = step.follow)
    val sounds get() = listOfNotNull(decision.notice?.id, decision.late?.id, decision.heavier?.id).size + if (decision.kept?.loud == true) 1 else 0
  }
  private fun slots(at: Long, rate: (Int) -> Double?) = List(240) { NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, rate(((at - now) / MINUTE).toInt() + it), null) }
  /** One check at [minute] from 15:00; [rate] by minute from then. */
  private fun check(state: NowcastState, minute: Int, place: NowcastPlace = here, age: Int = 5, rate: (Int) -> Double?): Checked {
    val at = now + minute * MINUTE
    val slots = slots(at, rate)
    val reading = NowcastRules.read(slots, at)!!
    val snapshot = (at - age * MINUTE) / 1_000
    val before = state.normalized(at)
    val decision = NowcastRules.decide(before, reading, place, at, snapshot = snapshot)
    return Checked(decision, RainFollow.step(before, decision, RainFollow.Seen(at, place, reading, slots, RainOutlook.Doubts(NowcastRules.stale(snapshot, at)))))
  }
  private fun run(minutes: IntProgression, from: NowcastState = NowcastState(), rate: (Int) -> Double?): List<Checked> {
    var state = from
    return minutes.map { minute -> check(state, minute, rate = rate).also { state = it.state } }
  }
  private fun RainFollow.Says.title() = RainFollowText.title(this, zone)
  private fun RainFollow.Says.detail(at: Long = now) = RainFollowText.detail(this, at, null, zone)

  /** Moderate from 15:20, heavy from 15:40 to 16:00, light until 16:30, dry until 17:20 and another rain. */
  private val whole = { minute: Int -> when (minute) { in 20 until 60 -> 4.0; in 60 until 90 -> 1.0; in 140..200 -> 3.0; else -> 0.0 } }

  @Test fun `a whole rain goes through every stage with one sound`() {
    val checks = run(0..100 step 10, rate = whole)
    assertEquals(1, checks.sumOf { it.sounds })
    assertEquals(listOf(Stage.EXPECTED, Stage.EXPECTED, Stage.RAINING, Stage.RAINING, Stage.RAINING, Stage.RAINING, Stage.EASING, Stage.STOPPING, Stage.STOPPING, Stage.STOPPED, Stage.STOPPED),
      checks.map { it.step.follow?.stage })
    assertTrue("the same notice", checks.mapNotNull { it.step.follow?.id }.distinct() == listOf(now))
    assertEquals("nothing but the notice until it rains", listOf(null, null), checks.take(2).map { it.step.says })
    assertEquals(listOf("Llueve, hasta cerca de las 16:30", "La lluvia afloja, hasta cerca de las 16:30", "Por parar, cerca de las 16:30", "Ya no llueve"),
      listOf(2, 6, 7, 9).map { checks[it].step.says!!.title() })
    assertEquals("Moderada · luego seco hasta cerca de las 17:20", checks[2].step.says!!.detail())
    assertEquals("Seco hasta cerca de las 17:20", checks[9].step.says!!.detail())
    assertEquals("half an hour after each answer", now + 60 * MINUTE, checks[3].step.says!!.until)
    assertEquals("and half an hour at most once it stopped", listOf(now + 120 * MINUTE, now + 120 * MINUTE), checks.takeLast(2).map { it.step.says!!.until })
    // The rain of 17:20 has its own notice, which ends the one before.
    assertEquals(now + 120 * MINUTE to Stage.EXPECTED, run(0..120 step 10, rate = whole).last().step.follow?.let { it.id to it.stage })
  }

  @Test fun `intermittent drops do not end a rain`() {
    val wet = run(0..30 step 10, rate = whole).last().state
    val patchy = check(wet, 40) { if (it % 3 == 0) 1.0 else 0.0 }
    assertEquals(Stage.UNCERTAIN, patchy.step.says?.stage)
    assertEquals(Stage.RAINING, check(patchy.state, 50, rate = whole).step.says?.stage)
  }

  @Test fun `a rain that grows again is not easing`() {
    val checks = run(0..60 step 10) { if (it in 20 until 30) 4.0 else if (it in 30 until 50) 1.0 else if (it in 50 until 120) 4.0 else 0.0 }
    assertTrue(checks.drop(2).all { it.step.follow?.stage == Stage.RAINING })
  }

  @Test fun `a drizzle that turns heavy sounds as always and its notice waits for it`() {
    val rate = { minute: Int -> if (minute < 20 || minute >= 150) 0.0 else if (minute < 100) 1.5 else 20.0 }
    val checks = run(0..120 step 10, rate = rate)
    val heavier = checks.single { it.decision.heavier != null }
    assertEquals(2, checks.sumOf { it.sounds })
    assertEquals(heavier.decision.heavier!!.id, checks.last().step.follow?.id)
    checks.filter { it.decision.state.fall.heavy?.let { heavy -> heavy.live && (it.step.follow?.at ?: 0L) < heavy.shownAt } == true }
      .also { assertTrue(it.size >= 2) }.forEach { assertNull("no stage over it", it.step.says) }
    assertEquals("Llueve, hasta cerca de las 17:30" to "Fuerte", checks[10].step.says?.title() to checks[10].step.says?.detail()?.substringBefore(" ·"))
  }

  @Test fun `pauses, windows and ends that are not known`() {
    fun at20(rate: (Int) -> Double?) = run(0..20 step 10, rate = rate).last().step.says!!
    assertEquals("Moderada · luego vuelve cerca de las 16:20", at20 { if (it in 20 until 60 || it >= 80) 4.0 else 0.0 }.detail())
    assertEquals("Moderada · luego seco hasta cerca de las 16:40", at20 { if (it in 20 until 60 || it >= 100) 4.0 else 0.0 }.detail())
    assertEquals("Llueve, al menos hasta las 19:20", at20 { if (it >= 20) 4.0 else 0.0 }.title())
    val gaps = at20 { if (it in 20 until 50) 4.0 else if (it in 50 until 70) null else 0.0 }
    assertEquals("Llueve" to "Moderada", gaps.title() to gaps.detail())
    val dry = run(0..60 step 10) { if (it in 20 until 50) 4.0 else if (it in 130 until 150) null else 0.0 }.last().step.says!!
    assertEquals("Ya no llueve" to "Sin lluvia en los datos de las 16:00", dry.title() to dry.detail(now + 60 * MINUTE))
  }

  @Test fun `without an answer, or with old data, what is said is not renewed`() {
    val raining = run(0..30 step 10, rate = whole).last().state
    assertEquals(now + 60 * MINUTE, raining.follow!!.until)
    val old = check(raining, 40, age = 45, rate = whole)
    assertNull(old.step.says)
    assertEquals(raining.follow, old.step.follow)
    assertEquals("Rainbow failed: only the place counts", raining.follow, RainFollow.moved(raining.follow, here).follow)
    // The hours ended, or Rainbow failed all along: half an hour later it is over, and a check then does not revive it.
    assertNull(raining.normalized(now + 60 * MINUTE).follow)
    assertNull(check(raining, 70, rate = whole).step.follow)
  }

  @Test fun `another city ends it and the habitual locality does not`() {
    val raining = run(0..30 step 10, rate = whole).last().state
    val away = NowcastPlace.of(WeatherPoint(-34.15, -58.38), home = false)
    val left = check(raining, 40, place = away) { 0.0 }
    assertEquals(now, left.step.left)
    assertNull(left.step.follow)
    assertEquals(now, RainFollow.moved(raining.follow, away).left)
    val home = check(raining, 40, place = NowcastPlace.of(away.point, home = true)) { 0.0 }
    assertEquals(raining.follow to null, home.step.follow to home.step.left)
    assertNull(home.step.says)
  }

  @Test fun `a radar notice is followed from when Rainbow sees its rain`() {
    val given = NowcastState(warned = NowcastState.Warned(now, now + 20 * MINUTE, heaviest = 0.0, point = here.point, byRadar = true))
    val unseen = check(given, 10) { 0.0 }
    assertNull(unseen.step.follow)
    assertEquals(now, check(unseen.state, 20) { if (it in 20 until 60) 4.0 else 0.0 }.step.follow?.id)
  }

  @Test fun `its place is kept for whoever taps it, and it survives a restart`() {
    val state = run(0..60 step 10, rate = whole).last().state.normalized(now + 61 * MINUTE)
    assertEquals("forty minutes after it began", here.point, state.notified(now)?.point)
    val saved = NowcastState.decode(state.encode())
    assertEquals(state.follow, saved.follow)
    assertEquals(Stage.EASING, saved.follow!!.stage)
    assertEquals(Stage.STOPPING, check(saved, 70, rate = whole).step.follow?.stage)
    assertNull(NowcastState.decode("""{"rainAt":5,"warned":{"id":1,"first":2,"shown":2,"live":true,"retracted":false}}""").follow)
  }

  @Test fun `the decisions are the ones of before`() {
    assertEquals(6, NowcastRules.VERSION)
    val random = Random(1_119)
    repeat(300) { round ->
      val wet = random.nextDouble()
      val slots = slots(now) { if (random.nextInt(20) == 0) null else if ((it / 10 + round) % 7 < 3 && random.nextDouble() < wet) random.nextDouble() * 9 else 0.0 }
      val minutes = NowcastRules.minutes(slots, now)
      val before = minutes.indices.firstOrNull { i -> NowcastRules.wet(minutes[i]) && minutes.subList(i, minOf(i + 8, 240)).count(NowcastRules::wet) >= 5 }
      val reading = NowcastRules.read(slots, now) ?: return@repeat
      assertEquals(before?.let { now + it * MINUTE }, reading.onset?.at)
      val followed = NowcastState(follow = RainFollow(7L, false, here.point, now - MINUTE, now + 20 * MINUTE, Stage.RAINING))
      assertEquals(NowcastRules.decide(NowcastState(), reading, here, now), NowcastRules.decide(followed, reading, here, now).let { it.copy(state = it.state.copy(follow = null)) })
    }
  }

  @Test fun `a notice of another rain ends the one before`() {
    val wet = run(0..60 step 10, rate = { if (it in 20 until 45 || it in 110 until 160) 4.0 else 0.0 }).last().state
    assertEquals(now, wet.follow?.id)
    val next = check(wet.copy(follow = wet.follow!!.copy(until = now + 200 * MINUTE)), 90) { if (it in 110 until 160) 4.0 else 0.0 }
    assertNotNull(next.decision.notice)
    assertEquals(next.decision.notice!!.id to Stage.EXPECTED, next.step.follow?.let { it.id to it.stage })
  }
}
