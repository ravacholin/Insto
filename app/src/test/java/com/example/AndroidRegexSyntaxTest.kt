package com.example

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Android compiles regexes with ICU, not with the JVM's engine, so a pattern every JVM test accepts can still throw
 * `PatternSyntaxException` on the phone. In 1.49.0 `[:.](\d{2})(?![\d:])` crashed Insto at class load: when a `[:` is
 * followed anywhere later by `:]`, ICU reads all of it as a POSIX class name (`[:alpha:]`). Write `[.:]` instead.
 */
class AndroidRegexSyntaxTest {
  private val regexCall = Regex("""Regex\(|toRegex\(|Pattern\.compile\(""")
  /** An unescaped `[:` that is not a real POSIX class (`[:alpha:]`, `[:^digit:]`) but has a `:]` after it. */
  private val posixOpening = Regex("""(?<!\\)\[:(?!\^?[A-Za-z]+:\]).*:\]""")

  @Test fun noRegexOpensACharacterClassWithAColon() {
    val main = listOf(File("src/main"), File("app/src/main")).firstOrNull { it.isDirectory }
      ?: error("app/src/main not found from ${File(".").absolutePath}")
    val sources = main.walkTopDown().filter { it.isFile && it.extension in setOf("kt", "java") }.toList()
    assertTrue("No sources found under $main", sources.size > 50)
    val offenders = sources.flatMap { file ->
      val path = file.relativeTo(main).invariantSeparatorsPath
      file.readLines().mapIndexedNotNull { index, line ->
        "$path:${index + 1}: ${line.trim()}".takeIf { regexCall.containsMatchIn(line) && posixOpening.containsMatchIn(line) }
      }
    }
    assertEquals("Regexes that throw on Android (ICU):\n" + offenders.joinToString("\n"), emptyList<String>(), offenders)
  }
}
