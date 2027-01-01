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

  private class Checked(val decision: NowcastRules.Decision, val step: RainFollow.Step, val seen: RainFollow.Seen) {
    val state get() = decision.state.copy(follow = step.follow, end = seen.end.kept)
    val sounds get() = listOfNotNull(decision.notice?.id, decision.late?.id, decision.heavier?.id).size + if (decision.kept?.loud == true) 1 else 0
  }
  private fun slots(at: Long, rate: (Int) -> Double?) = List(240) { NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, rate(((at - now) / MINUTE).toInt() + it), null) }
  /** One check at [minute] from 15:00; [rate] by minute from then. */
  private fun check(state: NowcastState, minute: Int, place: NowcastPlace = here, age: Int? = 5, rate: (Int) -> Double?): Checked {
    val at = now + minute * MINUTE
    val slots = slots(at, rate)
    val reading = NowcastRules.read(slots, at)!!
    val snapshot = age?.let { (at - it * MINUTE) / 1_000 }
    val before = state.normalized(at)
    val decision = NowcastRules.decide(before, reading, place, at, snapshot = snapshot)
    val seen = RainFollow.Seen(at, place, reading, slots, RainOutlook.Doubts(NowcastRules.stale(snapshot, at)), snapshot, before = before.end, episode = decision.state.episode(place.home)?.id)
    return Checked(decision, RainFollow.step(before, decision, seen), seen)
  }
  private fun run(minutes: IntProgression, from: NowcastState = NowcastState(), age: Int? = 5, rate: (Int) -> Double?): List<Checked> {
    var state = from
    return minutes.map { minute -> check(state, minute, age = age, rate = rate).also { state = it.state } }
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

  @Test fun `scattered drops, a short pause and gaps do not end a rain`() {
    val raining = run(0..30 step 10) { if (it in 20 until 100) 1.0 else 0.0 }.last().state
    val ways = mapOf<String, (Int) -> Double?>("drops" to { if (it < 100 && it % 3 == 0) 1.0 else 0.0 }, "a pause" to { if (it in 52 until 100) 1.0 else 0.0 },
      "gaps" to { if (it in 42 until 50) null else 0.0 })
    for ((name, rate) in ways) for (age in listOf(5, null)) {
      val unsure = check(raining, 40, age = age, rate = rate)
      assertEquals(name, raining.follow!!.id to Stage.UNSURE, unsure.step.follow?.let { it.id to it.stage })
      assertEquals(name, "Parece que está parando" to if (name == "a pause") "Puede volver cerca de las 15:50" else "Todavía puede lloviznar", unsure.step.says!!.let { it.title() to it.detail() })
      assertEquals("$name: silent", 0, unsure.sounds)
      assertEquals(unsure.step.follow, NowcastState.decode(unsure.state.encode()).follow)
      assertEquals(unsure.state.end, NowcastState.decode(unsure.state.encode()).end)
    }
  }

  @Test fun `a clear end is said at once, and the other one with a second look, also without the date of the data`() {
    for (age in listOf(5, null)) {
      val raining = run(0..30 step 10, age = age) { if (it in 20 until 100) 1.0 else 0.0 }.last().state
      assertEquals(Stage.STOPPED, check(raining, 40, age = age) { 0.0 }.step.follow?.stage)
      // Dry for twenty minutes and nothing known after them.
      val hazy = { minute: Int -> if (minute in 60..70) null else 0.0 }
      val once = check(raining, 40, age = age, rate = hazy)
      assertEquals(Stage.UNSURE, once.step.follow?.stage)
      assertEquals(Stage.STOPPED, check(once.state, 45, age = age, rate = { if (it in 65..75) null else 0.0 }).step.follow?.stage)
      // The same data looked at again is not a second look.
      if (age != null) assertEquals(Stage.UNSURE, check(once.state, 44, age = age + 4, rate = hazy).step.follow?.stage)
      assertEquals("a drop in between begins it again", Stage.UNSURE, check(check(once.state, 50, age = age) { if (it == 55) 1.0 else 0.0 }.state, 60, age = age, rate = { if (it in 80..90) null else 0.0 }).step.follow?.stage)
    }
  }

  @Test fun `a rain that comes back goes on with the same notice, and one that is never clear leaves`() {
    val showers = run(0..120 step 10) { if (it in 20 until 35 || it in 45 until 70 || it in 85 until 110) 4.0 else 0.0 }
    assertEquals(1, showers.sumOf { it.sounds })
    assertEquals(setOf(now), showers.mapNotNull { it.step.follow?.id }.toSet())
    assertTrue("${showers.map { it.step.follow?.stage }}", showers.dropLast(2).none { it.step.follow?.stage == Stage.STOPPED })
    assertEquals(listOf(Stage.STOPPED, Stage.STOPPED), showers.takeLast(2).map { it.step.follow?.stage })
    val drops = run(0..80 step 10) { if (it in 20 until 40) 4.0 else if (it >= 40 && it % 4 == 0) 0.5 else 0.0 }
    assertEquals(listOf(Stage.UNSURE, Stage.UNSURE, Stage.UNSURE, null, null), drops.takeLast(5).map { it.step.follow?.stage })
    assertEquals("until more rain would be another", now + 70 * MINUTE, drops[6].step.says!!.until)
  }

  @Test fun `what follows the rain and what says that it stops never contradict each other`() {
    val random = Random(1_123)
    repeat(200) { round ->
      var state = NowcastState()
      var stop: RainStop? = null
      val rates = List(600) { minute -> if (random.nextInt(25) == 0) null else if ((minute / 15 + round) % 5 < 3 && random.nextInt(10) < 7) 1.0 + random.nextInt(4) else 0.0 }
      for (minute in 0..200 step 10) {
        val at = now + minute * MINUTE
        if (NowcastRules.read(slots(at) { rates[it] }, at) == null) continue
        val checked = check(state, minute, age = if (round % 2 == 0) 5 else null) { rates[it] }
        val step = RainStop.step(stop, checked.seen, on = true, taken = checked.decision.given)
        state = checked.state
        stop = step.stop
        val one = checked.step.says?.stage ?: continue
        val two = step.says ?: continue
        assertEquals("$round at $minute", listOf(one == Stage.UNSURE, one == Stage.STOPPED), listOf(two.unsure, !two.raining && !two.unsure))
      }
    }
  }

  @Test fun `a rain followed by an earlier version is read and goes on`() {
    val raining = run(0..30 step 10, rate = whole).last().state
    val old = org.json.JSONObject(raining.encode()).also { it.remove("end"); it.getJSONObject("follow").remove("wet") }.toString()
    val read = NowcastState.decode(old)
    assertEquals(raining.follow, read.follow)
    assertEquals(Stage.UNSURE, check(read, 40) { if (it % 4 == 0) 0.5 else 0.0 }.step.follow?.stage)
    val stopped = run(0..90 step 10, rate = whole).last().state
    assertEquals("without what was kept of its end", Stage.STOPPED, check(stopped.copy(end = null), 100) { if (it % 4 == 0) 0.5 else 0.0 }.step.follow?.stage)
  }
}
