package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The black box's pure parts: which exits count, what of a trace is kept and how a week reads. No Android. */
class CrashLogTest {
  @Test fun `exits the person or an update caused are ignored and a trace keeps only classes and Insto's frames`() {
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
    assertTrue(kept.startsWith("java.lang.IllegalStateException\nat com.example.ui.MainViewModel.send"))
    assertTrue("Caused by: java.io.IOException" in kept)
    assertFalse("Juan" in kept || "privado" in kept || "android.os" in kept)
    assertTrue(kept.toByteArray().size <= CrashLog.MAX_TRACE)
    assertEquals("en el panel", CrashLog.place(kept, foreground = false))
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
