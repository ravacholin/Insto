package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Test

/** 1.95.0: the proximity alerts Android keeps after Insto restarts. JVM only, with a stand-in for its list. */
class PlaceAlertsTest {
  private val android = HashSet<Place>()
  private var calls = 0

  /** As [PlaceTriggers.sync], without permissions or addresses. */
  private fun sync(alerts: PlaceAlerts, vararg readers: Set<Place>?) {
    val (wanted, complete) = PlaceAlerts.wanted(*readers)
    for (place in Place.entries) {
      if (place in wanted) { if (alerts.needsAdding(place)) { calls++; android += place; alerts.added(place) } }
      else if (alerts.needsRemoving(place, complete)) { calls++; android -= place; alerts.removed(place) }
    }
  }

  @Test fun `after a restart the alert nobody needs goes, once`() {
    android += Place.HOME
    val restarted = PlaceAlerts()
    sync(restarted, emptySet(), emptySet(), emptySet())
    assertEquals(emptySet<Place>(), android)
    val once = calls
    repeat(10) { sync(restarted, emptySet(), emptySet(), emptySet()) }
    assertEquals("later evaluations do nothing", once, calls)
  }

  @Test fun `the ones of a reminder, a scene or a hasta que stay`() {
    for (reader in 0..2) {
      android.clear(); android += Place.entries
      val readers = Array<Set<Place>?>(3) { if (it == reader) setOf(Place.WORK) else emptySet() }
      sync(PlaceAlerts(), *readers)
      assertEquals("reader $reader", setOf(Place.WORK), android)
    }
  }

  @Test fun `a reader that could not be read removes nothing, and the leftover goes later`() {
    android += Place.HOME
    val alerts = PlaceAlerts()
    sync(alerts, null, emptySet(), emptySet())
    assertEquals(setOf(Place.HOME), android)
    sync(alerts, emptySet(), emptySet(), emptySet())
    assertEquals(emptySet<Place>(), android)
  }

  @Test fun `changing to the wifi of a place removes the alert it had`() {
    val alerts = PlaceAlerts()
    sync(alerts, setOf(Place.HOME))
    alerts.forget(Place.HOME)
    sync(alerts, emptySet())
    assertEquals(emptySet<Place>(), android)
  }
}
