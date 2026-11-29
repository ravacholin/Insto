package com.example.context

/**
 * What was on screen under Insto when the system assistant opened it: text only, read once, kept in memory.
 * Never persisted, logged or backed up (see docs/SCREEN-CONTEXT.md).
 */
data class ScreenContext(
  val appLabel: String,
  val packageName: String,
  val title: String?,
  val webUri: String?,
  val text: String,
  val entities: List<ScreenEntity>,
  val truncated: Boolean,
  /** [android.os.SystemClock.elapsedRealtime] at capture, to discard stale contexts. */
  val capturedAt: Long,
) {
  /** «Mirando: <app> · <título o dominio>». */
  val subtitle: String? get() = title?.takeIf { it.isNotBlank() && it != appLabel } ?: domain(webUri)

  /** Promoted to a quoted reference only for one deictic request (resumime esto, traducilo). */
  fun asReference(): SharedTextContext = SharedTextContext(text, SharedTextContext.Source.SCREEN)

  override fun toString(): String = "ScreenContext(package=$packageName, chars=${text.length}, truncated=$truncated)"

  companion object {
    const val MAX_CHARS = SharedTextContext.MAX_CHARS

    fun domain(uri: String?): String? {
      val value = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return null
      val host = value.substringAfter("://", value).substringBefore('/').substringBefore('?').substringBefore('#')
        .substringAfterLast('@').substringBefore(':')
      return host.removePrefix("www.").takeIf { it.isNotBlank() }
    }
  }
}

/** One node of the assist structure, already reduced to what the flattener needs. Coordinates are absolute. */
data class ScreenNode(
  val text: String?,
  val left: Int,
  val top: Int,
  val width: Int,
  val height: Int,
  val visible: Boolean = true,
  val password: Boolean = false,
  val assistBlocked: Boolean = false,
  val children: List<ScreenNode> = emptyList(),
)

data class ScreenWindow(val title: String?, val root: ScreenNode)

/** Pure: ordering, filtering, de-duplication and the 10000-character cap. Testable without Android. */
object ScreenContextFlattener {
  /** Lines whose tops differ by at most this many pixels are read as one row, left to right. */
  const val ROW_TOLERANCE_PX = 12
  /** Upper bound on visited nodes: a huge or recursive tree never stalls the capture. */
  const val MAX_NODES = 20_000

  data class Line(val text: String, val left: Int, val top: Int)

  fun flatten(
    windows: List<ScreenWindow>,
    packageName: String,
    appLabel: String,
    webUri: String?,
    ownPackage: String,
    excludedPackages: Set<String>,
    capturedAt: Long,
  ): ScreenContext? {
    if (packageName.isBlank() || packageName == ownPackage || packageName in excludedPackages) return null
    val lines = lines(windows)
    val (text, truncated) = cap(lines.joinToString("\n") { it.text })
    if (text.isBlank()) return null
    return ScreenContext(
      appLabel = appLabel.ifBlank { packageName },
      packageName = packageName,
      title = windows.firstNotNullOfOrNull { it.title?.trim()?.takeIf(String::isNotEmpty) },
      webUri = webUri?.takeIf { it.isNotBlank() },
      text = text,
      entities = ScreenEntities.extract(text),
      truncated = truncated,
      capturedAt = capturedAt,
    )
  }

  /** Visible text nodes in reading order (top to bottom, left to right), without repeats. */
  fun lines(windows: List<ScreenWindow>): List<Line> {
    val found = mutableListOf<Line>()
    var visited = 0
    fun visit(node: ScreenNode) {
      if (visited++ >= MAX_NODES) return
      // A hidden, blocked or password subtree is skipped whole: its children are never read.
      if (!node.visible || node.assistBlocked || node.password) return
      if (node.width <= 0 && node.height <= 0 && node.children.isEmpty()) return
      clean(node.text)?.let { found += Line(it, node.left, node.top) }
      node.children.forEach(::visit)
    }
    windows.forEach { visit(it.root) }
    val ordered = rows(found)
    val seen = HashSet<String>()
    return ordered.filter { seen.add(it.text.lowercase()) }
  }

  private fun rows(lines: List<Line>): List<Line> {
    val byTop = lines.withIndex().sortedWith(compareBy({ it.value.top }, { it.index })).map { it.value }
    val result = ArrayList<Line>(byTop.size)
    var row = mutableListOf<Line>()
    for (line in byTop) {
      if (row.isNotEmpty() && line.top - row.first().top > ROW_TOLERANCE_PX) {
        result += row.sortedBy { it.left }; row = mutableListOf()
      }
      row += line
    }
    result += row.sortedBy { it.left }
    return result
  }

  private fun clean(text: String?): String? = text
    ?.replace(' ', ' ')
    ?.lines()?.joinToString("\n") { it.replace(Regex("[ \\t]+"), " ").trim() }
    ?.replace(Regex("\n{3,}"), "\n\n")
    ?.trim()
    ?.takeIf { it.isNotEmpty() }

  /** Cuts at [ScreenContext.MAX_CHARS], preferably at a line or word boundary, and says whether it cut. */
  fun cap(text: String, max: Int = ScreenContext.MAX_CHARS): Pair<String, Boolean> {
    if (text.length <= max) return text to false
    val hard = text.substring(0, max)
    val boundary = maxOf(hard.lastIndexOf('\n'), hard.lastIndexOf(' '))
    val cut = if (boundary >= max * 9 / 10) hard.substring(0, boundary) else hard
    // Never leave half of a surrogate pair at the end.
    val safe = if (cut.isNotEmpty() && Character.isHighSurrogate(cut.last())) cut.dropLast(1) else cut
    return safe.trimEnd() to true
  }
}
