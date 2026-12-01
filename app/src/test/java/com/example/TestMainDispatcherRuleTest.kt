package com.example

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Tests swap Dispatchers.Main only through `setMainForTest`/`resetMainForTest` (testsupport/TestMain.kt). A direct
 * `Dispatchers.resetMain()` races with view model work resuming from Dispatchers.IO and failed CI at random with
 * «Dispatchers.Main is used concurrently with setting it».
 */
class TestMainDispatcherRuleTest {
  @Test fun testsNeverSwapMainDirectly() {
    val tests = listOf(File("src/test"), File("app/src/test")).firstOrNull { it.isDirectory }
      ?: error("app/src/test not found from ${File(".").absolutePath}")
    val sources = tests.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
    assertTrue("No sources found under $tests", sources.size > 50)
    val allowed = setOf("java/com/example/testsupport/TestMain.kt", "java/com/example/TestMainDispatcherRuleTest.kt")
    val offenders = sources.flatMap { file ->
      val path = file.relativeTo(tests).invariantSeparatorsPath
      file.readLines().mapIndexedNotNull { index, line ->
        "$path:${index + 1}: ${line.trim()}".takeIf {
          path !in allowed && ("Dispatchers.setMain(" in line || "Dispatchers.resetMain(" in line)
        }
      }
    }
    assertEquals("Use setMainForTest/resetMainForTest instead:\n" + offenders.joinToString("\n"), emptyList<String>(), offenders)
  }
}
