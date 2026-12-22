package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The black box's pure parts: which exits count, what of a trace is kept and how a week reads. No Android. */
class CrashLogTest {
  @Test fun `exits the person or an update caused are ignored and a trace keeps classes and frames, never messages`() {
    listOf(1, 10, 11, 16).forEach { assertNull(CrashLog.classify(it)) }
    assertEquals(CrashLog.Kind.CRASH, CrashLog.classify(4))
    assertEquals(CrashLog.Kind.ANR, CrashLog.classify(6))

    val trace = """
      java.lang.IllegalStateException: mandale a Juan que llego tarde
        at android.os.Handler.dispatchMessage(Handler.java:106)
        at com.example.ui.MainViewModel.send(MainViewModel.kt:42)
      Caused by: java.io.IOException: algo privado
        at com.example.phone.NotesStore.write(NotesStore.kt:9)
    """.trimIndent() + "\n" + "  at com.example.Loop.spin(Loop.kt:1)\n".repeat(400)
    val kept = CrashLog.extract(trace)
    assertTrue(kept.startsWith("java.lang.IllegalStateException\nat android.os.Handler.dispatchMessage(Handler.java:106)\nat com.example.ui.MainViewModel.send"))
    assertTrue("Caused by: java.io.IOException" in kept)
    assertFalse("Juan" in kept || "privado" in kept)
    // A release build renames Insto's classes and a crash may sit in Android or Compose: the first frames stay.
    val renamed = CrashLog.extract("java.lang.IllegalArgumentException: «el pronóstico de mañana»\n" +
      "\tat androidx.compose.ui.text.MultiParagraph.getBoundingBox(SourceFile:5)\n\tat a.b.c(SourceFile:12)\n" +
      "\tat x.y(Native Method)\n\t... 3 more\n" + "\tat z.w(SourceFile:1)\n".repeat(40))
    assertTrue(renamed.startsWith("java.lang.IllegalArgumentException\nat androidx.compose.ui.text.MultiParagraph.getBoundingBox(SourceFile:5)\nat a.b.c(SourceFile:12)\nat x.y(Native Method)"))
    assertFalse("mañana" in renamed || "more" in renamed)
    assertEquals(1 + CrashLog.TOP_FRAMES, renamed.lines().size)
    assertTrue(kept.toByteArray().size <= CrashLog.MAX_TRACE)
    assertEquals("en el panel", CrashLog.place(kept, foreground = false))
  }

  @Test fun `a record keeps the build that closed and the ones written before still read`() {
    val version = AppVersion.format("1.87.0", 117, "3adc6810")
    assertEquals("1.87.0 (117) · 3adc6810", version)
    val state = CrashLog.State(9, listOf(CrashLog.Entry(5, CrashLog.Kind.ANR, "en el panel", "x", version = version)))
    assertEquals(state, CrashLog.decode(CrashLog.encode(state)))
    assertTrue(version in CrashLog.report(state, "h") { "" })
    val old = CrashLog.decode("""{"lastExit":9,"entries":[{"at":5,"kind":"CRASH","place":"en el panel","trace":"x","handler":true}]}""")
    assertEquals(CrashLog.Entry(5, CrashLog.Kind.CRASH, "en el panel", "x", fromHandler = true), old.entries.single())
  }

  @Test fun `the handler's crash is not counted twice and the summary names the last one`() {
    val now = 10 * CrashLog.WEEK_MILLIS
    val fromHandler = CrashLog.Entry(now - 60_000, CrashLog.Kind.CRASH, "en el panel", "x", fromHandler = true)
    var state = CrashLog.merge(CrashLog.State(), fromHandler)
    state = CrashLog.merge(state, CrashLog.Entry(now - 55_000, CrashLog.Kind.CRASH, "en segundo plano", "x"))
    assertEquals(1, state.entries.size)
    state = CrashLog.merge(state, CrashLog.Entry(now - 1_000, CrashLog.Kind.ANR, "en el panel", ""))
    state = CrashLog.merge(state, CrashLog.Entry(now - 2 * CrashLog.WEEK_MILLIS, CrashLog.Kind.CRASH, "", ""))
    assertEquals("Se cerró 2 veces (ANR en el panel, 14:02)", CrashLog.summary(state, now) { "14:02" })
    assertEquals("Sin cierres inesperados en 7 días", CrashLog.summary(CrashLog.State(), now) { "" })
  }
}
