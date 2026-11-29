package com.example.phone

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * «Manos» (Insto mira, fase 4) run only at the person's request in the panel. Instinct, the HTTP mailbox, push, the
 * routines and the proposals can never reach them: they are not a capability, a category or a platform action, and
 * no code outside the panel and the Accessibility service names them.
 */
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

  /** Only the panel, its controller and the Accessibility service may name the hands. */
  private val allowed = setOf(
    "assist/ScreenActuator.kt", "assist/ScreenHands.kt", "assist/ScreenMarksOverlay.kt", "assist/ScreenPlanner.kt",
    "assist/PingAutoSendAccessibilityService.kt", "assist/AssistActivity.kt",
    "ui/ScreenHandsController.kt", "ui/MainViewModel.kt", "ui/screens/ScreenHandsBar.kt", "ui/screens/AssistOverlayScreen.kt",
    "ui/screens/ScreenContextSettings.kt",
  )
  private val handsTypes = Regex("\\b(?:ScreenHands|ScreenActuator|ScreenVerbs?|ScreenPlanner|ScreenHandsController)\\b")

  @Test fun nothingOutsideThePanelNamesTheHands() {
    val main = listOf(File("src/main/java/com/example"), File("app/src/main/java/com/example")).firstOrNull { it.isDirectory }
      ?: error("sources not found from ${File(".").absolutePath}")
    val offenders = main.walkTopDown().filter { it.isFile && it.extension == "kt" }.flatMap { file ->
      val path = file.relativeTo(main).invariantSeparatorsPath
      if (path in allowed) emptySequence() else file.readLines().asSequence().mapIndexedNotNull { index, line ->
        "$path:${index + 1}".takeIf { handsTypes.containsMatchIn(line) }
      }
    }.toList()
    // The pure grammar, marks and planner schema live in their own files and only define, never call, the hands.
    val definitions = setOf("assist/ScreenVerbs.kt", "assist/ScreenMarks.kt", "assist/ScreenPlan.kt")
    assertEquals(emptyList<String>(), offenders.filter { it.substringBefore(':') !in definitions })
    val instinct = main.resolve("phone").walkTopDown().filter { it.isFile }.toList()
    assertTrue(instinct.size > 20)
    assertTrue(instinct.none { file -> file.readText().let { "performAction" in it && "ScreenMark" in it } })
  }
}
