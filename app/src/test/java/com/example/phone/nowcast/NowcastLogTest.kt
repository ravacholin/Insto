package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastLog.Answer
import com.example.phone.nowcast.NowcastLog.Notice
import com.example.phone.nowcast.NowcastRules.MINUTE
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

  @Test fun `the percentage counts only yes and no and waits for ten answers`() {
    assertNull(log(7, 2).totals(false).percent)
    assertEquals(70, log(7, 3, unknown = 5, none = 3).totals(false).percent)
    val measured = NowcastLog(log(7, 3, none = 3).records).omission(at(10))!!.omission(at(12))!!
    assertEquals("Acertó 7 de 10 (70 %) · 2 omisiones · 3 sin respuesta · 1.240 consultas este mes", measured.summary(1_240))
    assertEquals("Todavía sin respuestas · 0 omisiones · 0 sin respuesta · 1 consulta este mes", NowcastLog().summary(1))
  }

  @Test fun `the habitual locality is counted apart`() {
    val mixed = NowcastLog(log(1, 0).records + record(50, Answer.NO, home = true))
    assertEquals(1, mixed.totals(false).answered)
    assertTrue(mixed.homeSummary()!!, "acertó 0 de 1" in mixed.homeSummary()!!)
    assertNull(log(1, 0).homeSummary())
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
