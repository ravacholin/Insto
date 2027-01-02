package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.weather.WeatherPoint
import java.io.File
import java.time.Instant
import java.util.zip.GZIPInputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** What is recorded, decided again, and the rules that run in the shadow. */
class NowcastRecordingTest {
  @get:Rule val folder = TemporaryFolder()
  private val now = Instant.parse("2026-12-29T15:00:00Z").toEpochMilli()

  /** Four hours from [at], raining [mm] from [from] minutes after [now] on, for forty. */
  private fun slots(at: Long, from: Int?, mm: Double = 1.5) = List(240) { val begin = at + it * MINUTE
    NowcastSlot(begin, begin + MINUTE, if (from != null && begin - now in from * MINUTE until (from + 40) * MINUTE) mm else 0.0, null) }
  private fun frame(minute: Int, rainFrom: Int?, mm: Double = 1.5, edit: (NowcastFrame) -> NowcastFrame = { it }) = (now + minute * MINUTE).let { at ->
    edit(NowcastFrame(at, slots = slots(at, rainFrom, mm), snapshot = at / 1_000 - 60)) }
  private fun radar(minute: Int, startMinute: Int?, quality: RadarQuality = RadarQuality.HIGH) = (now + minute * MINUTE).let { at ->
    RadarNote(at, "RMA2", if (startMinute == null) RadarNote.View.DRY else RadarNote.View.ARRIVAL, if (startMinute == null) 0L else now + startMinute * MINUTE, at - 12 * MINUTE, quality = quality) }
  private fun episode(vararg frames: NowcastFrame, said: List<NowcastSaid> = emptyList()) = NowcastEpisode(frames.first().at, frames.last().at, frames.toList(), said)
  /** Dry until minute 60, when it rains; seen from half an hour before. */
  private val storm = episode(frame(0, null), frame(20, null), frame(30, 60), frame(40, 60), frame(50, 60), frame(60, 60), frame(80, 60), frame(120, null))

  @Test fun `a check survives the disk as it was`() {
    val full = frame(10, 40).copy(home = true, approximate = true, east = 1.2, north = -0.4, around = NowcastFrame.Around(3, 4, listOf(true, false, true, false)), radar = radar(10, 35),
      cells = RadarCells.Outlook.Arrival(now, RadarCells.Trend.GROWS), percent = 60, warning = true, hourly = mapOf(now to 60),
      decided = NowcastFrame.Decided(now, NowcastLog.Reason.AROUND, retracted = true, missed = true, radarOnly = true, confidence = NowcastConfidence.LOW),
      shadow = mapOf(NowcastRule.FUSION to now), cut = true, station = StationRain(now, true, 7))
    val holes = full.copy(slots = full.slots.filterIndexed { i, _ -> i !in 50..60 }.map { if (it.beginMillis % 7 == 0L) it.copy(rate = null) else it })
    val failed = NowcastFrame(now, error = NowcastError.NETWORK, cells = RadarCells.Outlook.Unknown)
    val episode = NowcastEpisode(now, now + 1, listOf(full, holes, failed, NowcastFrame(now, cells = RadarCells.Outlook.Dry)), listOf(NowcastSaid(now, true)), since = 9)
    assertEquals(episode, NowcastEpisode.decode(episode.encode()))
    assertEquals(NowcastError.NETWORK, failed.input().failure!!.error)
    assertEquals(full.input().reading, NowcastRules.read(full.slots, full.at))
    val recording = NowcastRecording(listOf(full), NowcastRecording.Open(1, 2, 3, listOf(NowcastSaid(4, false)), 9), 5, mapOf(NowcastRule.CELLS to NowcastState(lastRunAt = 6)), mapOf(7L to 8L),
      mapOf(NowcastRule.LOCAL to NowcastRecording.Versus(NowcastTally(mapOf(Evidence.STATION to NowcastScore(1, 2, 3, 4, 5, listOf(6), 7, 8, 9))))), 10)
    assertEquals(recording, NowcastRecording.decode(recording.encode()))
  }

  @Test fun `an episode goes from two hours before to an hour and a half after`() {
    var recording = NowcastRecording()
    var closed: NowcastEpisode? = null
    fun check(minute: Int, marked: Boolean = false) { recording.plus(frame(minute, null), marked).let { (next, ended) -> recording = next; closed = ended ?: closed } }
    for (minute in 0..400 step 20) check(minute)
    assertEquals("three hours", 220, ((recording.frames.first().at - now) / MINUTE).toInt())
    assertEquals(400 * MINUTE, recording.dryMillis)
    check(420, marked = true)
    check(440)
    check(460, marked = true)
    for (minute in 480..540 step 20) check(minute)
    assertNull(closed)
    check(560)
    assertEquals(listOf(300, 540), closed!!.frames.let { listOf(it.first(), it.last()) }.map { ((it.at - now) / MINUTE).toInt() })
    assertEquals(mapOf(closed!!.id to closed!!.until), recording.unsettled)
    assertEquals("an episode is not a dry hour", 420 * MINUTE, recording.dryMillis)
    assertEquals(0.0 to 0.0, recording.begin(now + 1_000 * MINUTE, 3.0 to 1.0).second)
    assertEquals(3.0 to 1.0, recording.begin(now + 570 * MINUTE, 3.0 to 1.0).second)
  }

  @Test fun `the files have no coordinates, stay within their limits and can be deleted`() {
    val recorder = NowcastRecorder(folder.root)
    assertEquals(listOf(4L, 5L), NowcastRecording.excess((1L..70L).associateWith { if (it < 6) 1L else 1L }.filterKeys { it in 4..65 }))
    assertEquals(listOf(1L, 2L), NowcastRecording.excess(mapOf(1L to 50L, 2L to 60L, 3L to 90L), room = 100))
    val (step, up) = NowcastFrame.offset(WeatherPoint(-34.604, -58.382), WeatherPoint(-34.604, -58.349))
    assertEquals(3.0 to 0.0, step to up)
    val closed = NowcastEpisode(storm.id, storm.until, storm.frames.map { it.copy(east = step) })
    var recording = recorder.save(NowcastRecording(frames = closed.frames, unsettled = mapOf(closed.id to closed.until)), closed, closed.until)
    for (file in File(folder.root, NowcastRecorder.DIR).listFiles()!!) {
      val text = GZIPInputStream(file.inputStream()).use { it.readBytes().decodeToString() }
      assertFalse(file.name, "34.6" in text || "58.3" in text || "\"lat\"" in text)
    }
    recorder.said(now + 40 * MINUTE, now + 60 * MINUTE, rained = true)
    assertEquals(listOf(NowcastSaid(now + 60 * MINUTE, true)), recorder.episode(closed.id)!!.said)
    assertEquals("nothing more will be said of it", emptyMap<Long, Long>(), recorder.save(recording, null, closed.until + 13 * 60 * MINUTE).also { recording = it }.unsettled)
    assertEquals(1, recording.versus.getValue(NowcastRule.FUSION).current.solid.rains)
    assertEquals(recording, recorder.recording())
    assertTrue(recorder.clear())
    assertEquals(NowcastRecording() to emptyList<Long>(), recorder.recording() to recorder.ids())
  }

  @Test fun `the same episode always gives the same, and fewer checks are only the ones recorded`() {
    val first = NowcastReplay.run(storm, NowcastRule.CURRENT)
    // 1.5 mm/h waits for the second check: seen at 30, confirmed at 40.
    assertEquals(listOf(NowcastReplay.Given(now + 40 * MINUTE, now + 60 * MINUTE)), first)
    repeat(3) { assertEquals(first, NowcastReplay.run(NowcastEpisode.decode(storm.encode()), NowcastRule.CURRENT)) }
    assertEquals(listOf(now + 60 * MINUTE), NowcastReplay.rains(storm).map { it.from })
    assertEquals(NowcastTally(mapOf(Evidence.RAINBOW to NowcastScore(1, 1, 1, 0, 0, listOf(20)), Evidence.NONE to NowcastScore(checks = 8))), NowcastReplay.compare(listOf(storm), NowcastRule.CURRENT))
    assertEquals(listOf(0, 20, 40, 60, 80, 120), NowcastReplay.frames(storm, NowcastRules.CALM).map { ((it.at - now) / MINUTE).toInt() })
    assertEquals("with a lower threshold it does not wait", now + 40 * MINUTE, NowcastReplay.run(storm, NowcastRule.CURRENT, RuleSet(strong = 1.0), NowcastRules.CALM).single().at)
    assertEquals(emptyList<Any>(), NowcastReplay.run(storm, NowcastRule.CURRENT, RuleSet(leadMax = 10 * MINUTE), NowcastRules.CALM))
  }

  @Test fun `what the person says goes before what Rainbow marked`() {
    assertEquals(emptyList<Any>(), NowcastReplay.rains(storm.copy(said = listOf(NowcastSaid(now + 62 * MINUTE, false)))))
    val denied = storm.copy(said = listOf(NowcastSaid(now + 60 * MINUTE, false)))
    assertEquals(0 to 1, NowcastReplay.compare(listOf(denied), NowcastRule.CURRENT)[Evidence.PERSON].let { it.hits to it.misses })
    val dry = episode(frame(0, null), frame(20, null), said = listOf(NowcastSaid(now + 10 * MINUTE, true)))
    assertEquals(NowcastTally(mapOf(Evidence.PERSON to NowcastScore(rains = 1), Evidence.NONE to NowcastScore(checks = 2))), NowcastReplay.compare(listOf(dry), NowcastRule.CURRENT))
    val unknown = episode(frame(30, 60), frame(40, 60))
    assertEquals("nobody looked afterwards", NowcastTally(mapOf(Evidence.NONE to NowcastScore(unknown = 1, checks = 2))), NowcastReplay.compare(listOf(unknown), NowcastRule.CURRENT))
  }

  @Test fun `each rule of the shadow has its own way`() {
    fun first(episode: NowcastEpisode, rule: NowcastRule) = NowcastReplay.run(episode, rule).firstOrNull()?.let { ((it.at - now) / MINUTE).toInt() }
    // A light rain with the radar in favour: the fusion does not wait for the second check.
    val seen = storm.copy(frames = storm.frames.map { val minute = ((it.at - now) / MINUTE).toInt(); it.copy(radar = radar(minute, if (minute in 40..50) 60 else null)) })
    assertEquals(40, first(seen, NowcastRule.FUSION))
    assertEquals(40, first(seen, NowcastRule.RADAR))
    assertNull("the images were not good enough", first(seen.copy(frames = seen.frames.map { it.copy(radar = it.radar!!.copy(quality = RadarQuality.MEDIUM)) }), NowcastRule.RADAR))
    // Without Rainbow, only what looks at the radar goes on.
    val blind = seen.copy(frames = seen.frames.map { if (it.at in now + 30 * MINUTE..now + 50 * MINUTE) it.copy(slots = emptyList(), error = NowcastError.SERVER) else it })
    assertEquals(listOf(null, null, 40), listOf(NowcastRule.CURRENT, NowcastRule.FUSION, NowcastRule.RADAR).map { first(blind, it) })
    val cells = blind.copy(frames = blind.frames.map { it.copy(cells = if (it.at == now + 50 * MINUTE) RadarCells.Outlook.Arrival(now + 60 * MINUTE, RadarCells.Trend.STEADY) else RadarCells.Outlook.Unknown) })
    assertEquals(50, first(cells, NowcastRule.CELLS))
  }

  @Test fun `what the neighbors say only reaches their own rule`() {
    val hidden = radar(40, null).copy(view = RadarNote.View.NONE, gap = RadarGap.HIDDEN, quality = RadarQuality.NONE)
    val wide = hidden.copy(neighbors = RadarNote.Neighbors(RadarNote.View.ARRIVAL, now + 60 * MINUTE, RadarQuality.HIGH, 90))
    fun given(rule: NowcastRule, note: RadarNote) = NowcastReplay.run(episode(frame(20, null), frame(40, null) { it.copy(radar = note) }), rule).map { it.startAt }
    assertEquals(listOf(now + 60 * MINUTE), given(NowcastRule.NEIGHBORS, wide))
    for (rule in NowcastRule.entries - NowcastRule.NEIGHBORS) assertEquals("$rule", emptyList<Long>(), given(rule, wide))
    assertEquals(emptyList<Long>(), given(NowcastRule.NEIGHBORS, hidden))
    assertEquals("without a second reading, the first", listOf(now + 60 * MINUTE), given(NowcastRule.NEIGHBORS, radar(40, 60)))

    // The notices, with every switch of the radar on, the confidence, the pace, «Después» and the card.
    val place = NowcastPlace.of(WeatherPoint(-34.604, -58.382), home = false)
    val at = now + 40 * MINUTE
    val site = RadarSites.nearest(place.point)!!
    val zone = java.time.ZoneOffset.UTC
    fun told(note: RadarNote, rainFrom: Int?): List<Any?> {
      val input = NowcastInput(at, place, NowcastRules.read(slots(at, rainFrom), at), snapshot = at / 1_000 - 60, radar = note)
      val step = NowcastStep.run(NowcastState(), input, radarConfirms = true, rules = RuleSet(radarAlerts = true))
      val blind = NowcastStep.run(NowcastState(), input.copy(reading = null, failure = NowcastReply.Failed(NowcastError.SERVER)), radarConfirms = true, rules = RuleSet(radarAlerts = true))
      val minutes = RainOutlook.Minutes(slots(at, rainFrom), at)
      val picture = RadarPicture.of(site, place.point, note.frameAt, ByteArray(RadarSite.SIZE * RadarSite.SIZE), note, at)
      return listOf(step, blind).flatMap { listOf(it.decision.notice, it.decision.radarOnly, it.decision.askAround, it.state.copy(radar = null)) } +
        listOf(NowcastConfidence.trust(input, null), NowcastRules.attentive(input.reading, null, null, null, at, note), note.said(), note.available(),
          NowcastText.about(step.state, place.point).let { NowcastText.doubted(minutes, it, at) to NowcastText.seen(it, at, zone) }, NowcastText.radar(note, at, zone), picture.heading, picture.arriving, picture.spoken(zone))
    }
    for (rainFrom in listOf(null, 60)) assertEquals(told(hidden, rainFrom), told(wide, rainFrom))
  }

  @Test fun `a localized storm needs the point the rain comes over, or two others`() {
    fun around(agree: List<Boolean>, radar: RadarNote? = null) =
      NowcastShadow.around(frame(0, 20).copy(around = NowcastFrame.Around(1 + agree.count { it }, 4, agree), radar = radar).input()) as NowcastRules.Around.Points
    val north = listOf(true, false, false, false)
    val west = listOf(false, false, false, true)
    val eastward = radar(0, 20).copy(east = 1.0, south = 0.1)
    assertEquals("nothing says where it comes from", 3, around(north).count)
    assertEquals(3, around(west, eastward).count)
    assertEquals(1, around(north, eastward).count)
    assertEquals(3, around(listOf(true, true, false, false), eastward).count)
    assertEquals(1, around(List(4) { false }).count)
    // Too near for a second check and too short to go out by itself.
    val local = episode(frame(0, null), frame(8, 20) { it.copy(slots = slots(it.at, 20).map { slot -> if (slot.beginMillis >= now + 31 * MINUTE) slot.copy(rate = 0.0) else slot },
      around = NowcastFrame.Around(2, 4, west), radar = eastward) })
    assertEquals(emptyList<Any>() to 1, NowcastReplay.run(local, NowcastRule.CURRENT) to NowcastReplay.run(local, NowcastRule.LOCAL).size)
  }

  @Test fun `a rule is proposed with thirty rains and a clear gain`() {
    fun score(rains: Int, foretold: Int, misses: Int, lead: Int = 15) = NowcastScore(rains, foretold, foretold, misses, 0, List(foretold) { lead })
    fun verdict(own: NowcastScore, current: NowcastScore = score(40, 20, 5), sooner: List<Int> = List(20) { 0 }) = NowcastProposal.of(NowcastRecording.Versus(NowcastTally(mapOf(Evidence.STATION to current)), NowcastTally(mapOf(Evidence.PERSON to own)), sooner))
    assertEquals(NowcastProposal.Verdict.Missing(30), NowcastProposal.of(null))
    assertEquals(NowcastProposal.Verdict.Missing(1), verdict(score(29, 29, 0), score(29, 5, 0)))
    assertEquals(NowcastProposal.Verdict.Reached, verdict(score(40, 24, 6)))
    assertEquals("3 points more", NowcastProposal.Verdict.NotBetter, verdict(score(40, 21, 5)))
    assertEquals("precision falls", NowcastProposal.Verdict.NotBetter, verdict(score(40, 30, 10)))
    assertEquals("the other way round", NowcastProposal.Verdict.Reached, verdict(score(40, 20, 1)))
    assertEquals("too few announced by both", NowcastProposal.Verdict.Untimed, verdict(score(40, 24, 6), sooner = List(4) { 9 }))
    assertEquals("all there are", NowcastProposal.Verdict.Reached, verdict(score(40, 24, 6), score(40, 2, 1), sooner = listOf(-1, -2)))
    assertEquals("later", NowcastProposal.Verdict.NotBetter, verdict(score(40, 24, 6), sooner = List(20) { -3 }))
    assertEquals("the current rule announced none", NowcastProposal.Verdict.Reached, verdict(score(40, 24, 6), score(40, 0, 0), sooner = emptyList()))
    assertEquals("wrong more often than right", NowcastProposal.Verdict.NotBetter, verdict(score(40, 10, 20), score(40, 0, 0), sooner = emptyList()))
    assertEquals("Faltan 30 lluvias confirmadas por vos o por una estación para poder compararla.", NowcastLabText.verdict(NowcastProposal.of(null)))
    assertEquals("Precisión: 20 de 25 avisos (80 %) · cobertura: 20 de 40 lluvias (50 %) · anticipación estimada: 15 min.", NowcastLabText.score(score(40, 20, 5)))
  }

  @Test fun `the notice of the radar alone is one, and only the radar takes it back`() {
    val place = NowcastPlace.of(WeatherPoint(-34.6, -58.4), home = false)
    val on = RuleSet(radarAlerts = true)
    fun input(minute: Int, startMinute: Int?, rainFrom: Int? = null, down: Boolean = false, quality: RadarQuality = RadarQuality.HIGH) = (now + minute * MINUTE).let { at ->
      NowcastInput(at, place, if (down) null else NowcastRules.read(slots(at, rainFrom), at), NowcastReply.Failed(NowcastError.SERVER).takeIf { down }, at / 1_000, radar = radar(minute, startMinute, quality)) }
    fun NowcastState.run(input: NowcastInput, rules: RuleSet = on) = NowcastStep.run(this, input, radarConfirms = false, rules = rules)
    for (down in listOf(true, false)) {
      assertNull("off", NowcastState().run(input(0, 20, down = down), RuleSet()).decision.notice)
      assertNull(NowcastState().run(input(0, 20, down = down, quality = RadarQuality.MEDIUM)).decision.notice)
      assertNull("too far, only recorded", NowcastState().run(input(0, 30, down = down)).decision.also { assertEquals(now, it.radarOnly!!.id) }.notice)
      val first = NowcastState().run(input(0, 20, down = down))
      assertEquals(NowcastLog.Reason.ALONE to now + 20 * MINUTE, first.decision.notice!!.let { it.reason to it.startAt })
      assertNull("one record", first.decision.radarOnly)
      assertEquals(first.state, NowcastState.decode(first.state.encode()))
      val second = first.state.run(input(10, 24, down = down))
      assertNull(second.decision.notice)
      assertEquals(now + 24 * MINUTE, second.decision.kept!!.startAt)
      // Rainbow not seeing it says nothing; the radar has to stop seeing it twice.
      val doubt = first.state.run(input(5, null, down = down))
      assertNull(doubt.decision.retract)
      assertEquals(now, doubt.state.run(input(15, null, down = down)).decision.retract)
      assertNull(doubt.state.run(input(15, 22, down = down)).decision.retract)
    }
    // Rainbow sees the same rain: the same notice, now with its words.
    val joined = NowcastState().run(input(0, 20)).state.run(input(10, 20, rainFrom = 22))
    assertNull(joined.decision.notice)
    assertEquals(now to 1.5, joined.decision.kept!!.let { it.id to it.heaviest })
  }
}
