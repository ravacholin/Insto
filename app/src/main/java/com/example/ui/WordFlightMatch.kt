package com.example.ui

import com.example.phone.CommandDuration
import com.example.phone.PhoneCommandParser

/**
 * «La frase se convierte en la acción» (1.49.0): which words of the phrase heard also stand on the result card, so the
 * panel can fly them there. Same words of 3 letters or more that are not filler (names, apps, places), a spoken
 * duration and the same seconds written («diez minutos» ↔ «10 min»), and a spoken hour and the same hour written («a las
 * siete y media» ↔ «7:30»). At most [MAX_PAIRS], each the first of its kind in the phrase; the ranges are offsets of
 * the original texts, end exclusive. Pure, for the tests.
 */
object WordFlightMatch {
  enum class Target { TITLE, LINE }

  /** [sourceStart] to [sourceEnd] of the transcript lands on [targetStart] to [targetEnd] of the card's [target]. */
  data class Pair(val sourceStart: Int, val sourceEnd: Int, val target: Target, val targetStart: Int, val targetEnd: Int)

  const val MAX_PAIRS = 3

  /** Filler: articles, prepositions, pronouns and the verbs every request starts with (already normalized). */
  private val filler = setOf(
    "el", "la", "los", "las", "lo", "un", "una", "unos", "unas", "de", "del", "al", "a", "en", "con", "por", "para",
    "sin", "sobre", "que", "y", "o", "u", "e", "ni", "pero", "como", "mas", "muy", "este", "esta", "esto", "ese", "esa",
    "eso", "mi", "mis", "tu", "tus", "su", "sus", "me", "te", "se", "le", "les", "nos", "che", "insto", "favor", "porfa",
    "pone", "ponele", "ponelo", "poneme", "pon", "hace", "haceme", "hacer", "abri", "abrime", "abrir", "manda", "mandale",
    "mandame", "decile", "deci", "avisale", "avisa", "llama", "llamar", "quiero", "podes", "puedes", "dale", "bueno",
    "ahora", "hasta", "desde", "entre", "hacia", "segun", "tras", "cuando", "donde", "algo", "todo", "toda", "todos",
  )

  private val word = Regex("[\\p{L}\\p{N}]+")
  // «[.:]», never «[:.]»: Android's ICU reads «[:» as the start of a POSIX class («[:alpha:]») and throws at class load.
  private val writtenTime = Regex("(?<![\\d:])(\\d{1,2})[.:](\\d{2})(?![\\d:])")
  private val writtenDuration = Regex("(?<![\\p{L}\\p{N}])(\\d+)\\s*(h|hs|min|s|seg)(?![\\p{L}\\p{N}])")

  private data class Token(val start: Int, val end: Int, val norm: String)

  private sealed interface Piece {
    val start: Int
    val end: Int
  }
  private data class Word(override val start: Int, override val end: Int, val norm: String) : Piece
  private data class Duration(override val start: Int, override val end: Int, val seconds: Int) : Piece
  private data class Clock(override val start: Int, override val end: Int, val hour: Int, val minute: Int) : Piece

  fun pairs(transcript: String, title: String, line: String): List<Pair> {
    val sources = sourcePieces(transcript)
    if (sources.isEmpty()) return emptyList()
    val targets = listOf(Target.TITLE to targetPieces(title), Target.LINE to targetPieces(line))
    val used = mutableSetOf<kotlin.Pair<Target, Int>>()
    val seen = mutableSetOf<Any>()
    val out = ArrayList<Pair>()
    for (source in sources) {
      if (out.size >= MAX_PAIRS) break
      // The first of each: a word, duration or hour said twice flies once.
      val identity: Any = when (source) {
        is Word -> source.norm
        is Duration -> "d:${source.seconds}"
        is Clock -> "c:${source.hour % 12}:${source.minute}"
      }
      if (!seen.add(identity)) continue
      search@ for ((target, pieces) in targets) for (piece in pieces) {
        if ((target to piece.start) in used || !same(source, piece)) continue
        used += target to piece.start
        out += Pair(source.start, source.end, target, piece.start, piece.end)
        break@search
      }
    }
    return out
  }

  private fun same(a: Piece, b: Piece): Boolean = when {
    a is Word && b is Word -> a.norm == b.norm
    a is Duration && b is Duration -> a.seconds == b.seconds
    a is Clock && b is Clock -> a.hour % 12 == b.hour % 12 && a.minute == b.minute
    else -> false
  }

  private fun tokens(text: String): List<Token> =
    word.findAll(text).map { Token(it.range.first, it.range.last + 1, SettingsIndex.normalized(it.value)) }.toList()

  /** The transcript in order: spoken durations and hours first claim their words, then the plain words left. */
  private fun sourcePieces(text: String): List<Piece> {
    val tokens = tokens(text)
    val taken = BooleanArray(tokens.size)
    val pieces = ArrayList<Piece>()
    // «7:30» typed or transcribed as digits.
    writtenTime.findAll(text).forEach { m ->
      val hour = m.groupValues[1].toInt()
      val minute = m.groupValues[2].toInt()
      if (hour > 23 || minute > 59) return@forEach
      pieces += Clock(m.range.first, m.range.last + 1, hour, minute)
      tokens.forEachIndexed { i, t -> if (t.start >= m.range.first && t.end <= m.range.last + 1) taken[i] = true }
    }
    var i = 0
    while (i < tokens.size) {
      if (taken[i]) { i++; continue }
      clockAt(tokens, i)?.let { (piece, last) ->
        pieces += piece
        for (k in i..last) taken[k] = true
        i = last + 1
        continue
      }
      durationAt(tokens, i, taken)?.let { (piece, last) ->
        pieces += piece
        for (k in i..last) taken[k] = true
        i = last + 1
        continue
      }
      i++
    }
    tokens.forEachIndexed { k, t ->
      if (!taken[k] && t.norm.length >= 3 && t.norm !in filler) pieces += Word(t.start, t.end, t.norm)
    }
    return pieces.sortedBy { it.start }
  }

  /** The longest spoken duration starting at [i] («diez minutos», «hora y media»), up to six words. */
  private fun durationAt(tokens: List<Token>, i: Int, taken: BooleanArray): kotlin.Pair<Duration, Int>? {
    if (tokens[i].norm == "y") return null
    for (last in minOf(tokens.lastIndex, i + 5) downTo i) {
      if ((i..last).any { taken[it] }) continue
      val spoken = tokens.subList(i, last + 1).joinToString(" ") { it.norm }
      val seconds = runCatching { CommandDuration.seconds(spoken) }.getOrNull() ?: continue
      return Duration(tokens[i].start, tokens[last].end, seconds) to last
    }
    return null
  }

  /** «las siete y media», «la una y cuarto», «las ocho menos cuarto», «las 9»: the hour after «la»/«las». */
  private fun clockAt(tokens: List<Token>, i: Int): kotlin.Pair<Clock, Int>? {
    if (tokens[i].norm != "las" && tokens[i].norm != "la") return null
    val at = i + 1
    val hour = tokens.getOrNull(at)?.norm?.let(::number)?.takeIf { it in 0..23 } ?: return null
    // «la una» only: «la dos» is not an hour.
    if (tokens[i].norm == "la" && hour != 1) return null
    val next = tokens.getOrNull(at + 1)?.norm
    val after = tokens.getOrNull(at + 2)?.norm
    return when {
      next == "y" && after == "media" -> Clock(tokens[at].start, tokens[at + 2].end, hour, 30) to at + 2
      next == "y" && after == "cuarto" -> Clock(tokens[at].start, tokens[at + 2].end, hour, 15) to at + 2
      next == "menos" && after == "cuarto" -> Clock(tokens[at].start, tokens[at + 2].end, (hour + 23) % 24, 45) to at + 2
      next == "y" && after != null && number(after)?.takeIf { it in 1..59 } != null ->
        Clock(tokens[at].start, tokens[at + 2].end, hour, number(after)!!) to at + 2
      next == "en" && after == "punto" -> Clock(tokens[at].start, tokens[at + 2].end, hour, 0) to at + 2
      else -> Clock(tokens[at].start, tokens[at].end, hour, 0) to at
    }
  }

  private fun number(text: String): Int? = runCatching { PhoneCommandParser.number(text) }.getOrNull()

  /** The card's title or line: written hours, written durations («1 h 30 min» as one), then the plain words. */
  private fun targetPieces(text: String): List<Piece> {
    val pieces = ArrayList<Piece>()
    val covered = ArrayList<IntRange>()
    writtenTime.findAll(text).forEach { m ->
      val hour = m.groupValues[1].toInt()
      val minute = m.groupValues[2].toInt()
      if (hour > 23 || minute > 59) return@forEach
      pieces += Clock(m.range.first, m.range.last + 1, hour, minute)
      covered += m.range
    }
    // Consecutive pieces («1 h 30 min») are one duration.
    var group: Duration? = null
    fun flush() { group?.let { pieces += it; covered += it.start until it.end }; group = null }
    writtenDuration.findAll(text).forEach { m ->
      if (covered.any { m.range.first in it }) return@forEach
      val unit = when (m.groupValues[2]) { "h", "hs" -> 3600; "min" -> 60; else -> 1 }
      val seconds = m.groupValues[1].toIntOrNull()?.times(unit) ?: return@forEach
      val open = group
      group = if (open != null && text.substring(open.end, m.range.first).isBlank())
        Duration(open.start, m.range.last + 1, open.seconds + seconds)
      else { flush(); Duration(m.range.first, m.range.last + 1, seconds) }
    }
    flush()
    tokens(text).forEach { t ->
      if (covered.none { t.start in it } && t.norm.length >= 3) pieces += Word(t.start, t.end, t.norm)
    }
    return pieces.sortedBy { it.start }
  }
}
