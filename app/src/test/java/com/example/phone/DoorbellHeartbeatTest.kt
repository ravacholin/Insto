package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Latido del timbre»: the rule of missed rings and «timbre mudo», and the state file of older versions. */
class DoorbellHeartbeatTest {
  private val minute = 60_000L
  private val day = 24 * 60 * minute
  private val now = 1_800_000_000_000L
  private val confirmed = DoorbellState(token = "tok-1234", distributor = "io.heckel.ntfy", confirmed = true, informedAt = now - 10 * day)

  @Test fun `an order no ring announced counts as a missed ring once it is old enough`() {
    assertEquals(1, InstinctDoorbellPolicy.missedRings(listOf(now - 10 * minute), lastRingAt = null, now = now))
    assertEquals("a ring before the order did not announce it", 1,
      InstinctDoorbellPolicy.missedRings(listOf(now - 10 * minute), lastRingAt = now - 60 * minute, now = now))
    assertEquals("a ring after the order announced it", 0,
      InstinctDoorbellPolicy.missedRings(listOf(now - 10 * minute), lastRingAt = now - 9 * minute, now = now))
    assertEquals("Instinct's clock ahead of the phone's is tolerated", 0,
      InstinctDoorbellPolicy.missedRings(listOf(now - 10 * minute), lastRingAt = now - 11 * minute, now = now))
    assertEquals("a young order is not judged: its ring may still come", 0,
      InstinctDoorbellPolicy.missedRings(listOf(now - 2 * minute), lastRingAt = null, now = now))
  }

  @Test fun `orders a few seconds apart share one ring`() {
    val burst = listOf(now - 10 * minute, now - 10 * minute + 2_000, now - 10 * minute + 4_000)
    assertEquals(1, InstinctDoorbellPolicy.missedRings(burst, null, now))
    assertEquals(2, InstinctDoorbellPolicy.missedRings(burst + (now - 5 * minute), null, now))
  }

  @Test fun `missed rings add up only while a ring is expected, and a ring resets them`() {
    val orders = listOf(now - 10 * minute)
    assertSame("doorbell off: nothing is missing", confirmed, InstinctDoorbellPolicy.afterPoll(confirmed, false, orders, now))
    val one = InstinctDoorbellPolicy.afterPoll(confirmed, true, orders, now)
    assertEquals(1, one.missedRings); assertEquals(1, one.missedTotal); assertEquals(now, one.lastMissedAt)
    val two = InstinctDoorbellPolicy.afterPoll(one, true, listOf(now - 4 * minute), now + minute)
    assertEquals(2, two.missedRings); assertEquals(2, two.missedTotal)
    val rang = InstinctDoorbellPolicy.afterRing(two)
    assertEquals(0, rang.missedRings); assertEquals("the total stays for the diagnosis", 2, rang.missedTotal)
    assertSame(confirmed, InstinctDoorbellPolicy.afterRing(confirmed))
  }

  @Test fun `a ring is expected only with an endpoint the script confirmed`() {
    assertTrue(InstinctDoorbellPolicy.expecting(true, true, confirmed))
    assertFalse(InstinctDoorbellPolicy.expecting(false, true, confirmed))
    assertFalse(InstinctDoorbellPolicy.expecting(true, false, confirmed))
    assertFalse(InstinctDoorbellPolicy.expecting(true, true, confirmed.copy(informedAt = null)))
    assertFalse(InstinctDoorbellPolicy.expecting(true, true, confirmed.copy(informPending = true)))
  }

  @Test fun `two missed rings in a row make it mute`() {
    assertFalse(InstinctDoorbellPolicy.muted(true, confirmed.copy(missedRings = 1, lastMissedAt = now, lastRingAt = now - minute), now))
    assertTrue(InstinctDoorbellPolicy.muted(true, confirmed.copy(missedRings = 2, lastMissedAt = now), now))
    assertFalse("not expected, never mute", InstinctDoorbellPolicy.muted(false, confirmed.copy(missedRings = 5), now))
    assertFalse("a ring arrived", InstinctDoorbellPolicy.muted(true, InstinctDoorbellPolicy.afterRing(confirmed.copy(missedRings = 3)), now))
  }

  @Test fun `days without any ring while orders arrived by polling make it mute`() {
    val silent = confirmed.copy(lastRingAt = now - 4 * day, missedRings = 1, lastMissedAt = now - day)
    assertTrue(InstinctDoorbellPolicy.muted(true, silent, now))
    assertFalse("not long enough", InstinctDoorbellPolicy.muted(true, silent.copy(lastRingAt = now - 2 * day), now))
    assertFalse("no order arrived without a ring: nothing proves it is mute",
      InstinctDoorbellPolicy.muted(true, silent.copy(missedRings = 0, lastMissedAt = null), now))
    assertTrue("never rang: counted from the script's confirmation",
      InstinctDoorbellPolicy.muted(true, confirmed.copy(missedRings = 1, lastMissedAt = now - day), now))
  }

  @Test fun `the notification is shown at most once a day and only while mute`() {
    val muted = confirmed.copy(missedRings = 2, lastMissedAt = now)
    assertTrue(InstinctDoorbellPolicy.shouldNotifyMuted(true, muted, now))
    assertFalse(InstinctDoorbellPolicy.shouldNotifyMuted(false, muted, now))
    assertFalse(InstinctDoorbellPolicy.shouldNotifyMuted(true, muted.copy(mutedNoticeAt = now - 23 * 60 * minute), now))
    assertTrue(InstinctDoorbellPolicy.shouldNotifyMuted(true, muted.copy(mutedNoticeAt = now - day), now))
  }

  @Test fun `a mute doorbell is not trusted to skip the panel's poll`() {
    val healthy = confirmed.copy(lastRingAt = now - minute)
    assertTrue(InstinctDoorbellPolicy.healthyRecently(true, healthy, now))
    assertFalse(InstinctDoorbellPolicy.healthyRecently(true, healthy.copy(missedRings = 2, lastMissedAt = now), now))
  }

  @Test fun `the new counters survive a restart and an older file reads as nothing missed`() {
    val state = confirmed.copy(missedRings = 2, missedTotal = 7, lastMissedAt = now, mutedNoticeAt = now - day)
    assertEquals(state, DoorbellState.decode(state.encode()))
    // A 1.35.1 file, written before «latido del timbre».
    val old = DoorbellState.decode("""{"token":"tok-1234","distributor":"io.heckel.ntfy","confirmed":true,"informedAt":$now,""" +
      """"rings":4,"encryptionConfirmed":true,"perOrderRing":true,"pendingTaken":["a"],"referencedOrders":2}""")
    assertEquals("tok-1234", old.token); assertEquals(4, old.rings); assertEquals(2, old.referencedOrders)
    assertTrue(old.encryptionConfirmed); assertEquals(listOf("a"), old.pendingTaken)
    assertEquals(0, old.missedRings); assertEquals(0, old.missedTotal); assertNull(old.lastMissedAt); assertNull(old.mutedNoticeAt)
    assertEquals("negative counters from a damaged file are not trusted", 0,
      DoorbellState.decode("""{"missedRings":-3}""").missedRings)
    assertEquals(DoorbellState(), DoorbellState.decode("{roto"))
  }
}
