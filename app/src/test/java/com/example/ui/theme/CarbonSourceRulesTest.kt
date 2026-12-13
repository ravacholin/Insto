package com.example.ui.theme

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Carbon 3.0 (1.81.0): the rules that keep a new screen inside the system. Material's components still work under
 * Insto's (behaviour, semantics, windows), but a call site takes Carbon's: the wrappers in `theme/InstoControls.kt`,
 * `CarbonDialog`, `CarbonSheet`, `CarbonTextField`, `DropdownMenu`, `HorizontalDivider` and `CarbonProgress`. Only the
 * files that build those may reach Material's directly. Colours are named in `theme/Color.kt`, and corners come from
 * `InstoCarbon`'s roles. Each exception below says why; a new one needs its reason (docs/CARBON.md, «Excepciones»).
 */
class CarbonSourceRulesTest {
  private val main = listOf(File("src/main/java"), File("app/src/main/java")).firstOrNull { it.isDirectory }
    ?: error("app/src/main/java not found from ${File(".").absolutePath}")

  private val sources: List<Pair<String, String>> by lazy {
    main.walkTopDown().filter { it.isFile && it.extension == "kt" }
      .map { it.relativeTo(main).invariantSeparatorsPath to it.readText() }.toList()
  }

  /** The files that build Carbon's components out of Material's. */
  private val builders = setOf(
    "com/example/ui/theme/InstoControls.kt",
    "com/example/ui/theme/CarbonComponents.kt",
    "com/example/ui/components/TracedTextField.kt",
  )

  /** Material components a call site never uses directly, and what it uses instead. */
  private val replaced = mapOf(
    "OutlinedTextField" to "CarbonTextField", "TextField" to "CarbonTextField", "AlertDialog" to "CarbonDialog",
    "ModalBottomSheet" to "CarbonSheet", "Button" to "theme.Button", "OutlinedButton" to "theme.OutlinedButton",
    "TextButton" to "theme.TextButton", "FilledTonalButton" to "theme.FilledTonalButton", "IconButton" to "theme.IconButton",
    "FilterChip" to "theme.FilterChip", "AssistChip" to "theme.AssistChip", "SuggestionChip" to "theme.SuggestionChip",
    "Switch" to "theme.Switch", "Checkbox" to "theme.Checkbox", "DropdownMenu" to "theme.DropdownMenu",
    "DropdownMenuItem" to "theme.DropdownMenuItem", "HorizontalDivider" to "theme.HorizontalDivider",
    "Card" to "carbonPlate", "LinearProgressIndicator" to "CarbonProgress", "CircularProgressIndicator" to "CarbonGlyph",
  )

  @Test fun `call sites use Carbon's components, not Material's`() {
    sources.assertNone("Material component used directly") { path, text ->
      if (path in builders) return@assertNone emptyList()
      val star = "import androidx.compose.material3.*" in text
      replaced.keys.mapNotNull { name ->
        val call = Regex("""(?<![\w.])$name\(""")
        when {
          "import androidx.compose.material3.$name\n" in text -> "$name (import; use ${replaced[name]})"
          "androidx.compose.material3.$name(" in text -> "$name (qualified call; use ${replaced[name]})"
          // A star import gives Material's unless the file imports Insto's by name.
          star && call.containsMatchIn(text) && !Regex("""import com\.example\.[\w.]+\.$name\n""").containsMatchIn(text) &&
            !path.startsWith("com/example/ui/theme/") -> "$name (through material3.*; import ${replaced[name]})"
          else -> null
        }
      }
    }
  }

  @Test fun `colours are named once, in the palette`() {
    sources.assertNone("Literal colour outside theme/Color.kt") { path, text ->
      if (path == "com/example/ui/theme/Color.kt") emptyList()
      else text.lines().mapIndexedNotNull { i, line -> "line ${i + 1}".takeIf { Regex("""Color\(0x""").containsMatchIn(line) } }
    }
  }

  /** Corners with a number of their own: only where a role is computed (the pill squaring off into Inicio). */
  private val cornerExceptions = setOf(
    // The slab's corner shrinks as it stretches into Inicio, from InstoCarbon.Radius.SURFACE (PillMetrics.CORNER).
    "com/example/ui/screens/AssistOverlayScreen.kt",
  )

  @Test fun `corners come from Carbon's roles`() {
    sources.assertNone("Literal corner outside InstoCarbon's roles") { path, text ->
      if (path.startsWith("com/example/ui/theme/") || path in cornerExceptions) emptyList()
      else text.lines().mapIndexedNotNull { i, line ->
        "line ${i + 1}: ${line.trim()}".takeIf { Regex("""RoundedCornerShape\(\s*\d""").containsMatchIn(line) }
      }
    }
  }

  @Test fun `the rules read the real sources`() {
    assertTrue("No sources under $main", sources.size > 100)
    assertTrue(sources.any { it.first == "com/example/ui/theme/CarbonComponents.kt" })
  }

  private fun List<Pair<String, String>>.assertNone(what: String, find: (String, String) -> List<String>) {
    val found = flatMap { (path, text) -> find(path, text).map { "$path: $it" } }
    assertEquals("$what:\n" + found.joinToString("\n"), emptyList<String>(), found)
  }
}
