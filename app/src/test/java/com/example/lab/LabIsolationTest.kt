package com.example.lab

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Insto Lab's isolation is architectural (docs/LAB.md, «Simulación segura»): nothing in `com.example.lab` may reach
 * what executes or what learns. A new reference here fails before it can turn a simulation into an action, or a case
 * into a learned phrase. The screen ([com.example.ui.screens.LabSection]) is checked too: it may only pass the
 * simulator providers, never an executor.
 */
class LabIsolationTest {
  private val forbidden = listOf(
    "PhoneActionExecutor", "PlatformActionExecutor", "EverydayActionExecutor", ".execute(",
    "AccessibilityService", "InstoAccessibility", "AutoSend",
    "Spotify", "Omniremote", "InstinctProposal", "InstinctExecution", "InstinctLog", "InstinctPush", "InstinctCatalog",
    "LearnedPhrase", "LearnedPattern", "PhraseTeaching", "Habit", "AmbientStore", "ContextMemory", "MemoryStore",
    "ActionResources.acquire", "PanelUndo", "InstinctUndoActions", "startActivity(Intent(Settings",
  )

  private fun main(): File = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
    ?: error("app/src/main/java not found from ${File(".").absolutePath}")

  @Test fun theLabNeverReachesExecutionLearningOrInstinct() {
    val root = main()
    val lab = File(root, "com/example/lab").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    assertTrue("the lab package exists", lab.size >= 4)
    val screens = listOf("LabSection.kt", "RoutingLabSection.kt", "ArchitectureLabSection.kt", "ExtractionLabSection.kt").map { File(root, "com/example/ui/screens/$it") }
    assertTrue(screens.all { it.isFile })
    // The shadow mode compares real requests: the same rules, it never executes, learns or reaches Instinct.
    val shadow = File(root, "com/example/shadow").walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    assertTrue("the shadow package exists", shadow.size >= 4)
    val offenders = (lab + screens + shadow).flatMap { file ->
      file.readLines().mapIndexedNotNull { index, line ->
        val code = line.substringBefore("//").trim()
        if (code.startsWith("*") || code.startsWith("/*")) return@mapIndexedNotNull null
        forbidden.firstOrNull { it in code }?.let { "${file.name}:${index + 1}: $it" }
      }
    }
    assertEquals("El Laboratorio no puede usar ejecución, aprendizaje ni Instinct:\n" + offenders.joinToString("\n"),
      emptyList<String>(), offenders)
  }
}
