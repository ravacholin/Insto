package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastLog.Answer
import com.example.phone.nowcast.NowcastLog.Kind
import com.example.phone.nowcast.NowcastLog.Delivery
import com.example.phone.nowcast.NowcastLog.Reason
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.RadarNote.View
import com.example.phone.weather.SmnObservationParser
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowcastLogTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private fun at(hour: Int, minute: Int = 0, day: Int = 29) = LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
  private fun record(id: Long, answer: Answer = Answer.PENDING, home: Boolean = false, delivery: Delivery = Delivery.POSTED) =
    NowcastLog.Record(id, id, home = home, delivery = delivery, answer = answer, askedAt = if (answer == Answer.PENDING) 0 else id)
  private fun log(yes: Int, no: Int, unknown: Int = 0, none: Int = 0, home: Boolean = false): NowcastLog {
    val answers = List(yes) { Answer.YES } + List(no) { Answer.NO } + List(unknown) { Answer.UNKNOWN } + List(none) { Answer.NONE }
    return NowcastLog(answers.mapIndexed { i, answer -> record(i + 1L, answer, home) })
  }

  private fun said(view: View, radar: String = "RMA2") = NowcastLog.RadarSaid(radar, view, 0L, 15)

  @Test fun `each source has its line and the percentages wait for ten cases`() {
    assertEquals("todavía sin respuestas", NowcastLog().rainbow().text())
    assertEquals("acertó 7 de 9 · 2 falsos avisos · previó 7 de 7 lluvias", log(7, 2).rainbow().text())
    val measured = log(7, 3, unknown = 5, none = 3).omission(at(10))!!.omission(at(12))!!
    assertEquals("Rainbow: acertó 7 de 10 (70 %) · 3 falsos avisos · previó 7 de 9 lluvias · 2 sin prever", measured.sources().first())
    assertEquals("Radar: todavía sin respuestas", measured.sources().last())
    assertEquals("Omisiones: 2 anotadas · 0 detectadas · 0 sin confirmar", measured.omissions())
    assertEquals("3 sin respuesta · 5 «no sé» · 1.240 consultas este mes", measured.rest(1_240))
    assertEquals("0 sin respuesta · 1 consulta este mes", NowcastLog().rest(1))
  }

  @Test fun `the radar counts only when it had data, and each radar apart`() {
    val records = listOf(
      record(1, Answer.YES).copy(radar = said(View.ARRIVAL)), record(2, Answer.NO).copy(radar = said(View.ARRIVAL)),
      record(3, Answer.YES).copy(radar = said(View.DRY)), record(4, Answer.YES).copy(radar = said(View.NONE)), record(5, Answer.YES),
      record(6, Answer.YES).copy(kind = Kind.RADAR, radar = said(View.ARRIVAL)))
    assertEquals(listOf("Rainbow: acertó 4 de 5 · 1 falso aviso · previó 4 de 5 lluvias · 1 sin prever", "Radar: acertó 2 de 3 · 1 falso aviso · previó 2 de 3 lluvias · 1 sin prever"), NowcastLog(records).sources())
    val both = NowcastLog(records).omission(at(10), said(View.DRY, "RMA6"))!!.sources()
    assertEquals(listOf("Radar: acertó 2 de 3 · 1 falso aviso · previó 2 de 4 lluvias · 2 sin prever", "Radar de Ezeiza: acertó 2 de 3 · 1 falso aviso · previó 2 de 3 lluvias · 1 sin prever",
      "Radar de Mar del Plata: todavía sin respuestas · previó 0 de 1 lluvia · 1 sin prever"), both.drop(1))
  }

  @Test fun `the habitual locality is counted apart`() {
    val mixed = NowcastLog(log(1, 0).records + record(50, Answer.NO, home = true))
    assertEquals(1, mixed.rainbow().answered)
    assertEquals(1, mixed.rainbow(home = true).answered)
    assertNull(log(1, 0).homeSummary())
    assertTrue("acertó 0 de 1" in mixed.homeSummary()!!)
  }

  @Test fun `a detected omission is asked about and only a yes confirms it`() {
    val found = NowcastLog().detected(at(15), home = false, said(View.DRY))
    assertEquals(1, found.due(at(16, 10), zone).size)
    fun after(answer: Answer) = found.asked(at(15), at(15, 20)).answered(at(15), answer)
    assertEquals("Omisiones: 0 anotadas · 1 detectada · 0 sin confirmar", after(Answer.YES).omissions())
    assertEquals("todavía sin respuestas · previó 0 de 1 lluvia · 1 sin prever", after(Answer.YES).rainbow().text())
    assertEquals("a false «it rains now»", "Omisiones: 0 anotadas · 0 detectadas · 0 sin confirmar", after(Answer.NO).omissions())
    assertEquals(0, after(Answer.NO).rainbow().rains)
    assertEquals("Omisiones: 0 anotadas · 0 detectadas · 1 sin confirmar", after(Answer.UNKNOWN).omissions())
    assertEquals("Omisiones: 0 anotadas · 0 detectadas · 1 sin confirmar", found.expired(at(18, 20)).closed().omissions())
  }

  @Test fun `one rain is one record whoever noticed it`() {
    val byHand = NowcastLog().detected(at(15), false, null).omission(at(15, 29))!!
    assertEquals(Answer.YES, byHand.records.single().answer)
    assertNull("already said", byHand.omission(at(15, 29)))
    assertEquals(1, NowcastLog().omission(at(15))!!.detected(at(15, 29), false, null).records.size)
    assertEquals(2, NowcastLog().omission(at(15))!!.detected(at(15, 30), false, null).records.size)

    val radar = NowcastLog(listOf(record(at(14, 50)).copy(startAt = at(15, 15), kind = Kind.RADAR, radar = said(View.ARRIVAL))))
    val joined = radar.predicted(NowcastLog.Record(at(14, 50), at(15, 20), reason = Reason.LATE, radar = said(View.DRY))).records.single()
    assertEquals(Kind.PREDICTION, joined.kind)
    assertTrue("the radar said it first", joined.radarPredicted)
    assertEquals(Kind.DETECTED, radar.detected(at(15, 10), false, null).records.single().kind)
    val noted = radar.omission(at(15, 10))!!
    assertEquals("todavía sin respuestas · previó 0 de 1 lluvia · 1 sin prever", noted.rainbow().text())
    assertEquals("acertó 1 de 1 · previó 1 de 1 lluvia", noted.radar().text())
    val later = NowcastLog(listOf(record(at(15)).copy(radar = said(View.DRY)))).seconded(at(15), said(View.ARRIVAL))
    assertTrue(later.records.single().radarPredicted)
  }

  @Test fun `the log of 1_107_0 is still read`() {
    val old = NowcastLog.decode("""{"records":[
      {"id":1,"start":1,"omission":false,"peak":2.5,"confirmed":true,"home":false,"notice":"SHOWN","askedAt":9,"answer":"YES"},
      {"id":2,"start":2,"omission":false,"peak":1.5,"confirmed":false,"home":true,"notice":"SILENCED","askedAt":0,"answer":"PENDING"},
      {"id":3,"start":3,"omission":true,"peak":0,"confirmed":false,"home":false,"notice":"NOT_SHOWN","askedAt":0,"answer":"NONE"}]}""").records
    assertEquals(listOf(Kind.PREDICTION, Kind.PREDICTION, Kind.MANUAL), old.map { it.kind })
    assertEquals(listOf(Reason.CONFIRMED, Reason.STRONG, null), old.map { it.reason })
    assertEquals(NowcastLog(old), NowcastLog.decode(NowcastLog(old).encode()))
    val new = NowcastLog(listOf(record(5).copy(kind = Kind.RADAR, radar = said(View.ARRIVAL)), record(6).copy(reason = Reason.RADAR)))
    assertEquals(new, NowcastLog.decode(new.encode()))
  }

  @Test fun `the log of 1_111_0 is still read, and its rule is counted apart`() {
    val old = NowcastLog.decode("""{"records":[{"id":1,"start":2,"kind":"PREDICTION","peak":1.5,"reason":"STRONG","home":false,"notice":"SHOWN","askedAt":9,
      "answer":"YES","corrected":4,"radar":{"id":"RMA2","view":"ARRIVAL","start":3,"age":15}},
      {"id":5,"start":5,"kind":"DETECTED","peak":0,"home":false,"notice":"NOT_SHOWN","askedAt":0,"answer":"PENDING"}]}""")
    val first = old.records.first()
    assertEquals(listOf(1, 1), old.records.map { it.rule })
    assertEquals(4L to Reason.STRONG, first.expectedAt to first.reason)
    assertNull(first.watch)
    assertEquals(old, NowcastLog.decode(old.encode()))
    val both = NowcastLog(old.records + record(50, Answer.NO))
    assertEquals("acertó 0 de 1 · 1 falso aviso", both.rainbow().text())
    assertEquals("Con las reglas anteriores (2 registros): acertó 1 de 1 · previó 1 de 1 lluvia", both.earlier())
    assertNull(log(1, 1).earlier())
  }

  // ---- 1.112.0: what is measured without asking ----------------------------------------------------------------------

  private val start = at(15, 20)
  private fun watched(from: Long = at(15), home: Boolean = false) = NowcastLog(listOf(NowcastLog.Record(from, start, home = home, watch = NowcastLog.Watch(from))))
  /** A check every [every] minutes from 15:10 to [until]; [rain]: the ones that marked rain. */
  private fun NowcastLog.checks(until: Long = at(16, 30), every: Int = 10, rain: (Long) -> Boolean = { false }) =
    generateSequence(at(15, 10)) { it + every * MINUTE }.takeWhile { it <= until }.fold(this) { log, at -> log.checked(at, false, rain(at), near = true) }
  private fun NowcastLog.station(wet: Boolean, at: Long = at(16)) = observed(StationRain(at, wet), false, at(16, 30))
  private fun NowcastLog.auto(now: Long = at(16, 30)) = settled(now).records.single().auto

  @Test fun `Rainbow and the station together say whether it rained`() {
    val rain = watched().checks { it in at(15, 30)..at(15, 50) }
    assertEquals(NowcastLog.Auto.YES, rain.station(true).auto())
    assertEquals("without waiting for the end", NowcastLog.Auto.YES, watched().checks(at(15, 40)) { it == at(15, 30) }.station(true).auto(at(16, 5)))
    val dry = watched().checks().station(false)
    assertEquals(NowcastLog.Auto.NO, dry.auto())
    assertNull("the time is not over", dry.auto(at(16, 29)))
    val settled = dry.settled(at(16, 30))
    assertTrue("it is not asked", settled.due(at(16, 30), zone).isEmpty())
    assertNull(settled.nextQuestion(zone))
    assertEquals("acertó 0 de 1 · 1 falso aviso", settled.expired(at(23)).rainbow(by = NowcastLog.Judge.AUTO).text())
    assertEquals("0 sin respuesta · 1 resuelto sin preguntar · 1 consulta este mes", settled.rest(1))
    assertEquals(settled, NowcastLog.decode(settled.encode()))
    assertEquals("the person always has the last word", "acertó 1 de 1 · previó 1 de 1 lluvia", settled.answered(at(15), Answer.YES).rainbow().text())
  }

  @Test fun `they disagree or something is missing, and the person is asked`() {
    val rain = watched().checks { it == at(15, 30) }
    val cases = listOf(rain.station(false), watched().checks().station(true), rain, watched().checks(), watched().station(false),
      // Rainbow stopped answering, or the hour is of before.
      watched().checks(at(16, 10)).station(false), watched().checks(every = 30).station(false), watched().checks().station(false, at(15)),
      // The phone went somewhere else.
      watched().checks(at(15, 40)).checked(at(15, 50), false, true, near = false).station(true),
      // The checks of the habitual locality are not of this rain.
      watched(home = true).checks { true }.station(true), NowcastLog(listOf(record(start))))
    cases.forEachIndexed { i, log ->
      assertNull("$i", log.auto())
      assertEquals("$i", 1, log.settled(at(16, 30)).due(at(16, 30), zone).size)
    }
    // With two hours inside, both are needed.
    val long = NowcastLog(listOf(NowcastLog.Record(at(14, 40), at(14, 55), watch = NowcastLog.Watch(at(14, 40))))).checked(at(15), false, false, true).checks(at(16, 5))
    val one = long.observed(StationRain(at(16), false), false, at(16, 5))
    assertNull(one.auto(at(16, 5)))
    assertEquals(NowcastLog.Auto.NO, one.observed(StationRain(at(15), false), false, at(16, 5)).auto(at(16, 5)))
    assertFalse("before its time the station is not asked", watched().watching(at(15, 9)))
    assertTrue(watched().watching(at(15, 10)))
  }

  @Test fun `only the station's known descriptions say something of the rain`() {
    val rows = SmnObservationParser.parseZip(javaClass.getResourceAsStream("/smn/tiepre-20261120.zip")!!.readBytes())
    val said = rows.mapNotNull { it.description }.distinct().groupBy { StationRain.wet(it) }
    assertEquals(setOf("Cubierto con llovizna en la hora anterior", "Cubierto con lluvia", "Nublado con lluvia", "Nublado con lluvia en la hora anterior",
      "Parcialmente nublado con lluvia en la hora anterior"), said[true]!!.toSet())
    assertEquals(setOf("Nublado con nevada", "Nublado con precipitación a la vista", "Nublado con relámpagos sin truenos", "Nublado con tormenta en la hora anterior"),
      said[null]!!.toSet())
    for (unknown in listOf(null, "", "Lluvia", "Cubierto con ceniza", "Estado variable")) assertNull(unknown, StationRain.wet(unknown))
  }

  @Test fun `a notice taken back counts for nothing and is said apart`() {
    val taken = listOf(record(1, Answer.YES), record(2, Answer.NO), record(3, Answer.NONE)).fold(NowcastLog()) { log, record -> log.plus(record).retracted(record.id) }
    assertEquals("todavía sin respuestas · previó 0 de 1 lluvia · 1 sin prever", taken.rainbow().text())
    assertEquals("3 avisos retirados · llovió en 1", taken.retractedSummary())
    assertEquals("Entrega de los avisos: 1 publicado.", log(1, 0).noticeSummary())
    assertNull(log(1, 1).retractedSummary())
    val silenced = NowcastLog(listOf(record(1, Answer.NO, delivery = Delivery.SILENCED))).retracted(1)
    assertEquals("nor one nobody saw", "todavía sin respuestas", silenced.rainbow().text())
  }

  @Test fun `the usual error waits for ten rains`() {
    fun rains(count: Int) = NowcastLog(List(count) { i -> record(i * 1_000L * MINUTE, Answer.YES).let {
      it.copy(watch = NowcastLog.Watch(it.startAt, rainAt = it.startAt + (if (i % 2 == 0) -4 else 6) * MINUTE, rainTo = it.startAt)) } })
    assertNull(rains(9).timing())
    assertEquals("Error típico de la hora: 5 minutos, en 10 lluvias. Es aproximado: se consulta cada 10 minutos.", rains(10).timing())
    assertNull("not the ones denied", NowcastLog(rains(10).records.map { it.copy(answer = Answer.NO) }).timing())
  }

  @Test fun `it asks seventy minutes later, never at night, whatever became of the notice`() {
    val start = at(15)
    for (delivery in Delivery.entries) {
      val log = NowcastLog(listOf(record(start, delivery = delivery)))
      assertTrue(log.due(start + 69 * MINUTE, zone).isEmpty())
      assertEquals(1, log.due(start + 70 * MINUTE, zone).size)
    }
    assertEquals(at(22, 59), NowcastLog.askAt(record(at(21, 49)), zone))
    assertEquals(at(7, day = 30), NowcastLog.askAt(record(at(21, 50)), zone))
    assertEquals(at(7), NowcastLog.askAt(record(at(5)), zone))
    val late = NowcastLog(listOf(record(at(21, 40))))
    assertTrue("the alarm came late", late.due(at(23, 5), zone).isEmpty())
    assertEquals(at(22, 50), late.nextQuestion(zone))
  }

  @Test fun `a notice that moved is asked about its new time and measured by the first`() {
    val moved = NowcastLog(listOf(record(at(15)))).moved(at(15), at(15, 40))
    assertTrue(moved.due(at(16, 49), zone).isEmpty())
    assertEquals(1, moved.due(at(16, 50), zone).size)
    assertEquals(at(15), moved.records.single().startAt)
    assertEquals("Rainbow Weather preveía lluvia cerca de las 15:40.", NowcastText.question(moved.records.single(), at(16), zone))
    assertEquals(moved, NowcastLog.decode(moved.encode()))
  }

  @Test fun `the log of 1_109_0 is still read`() {
    val old = NowcastLog.decode("""{"records":[{"id":1,"start":2,"kind":"PREDICTION","peak":1.5,"reason":"LATE","home":false,"notice":"RETRACTED",
      "askedAt":0,"answer":"PENDING","radar":{"id":"RMA2","view":"DRY","start":0,"age":15}}]}""").records.single()
    assertEquals(NowcastLog.Record(1, 2, peak = 1.5, reason = Reason.LATE, delivery = Delivery.RETRACTED, radar = said(View.DRY), rule = 1), old)
    assertEquals(2L, old.expectedAt)
  }

  @Test fun `three hours without an answer close the question`() {
    val asked = NowcastLog(listOf(record(at(15)))).asked(at(15), at(15, 20))
    assertTrue(asked.due(at(16), zone).isEmpty())
    assertEquals(Answer.PENDING, asked.expired(at(18, 19)).records.single().answer)
    val closed = asked.expired(at(18, 20))
    assertEquals(Answer.NONE, closed.records.single().answer)
    assertEquals("too late", closed, closed.answered(at(15), Answer.YES))
    assertEquals(Answer.YES, asked.answered(at(15), Answer.YES).answered(at(15), Answer.NO).records.single().answer)
  }

  @Test fun `it keeps two hundred, an omission once, and reads what it wrote`() {
    val full = (1L..205L).fold(NowcastLog()) { log, id -> log.plus(record(id)) }
    assertEquals(200, full.records.size)
    assertEquals(6L, full.records.first().id)
    val omitted = NowcastLog(listOf(record(at(9), delivery = Delivery.POSTED))).retracted(at(9)).omission(at(10))!!
    assertNull(omitted.omission(at(10, 29)))
    assertEquals(omitted, NowcastLog.decode(omitted.encode()))
    assertEquals(Delivery.RETRACTED, omitted.records.first().delivery)
  }

  // ---- 1.118.0: what is measured, each thing apart --------------------------------------------------------------------

  @Test fun `the person's result and the automatic one are never added up`() {
    val auto = watched().checks { it == at(15, 30) }.observed(StationRain(at(16), true, km = 9), false, at(16, 30)).settled(at(16, 30))
    val both = NowcastLog(auto.records + record(at(10), Answer.NO))
    assertEquals(1 to 0, both.rainbow().let { it.answered to it.hits })
    assertEquals(1 to 1, both.rainbow(by = NowcastLog.Judge.AUTO).let { it.answered to it.hits })
    assertTrue("a 9 km" in both.automatic()!!)
    assertNull(log(3, 1).automatic())
    val said = both.answered(at(15), Answer.NO)
    assertNull("the person's goes first", said.automatic())
    assertEquals(2, said.rainbow().answered)
    assertEquals(both, NowcastLog.decode(both.encode()))
    assertNull("a radar's notice on its own is no hit of Rainbow", NowcastLog(listOf(record(1, Answer.YES).copy(kind = Kind.RADAR))).byConfidence())
  }

  @Test fun `a good notice that was not delivered is no mistake of the forecast`() {
    val blocked = NowcastLog(listOf(NowcastLog.Record(at(15), at(15, 20), delivery = Delivery.PENDING))).delivered(at(15), Delivery.BLOCKED, at(15))
    val noted = blocked.omission(at(15, 30))!!
    assertEquals("one record", Kind.PREDICTION to Answer.YES, noted.records.single().let { it.kind to it.answer })
    assertEquals("acertó 1 de 1 · previó 1 de 1 lluvia", noted.rainbow().text())
    assertNull(noted.causes())
    assertNull("already noted", noted.omission(at(15, 35)))
    assertEquals("Anotado. La lluvia estaba prevista, pero el aviso no te llegó: Android tiene bloqueadas las notificaciones.",
      noted.noted(at(15, 30))!!.let { NowcastText.noted(it.cause, it.delivery) })
    assertEquals(noted, NowcastLog.decode(noted.encode()))
    val all = NowcastLog(noted.records + listOf(record(1).copy(postedAt = 1, opened = true), record(2).copy(delivery = Delivery.RETRACTED, postedAt = 2, withdrawn = true),
      record(3, delivery = Delivery.FAILED), record(4, delivery = Delivery.SILENCED), record(5, delivery = Delivery.ABANDONED), record(6).copy(kind = Kind.RADAR, delivery = null)))
    assertEquals("Entrega de los avisos: 2 publicados (1 abierto) · 1 bloqueado en los ajustes de notificaciones · 1 fallido · 1 silenciado por una escena · " +
      "1 abandonado porque te fuiste a otro lugar. En 1 llovió y el aviso no te llegó: falló la entrega, no el pronóstico.", all.noticeSummary())
    assertNull(NowcastLog().noticeSummary())
  }

  @Test fun `the lead goes from the notice to the first sign of rain`() {
    fun posted(i: Int, minutes: Int, answer: Answer = Answer.YES) = record(i * 10_000L * MINUTE, answer).let {
      it.copy(postedAt = it.startAt, watch = NowcastLog.Watch(it.startAt, rainAt = it.startAt + minutes * MINUTE)) }
    assertEquals("Anticipación: 14 minutos del aviso a la primera señal de lluvia, en 3 avisos. Es aproximada: se consulta cada 10 minutos.",
      NowcastLog(listOf(posted(1, 10), posted(2, 14), posted(3, 30), posted(4, 90, Answer.NO), record(5, Answer.YES))).lead())
    assertNull(log(3, 0).lead())
  }

  @Test fun `an intensification came, or two checks did not see it`() {
    val given = NowcastLog().heavier(at(15), at(15, 20), 20.0, false, Delivery.POSTED)
    fun NowcastLog.at(minute: Int, mm: Double, near: Boolean = true) = checked(at(15, minute), false, true, near, mm)
    assertEquals(NowcastLog.Auto.YES, given.at(20, 8.0).records.single().auto)
    assertNull("too early", given.at(10, 8.0).records.single().auto)
    assertNull("one check is not enough", given.at(20, 3.0).records.single().auto)
    assertEquals(NowcastLog.Auto.NO, given.at(20, 3.0).at(30, 3.0).records.single().auto)
    assertNull("somewhere else", given.at(20, 3.0, near = false).at(30, 9.0).records.single().auto)
    val worse = NowcastLog().heavier(at(15), at(15, 20), 20.0, false, Delivery.POSTED, worse = true)
    assertEquals("Intensificaciones: 1 aviso · 1 fallido. Según lo que después marcó Rainbow.", worse.at(20, 9.0).at(30, 9.0).heavierSummary())
    assertEquals(NowcastLog.Auto.YES, NowcastLog.decode(worse.encode()).at(20, 15.0).records.single().auto)
  }

  @Test fun `each source's answers in thirty days`() {
    val today = java.time.LocalDate.of(2026, 12, 29)
    val log = (0 until 12).fold(NowcastLog().asked(today.minusDays(30), true, true)) { log, i -> log.asked(today, i > 2, if (i < 4) true else null) }
    assertEquals("Últimos 30 días, por consulta: Rainbow respondió 9 de 12 (75 %) · el radar tuvo datos en 4 de 4.", log.availability(today))
    assertNull(NowcastLog().availability(today))
  }

  @Test fun `the files of 1_107_0 and 1_117_0 are still read`() {
    val first = NowcastLog.decode("""{"records":[{"id":1,"start":2,"confirmed":true,"peak":1.5,"home":false,"notice":"SHOWN","askedAt":3,"answer":"YES"},
      {"id":4,"start":4,"omission":true,"home":false,"notice":"NOT_SHOWN","askedAt":0,"answer":"NONE"}]}""")
    assertEquals(listOf(Kind.PREDICTION, Kind.MANUAL), first.records.map { it.kind })
    assertEquals(listOf(Delivery.POSTED, null), first.records.map { it.delivery })
    assertEquals(NowcastLog.Reason.CONFIRMED to 1, first.records[0].let { it.reason to it.rule })
    assertEquals("Con las reglas anteriores (2 registros): acertó 1 de 1 · previó 1 de 2 lluvias · 1 sin prever", first.earlier())
    val last = NowcastLog.decode("""{"records":[{"id":10,"start":20,"kind":"PREDICTION","peak":3.2,"reason":"AROUND","home":true,"notice":"SILENCED","askedAt":0,"answer":"PENDING",
      "corrected":25,"around":4,"rule":3,"withdrawn":false,"auto":"YES","late":false,"watch":{"from":10,"to":30,"rainAt":21,"rainTo":30,"broken":false,"station":[{"at":25,"wet":true}]},
      "radar":{"id":"RMA2","view":"ARRIVAL","start":22,"age":12}},{"id":11,"start":30,"kind":"HEAVIER","peak":12,"home":false,"notice":"RETRACTED","askedAt":0,"answer":"NONE","rule":3,"withdrawn":true,"late":false},
      {"id":12,"start":40,"kind":"DETECTED","peak":0,"home":false,"notice":"NOT_SHOWN","askedAt":41,"answer":"NO","rule":3,"withdrawn":false,"cause":"RULE","why":"AROUND","late":true}]}""")
    assertEquals(listOf(Delivery.SILENCED, Delivery.RETRACTED, null), last.records.map { it.delivery })
    val silenced = last.records.first()
    assertEquals(StationRain(25, true, null), silenced.watch!!.station.single())
    assertEquals(listOf(null, null, null, null), listOf(silenced.episode, silenced.postedAt, silenced.confidence, silenced.answers))
    assertEquals(NowcastLog.Judge.AUTO to 25L, silenced.judge to silenced.expectedAt)
    assertEquals(NowcastRules.Why.AROUND to true, last.records.last().let { it.cause!!.why to it.late })
    assertEquals(last, NowcastLog.decode(last.encode()))
    assertEquals("counted from zero", 0, last.rainbow().answered)
  }
}
