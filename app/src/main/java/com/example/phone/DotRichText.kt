package com.example.phone

/**
 * 1.68.0: a message of the Dot as Insto shows and reads it (pure). Slack sends escaped mrkdwn; this keeps what is
 * text and drops what is an order:
 *  - the same unescaping as the orders (`&amp; &lt; &gt;`, `<url|texto>`), and mentions `<@U…>` with the visible name;
 *  - no `#insto` lines (those are orders, run by [DotSlackInbox] as in 1.67.0, never here);
 *  - when the message carried orders, one last line «También: <resumen>», the orders as Inicio lists them;
 *  - nothing at all when no text is left once the orders are out.
 * Format: bold, italic, strike, inline and block code, lists and links (Slack's `*b* _i_ ~s~` and Markdown's
 * `**b** *i* ~~s~~ [texto](url)`).
 */
data class DotRich(val blocks: List<Block>) {
  sealed interface Block {
    /** A paragraph line, or a list item with its [marker] («•», «1.»). */
    data class Text(val spans: List<Span>, val marker: String? = null) : Block
    data class Code(val text: String) : Block
    /** «También: …»: the orders the message carried, as a summary. Shown, never read aloud. */
    data class Also(val text: String) : Block
  }

  data class Span(
    val text: String,
    val bold: Boolean = false,
    val italic: Boolean = false,
    val strike: Boolean = false,
    val code: Boolean = false,
    val url: String? = null,
  )

  /** The text as plain lines: what the tests and TalkBack read. */
  fun plain(): String = blocks.joinToString("\n") { block ->
    when (block) {
      is Block.Text -> (block.marker?.let { "$it " } ?: "") + block.spans.joinToString("") { it.text }
      is Block.Code -> block.text
      is Block.Also -> "${DotRichText.ALSO}${block.text}"
    }
  }

  val isEmpty: Boolean get() = blocks.none { it !is Block.Also }
}

object DotRichText {
  const val ALSO = "También: "
  /** Read aloud at the end when the card holds more than what was read. */
  const val REST = "El resto está en pantalla."
  const val SPEECH_SENTENCES = 3
  const val SPEECH_CHARS = 350

  private val mention = Regex("<@([UW][A-Z0-9]{2,32})(?:\\|([^<>]*))?>")
  private val channelRef = Regex("<#([CG][A-Z0-9]{2,32})(?:\\|([^<>]*))?>")
  private val special = Regex("<!(here|channel|everyone)(?:\\|[^<>]*)?>")
  private val fence = Regex("^`{3,}[A-Za-z0-9_+-]*$")
  private val bullet = Regex("^(?:[•◦▪‣*-]|\\d{1,3}[.)])\\s+")

  /**
   * The message [raw] (escaped mrkdwn, as Slack returns it) for the screen, or null when nothing but orders is in it.
   * [names] gives the visible name of a Slack id for its mentions.
   */
  fun of(raw: String, names: (String) -> String?): DotRich? {
    val orders = SlackText.orders(raw)
    val blocks = ArrayList<DotRich.Block>()
    var code: StringBuilder? = null
    for (rawLine in raw.split("\n")) {
      val line = rawLine.trimEnd()
      val trimmed = line.trim()
      if (code != null) {
        val closes = trimmed.endsWith("```")
        val content = if (closes) trimmed.removeSuffix("```") else line
        // An order inside a fence is still an order (the inbox reads through fences): never shown as code.
        if (!isOrder(content.trim()) && !(closes && content.isBlank())) {
          code.append(if (code.isEmpty()) "" else "\n").append(SlackText.unescape(content))
        }
        if (closes) {
          code.toString().trimEnd().takeIf { it.isNotBlank() }?.let { blocks += DotRich.Block.Code(it) }
          code = null
        }
        continue
      }
      if (isOrder(trimmed)) continue
      if (fence.matches(trimmed) || (trimmed.startsWith("```") && !trimmed.endsWith("```"))) {
        code = StringBuilder(trimmed.removePrefix("```").takeIf { !fence.matches(trimmed) }?.let(SlackText::unescape).orEmpty())
        continue
      }
      if (trimmed.length > 6 && trimmed.startsWith("```") && trimmed.endsWith("```")) {
        val inner = trimmed.removePrefix("```").removeSuffix("```")
        if (!isOrder(SlackText.plain(inner).trim())) blocks += DotRich.Block.Code(SlackText.unescape(inner))
        continue
      }
      if (trimmed.isEmpty()) { blocks += DotRich.Block.Text(emptyList()); continue }
      val marker = bullet.find(trimmed)?.value
      val body = if (marker != null) trimmed.substring(marker.length) else trimmed
      val shownMarker = marker?.trim()?.let { if (it[0].isDigit()) it.dropLast(1) + "." else "•" }
      blocks += DotRich.Block.Text(spans(resolve(body, names)), shownMarker)
    }
    code?.toString()?.trimEnd()?.takeIf { it.isNotBlank() }?.let { blocks += DotRich.Block.Code(it) }
    // Blank lines only between paragraphs: none at the ends, never two in a row.
    val tidy = blocks.filterIndexed { i, b -> !(b.blank() && (i == 0 || blocks[i - 1].blank())) }.dropLastWhile { it.blank() }
    if (tidy.isEmpty()) return null
    val also = orders.filter { it.isNotBlank() }.takeIf { it.isNotEmpty() }?.joinToString(" · ") { it.take(80) }
    return DotRich(tidy + listOfNotNull(also?.let { DotRich.Block.Also(it) }))
  }

  private fun DotRich.Block.blank() = this is DotRich.Block.Text && spans.all { it.text.isBlank() } && marker == null

  /** A line that is an order: `#insto …` once its backticks and fences are read away, as the inbox reads it. */
  private fun isOrder(line: String): Boolean {
    val plain = SlackText.plain(line).trim()
    return plain == InstinctProposalProtocol.PREFIX || plain.startsWith(InstinctProposalProtocol.PREFIX + " ") ||
      plain.startsWith(InstinctProposalProtocol.PREFIX + "\t")
  }

  /** Mentions, channels and @here become text; links stay as `<url|texto>` for [spans]. Entities stay escaped. */
  private fun resolve(text: String, names: (String) -> String?): String {
    var s = mention.replace(text) { m ->
      val name = names(m.groupValues[1]) ?: m.groupValues[2].takeIf { it.isNotBlank() } ?: "alguien"
      "@" + SlackText.escape(name)
    }
    s = channelRef.replace(s) { m -> "#" + (m.groupValues[2].takeIf { it.isNotBlank() } ?: "canal") }
    s = special.replace(s) { m -> "@" + m.groupValues[1] }
    return s
  }

  private val token = Regex(
    "<([^<>|\\s]+)\\|([^<>]*)>" +          // 1,2: Slack link with text
      "|<((?:https?|mailto|slack):[^<>\\s]+)>" + // 3: Slack bare link
      "|\\[([^\\]]{1,200})\\]\\((https?://[^)\\s]+)\\)" + // 4,5: Markdown link
      "|`([^`]+)`" +                          // 6: inline code
      "|\\*\\*([^*]+)\\*\\*" +                // 7: Markdown bold
      "|(?<![\\w*])\\*([^*\\s](?:[^*]*[^*\\s])?)\\*(?![\\w*])" + // 8: Slack bold
      "|(?<![\\w_])_([^_\\s](?:[^_]*[^_\\s])?)_(?![\\w_])" +     // 9: italic
      "|~~([^~]+)~~" +                        // 10: Markdown strike
      "|(?<![\\w~])~([^~\\s](?:[^~]*[^~\\s])?)~(?![\\w~])" +     // 11: Slack strike
      "|(https?://[^\\s<>]+)"                 // 12: a bare URL in the text
  )

  /** One line of escaped mrkdwn in spans; one level of style (no nesting beyond what a span carries). */
  fun spans(line: String): List<DotRich.Span> {
    val out = ArrayList<DotRich.Span>()
    var at = 0
    fun text(until: Int) { if (until > at) out += DotRich.Span(SlackText.unescape(line.substring(at, until))) }
    for (m in token.findAll(line)) {
      text(m.range.first)
      val g = m.groupValues
      out += when {
        g[1].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[2].ifBlank { g[1] }), url = SlackText.unescape(g[1]))
        g[3].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[3]), url = SlackText.unescape(g[3]))
        g[4].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[4]), url = SlackText.unescape(g[5]))
        g[6].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[6]), code = true)
        g[7].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[7]), bold = true)
        g[8].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[8]), bold = true)
        g[9].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[9]), italic = true)
        g[10].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[10]), strike = true)
        g[11].isNotEmpty() -> DotRich.Span(SlackText.unescape(g[11]), strike = true)
        else -> DotRich.Span(SlackText.unescape(g[12]), url = SlackText.unescape(g[12]))
      }
      at = m.range.last + 1
    }
    text(line.length)
    return out
  }

  /**
   * The first part of [rich] that fits in about [maxLines] lines of [perLine] characters, cut between words (never in
   * the middle of one), with «…» when something was left out. Returns the blocks and whether they are all.
   */
  fun clip(rich: DotRich, maxLines: Int = 12, perLine: Int = 38): Pair<DotRich, Boolean> {
    require(maxLines > 0 && perLine > 4)
    var left = maxLines
    val kept = ArrayList<DotRich.Block>()
    for (block in rich.blocks) {
      val lines = when (block) {
        is DotRich.Block.Text -> linesOf(block.spans.sumOf { it.text.length } + (block.marker?.length?.plus(1) ?: 0), perLine)
        is DotRich.Block.Code -> block.text.split("\n").sumOf { linesOf(it.length, perLine) }
        is DotRich.Block.Also -> linesOf(ALSO.length + block.text.length, perLine)
      }
      if (lines <= left) { kept += block; left -= lines; continue }
      if (left > 0) cut(block, left * perLine)?.let { kept += it }
      return DotRich(kept) to false
    }
    return rich to true
  }

  private fun linesOf(chars: Int, perLine: Int) = maxOf(1, (chars + perLine - 1) / perLine)

  /** [block] shortened to about [chars] characters at a word boundary, with «…»; null when not even a word fits. */
  private fun cut(block: DotRich.Block, chars: Int): DotRich.Block? = when (block) {
    is DotRich.Block.Text -> {
      val spans = ArrayList<DotRich.Span>()
      var room = chars - 1 - (block.marker?.length?.plus(1) ?: 0)
      for (span in block.spans) {
        if (span.text.length <= room) { spans += span; room -= span.text.length; continue }
        val word = wordCut(span.text, room)
        if (word.isNotEmpty()) spans += span.copy(text = word)
        break
      }
      val last = spans.lastOrNull()
      if (last == null) null else DotRich.Block.Text(spans.dropLast(1) + last.copy(text = last.text.trimEnd() + "…"), block.marker)
    }
    is DotRich.Block.Code -> block.text.split("\n").let { lines ->
      val kept = ArrayList<String>(); var room = chars
      for (l in lines) { if (l.length > room) break; kept += l; room -= maxOf(l.length, 1) }
      if (kept.isEmpty()) null else DotRich.Block.Code(kept.joinToString("\n") + "\n…")
    }
    is DotRich.Block.Also -> null
  }

  /** The longest start of [text] of at most [max] characters that ends between words. */
  fun wordCut(text: String, max: Int): String {
    if (text.length <= max) return text
    if (max <= 0) return ""
    val cut = text.substring(0, max + 1).lastIndexOf(' ')
    return if (cut <= 0) "" else text.substring(0, cut).trimEnd()
  }

  /**
   * What is read aloud of [rich]: no code, no links' addresses (a link with a text is read as that text), no
   * «También»; at most [SPEECH_SENTENCES] sentences or about [SPEECH_CHARS] characters, cut between words. When more
   * was left, [REST] at the end. Null when there is nothing to read.
   */
  fun speech(rich: DotRich): String? {
    val parts = rich.blocks.mapNotNull { block ->
      if (block !is DotRich.Block.Text) return@mapNotNull null
      block.spans.filter { !it.code && !(it.url != null && it.text == it.url) }.joinToString("") { it.text }
        .replace(Regex("\\s+"), " ").replace(Regex(" ([.,;:!?])"), "$1").trim().takeIf { it.isNotEmpty() }?.let { if (it.last() in ".!?…:") it else "$it." }
    }
    val skipped = rich.blocks.any { it is DotRich.Block.Code }
    if (parts.isEmpty()) return null
    val all = parts.joinToString(" ")
    val sentences = all.split(Regex("(?<=[.!?…])\\s+")).filter { it.isNotBlank() }
    var spoken = sentences.take(SPEECH_SENTENCES).joinToString(" ")
    var more = sentences.size > SPEECH_SENTENCES
    if (spoken.length > SPEECH_CHARS) {
      spoken = wordCut(spoken, SPEECH_CHARS).trimEnd(',', ';', ':', ' ')
      if (spoken.isEmpty()) return null
      if (spoken.last() !in ".!?…") spoken += "…"
      more = true
    }
    return if (more || skipped) "$spoken $REST" else spoken
  }
}
