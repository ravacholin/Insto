package com.example

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A `runCatching` or a `catch (Exception)` around a suspending call also catches the coroutine's cancellation, and the
 * cancelled work goes on as if it had only failed. [runCatchingCancellable] (or a `catch` of CancellationException
 * before the broad one) avoids it. Where swallowing it is deliberate, a «Cancelación: …» comment right above, or inside
 * the block, says why.
 *
 * Scope: this reads text, it has no types. It only knows a call suspends when its name is a `suspend fun` of the app
 * that no ordinary function shares, or one of [LIBRARY]. A call with a shared name (`read`, `load`, `extract`…), or
 * through a function-typed value, passes unseen: no finding here is not proof there are none.
 */
class SwallowedCancellationTest {
  @Test fun productionCodeDoesNotSwallowCancellations() {
    val main = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
      ?: error("app/src/main/java not found from ${File(".").absolutePath}")
    val sources = main.walkTopDown().filter { it.isFile && it.extension == "kt" }
      .associate { it.relativeTo(main).invariantSeparatorsPath to it.readText() }
    assertTrue("No sources found under $main", sources.size > 50)
    val offenders = offenders(sources)
    assertEquals("Suspending calls whose cancellation is swallowed (use runCatchingCancellable):\n" + offenders.joinToString("\n"),
      emptyList<String>(), offenders)
  }

  @Test fun theRuleSeesTheTwoShapesAndLeavesTheRest() {
    fun lines(body: String) = offenders(mapOf("A.kt" to "suspend fun fetchAll() {}\nfun plain() {}\nsuspend fun x() {\n$body\n}")).size
    assertEquals(1, lines("runCatching { fetchAll() }"))
    assertEquals(1, lines("runCatching {\n  val a = 1\n  fetchAll()\n}.getOrNull()"))
    assertEquals(1, lines("runCatching { job.await() }"))
    assertEquals(1, lines("try { fetchAll() } catch (_: Exception) { }"))
    assertEquals(1, lines("try { fetchAll() } catch (e: IllegalArgumentException) { } catch (e: Throwable) { log(e) }"))
    // Nothing suspends, it is thrown again, it is another coroutine, it is only text, or the reason is written down.
    assertEquals(0, lines("runCatching { plain() }"))
    assertEquals(0, lines("runCatching { latch.await(1, SECONDS) }"))
    assertEquals(0, lines("runCatchingCancellable { fetchAll() }"))
    assertEquals(0, lines("runCatching { fetchAll() }.getOrElse { if (it is CancellationException) throw it else null }"))
    assertEquals(0, lines("try { fetchAll() } catch (e: CancellationException) { throw e } catch (_: Exception) { }"))
    assertEquals(0, lines("runCatching { scope.launch { fetchAll() } }"))
    assertEquals(0, lines("runCatching { WorkerThreadAwait.await { fetchAll() } }"))
    assertEquals(0, lines("// runCatching { fetchAll() }\nval s = \"runCatching { fetchAll() }\""))
    assertEquals(0, lines("// Cancelación: es lo último.\nrunCatching { fetchAll() }"))
  }

  private fun offenders(sources: Map<String, String>): List<String> {
    val code = sources.mapValues { blanked(it.value) }
    val suspending = HashSet<String>()
    val ordinary = HashSet<String>()
    code.values.forEach { text ->
      FUNCTION.findAll(text).forEach { m ->
        val before = text.substring(text.lastIndexOf('\n', m.range.first) + 1, m.range.first)
        (if ("suspend" in before) suspending else ordinary) += m.groupValues[1]
      }
    }
    val names = suspending - ordinary + LIBRARY
    return code.flatMap { (path, text) ->
      val raw = sources.getValue(path)
      fun report(at: Int, end: Int, call: String): String? {
        val line = text.substring(0, at).count { it == '\n' } + 1
        val explained = "Cancelación:" in raw.lines().subList(maxOf(0, line - 3), line).joinToString("\n") + raw.substring(at, end)
        return "$path:$line: $call".takeUnless { explained }
      }
      CATCHING.findAll(text).mapNotNull { m ->
        val end = closing(text, m.range.last)
        val call = suspendingCall(text.substring(m.range.last + 1, end), names) ?: return@mapNotNull null
        if ("CancellationException" in text.substring(end).lineSequence().first()) null else report(m.range.first, end, call)
      }.toList() + TRY.findAll(text).mapNotNull { m ->
        val end = closing(text, m.range.last)
        val call = suspendingCall(text.substring(m.range.last + 1, end), names) ?: return@mapNotNull null
        broadCatch(text, end + 1)?.let { report(m.range.first, it, call) }
      }.toList()
    }
  }

  /** Where the first broad catch from [from] ends, when it neither follows one of the cancellation nor throws again. */
  private fun broadCatch(text: String, from: Int): Int? {
    var at = from
    while (true) {
      val next = CATCH.matchAt(text, at) ?: return null
      val end = closing(text, next.range.last)
      val type = next.groupValues[1].substringAfterLast('.')
      if (type == "CancellationException") return null
      if (type in BROAD) return end.takeUnless { RETHROWS.containsMatchIn(text.substring(next.range.last, end)) }
      at = end + 1
    }
  }

  private fun suspendingCall(block: String, names: Set<String>): String? {
    var body = block
    // What another coroutine or thread runs is not cancelled here.
    while (true) {
      val other = ELSEWHERE.find(body) ?: break
      val end = closing(body, other.range.last)
      body = body.substring(0, other.range.first) + body.substring(minOf(end + 1, body.length))
    }
    return CALL.findAll(body).map { it.groupValues[1] }.firstOrNull { it in names } ?: "await".takeIf { ".await()" in body }
  }

  private fun closing(text: String, open: Int): Int {
    var depth = 0
    for (i in open until text.length) {
      if (text[i] == '{') depth++ else if (text[i] == '}' && --depth == 0) return i
    }
    return text.length - 1
  }

  /** The source with its comments and literals as spaces, so positions and lines stay. */
  private fun blanked(source: String): String {
    val out = StringBuilder(source)
    LITERALS.findAll(source).forEach { m -> m.range.forEach { if (out[it] != '\n') out[it] = ' ' } }
    return out.toString()
  }

  private companion object {
    val LIBRARY = setOf("delay", "withContext", "withTimeout", "withTimeoutOrNull", "awaitAll", "joinAll", "cancelAndJoin", "awaitCancellation",
      "suspendCancellableCoroutine")
    val BROAD = setOf("Exception", "Throwable", "RuntimeException", "IllegalStateException")
    val FUNCTION = Regex("""\bfun\s+(?:<[^>]*>\s*)?(?:[\w.<>?, ]+\.)?(\w+)\s*\(""")
    val CATCHING = Regex("""\brunCatching\s*\{""")
    val TRY = Regex("""\btry\s*\{""")
    val CATCH = Regex("""\s*catch\s*\(\s*\w+\s*:\s*([\w.]+)\s*\)\s*\{""")
    val RETHROWS = Regex("""CancellationException|ensureActive|\bthrow\b""")
    val ELSEWHERE = Regex("""\b(?:launch|async|WorkerThreadAwait\.await|runCatchingCancellable)\b\s*(?:\([^()]*\))?\s*\{""")
    val CALL = Regex("""\b(\w+)\s*[({]""")
    val LITERALS = Regex("//[^\\n]*|/\\*[\\s\\S]*?\\*/|\"\"\"[\\s\\S]*?\"\"\"|\"(?:\\\\.|[^\"\\\\\\n])*+\"|'(?:\\\\u....|\\\\.|[^'\\\\\\n])'")
  }
}
