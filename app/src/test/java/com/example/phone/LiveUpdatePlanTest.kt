package com.example.phone

import com.example.phone.LiveUpdatePlan.Action
import com.example.phone.LiveUpdatePlan.Status
import com.example.ui.NowStrip
import com.example.ui.NowStrip.Kind
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveUpdatePlanTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  // 15:00 in Buenos Aires.
  private val now = 1_765_216_800_000L
  private val on = LiveUpdatePlan.Settings()
  private val min = 60_000L

  private fun timer(id: String, left: Long, label: String = "Temporizador «$id»") =
    NowStrip.Item("timer:$id", Kind.TIMER, label, now + left, detail = id)
  private fun paused(id: String, left: Long) =
    NowStrip.Item("timer:$id", Kind.TIMER, "Temporizador «$id»", NowStrip.OPEN_ENDED, detail = id, paused = left)
  private fun mode(left: Long) = NowStrip.Item("mode:${now + left}", Kind.MODE, "No molestar", now + left)
  private fun scene(left: Long) = NowStrip.Item("scene:1", Kind.SCENE, "Modo clase", now + left, detail = "clase")
  private val running = NowStrip.stopwatch(running = true, elapsed = 5 * min, now = now)
  private val stopped = NowStrip.stopwatch(running = false, elapsed = 12 * min + 3_000, now = now)
  private val pending = NowStrip.Item("pending:1", Kind.PENDING, "Audio guardado", now + 30 * min, detail = "1")
  private val place = NowStrip.Item("reminder:1", Kind.PLACE_REMINDER, "Comprar pan", now + 60 * min, detail = "1")
  private val state = NowStrip.Item("reminder:2", Kind.STATE_REMINDER, "Cargar", now + 60 * min, detail = "2")
  private val openScene = NowStrip.Item("scene:2", Kind.SCENE, "Modo rodaje", NowStrip.OPEN_ENDED, detail = "rodaje")

  private fun plan(vararg items: NowStrip.Item, settings: LiveUpdatePlan.Settings = on) =
    LiveUpdatePlan.plan(items.toList(), now, settings, zone)

  @Test fun theNearestRunningTimerWinsEvenWhenAModeEndsSooner() {
    assertEquals("timer:pasta", plan(mode(20 * min), timer("pasta", 5 * min), scene(40 * min))!!.item.id)
    assertEquals("timer:pasta", plan(mode(3 * min), timer("pasta", 5 * min), timer("rice", 6 * min))!!.item.id)
    assertEquals(Kind.SCENE, plan(scene(3 * min), mode(30 * min))!!.item.kind)
  }

  @Test fun thePausedTimerWithTheLeastTimeLeftWinsWithoutARunningTimer() {
    assertEquals("timer:b", plan(paused("a", 1 * min), timer("b", 50 * min))!!.item.id)
    assertEquals(Kind.TIMER, plan(running, timer("b", 50 * min))!!.item.kind)
    assertEquals(Kind.TIMER, plan(paused("a", 1 * min), running, mode(3 * min))!!.item.kind)
    assertEquals(Kind.TIMER, plan(stopped, paused("a", 4 * min))!!.item.kind)
    assertEquals("timer:c", plan(stopped, paused("a", 4 * min), paused("c", 2 * min))!!.item.id)
    assertEquals(Kind.STOPWATCH, plan(stopped)!!.item.kind)
  }

  @Test fun pendingRemindersAndOpenScenesNeitherEnterNorCount() {
    assertNull(plan(pending, place, state, openScene))
    val shown = plan(timer("pasta", 5 * min), pending, place, state, openScene)!!
    assertEquals(0, shown.more)
    assertEquals("Termina a las 15:05", shown.body)
  }

  @Test fun theOthersAreSummed() {
    val shown = plan(timer("pasta", 5 * min), mode(20 * min), running, pending)!!
    assertEquals(2, shown.more)
    assertEquals("Termina a las 15:05 · +2 en curso", shown.body)
    assertEquals("Pausado · 4:00 restantes · +1 en curso", plan(paused("a", 4 * min), stopped)!!.body)
  }

  @Test fun aRunningTimerCountsDownWithTheSystemsChronometer() {
    val shown = plan(timer("pasta", 5 * min))!!
    assertEquals("Temporizador «pasta»", shown.title)
    assertNull(shown.chip)
    assertEquals(now + 5 * min, shown.countdownTo)
    assertEquals(now + 5 * min, shown.timeoutAt)
    assertEquals(listOf(Action.PAUSE, Action.ADD_MINUTE, Action.CANCEL), shown.actions)
    assertEquals("Temporizador de 10 minutos", plan(timer("x", 5 * min, "Temporizador de 10 minutos"))!!.title)
  }

  @Test fun aPausedTimerShowsItsFrozenTime() {
    val shown = plan(paused("pasta", 4 * min + 12_000))!!
    assertEquals("4:12", shown.chip)
    assertEquals("Pausado · 4:12 restantes", shown.body)
    assertNull(shown.countdownTo)
    assertNull(shown.timeoutAt)
    assertEquals(listOf(Action.RESUME, Action.CANCEL), shown.actions)
  }

  @Test fun theStopwatchCountsUpOrStaysFrozen() {
    val shown = plan(running)!!
    assertEquals("Cronómetro", shown.title)
    assertEquals(now - 5 * min, shown.countupFrom)
    assertNull(shown.chip)
    assertNull(shown.timeoutAt)
    assertEquals("En marcha", shown.body)
    assertEquals(listOf(Action.PAUSE), shown.actions)
    val frozen = plan(stopped)!!
    assertEquals("12:03", frozen.chip)
    assertEquals("Pausado · 12:03", frozen.body)
    assertEquals(listOf(Action.RESUME, Action.RESET), frozen.actions)
  }

  @Test fun aModeCountsDownOrSaysItsCondition() {
    val plain = plan(mode(30 * min))!!
    assertEquals("No molestar", plain.title)
    assertEquals(now + 30 * min, plain.countdownTo)
    assertEquals("Hasta las 15:30", plain.body)
    assertEquals(listOf(Action.END), plain.actions)
    val home = mode(4 * 60 * min).copy(condition = "llegues a casa", conditionShort = "hasta casa")
    val shown = plan(home)!!
    assertEquals("hasta casa", shown.chip)
    assertNull(shown.countdownTo)
    assertEquals("Hasta que llegues a casa o hasta las 19:00", shown.body)
    val blind = plan(home.copy(blind = "No puedo ver cuándo llegás; termina 19:00."))!!
    assertEquals("No puedo ver cuándo llegás; termina 19:00.", blind.body)
    assertEquals("hasta casa", blind.chip)
    assertEquals(listOf(Action.END), plan(scene(10 * min))!!.actions)
  }

  @Test fun switchesOffPublishNothing() {
    assertNull(plan(timer("pasta", 5 * min), mode(10 * min), running, settings = LiveUpdatePlan.Settings(enabled = false)))
    assertNull(plan(running, settings = LiveUpdatePlan.Settings(stopwatch = false)))
    val shown = plan(timer("pasta", 5 * min), running, settings = LiveUpdatePlan.Settings(stopwatch = false))!!
    assertEquals(0, shown.more)
  }

  @Test fun anEndedTimerIsNotShown() {
    assertNull(plan(timer("pasta", -1_000)))
  }

  @Test fun notificationAccessAndPromotionAreIndependent() {
    assertEquals(Status.OFF, LiveUpdatePlan.status(enabled = false, canNotify = true, channelBlocked = false, canPromote = true))
    assertEquals(Status.APP_BLOCKED, LiveUpdatePlan.status(enabled = true, canNotify = false, channelBlocked = true, canPromote = true))
    assertEquals(Status.CHANNEL_BLOCKED, LiveUpdatePlan.status(enabled = true, canNotify = true, channelBlocked = true, canPromote = true))
    assertEquals(Status.STANDARD, LiveUpdatePlan.status(enabled = true, canNotify = true, channelBlocked = false, canPromote = false))
    assertEquals(Status.PROMOTION_AVAILABLE, LiveUpdatePlan.status(enabled = true, canNotify = true, channelBlocked = false, canPromote = true))
  }

  @Test fun aTimerWithItsWholeDurationGetsABar() {
    val item = timer("pasta", 3 * min).copy(totalMs = 10 * min)
    val shown = LiveUpdatePlan.plan(listOf(item), now, on, zone)!!
    assertEquals(LiveUpdatePlan.Progress(10 * min, 7 * min), shown.progress)
    // The chronometer and the chip stay as they were.
    assertEquals(now + 3 * min, shown.countdownTo)
    assertNull(shown.chip)
    assertEquals(now + LiveUpdatePlan.PROGRESS_REFRESH_MS, LiveUpdatePlan.nextProgressRefresh(shown, now))
    // «+1 min» lengthens the whole and what is left alike: what has run does not go back.
    val longer = LiveUpdatePlan.plan(listOf(item.copy(until = item.until + min, totalMs = 11 * min)), now, on, zone)!!
    assertEquals(7 * min, longer.progress!!.elapsedMs)
  }

  @Test fun aBarStaysStillWhilePausedAndIsAbsentWithoutATotal() {
    val frozen = LiveUpdatePlan.plan(listOf(paused("pasta", 4 * min).copy(totalMs = 10 * min)), now, on, zone)!!
    assertEquals(LiveUpdatePlan.Progress(10 * min, 6 * min), frozen.progress)
    assertNull(LiveUpdatePlan.nextProgressRefresh(frozen, now))
    assertNull(LiveUpdatePlan.plan(listOf(timer("pasta", 3 * min)), now, on, zone)!!.progress)
    // Less than a minute left: the alarm's own event posts next.
    val last = LiveUpdatePlan.plan(listOf(timer("pasta", 30_000L).copy(totalMs = 10 * min)), now, on, zone)!!
    assertNull(LiveUpdatePlan.nextProgressRefresh(last, now))
    assertNull(LiveUpdatePlan.plan(listOf(mode(30 * min)), now, on, zone)!!.progress)
  }
  @Test fun aStartedStopwatchSaysWhyItWillNotShow() {
    assertNull(LiveUpdatePlan.stopwatchHidden(Status.STANDARD, on))
    assertNull(LiveUpdatePlan.stopwatchHidden(Status.PROMOTION_AVAILABLE, on))
    for (status in listOf(Status.OFF, Status.APP_BLOCKED, Status.CHANNEL_BLOCKED))
      assertTrue(LiveUpdatePlan.stopwatchHidden(status, on)!!.startsWith("No lo vas a ver en las notificaciones"))
    assertTrue(LiveUpdatePlan.stopwatchHidden(Status.APP_BLOCKED, on)!!.contains("bloqueó las notificaciones"))
    assertTrue(LiveUpdatePlan.stopwatchHidden(Status.STANDARD, LiveUpdatePlan.Settings(stopwatch = false))!!.contains("«Cronómetro»"))
  }
}
