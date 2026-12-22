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
    assertEquals("en el panel", CrashLog.place(kept, importance = 400))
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
    assertEquals("Se cerró 2 veces: 1 por error, 1 por ANR (último: ANR en el panel, 14:02)", CrashLog.summary(state, now) { "14:02" })
    val same = CrashLog.State(entries = state.entries.filter { it.kind == CrashLog.Kind.ANR }.let { it + it })
    assertEquals("Se cerró 2 veces (ANR en el panel, 14:02)", CrashLog.summary(same, now) { "14:02" })
    assertEquals("Sin cierres inesperados en 7 días", CrashLog.summary(CrashLog.State(), now) { "" })
  }

  /** 1.88.0: «cierre forzado» hid several of Android's reasons. */
  @Test fun `each exit keeps Android's reason and tells it apart, and an older record still reads`() {
    val now = 10 * CrashLog.WEEK_MILLIS
    fun other(at: Long, reason: Int) = CrashLog.Entry(at, CrashLog.classify(reason)!!, CrashLog.place("", 125), "", reason = reason,
      status = 0, importance = 125, description = CrashLog.systemText(reason, "too many cached"))
    val state = CrashLog.State(9, listOf(other(now - 3, 13), other(now - 2, 13), other(now - 1, 8)))
    assertEquals(state, CrashLog.decode(CrashLog.encode(state)))
    assertEquals("Se cerró 3 veces: 2 por decisión del sistema, 1 por cambio de permisos (último: cambio de permisos con un servicio activo, 0:10)",
      CrashLog.summary(state, now) { "0:10" })
    assertTrue("motivo 13 OTHER · estado 0 · importancia 125 · too many cached" in CrashLog.report(state, "h") { "" })
    assertEquals("REASON_99", CrashLog.reasonName(99))

    val old = CrashLog.decode("""{"entries":[{"at":5,"kind":"OTHER","place":"en segundo plano","trace":""}]}""").entries.single()
    assertEquals("cierre forzado", old.label)
    assertNull(CrashLog.detail(old))
    // The handler's record gets what Android knew when both are the same crash.
    val merged = CrashLog.merge(CrashLog.State(entries = listOf(CrashLog.Entry(1, CrashLog.Kind.CRASH, "p", "x", fromHandler = true))),
      CrashLog.Entry(2, CrashLog.Kind.CRASH, "q", "x", reason = 4, status = 0, importance = 100)).entries.single()
    assertEquals(listOf(4, 0, 100), listOf(merged.reason, merged.status, merged.importance))
  }

  @Test fun `an open screen is not a service, and a description that may quote someone is dropped`() {
    assertEquals(listOf("con Insto abierto", "con un servicio activo", "en segundo plano", "sin datos de pantalla"),
      listOf(100, 125, 400, null).map { CrashLog.place("", it) })
    assertNull(CrashLog.systemText(4, "crash"))
    assertNull(CrashLog.systemText(6, "Input dispatching timed out"))
    for (text in listOf("Intent { dat=tel:123 }", "\"mandale a Juan\"", "mañana", "https://x.y", "", null)) assertNull(CrashLog.systemText(13, text))
    assertEquals(CrashLog.MAX_DESCRIPTION, CrashLog.systemText(13, "a".repeat(500))!!.length)
  }

  @Test fun `a silent error says when it was`() {
    val old = SwallowedFailures.Row(SwallowedFailures.Area.BITACORA, 0, "java.io.IOException", 5)
    val none = SwallowedFailures.Row(SwallowedFailures.Area.VOZ, 0, null, null)
    assertEquals("Bitácora: último IOException, el 5", SwallowedFailures.last(old) { "el $it" })
    assertNull(SwallowedFailures.last(none) { "" })
    assertEquals("Errores silenciosos (24 h)\nBITACORA: 0 · último: java.io.IOException · el 5\nVOZ: 0",
      SwallowedFailures.report(listOf(old, none)) { "el $it" })
  }
}
