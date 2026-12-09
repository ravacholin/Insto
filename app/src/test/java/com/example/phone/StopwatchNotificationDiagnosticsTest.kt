package com.example.phone

import com.example.phone.StopwatchNotificationDiagnostics.Check
import com.example.phone.StopwatchNotificationDiagnostics.Found
import com.example.phone.StopwatchNotificationDiagnostics.Outcome
import com.example.phone.StopwatchNotificationDiagnostics.Pass
import com.example.phone.StopwatchNotificationDiagnostics.Variant
import com.example.ui.NowStrip
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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

  @Test fun theCheckSaysWhetherTheNotificationIsActiveAndHow() {
    val missing = Check(at + 2_500L, at, null, listOf(52, 43), channelImportance = 3, appEnabled = true)
    assertEquals("A los 2,5 s de la publicación de las 14:02:10: la 53 NO está activa (activas de Insto: 43, 52; " +
      "importancia de la categoría: 3).", StopwatchNotificationDiagnostics.checkLine(missing, utc))
    val found = missing.copy(found = Found(0x2a, "stopwatch", "insto_live", null), activeIds = listOf(53))
    assertEquals("A los 2,5 s de la publicación de las 14:02:10: la 53 está activa (flags 0x2a (ONGOING_EVENT, " +
      "ONLY_ALERT_ONCE, NO_CLEAR); categoría stopwatch; canal insto_live; grupo ninguno; activas de Insto: 53; " +
      "importancia de la categoría: 3).", StopwatchNotificationDiagnostics.checkLine(found, utc))
  }

  @Test fun theHealthRowShowsTheLastPublicationAndItsCheck() {
    assertEquals(listOf("Todavía no se publicó ni se canceló la notificación del cronómetro."),
      StopwatchNotificationDiagnostics.healthLines(null, null, null, utc))
    val check = Check(at + 2_500L, at, null, emptyList(), null, null)
    val lines = StopwatchNotificationDiagnostics.healthLines(posted, posted, check, utc)
    assertEquals(2, lines.size)
    assertTrue(lines[0], lines[0].startsWith("Última publicación: 14:02:10"))
    assertTrue(lines[1], lines[1].contains("la 53 NO está activa"))
    // A check of an older publication is not shown as this one's.
    val newer = posted.copy(at = at + 60_000L)
    assertEquals("Sin lectura de las notificaciones activas para esa publicación.",
      StopwatchNotificationDiagnostics.healthLines(newer, newer, check, utc).last())
    val cancelled = Pass(at + 90_000L, "main", "no hay cronómetro en «Ahora»", null, cancelled = true)
    assertTrue(StopwatchNotificationDiagnostics.healthLines(posted, cancelled, check, utc)[1].startsWith("Última pasada:"))
  }

  @Test fun theReplySaysSoOnlyWhenAndroidDoesNotHaveIt() {
    assertNull(StopwatchNotificationDiagnostics.notActiveReply(null))
    assertNull(StopwatchNotificationDiagnostics.notActiveReply(Check(at, at, Found(0, null, null, null), emptyList(), null, null)))
    val reply = checkNotNull(StopwatchNotificationDiagnostics.notActiveReply(Check(at, at, null, emptyList(), null, null)))
    assertTrue(reply, reply.startsWith("Ojo: Android no tiene su notificación activa a los 2,5 s"))
    assertTrue(reply, reply.contains("«Notificación del cronómetro»"))
    assertNull(StopwatchNotificationDiagnostics.failedReply(posted))
    assertEquals("No pude publicar su notificación (IllegalStateException: x).",
      StopwatchNotificationDiagnostics.failedReply(posted.copy(notify = "IllegalStateException: x")))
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
    assertEquals("En marcha · cuenta desde 14:01:10 · 1 acción · sin vencimiento",
      StopwatchNotificationDiagnostics.describe(StopwatchNotificationDiagnostics.stopwatchPlan(at), utc))
  }

  @Test fun eachVariantChangesOneDifferenceOnly() {
    val base = StopwatchNotificationDiagnostics.stopwatchPlan(at)
    assertEquals(NowStrip.Kind.STOPWATCH, base.item.kind)
    assertNotNull(base.countupFrom)
    assertNull(base.timeoutAt)
    fun changed(variant: Variant) = StopwatchNotificationDiagnostics.apply(variant, base, at)
    assertEquals(base, changed(Variant.BASE))
    assertEquals(base, changed(Variant.ONCE))
    assertEquals(base, changed(Variant.AFTER_OTHER))
    assertEquals(base.copy(timeoutAt = at + StopwatchNotificationDiagnostics.TEST_SPAN_MS), changed(Variant.TIMEOUT))
    assertEquals(base.copy(countupFrom = null, countdownTo = at + StopwatchNotificationDiagnostics.TEST_SPAN_MS), changed(Variant.COUNTDOWN))
    assertEquals(base.copy(progress = LiveUpdatePlan.Progress(StopwatchNotificationDiagnostics.TEST_SPAN_MS, 60_000L)), changed(Variant.PROGRESS))
    assertEquals(3, changed(Variant.ACTIONS).actions.size)
    assertEquals(base.copy(actions = changed(Variant.ACTIONS).actions), changed(Variant.ACTIONS))
    assertEquals(NowStrip.Kind.TIMER, changed(Variant.TIMER).item.kind)
    assertNotNull(changed(Variant.TIMER).progress)

    // Differences 1 to 5 are covered; only «publicada una sola vez» is posted once among the stopwatch's copies.
    assertEquals((1..5).toSet(), Variant.values().map { it.difference }.filter { it > 0 }.toSet())
    assertEquals(listOf(Variant.ONCE), Variant.values().filter { !it.twice && it != Variant.TIMER })
    val ids = StopwatchNotificationDiagnostics.TEST_IDS
    assertEquals(ids.size, ids.toSet().size)
    assertFalse(ids.any { it == LiveUpdates.NOTIFICATION_ID || it == LiveUpdates.STOPWATCH_NOTIFICATION_ID })
  }

  @Test fun theRunSaysWhatItShows() {
    fun outcomes(vararg active: Variant) = Variant.values().map { Outcome(it, it in active) }
    assertTrue(StopwatchNotificationDiagnostics.conclusion(outcomes()).startsWith("Android no dejó activa ninguna"))
    assertTrue(StopwatchNotificationDiagnostics.conclusion(outcomes(Variant.BASE, Variant.TIMER)).startsWith("La copia del cronómetro con otro ID quedó activa"))
    assertEquals("Sin cambios no queda activa; sí con: 2 · con setTimeoutAfter.",
      StopwatchNotificationDiagnostics.conclusion(outcomes(Variant.TIMEOUT, Variant.TIMER)))
    assertEquals("2 · con setTimeoutAfter: NO activa", StopwatchNotificationDiagnostics.outcomeLine(Outcome(Variant.TIMEOUT, false)))
    assertEquals("4 · con la barra de Android 16 (ProgressStyle): no aplica (la barra es de Android 16)",
      StopwatchNotificationDiagnostics.outcomeLine(Outcome(Variant.PROGRESS, false, skipped = "la barra es de Android 16")))
  }
}
