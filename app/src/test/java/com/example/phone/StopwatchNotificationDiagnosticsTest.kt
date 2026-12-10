package com.example.phone

import com.example.phone.StopwatchNotificationDiagnostics.Pass
import com.example.ui.NowStrip
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The passive record of the stopwatch's notification (1.60.4; without the probe since 1.62.0). */
class StopwatchNotificationDiagnosticsTest {
  private val utc = TimeZone.getTimeZone("UTC")
  private val at = 14 * 3_600_000L + 2 * 60_000L + 10_000L // 14:02:10 UTC on 1 January 1970
  private val posted = Pass(at, "insto-live-updates", "En marcha", StopwatchNotificationDiagnostics.OK, cancelled = false)

  @Test fun aPassSaysTheTimeTheThreadThePlanAndNotifysOutcome() {
    assertEquals("14:02:10 · hilo insto-live-updates · publicada, notify() ok (En marcha)",
      StopwatchNotificationDiagnostics.passLine(posted, utc))
    val failed = posted.copy(notify = StopwatchNotificationDiagnostics.notifyResult(SecurityException("sin permiso")))
    assertTrue(failed.failed)
    assertEquals("14:02:10 · hilo insto-live-updates · notify() falló: SecurityException: sin permiso (En marcha)",
      StopwatchNotificationDiagnostics.passLine(failed, utc))
    assertEquals("14:02:10 · hilo main · cancelada (sin plan: no hay cronómetro en «Ahora»)",
      StopwatchNotificationDiagnostics.passLine(Pass(at, "main", "no hay cronómetro en «Ahora»", null, cancelled = true), utc))
    assertTrue(StopwatchNotificationDiagnostics.passLine(posted.copy(cancelled = true), utc).endsWith("; la misma pasada la canceló"))
  }

  @Test fun theHealthRowShowsTheLastPublicationAndTheLastPass() {
    assertEquals(listOf("Todavía no se publicó ni se canceló la notificación del cronómetro."),
      StopwatchNotificationDiagnostics.healthLines(null, null, utc))
    val lines = StopwatchNotificationDiagnostics.healthLines(posted, posted, utc)
    assertEquals(1, lines.size)
    assertTrue(lines[0], lines[0].startsWith("Última publicación: 14:02:10"))
    val cancelled = Pass(at + 90_000L, "main", "no hay cronómetro en «Ahora»", null, cancelled = true)
    assertTrue(StopwatchNotificationDiagnostics.healthLines(posted, cancelled, utc)[1].startsWith("Última pasada:"))
    assertEquals("Todavía no se publicó.", StopwatchNotificationDiagnostics.healthLines(null, cancelled, utc)[0])
  }

  @Test fun whyThereIsNoPlan() {
    val ok = LiveUpdatePlan.Status.OK
    val on = LiveUpdatePlan.Settings()
    val running = listOf(NowStrip.stopwatch(running = true, elapsed = 1_000L, now = at))
    assertNull(StopwatchNotificationDiagnostics.whyNoPlan(ok, on, running, at))
    assertEquals(LiveUpdatePlan.Status.APP_BLOCKED.text,
      StopwatchNotificationDiagnostics.whyNoPlan(LiveUpdatePlan.Status.APP_BLOCKED, on, emptyList(), at))
    assertEquals("no hay cronómetro en «Ahora»", StopwatchNotificationDiagnostics.whyNoPlan(ok, on, emptyList(), at))
    assertEquals("el interruptor «Cronómetro en las notificaciones» está apagado",
      StopwatchNotificationDiagnostics.whyNoPlan(ok, on.copy(stopwatch = false), running, at))
  }

  @Test fun thePlanInAFewWords() {
    val plan = checkNotNull(LiveUpdatePlan.plan(listOf(NowStrip.stopwatch(running = true, elapsed = 60_000L, now = at)), at,
      LiveUpdatePlan.Settings()))
    assertEquals("En marcha · cuenta desde 14:01:10 · 1 acción · sin vencimiento", StopwatchNotificationDiagnostics.describe(plan, utc))
  }
}
