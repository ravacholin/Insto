package com.example.clock

import com.example.phone.LiveUpdatePlan
import com.example.ui.NowStrip
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClockSheetTest {
  private val now = 1_000_000L
  private val pasta = NowStrip.Item("timer:a", NowStrip.Kind.TIMER, "Temporizador «Pasta»", now + 60_000L, detail = "a", totalMs = 120_000L)
  private val arroz = NowStrip.Item("timer:b", NowStrip.Kind.TIMER, "Temporizador «Arroz»", now + 90_000L, detail = "b")
  private val watch = NowStrip.stopwatch(running = true, elapsed = 5_000L, now = now)

  @Test fun onlyTimersAndTheStopwatchOpenTheSheetEachWithItsOwnIntent() {
    assertTrue(ClockSheet.opens(NowStrip.Kind.TIMER) && ClockSheet.opens(NowStrip.Kind.STOPWATCH))
    assertTrue(NowStrip.Kind.entries.filter(ClockSheet::opens).size == 2)
    assertNotEquals(ClockSheet.part(pasta), ClockSheet.part(arroz))
    assertNotEquals(ClockSheet.requestCode(pasta), ClockSheet.requestCode(arroz))
  }

  @Test fun theTouchedOneIsInFocusAndTheOthersBelow() {
    val next = ClockSheet.next(listOf(pasta, arroz, watch), ClockSheet.target(arroz), emptySet(), setOf("a", "b"))
    assertEquals(ClockSheet.Next.Show(arroz, listOf(pasta, watch)), next)
  }

  @Test fun aTimerThatWentShowsTheRestWithANoticeOrCloses() {
    val gone = ClockSheet.Target(NowStrip.Kind.TIMER, "timer:x", "x")
    assertEquals(ClockSheet.Next.Show(pasta, listOf(watch), ClockSheet.GONE_TIMER), ClockSheet.next(listOf(pasta, watch), gone, emptySet(), setOf("a")))
    assertEquals(ClockSheet.Next.Close(ClockSheet.GONE_TIMER), ClockSheet.next(emptyList(), gone, emptySet(), emptySet()))
    // Its own «Cancelar»: no notice.
    assertEquals(ClockSheet.Next.Close(null), ClockSheet.next(emptyList(), gone, emptySet(), emptySet(), own = true))
  }

  @Test fun theTimerInFocusRingingClosesTheSheet() {
    val target = ClockSheet.target(pasta)
    assertEquals(ClockSheet.Next.Ring, ClockSheet.next(listOf(watch), target, setOf("a"), setOf("a")))
    // At zero, before its alarm: the sheet waits.
    assertEquals(ClockSheet.Next.Wait, ClockSheet.next(listOf(watch), target, emptySet(), setOf("a")))
  }

  @Test fun theControlsAreTheNotificationsActions() {
    assertEquals(listOf(LiveUpdatePlan.Action.PAUSE, LiveUpdatePlan.Action.ADD_MINUTE, LiveUpdatePlan.Action.CANCEL), ClockSheet.actions(pasta))
    assertEquals(listOf(LiveUpdatePlan.Action.RESUME, LiveUpdatePlan.Action.RESET),
      ClockSheet.actions(NowStrip.stopwatch(running = false, elapsed = 5_000L, now = now)))
  }
}
