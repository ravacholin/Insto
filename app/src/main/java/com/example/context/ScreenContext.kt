package com.example.context

/**
 * What was on screen under Insto when it opened: the text, its lines with their bounds and, since the third phase, a
 * reduced capture of the image. Read once, kept in memory. Never persisted, logged or backed up
 * (see docs/SCREEN-CONTEXT.md).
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
  /** Who read it: the system assistant (gesture) or Insto's Accessibility service (pill, tile). */
  val source: Source = Source.ASSIST,
  /** The lines of [text] with their absolute bounds, for a marked zone. In memory only. */
  val lines: List<ScreenContextFlattener.Line> = emptyList(),
  /** The capture, reduced and compressed; null when there is none or it was discarded or removed. */
  val image: ScreenImage? = null,
  /** True when [text], [entities] and [image] are restricted to a zone the person marked. */
  val zoned: Boolean = false,
) {
  enum class Source { ASSIST, ACCESSIBILITY }

  /** «Mirando: <app> · <título o dominio>». */
  val subtitle: String? get() = title?.takeIf { it.isNotBlank() && it != appLabel } ?: domain(webUri)

  /** Promoted to a quoted reference only for one deictic request (resumime esto, traducilo). */
  fun asReference(): SharedTextContext = SharedTextContext(text, SharedTextContext.Source.SCREEN)

  override fun toString(): String =
    "ScreenContext(package=$packageName, source=$source, chars=${text.length}, truncated=$truncated, image=${image != null}, zoned=$zoned)"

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

  /** One line read from the screen, with its absolute bounds ([width] and [height] 0 when unknown). */
  data class Line(val text: String, val left: Int, val top: Int, val width: Int = 0, val height: Int = 0) {
    val right: Int get() = left + width
    val bottom: Int get() = top + height
    override fun toString() = "Line(chars=${text.length}, $left,$top ${width}x$height)"
  }

  /**
   * [allowEmpty]: a capture with an image is kept even when the screen has no readable text (a photo, a map).
   */
  fun flatten(
    windows: List<ScreenWindow>,
    packageName: String,
    appLabel: String,
    webUri: String?,
    ownPackage: String,
    excludedPackages: Set<String>,
    capturedAt: Long,
    source: ScreenContext.Source = ScreenContext.Source.ASSIST,
    image: ScreenImage? = null,
    allowEmpty: Boolean = false,
  ): ScreenContext? {
    if (packageName.isBlank() || packageName == ownPackage || packageName in excludedPackages) return null
    val lines = lines(windows)
    val (text, truncated) = cap(lines.joinToString("\n") { it.text })
    if (text.isBlank() && !(allowEmpty && image != null)) return null
    return ScreenContext(
      appLabel = appLabel.ifBlank { packageName },
      packageName = packageName,
      title = windows.firstNotNullOfOrNull { it.title?.trim()?.takeIf(String::isNotEmpty) },
      webUri = webUri?.takeIf { it.isNotBlank() },
      text = text,
      entities = ScreenEntities.extract(text),
      truncated = truncated,
      capturedAt = capturedAt,
      source = source,
      lines = keptLines(lines, text.length),
      image = image,
    )
  }

  /** The lines that fit in the capped text, so a zone never brings back what the cap cut. */
  fun keptLines(lines: List<Line>, chars: Int): List<Line> {
    var used = 0
    return lines.takeWhile { line ->
      val fits = used + line.text.length <= chars
      used += line.text.length + 1
      fits
    }
  }

  /**
   * True when the tree shows something the image must never carry: a visible password field or a node the app
   * blocked from the assistant. The text skips those nodes; an image cannot, so it is discarded whole.
   */
  fun sensitive(windows: List<ScreenWindow>): Boolean {
    var visited = 0
    fun visit(node: ScreenNode): Boolean {
      if (visited++ >= MAX_NODES) return false
      if (node.assistBlocked) return true
      if (!node.visible) return false
      if (node.password && (node.width > 0 || node.height > 0)) return true
      return node.children.any(::visit)
    }
    return windows.any { visit(it.root) }
  }

  /** The largest right and bottom edge of the visible text, to check the tree against the capture. */
  fun extent(lines: List<Line>): Pair<Int, Int> = (lines.maxOfOrNull { it.right } ?: 0) to (lines.maxOfOrNull { it.bottom } ?: 0)

  /** Visible text nodes in reading order (top to bottom, left to right), without repeats. */
  fun lines(windows: List<ScreenWindow>): List<Line> {
    val found = mutableListOf<Line>()
    var visited = 0
    fun visit(node: ScreenNode) {
      if (visited++ >= MAX_NODES) return
      // A hidden, blocked or password subtree is skipped whole: its children are never read.
      if (!node.visible || node.assistBlocked || node.password) return
      if (node.width <= 0 && node.height <= 0 && node.children.isEmpty()) return
      clean(node.text)?.let { found += Line(it, node.left, node.top, node.width.coerceAtLeast(0), node.height.coerceAtLeast(0)) }
      node.children.forEach(::visit)
    }
    windows.forEach { visit(it.root) }
    val ordered = rows(found)
    val seen = HashSet<String>()
    return ordered.filter { seen.add(it.text.lowercase()) }
  }

  private fun rows(lines: List<Line>): List<Line> = readingOrder(lines, { it.top }, { it.left })

  /**
   * Reading order shared with the marks of the fourth phase: top to bottom and, inside a row
   * ([ROW_TOLERANCE_PX]), left to right. Stable for equal coordinates.
   */
  fun <T> readingOrder(items: List<T>, top: (T) -> Int, left: (T) -> Int): List<T> {
    val byTop = items.withIndex().sortedWith(compareBy({ top(it.value) }, { it.index })).map { it.value }
    val result = ArrayList<T>(byTop.size)
    var row = mutableListOf<T>()
    for (item in byTop) {
      if (row.isNotEmpty() && top(item) - top(row.first()) > ROW_TOLERANCE_PX) {
        result += row.sortedBy(left); row = mutableListOf()
      }
      row += item
    }
    result += row.sortedBy(left)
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
