package com.example

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `runBlocking` in app code has meant reading DataStore on the main thread (ANR risk). Production code suspends or
 * reads [com.example.data.AssistantPreferencesCache] instead. The allowlist is empty on purpose: adding to it needs a
 * reason that no coroutine-based alternative exists.
 */
class NoBlockingCallsInProductionTest {
  private val allowlist = emptySet<String>()

  @Test fun productionSourcesNeverCallRunBlocking() {
    val main = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }
      ?: error("app/src/main not found from ${File(".").absolutePath}")
    val sources = main.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
    assertTrue("No sources found under $main", sources.size > 50)
    val offenders = sources.flatMap { file ->
      val path = file.relativeTo(main).invariantSeparatorsPath
      file.readLines().mapIndexedNotNull { index, line ->
        "$path:${index + 1}: ${line.trim()}".takeIf { "runBlocking" in line && path !in allowlist }
      }
    }
    assertEquals("runBlocking in production code:\n" + offenders.joinToString("\n"), emptyList<String>(), offenders)
  }

  /**
   * `Thread.sleep` blocks whatever thread runs it. These files sleep only on worker threads (each one checks the
   * Looper or runs on its own executor); a new file that sleeps must show the same and be added here.
   */
  private val sleepAllowlist = setOf(
    "java/com/example/alarmvoice/AlarmVoiceStopService.kt",
    "java/com/example/alarmvoice/AlarmVoiceCoordinator.kt",
    "java/com/example/phone/AndroidActionOutcomeVerifier.kt",
    "java/com/example/phone/InstinctProposalCenter.kt",
    "java/com/example/phone/OmniremoteLocalProvider.kt",
    "java/com/example/phone/InstinctDoorbellService.kt",
  )

  @Test fun productionSourcesSleepOnlyWhereAllowed() {
    val main = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }
      ?: error("app/src/main not found from ${File(".").absolutePath}")
    val offenders = main.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.flatMap { file ->
      val path = file.relativeTo(main).invariantSeparatorsPath
      file.readLines().mapIndexedNotNull { index, line ->
        "$path:${index + 1}: ${line.trim()}".takeIf { "Thread.sleep(" in line && path !in sleepAllowlist }
      }.asSequence()
    }.toList()
    assertEquals("Thread.sleep outside the allowlist:\n" + offenders.joinToString("\n"), emptyList<String>(), offenders)
  }
}
