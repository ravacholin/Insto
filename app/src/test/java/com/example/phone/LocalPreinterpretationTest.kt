package com.example.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

/** 1.72.0: the speculative local pre-interpretation of Live's final text. Pure: a counting parser stands in. */
class LocalPreinterpretationTest {
  private val parsed = mutableListOf<String>()
  private val counts = mutableListOf<LocalCounters.Key>()
  private var validity: Any = "atajos-1"
  private val routes = mutableMapOf<String, PhoneRoute>()
  private val pre = LocalPreinterpretation({ text -> parsed += text; routes.getOrPut(text) { PhoneRoute.Instinct } },
    validity = { validity }, count = { counts += it })

  @Test fun theExactFinalTextIsReadOnceAndHandedOverOnce() {
    val route = pre.prepare("prendé la linterna")
    assertSame(route, pre.prepare("prendé la linterna"))
    assertEquals(listOf("prendé la linterna"), parsed)
    assertSame(route, pre.take("prendé la linterna"))
    assertEquals(listOf(LocalCounters.Key.LIVE_PREINTERPRETATION_USED), counts)
    // Taken: a second request with the same text parses as usual.
    assertNull(pre.take("prendé la linterna"))
  }

  @Test fun aDifferentFinalTextIsNeverServedFromThePreparedOne() {
    pre.prepare("prendé la linterna")
    assertNull(pre.take("prendé la linterna y apagá el wifi"))
    assertEquals(listOf(LocalCounters.Key.LIVE_PREINTERPRETATION_DISCARDED), counts)
  }

  @Test fun aChangeOfTextOrProvisionalTextDiscardsWhatWasPrepared() {
    pre.prepare("poné música")
    pre.prepare("poné música de Coldplay")
    assertNull(pre.take("poné música"))
    pre.prepare("pausá")
    pre.invalidate()
    assertNull(pre.take("pausá"))
    assertEquals(3, counts.count { it == LocalCounters.Key.LIVE_PREINTERPRETATION_DISCARDED })
    assertEquals(0, counts.count { it == LocalCounters.Key.LIVE_PREINTERPRETATION_USED })
  }

  @Test fun changedShortcutsRoutinesOrMinuteMeanTheTextIsReadAgain() {
    pre.prepare("abrí la rutina casa")
    validity = "atajos-2"
    assertNull(pre.take("abrí la rutina casa"))
    pre.prepare("abrí la rutina casa")
    assertEquals(2, parsed.size)
  }
}
