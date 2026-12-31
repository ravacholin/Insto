package com.example.phone.nowcast

import com.example.phone.nowcast.NowcastLog.Delivery
import com.example.phone.nowcast.NowcastRules.MINUTE
import com.example.phone.nowcast.NowcastState.Run
import com.example.phone.nowcast.NowcastState.Waiting
import com.example.phone.nowcast.NowcastState.Warned
import java.time.LocalDateTime
import java.time.ZoneId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What becomes of a notice, apart from its rain, and of each run of the alarm (1.118.0). */
class RainNowcastDeliveryTest {
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private val now = LocalDateTime.of(2026, 12, 29, 15, 0).atZone(zone).toInstant().toEpochMilli()
  private val words = Waiting("unos 40 min", null)
  private val given = Warned(now, now + 20 * MINUTE, heaviest = 3.0, unposted = words)

  @Test fun `a notice nobody could see goes out while its rain has not come`() {
    val state = NowcastState(warned = given)
    assertEquals(state, NowcastState.decode(state.encode()))
    assertEquals(given, state.undelivered(now + 19 * MINUTE)!!.given)
    assertNull("too late", state.undelivered(now + 20 * MINUTE))
    assertNull("once", state.posted(now).undelivered(now))
    assertEquals("another one was posted", given, state.posted(1).undelivered(now)!!.given)
    for (over in listOf(given.copy(live = false), given.copy(retracted = true), given.copy(waiting = words), given.copy(unposted = null)))
      assertNull(NowcastState(warned = over).undelivered(now))
    val both = state.copy(homeFall = NowcastState.Fall(heavy = given.copy(id = 7)))
    assertEquals(7L to true, both.undelivered(now)!!.let { it.given.id to it.heavier })
    assertEquals(now to false, both.posted(7).undelivered(now)!!.let { it.given.id to it.heavier })
  }

  @Test fun `the log says how each notice went`() {
    fun log(delivery: Delivery) = NowcastLog(listOf(NowcastLog.Record(1, now + 20 * MINUTE, delivery = delivery)))
    fun NowcastLog.one() = records.single()
    assertEquals(Delivery.POSTED to now, log(Delivery.PENDING).delivered(1, Delivery.POSTED, now).one().let { it.delivery to it.postedAt })
    assertEquals(Delivery.POSTED, log(Delivery.BLOCKED).delivered(1, Delivery.POSTED, now).one().delivery)
    assertEquals("what was posted stays posted", Delivery.POSTED, log(Delivery.POSTED).delivered(1, Delivery.FAILED, now).one().delivery)
    assertEquals(Delivery.RETRACTED, log(Delivery.RETRACTED).delivered(1, Delivery.POSTED, now).one().delivery)
    assertEquals(Delivery.PENDING, log(Delivery.PENDING).overdue(now + 19 * MINUTE).one().delivery)
    assertEquals(Delivery.FAILED, log(Delivery.PENDING).overdue(now + 20 * MINUTE).one().delivery)
    assertEquals(Delivery.BLOCKED, log(Delivery.BLOCKED).overdue(now + 20 * MINUTE).one().delivery)
    val opened = log(Delivery.PENDING).opened(1)
    assertEquals(Delivery.POSTED to true, opened.one().let { it.delivery to it.opened })
    assertEquals(opened, NowcastLog.decode(opened.encode()))

    val late = NowcastLog().detected(now, false, null, episode = 3)
    assertEquals(null to false, late.one().let { it.delivery to it.late })
    val shown = late.lateDelivered(now, 3, Delivery.POSTED, now)
    assertEquals(Delivery.POSTED to true, shown.one().let { it.delivery to it.late })
    assertTrue(shown.opened(now).one().opened)
    assertFalse(late.lateDelivered(now, 3, Delivery.BLOCKED, now).one().late)
  }

  @Test fun `each run says how it ended`() {
    val began = NowcastState(lastRunAt = now).began(Run(now - 2 * MINUTE, now))
    fun ended(state: NowcastState = began, due: Boolean = true, cut: Boolean = false) = state.ended(now, now + 5_000, due, cut)
    assertNull("the process died", NowcastState.decode(began.encode()).runs.single().endedAt)
    assertEquals(Run.Result.NOT_DUE, ended(due = false).runs.single().result)
    val answered = began.consulted(NowcastState.Consult(now, false))
    assertEquals(Run.Result.ASKED, ended(answered).runs.single().result)
    assertEquals("cut after its check", Run.Result.ASKED, ended(answered, cut = true).runs.single().result)
    assertEquals(Run.Result.ERROR, ended(began.consulted(NowcastState.Consult(now, false, NowcastError.SERVER))).runs.single().result)

    val cut = ended(cut = true)
    assertEquals(Run(now - 2 * MINUTE, now, now + 5_000, Run.Result.TIMEOUT), cut.runs.single())
    assertEquals(NowcastError.TIMEOUT to 1, cut.error to cut.failures)
    assertEquals(now + 5_000 + 10 * MINUTE, cut.nextCheckAt)
    assertEquals(NowcastRules.Gap.CUT, NowcastRules.cause(cut, null, now + 15 * MINUTE, home = false, noted = true, NowcastHours(), zone)!!.gap)
    assertEquals(cut, NowcastState.decode(cut.encode()))
    var many = NowcastState()
    repeat(30) { many = many.began(Run(now, now + it)) }
    assertEquals(24, many.runs.size)

    val hours = NowcastHours()
    assertEquals("the first one has no delay", now, NowcastRules.planned(NowcastState(), hours, null, now, zone))
    assertEquals(now - 3 * MINUTE, NowcastRules.planned(NowcastState(lastRunAt = now - 23 * MINUTE, nextCheckAt = now - 3 * MINUTE), hours, null, now, zone))
    assertEquals("a question came first", now - 9 * MINUTE,
      NowcastRules.planned(NowcastState(lastRunAt = now - 23 * MINUTE, nextCheckAt = now - 3 * MINUTE), hours, now - 9 * MINUTE, now, zone))
  }
}
