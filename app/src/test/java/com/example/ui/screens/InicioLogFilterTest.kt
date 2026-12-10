package com.example.ui.screens

import com.example.ui.ActionIcon
import com.example.ui.RecentActions
import com.example.ui.RecentActions.Status.DONE
import com.example.ui.RecentActions.Status.FAILED
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class InicioLogFilterTest {
  private val group = RecentActions.Group("id", "clima", ActionIcon.WEATHER, "10:30", DONE,
    listOf(RecentActions.Run("id", "10:30", DONE), RecentActions.Run("old", "09:30", FAILED)),
    RecentActions.Primary.REPEAT, canPin = false, pinnedRoutineId = null, fields = emptyList(), stale = false, query = true)

  @Test fun errorsRemainFindableAfterASuccessfulRepeatAndFavoritesFollowQuickMarks() {
    assertTrue(LogFilter.QUERIES.includes(group))
    assertTrue(LogFilter.ERRORS.includes(group))
    assertFalse(LogFilter.ACTIONS.includes(group))
    assertFalse(LogFilter.PINNED.includes(group))
    assertTrue(LogFilter.PINNED.includes(group.copy(pinnedRoutineId = "quick")))
  }
}
