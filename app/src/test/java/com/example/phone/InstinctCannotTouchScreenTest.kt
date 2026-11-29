package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The protocol offers no gestures, screen capture, or autonomous interaction with another app's UI. */
class InstinctCannotTouchScreenTest {
  private val screenWords = Regex("(?i)tap|toc|touch|type|escrib|scroll|desplaz|toggle|tild|pantalla|screen|mano|hands|gesture|gesto|click|clic")

  @Test fun screenActionsAreNotInstinctCapabilities() {
    val ids = InstinctCapabilities.specs.keys.toList()
    assertTrue("No capabilities found", ids.isNotEmpty())
    assertEquals(emptyList<String>(), ids.filter { screenWords.containsMatchIn(it) })
  }

  @Test fun screenActionsAreNotInstinctCategoriesNorPlatformActions() {
    assertEquals(emptyList<String>(), InstinctCategory.entries.map { it.name + " " + it.label }.filter { screenWords.containsMatchIn(it) })
    assertEquals(emptyList<String>(), PlatformAction.entries.map { it.name }.filter { screenWords.containsMatchIn(it) })
  }

}
