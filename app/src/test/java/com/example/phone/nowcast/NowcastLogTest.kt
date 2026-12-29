package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastLog.Answer
import com.example.phone.nowcast.NowcastLog.Kind
import com.example.phone.nowcast.NowcastLog.Notice
import com.example.phone.nowcast.NowcastLog.Reason
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.RadarNote.View
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NowcastLogTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private fun at(hour: Int, minute: Int = 0, day: Int = 29) = LocalDateTime.of(2026, 12, day, hour, minute).atZone(zone).toInstant().toEpochMilli()
  private fun record(id: Long, answer: Answer = Answer.PENDING, home: Boolean = false, notice: Notice = Notice.SHOWN) =
    NowcastLog.Record(id, id, home = home, notice = notice, answer = answer, askedAt = if (answer == Answer.PENDING) 0 else id)
  private fun log(yes: Int, no: Int, unknown: Int = 0, none: Int = 0, home: Boolean = false): NowcastLog {
    val answers = List(yes) { Answer.YES } + List(no) { Answer.NO } + List(unknown) { Answer.UNKNOWN } + List(none) { Answer.NONE }
    return NowcastLog(answers.mapIndexed { i, answer -> record(i + 1L, answer, home) })
  }

  private fun said(view: View, radar: String = "RMA2") = NowcastLog.RadarSaid(radar, view, 0L, 15)

  @Test fun `each source has its line and the percentages wait for ten cases`() {
    assertEquals("todavía sin respuestas", NowcastLog().rainbow().text())
    assertEquals("acertó 7 de 9 · previó 7 de 7 lluvias", log(7, 2).rainbow().text())
    val measured = log(7, 3, unknown = 5, none = 3).omission(at(10))!!.omission(at(12))!!
    assertEquals("Rainbow: acertó 7 de 10 (70 %) · previó 7 de 9 lluvias", measured.sources().first())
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
    assertEquals(listOf("Rainbow: acertó 4 de 5 · previó 4 de 5 lluvias", "Radar: acertó 2 de 3 · previó 2 de 3 lluvias"), NowcastLog(records).sources())
    val both = NowcastLog(records).omission(at(10), said(View.DRY, "RMA6"))!!.sources()
    assertEquals(listOf("Radar: acertó 2 de 3 · previó 2 de 4 lluvias", "Radar de Ezeiza: acertó 2 de 3 · previó 2 de 3 lluvias",
      "Radar de Mar del Plata: todavía sin respuestas · previó 0 de 1 lluvia"), both.drop(1))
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
    assertEquals(1, found.due(at(15, 20), zone).size)
    fun after(answer: Answer) = found.asked(at(15), at(15, 20)).answered(at(15), answer)
    assertEquals("Omisiones: 0 anotadas · 1 detectada · 0 sin confirmar", after(Answer.YES).omissions())
    assertEquals("todavía sin respuestas · previó 0 de 1 lluvia", after(Answer.YES).rainbow().text())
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
    assertEquals("todavía sin respuestas · previó 0 de 1 lluvia", noted.rainbow().text())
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

  @Test fun `it asks twenty minutes later, never at night, whatever became of the notice`() {
    val start = at(15)
    for (notice in Notice.entries) {
      val log = NowcastLog(listOf(record(start, notice = notice)))
      assertTrue(log.due(start + 19 * MINUTE, zone).isEmpty())
      assertEquals(1, log.due(start + 20 * MINUTE, zone).size)
    }
    assertEquals(at(22, 59), NowcastLog.askAt(record(at(22, 39)), zone))
    assertEquals(at(7, day = 30), NowcastLog.askAt(record(at(22, 40)), zone))
    assertEquals(at(7), NowcastLog.askAt(record(at(5)), zone))
    val late = NowcastLog(listOf(record(at(22, 30))))
    assertTrue("the alarm came late", late.due(at(23, 5), zone).isEmpty())
    assertEquals(at(22, 50), late.nextQuestion(zone))
  }

  @Test fun `a notice that moved is asked about its new time and measured by the first`() {
    val moved = NowcastLog(listOf(record(at(15)))).moved(at(15), at(15, 40))
    assertTrue(moved.due(at(15, 59), zone).isEmpty())
    assertEquals(1, moved.due(at(16), zone).size)
    assertEquals(at(15), moved.records.single().startAt)
    assertEquals("Rainbow Weather preveía lluvia cerca de las 15:40.", NowcastText.question(moved.records.single(), at(16), zone))
    assertEquals(moved, NowcastLog.decode(moved.encode()))
  }

  @Test fun `the log of 1_109_0 is still read`() {
    val old = NowcastLog.decode("""{"records":[{"id":1,"start":2,"kind":"PREDICTION","peak":1.5,"reason":"LATE","home":false,"notice":"RETRACTED",
      "askedAt":0,"answer":"PENDING","radar":{"id":"RMA2","view":"DRY","start":0,"age":15}}]}""").records.single()
    assertEquals(NowcastLog.Record(1, 2, peak = 1.5, reason = Reason.LATE, notice = Notice.RETRACTED, radar = said(View.DRY)), old)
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
    val omitted = NowcastLog(listOf(record(at(9), notice = Notice.SHOWN))).retracted(at(9)).omission(at(10))!!
    assertNull(omitted.omission(at(10, 29)))
    assertEquals(omitted, NowcastLog.decode(omitted.encode()))
    assertEquals(Notice.RETRACTED, omitted.records.first().notice)
  }
}
