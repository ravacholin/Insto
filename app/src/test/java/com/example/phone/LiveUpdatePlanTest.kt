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

  @Test fun aModeNeverEntersTheNotificationButCountsInTheSummary() {
    // Its own notice (ID 43) says it, with «Terminar»: alone, nothing is shown here.
    assertNull(plan(mode(3 * min)))
    val scene = plan(mode(3 * min), scene(30 * min))!!
    assertEquals(Kind.SCENE, scene.item.kind)
    assertEquals("Hasta las 15:30 · +1 en curso", scene.body)
    assertEquals("Termina a las 15:05 · +1 en curso", plan(timer("pasta", 5 * min), mode(3 * min))!!.body)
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
    assertEquals(now + 5 * min, shown.countdownTo)
    assertEquals(now + 5 * min, shown.timeoutAt)
    assertEquals(listOf(Action.PAUSE, Action.ADD_MINUTE, Action.CANCEL), shown.actions)
    assertEquals("Temporizador de 10 minutos", plan(timer("x", 5 * min, "Temporizador de 10 minutos"))!!.title)
  }

  @Test fun aPausedTimerShowsWhatIsLeftInTheBody() {
    val shown = plan(paused("pasta", 4 * min + 12_000))!!
    assertEquals("Pausado · 4:12 restantes", shown.body)
    assertNull(shown.countupFrom)
    assertNull(shown.countdownTo)
    assertNull(shown.timeoutAt)
    assertEquals(listOf(Action.RESUME, Action.CANCEL), shown.actions)
  }

  @Test fun theStopwatchCountsUpOrStaysFrozen() {
    val shown = plan(running)!!
    assertEquals("Cronómetro", shown.title)
    assertEquals(now - 5 * min, shown.countupFrom)
    assertNull(shown.timeoutAt)
    assertEquals("En marcha", shown.body)
    assertEquals(listOf(Action.PAUSE), shown.actions)
    val frozen = plan(stopped)!!
    assertNull(frozen.countupFrom)
    assertEquals("Pausado · 12:03", frozen.body)
    assertEquals(listOf(Action.RESUME, Action.RESET), frozen.actions)
  }

  @Test fun aSceneCountsDownOrSaysItsCondition() {
    val plain = plan(scene(30 * min))!!
    assertEquals("Modo clase", plain.title)
    assertEquals(now + 30 * min, plain.countdownTo)
    assertEquals("Hasta las 15:30", plain.body)
    assertEquals(listOf(Action.END), plain.actions)
    val home = scene(4 * 60 * min).copy(condition = "llegues a casa")
    val shown = plan(home)!!
    assertNull(shown.countdownTo)
    assertEquals("Hasta que llegues a casa o hasta las 19:00", shown.body)
    val blind = plan(home.copy(blind = "No puedo ver cuándo llegás; termina 19:00."))!!
    assertEquals("No puedo ver cuándo llegás; termina 19:00.", blind.body)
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

  @Test fun theStatusComesFromTheSwitchAndAndroidsSettingsOnly() {
    assertEquals(Status.OFF, LiveUpdatePlan.status(enabled = false, canNotify = true, channelBlocked = false))
    assertEquals(Status.APP_BLOCKED, LiveUpdatePlan.status(enabled = true, canNotify = false, channelBlocked = true))
    assertEquals(Status.CHANNEL_BLOCKED, LiveUpdatePlan.status(enabled = true, canNotify = true, channelBlocked = true))
    assertEquals(Status.OK, LiveUpdatePlan.status(enabled = true, canNotify = true, channelBlocked = false))
    assertEquals("Avisos en curso: activos", Status.OK.text)
    assertNull(LiveUpdatePlan.fix(Status.OK))
    assertNull(LiveUpdatePlan.fix(Status.OFF))
    assertEquals("Habilitá las notificaciones de Insto en Ajustes › Notificaciones en curso.", LiveUpdatePlan.fix(Status.APP_BLOCKED))
    assertTrue(LiveUpdatePlan.fix(Status.CHANNEL_BLOCKED)!!.endsWith("en Ajustes › Notificaciones en curso."))
  }

  @Test fun aTimerWithItsWholeDurationGetsABar() {
    val item = timer("pasta", 3 * min).copy(totalMs = 10 * min)
    val shown = LiveUpdatePlan.plan(listOf(item), now, on, zone)!!
    assertEquals(LiveUpdatePlan.Progress(10 * min, 7 * min), shown.progress)
    // The chronometer stays as it was.
    assertEquals(now + 3 * min, shown.countdownTo)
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
    assertNull(LiveUpdatePlan.plan(listOf(scene(30 * min)), now, on, zone)!!.progress)
  }
  @Test fun aStartedStopwatchSaysWhyItWillNotShow() {
    assertNull(LiveUpdatePlan.stopwatchHidden(Status.OK, on))
    for (status in listOf(Status.OFF, Status.APP_BLOCKED, Status.CHANNEL_BLOCKED))
      assertTrue(LiveUpdatePlan.stopwatchHidden(status, on)!!.startsWith("No lo vas a ver en las notificaciones"))
    assertTrue(LiveUpdatePlan.stopwatchHidden(Status.APP_BLOCKED, on)!!.contains("bloqueó las notificaciones"))
    assertEquals("No lo vas a ver en las notificaciones: el interruptor «Cronómetro en las notificaciones» está apagado " +
      "en Ajustes › Notificaciones en curso.", LiveUpdatePlan.stopwatchHidden(Status.OK, LiveUpdatePlan.Settings(stopwatch = false)))
  }

  @Test fun aStartedTimerSaysWhyItWillNotShowOnlyWhenItWillNot() {
    assertNull(LiveUpdatePlan.timerHidden(Status.OK))
    assertEquals("No lo vas a ver en las notificaciones: los avisos en curso están apagados; encendelos en " +
      "Ajustes › Notificaciones en curso.", LiveUpdatePlan.timerHidden(Status.OFF))
    assertEquals("No lo vas a ver en las notificaciones: Android bloqueó las notificaciones de Insto; habilitalas en " +
      "Ajustes › Notificaciones en curso.", LiveUpdatePlan.timerHidden(Status.APP_BLOCKED))
    assertTrue(LiveUpdatePlan.timerHidden(Status.CHANNEL_BLOCKED)!!.contains("la categoría «Insto · en curso» está bloqueada"))
  }

  @Test fun theModesOwnNoticeSaysItsEndAndCondition() {
    val lease = ModeLease("1", ModeKind.DND, 0, 0, now + 30 * min, owned = true)
    assertEquals("Restauración a las 15:30 · tocar Terminar para restaurar ahora", TemporaryModeService.text(lease, zone))
    assertEquals("Restauración programada · tocar Terminar para restaurar ahora", TemporaryModeService.text(null, zone))
    assertEquals("Hasta que llegues a casa · Restauración a las 15:30 · tocar Terminar para restaurar ahora",
      TemporaryModeService.text(lease.copy(until = UntilCondition(UntilKind.ARRIVE, "casa")), zone))
  }
}
