package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.speech.StoredKey
import java.time.Instant
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Who says whether it rained in what was recorded, and what leaves the phone (1.119.0). */
class NowcastEvidenceTest {
  /** On the hour, as the stations report. */
  private val now = Instant.parse("2026-12-29T15:00:00Z").toEpochMilli()
  private fun frame(minute: Int, rain: Int?, decided: Int? = null, east: Double = 0.0, station: StationRain? = null, radar: RadarNote? = null) = (now + minute * MINUTE).let { at ->
    NowcastFrame(at, east = east, slots = List(240) { NowcastSlot(at + it * MINUTE, at + (it + 1) * MINUTE, if (rain != null && minute + it in rain until rain + 40) 1.5 else 0.0, null) },
      decided = decided?.let { NowcastFrame.Decided(now + it * MINUTE) }, station = station, radar = radar) }
  private fun hour(minute: Int, wet: Boolean, km: Int = 8) = StationRain(now + minute * MINUTE, wet, km)
  private fun episode(vararg frames: NowcastFrame, said: List<NowcastSaid> = emptyList()) = NowcastEpisode(frames.first().at, frames.last().at, frames.toList(), said)
  private fun NowcastEpisode.scored() = NowcastReplay.score(this, NowcastReplay.given(this), NowcastReplay.rains(this))
  /** Announced at 20 for minute 40, when Rainbow marks it. */
  private fun storm(vararg station: StationRain, said: Boolean? = null) = episode(frame(0, null), frame(20, 40, 40), frame(40, 40), frame(60, 40), frame(90, null),
    *station.mapIndexed { i, hour -> frame(130 + i * 10, null, station = hour) }.toTypedArray(), said = listOfNotNull(said?.let { NowcastSaid(now + 40 * MINUTE, it) }))

  @Test fun `the person goes before the station, and the station before Rainbow`() {
    fun told(episode: NowcastEpisode) = NowcastReplay.rains(episode).map { Triple(it.by, it.start, it.km) }
    assertEquals(listOf(Triple(Evidence.RAINBOW, Evidence.RAINBOW, null)), told(storm()))
    assertEquals(listOf(Triple(Evidence.STATION, Evidence.RAINBOW, 8)), told(storm(hour(60, true), hour(120, false))))
    assertEquals(listOf(Triple(Evidence.PERSON, Evidence.RAINBOW, null)), told(storm(hour(60, false), said = true)))
    assertEquals("one hour alone does not deny it", Evidence.RAINBOW, NowcastReplay.rains(storm(hour(120, false))).single().by)
    // Rainbow marked it and the person denied it, or the station did.
    for ((denied, by) in listOf(storm(hour(60, true), said = false) to Evidence.PERSON, storm(hour(60, false)) to Evidence.STATION)) {
      assertEquals(emptyList<Any>(), NowcastReplay.rains(denied))
      assertEquals("$by", NowcastScore(misses = 1), denied.scored()[by])
      assertEquals(NowcastScore(), denied.scored()[Evidence.RAINBOW])
    }
  }

  @Test fun `a rain only the station saw counts, without its minute`() {
    val dry = arrayOf(frame(0, null), frame(20, null), frame(40, null), frame(60, null), frame(80, null, station = hour(60, true, km = 12)), frame(130, null, station = hour(120, true)))
    val missed = episode(*dry)
    assertEquals(listOf(NowcastReplay.Rain(now, now + 60 * MINUTE, Evidence.STATION, Evidence.STATION, km = 12)), NowcastReplay.rains(missed))
    assertEquals(NowcastScore(rains = 1), missed.scored()[Evidence.STATION])
    val foretold = missed.copy(frames = missed.frames.map { if (it.at == now + 20 * MINUTE) it.copy(decided = NowcastFrame.Decided(now + 40 * MINUTE)) else it })
    assertEquals("a hit, and no minutes", NowcastScore(rains = 1, foretold = 1, hits = 1), foretold.scored()[Evidence.STATION])
    assertEquals("the person was there", emptyList<Any>(), NowcastReplay.rains(missed.copy(said = listOf(NowcastSaid(now + 40 * MINUTE, false)))))
    assertEquals("it had begun before anybody looked", emptyList<Any>(), NowcastReplay.rains(episode(*dry.drop(1).toTypedArray())))
    assertEquals("already raining for Rainbow: no beginning", emptyList<Any>(), NowcastReplay.rains(episode(frame(0, -30), frame(20, null), frame(80, null, station = hour(60, true)))))
  }

  @Test fun `thirty rains only Rainbow marked are not enough to propose a rule`() {
    fun verdict(episode: NowcastEpisode) = NowcastProposal.of((1..30).fold(NowcastRecording()) { all, _ -> all.settled(episode) }.versus[NowcastRule.FUSION])
    assertEquals(NowcastProposal.Verdict.Missing(30), verdict(storm()))
    assertEquals(NowcastProposal.Verdict.NotBetter, verdict(storm(hour(60, true))))
  }

  @Test fun `a rain goes with one notice and a notice with one rain`() {
    val twice = episode(frame(0, null), frame(20, 50, 45), frame(30, 50, 50), frame(50, 50), frame(90, 50))
    assertEquals("the nearest one", NowcastScore(1, 1, 1, leads = listOf(20), repeated = 1), twice.scored()[Evidence.RAINBOW])
    val late = episode(frame(0, null), frame(20, 20, 30), frame(60, null), frame(100, null))
    assertEquals("the notice came with the rain", 1, late.scored()[Evidence.RAINBOW].hits)
    // Two episodes that share their first hours count what is in both once.
    val second = NowcastEpisode(now + 200 * MINUTE, now + 290 * MINUTE, storm().frames + frame(200, null) + frame(290, null))
    val both = NowcastReplay.compare(listOf(second, storm()), NowcastRule.CURRENT)
    assertEquals(1, both[Evidence.RAINBOW].rains)
    assertEquals(7, both[Evidence.NONE].checks)
  }

  @Test fun `a travel of more than ten kilometres ends the episode`() {
    val first = NowcastRecording().plus(frame(0, null), true).first
    assertNull(first.plus(frame(10, null, east = 9.0), false).second)
    val (next, closed) = first.plus(frame(10, null, east = 6.0), false).first.plus(frame(20, null, east = 12.0), true)
    assertEquals(listOf(now, now + 10 * MINUTE), closed!!.frames.map { it.at })
    assertEquals(now + 10 * MINUTE, closed.until)
    assertEquals("of the hours before, only what was near", listOf(now + 10 * MINUTE, now + 20 * MINUTE), next.frames.map { it.at })
    assertEquals(Triple(now + 20 * MINUTE, now + 10 * MINUTE, closed.until), next.open!!.let { Triple(it.id, it.from, it.since) })
    assertEquals(next, NowcastRecording.decode(next.encode()))
    assertEquals("no dry hours on the way", 0L, NowcastRecording().plus(frame(0, null), false).first.plus(frame(10, null, east = 50.0), false).first.dryMillis)
  }

  @Test fun `an episode with the radar hardly asked says nothing of its rules`() {
    fun radar(gap: RadarGap?, sparse: Boolean) = RadarNote(now, "RMA2", gap = gap, sparse = sparse)
    val idle = storm().let { it.copy(frames = it.frames.map { frame -> frame.copy(radar = radar(RadarGap.OLD, true)) }) }
    val asked = storm().let { it.copy(frames = it.frames.map { frame -> frame.copy(radar = radar(RadarGap.OLD, false)) }) }
    assertEquals(listOf(true, false), listOf(idle, asked).map { it.radarIdle })
    assertEquals(setOf(NowcastRule.FUSION, NowcastRule.LOCAL), NowcastRecording().settled(idle).versus.filterValues { it != NowcastRecording.Versus() }.keys)
    assertEquals(NowcastTally(), NowcastReplay.compare(listOf(idle), NowcastRule.RADAR))
    assertEquals("1 episodio se grabó mientras el radar casi no consultaba: no cuenta para «Células», «Solo radar» ni «Radar con vecinos».", NowcastLabText.idle(listOf(idle, asked)))
    // 1.118.0 did not say, and the calm pace did not ask on purpose.
    val old = org.json.JSONObject(idle.encode()).also { o -> o.remove("since"); o.getJSONArray("frames").let { all -> for (i in 0 until all.length()) all.getJSONObject(i).getJSONObject("radar").remove("sparse") } }
    assertEquals(idle, NowcastEpisode.decode(old.toString()))
  }

  @Test fun `the recordings of 1_118_0 are still read, and its rules measured again`() {
    val score = """{"rains":30,"foretold":9,"hits":9,"misses":1,"retracted":0,"leads":[10],"checks":5}"""
    val text = """{"version":1,"frames":[{"at":5,"slots":[]}],"open":{"id":5,"from":1,"until":9,"said":[{"at":6,"rained":true}]},"dry":7,"shadows":{},"unsettled":{"3":4},
      "versus":{"CELLS":{"current":$score,"own":$score}}}"""
    val recording = NowcastRecording.decode(text)
    assertEquals(NowcastRecording.Open(5, 1, 9, listOf(NowcastSaid(6, true))), recording.open)
    assertEquals(Triple(7L, mapOf(3L to 4L), emptyMap<Any, Any>()), Triple(recording.dryMillis, recording.unsettled, recording.versus))
    assertNull(recording.frames.single().station)
  }

  @Test fun `the recordings of 1_120_0 have no second reading, and the rules are measured again`() {
    val score = """{"rains":30,"foretold":9,"hits":9,"misses":1,"retracted":0,"leads":[10],"checks":5}"""
    val radar = """{"at":5,"radar":"RMA2","view":"NONE","start":0,"frame":4,"learned":36,"gap":"HIDDEN","errorAt":0,"quality":"NONE","known":20,"east":0.5,"south":0.1,"sparse":false}"""
    val note = RadarNote(5, "RMA2", frameAt = 4, learned = 36, gap = RadarGap.HIDDEN, known = 20, east = 0.5, south = 0.1)
    val recording = NowcastRecording.decode("""{"version":2,"frames":[{"at":5,"slots":[],"radar":$radar}],"dry":7,"shadows":{},"unsettled":{},"versus":{"RADAR":{"current":{"STATION":$score},"own":{"STATION":$score}}}}""")
    assertEquals(note, recording.frames.single().radar)
    assertEquals(emptyMap<Any, Any>(), recording.versus)
    val state = org.json.JSONObject(NowcastState(radar = note).encode()).put("radar", org.json.JSONObject(radar))
    assertEquals(note, NowcastState.decode(state.toString()).radar)
    val wide = note.copy(neighbors = RadarNote.Neighbors(RadarNote.View.ARRIVAL, 9, RadarQuality.MEDIUM, 70))
    assertEquals(wide, NowcastState.decode(NowcastState(radar = wide).encode()).radar)
  }

  @Test fun `what is exported says neither where nor when`() {
    val radar = RadarNote(now, "RMA2", RadarNote.View.ARRIVAL, now + 40 * MINUTE, now - 12 * MINUTE, quality = RadarQuality.HIGH, east = 12.5)
    val source = storm(hour(60, true), said = true).let { it.copy(frames = it.frames.mapIndexed { i, frame -> frame.copy(home = true, east = 3.2, north = -4.1, snapshot = now / 1_000, hourly = mapOf(now to 40),
      radar = if (i == 1) radar.copy(radar = "RMA6") else radar, cells = RadarCells.Outlook.Arrival(now + 40 * MINUTE, RadarCells.Trend.STEADY)) }) }
    val json = NowcastExport.json(NowcastRecording().settled(source), listOf(source), "1.119.0 (158)")
    val text = json.toString()
    assertEquals(listOf("1.119.0 (158)", NowcastRules.VERSION, NowcastRule.VERSION), listOf("app", "rule", "shadowRule").map(json::get))
    val sites = RadarSites.all.flatMap { listOf(it.id, it.name) }
    for (word in sites + listOf("Capital", "clave", "lat", "lon", "\"east\":3.2", "-4.1", "north")) assertFalse(word, "\"$word" in text || word in sites && word in text || word.startsWith("-") && word in text)
    assertFalse("no date: nothing as large as one", Regex("\\d{8,}").containsMatchIn(text))
    val episode = json.getJSONArray("episodes").getJSONObject(0)
    val checks = episode.getJSONArray("checks")
    assertEquals(listOf(0L, 1_200L), listOf(0, 1).map { checks.getJSONObject(it).getLong("at") })
    assertEquals(listOf("A", "B", "A"), (0..2).map { checks.getJSONObject(it).getJSONObject("radar").getString("radar") })
    assertEquals("PERSON", episode.getJSONArray("rains").getJSONObject(0).getString("by"))
    assertEquals("dry, rain, dry", 3, checks.getJSONObject(1).getJSONArray("rain").length())
    assertTrue("${text.length}", text.length < 12_000)
  }

  @Test fun `neither the hour of a station nor an answer says the minute`() {
    for (episode in listOf(storm(hour(60, true)), storm(said = true))) assertEquals(emptyList<Int>(), episode.scored().solid.leads)
  }

  @Test fun `minutes that are not known are not zero`() {
    fun score(foretold: Int, leads: List<Int>) = NowcastTally(mapOf(Evidence.STATION to NowcastScore(40, foretold, foretold, 0, leads = leads)))
    val verdict = NowcastProposal.of(NowcastRecording.Versus(score(20, emptyList()), score(36, List(36) { 1 })))
    assertEquals(NowcastProposal.Verdict.Untimed, verdict)
  }

  @Test fun `an hour of a station or an answer confirms one rain`() {
    val two = episode(frame(0, null), frame(20, 20), frame(64, null), frame(70, 70), frame(110, 70), frame(130, null))
    fun told(episode: NowcastEpisode) = NowcastReplay.rains(episode).map { ((it.from - now) / MINUTE).toInt() to it.by }
    assertEquals(listOf(20 to Evidence.RAINBOW, 70 to Evidence.RAINBOW), told(two))
    val station = two.copy(frames = two.frames.map { if (it.at == now + 70 * MINUTE) it.copy(station = hour(60, true)) else it })
    assertEquals("the hour before the second one", listOf(20 to Evidence.STATION, 70 to Evidence.RAINBOW), told(station))
    assertEquals("the nearest", listOf(20 to Evidence.RAINBOW, 70 to Evidence.PERSON), told(two.copy(said = listOf(NowcastSaid(now + 46 * MINUTE, true)))))
  }

  /** Light rain at 40 that the radar sees too: the fusion announces it at 18, and the current rule only with a [second] check. */
  private fun confirmed(second: Boolean, person: Boolean): NowcastEpisode {
    fun seen(minute: Int) = frame(minute, 40, radar = RadarNote(now + minute * MINUTE, "RMA2", RadarNote.View.ARRIVAL, now + 40 * MINUTE, now + (minute - 5) * MINUTE, quality = RadarQuality.HIGH))
    return episode(*listOfNotNull(frame(0, null), seen(18), if (second) seen(28) else null, frame(40, 40), frame(60, 40), frame(90, null),
      frame(130, null, station = if (person) null else hour(60, true))).toTypedArray(), said = if (person) listOf(NowcastSaid(now + 40 * MINUTE, true)) else emptyList())
  }

  @Test fun `a rule that is clearly better reaches the criterion with thirty confirmed rains`() {
    fun versus(both: Int, alone: Int) = ((1..both).map { true } + (1..alone).map { false }).foldIndexed(NowcastRecording()) { i, all, second -> all.settled(confirmed(second, person = i % 2 == 0)) }
      .versus.getValue(NowcastRule.FUSION)
    val mixed = versus(both = 12, alone = 18)
    assertEquals(listOf(30, 12, 30, 30), listOf(mixed.current.solid.rains, mixed.current.solid.foretold, mixed.own.solid.rains, mixed.own.solid.foretold))
    assertEquals("only what both announced", List(12) { 10 }, mixed.sooner)
    assertEquals(NowcastProposal.Verdict.Reached, NowcastProposal.of(mixed))
    assertEquals("the current rule announced none", NowcastProposal.Verdict.Reached, NowcastProposal.of(versus(both = 0, alone = 30)))
    assertEquals(NowcastProposal.Verdict.Missing(1), NowcastProposal.of(versus(both = 12, alone = 17)))
    val recording = NowcastRecording(versus = mapOf(NowcastRule.FUSION to mixed))
    assertEquals(recording, NowcastRecording.decode(recording.encode()))
  }

  @Test fun `a notice counts as it was decided, delivered or not`() {
    val episode = confirmed(second = true, person = true)
    val silent = episode.copy(frames = episode.frames.map { it.copy(decided = null) })
    val posted = episode.copy(frames = episode.frames.map { if (it.at == now + 28 * MINUTE) it.copy(decided = NowcastFrame.Decided(now + 40 * MINUTE)) else it })
    assertEquals(NowcastRecording().settled(posted).versus, NowcastRecording().settled(silent).versus)
  }
}
