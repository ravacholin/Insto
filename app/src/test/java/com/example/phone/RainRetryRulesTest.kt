package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 1.58.0: when today's rain notice counts as handled, and the one retry after a forecast without data. */
class RainRetryRulesTest {
  private val now = 1_765_000_000_000L
  private val warn = RainAlertRules.Outcome.Warn("Llevá paraguas: 70 % de lluvia a la tarde. · SMN", 70)

  @Test fun `an answer marks the day, never a retry`() {
    assertEquals(RainAlertRules.Attempt(markDay = true, retryAt = null), RainAlertRules.afterAttempt(warn, wasRetry = false, now = now))
    assertEquals(RainAlertRules.Attempt(markDay = true, retryAt = null),
      RainAlertRules.afterAttempt(RainAlertRules.Outcome.Dry, wasRetry = false, now = now))
  }

  @Test fun `no data does not mark the day and retries once, fifteen minutes later at most`() {
    val first = RainAlertRules.afterAttempt(RainAlertRules.Outcome.NoData, wasRetry = false, now = now)
    assertFalse(first.markDay)
    assertEquals(now + 15 * 60_000L, first.retryAt)
    val second = RainAlertRules.afterAttempt(RainAlertRules.Outcome.NoData, wasRetry = true, now = now + 15 * 60_000L)
    assertEquals(RainAlertRules.Attempt(markDay = true, retryAt = null), second)
  }

  @Test fun `the retry can still warn`() {
    assertEquals(RainAlertRules.Attempt(markDay = true, retryAt = null), RainAlertRules.afterAttempt(warn, wasRetry = true, now = now))
  }

  @Test fun `the retry runs when its time comes or when the network returns, whichever first`() {
    val at = now + RainAlertRules.RETRY_MILLIS
    assertFalse(RainAlertRules.retryNow(at, offlineAtFailure = true, online = false, now = now + 60_000L))
    assertTrue(RainAlertRules.retryNow(at, offlineAtFailure = true, online = true, now = now + 60_000L))
    // A server without data while online: the network being up does not bring it forward.
    assertFalse(RainAlertRules.retryNow(at, offlineAtFailure = false, online = true, now = now + 60_000L))
    assertTrue(RainAlertRules.retryNow(at, offlineAtFailure = false, online = false, now = at))
  }

  @Test fun `a retry past the window skips the day`() {
    val settings = RainSettings(alertMinute = 7 * 60 + 50, days = (1..7).toSet(), outFrom = 8 * 60, outUntil = 20 * 60, threshold = 60)
    assertEquals(RainAlertRules.Due.NOW, RainAlertRules.due(settings, 2, 7 * 60 + 50, handled = false))
    assertEquals(RainAlertRules.Due.LATE_SKIP, RainAlertRules.due(settings, 2, 8 * 60 + 5, handled = false))
  }

  @Test fun `the pending retry survives the state file`() {
    val day = ProactiveState.day(now)
    val state = ProactiveState(day = day, rainRetryDay = day, rainRetryAt = now + 900_000L, rainRetryOffline = true)
    val read = ProactiveState.decode(state.encode())
    assertTrue(read.rainRetryPending(day))
    assertEquals(now + 900_000L, read.rainRetryAt)
    assertTrue(read.rainRetryOffline)
    assertFalse(read.rainRetryPending("2000-01-01"))
    assertFalse(ProactiveState.decode(ProactiveState(day = day, rainDay = day).encode()).rainRetryPending(day))
  }

  @Test fun `the forecast ends well inside the receiver budget`() {
    assertTrue(RainAlertRules.FORECAST_BUDGET_MILLIS <= 15_000L)
    assertTrue(RainAlertRules.RECEIVER_BUDGET_MILLIS <= 20_000L)
    assertTrue(RainAlertRules.FORECAST_BUDGET_MILLIS < RainAlertRules.RECEIVER_BUDGET_MILLIS)
  }
}
