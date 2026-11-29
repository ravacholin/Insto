package com.example.context

import org.junit.Assert.*
import org.junit.Test

class ScreenContextFlattenerTest {
  private fun node(text: String?, left: Int, top: Int, vararg children: ScreenNode, visible: Boolean = true,
    password: Boolean = false, blocked: Boolean = false) =
    ScreenNode(text, left, top, 100, 20, visible, password, blocked, children.toList())

  private fun flatten(vararg nodes: ScreenNode, pkg: String = "com.app", excluded: Set<String> = emptySet()) =
    ScreenContextFlattener.flatten(listOf(ScreenWindow("Chat", node(null, 0, 0, *nodes))), pkg, "App", null,
      "com.insto", excluded, capturedAt = 1_000)

  @Test fun readsTopToBottomThenLeftToRight() {
    val screen = flatten(
      node("abajo", 0, 400),
      node("derecha", 300, 100),
      node("izquierda", 10, 104), // same row as «derecha»: within the row tolerance
      node("arriba", 50, 0),
    )!!
    assertEquals("arriba\nizquierda\nderecha\nabajo", screen.text)
    assertEquals("App", screen.appLabel)
    assertEquals("Chat", screen.title)
    assertEquals(1_000, screen.capturedAt)
    assertFalse(screen.truncated)
  }

  @Test fun skipsHiddenPasswordAndBlockedSubtreesAndRepeats() {
    val screen = flatten(
      node("visible", 0, 0),
      node("oculto", 0, 10, node("hijo de oculto", 0, 12), visible = false),
      node("hunter2", 0, 20, password = true),
      node("privado", 0, 30, node("también privado", 0, 31), blocked = true),
      node("Visible", 0, 40),
      node("   ", 0, 50),
      node(null, 0, 60, node("anidado", 5, 61)),
    )!!
    assertEquals("visible\nanidado", screen.text)
  }

  @Test fun childCoordinatesOrderNestedText() {
    // Coordinates are absolute: a child far down in a top container still reads after a sibling above it.
    val screen = flatten(node(null, 0, 0, node("segundo", 0, 300)), node("primero", 0, 100))!!
    assertEquals("primero\nsegundo", screen.text)
  }

  @Test fun excludesInstoItselfAndListedApps() {
    assertNull(flatten(node("hola", 0, 0), pkg = "com.insto"))
    assertNull(flatten(node("hola", 0, 0), pkg = "com.banco", excluded = setOf("com.banco")))
    assertNull(flatten(node("  ", 0, 0)))
    assertNotNull(flatten(node("hola", 0, 0), pkg = "com.otra", excluded = setOf("com.banco")))
  }

  @Test fun longScreensAreCutAndMarkedNotRejected() {
    val lines = (0 until 400).map { node("Línea número $it con algo de texto para llenar", 0, it * 30) }
    val screen = flatten(*lines.toTypedArray())!!
    assertTrue(screen.truncated)
    assertTrue(screen.text.length <= ScreenContext.MAX_CHARS)
    assertTrue(screen.text.startsWith("Línea número 0 "))
    // It still fits as a quoted reference.
    assertEquals(SharedTextContext.Source.SCREEN, screen.asReference().source)
  }

  @Test fun capPrefersBoundariesAndKeepsShortText() {
    assertEquals("corto" to false, ScreenContextFlattener.cap("corto", 10))
    // A boundary near the end is preferred; one far back would drop too much, so the cut is exact.
    assertEquals("abcdefghi" to true, ScreenContextFlattener.cap("abcdefghi jkl", 10))
    assertEquals("uno dos tr" to true, ScreenContextFlattener.cap("uno dos tres", 10))
    assertEquals("abcdefghij" to true, ScreenContextFlattener.cap("abcdefghijklmnop", 10))
  }

  @Test fun subtitleUsesTitleOrDomain() {
    val base = flatten(node("hola", 0, 0))!!
    assertEquals("Chat", base.subtitle)
    val web = base.copy(title = null, webUri = "https://www.ejemplo.com.ar/nota?id=3")
    assertEquals("ejemplo.com.ar", web.subtitle)
    assertNull(base.copy(title = "App", webUri = null).subtitle)
  }

  @Test fun toStringNeverContainsTheText() {
    val screen = flatten(node("dato secreto", 0, 0))!!
    assertFalse(screen.toString().contains("secreto"))
  }
}
