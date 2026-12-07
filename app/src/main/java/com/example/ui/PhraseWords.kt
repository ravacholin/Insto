package com.example.ui

/**
 * Tocar la frase escuchada (1.44.0): the words of a phrase heard, for «Corregir esta palabra» and «Recordar cómo se
 * escribe». Pure, for the tests.
 */
object PhraseWords {
  /** One word of the phrase: [start] to [end] (exclusive) in the phrase, without the punctuation around it. */
  data class Word(val start: Int, val end: Int, val text: String)

  private val word = Regex("[\\p{L}\\p{N}][\\p{L}\\p{N}'’\\-]*")

  fun words(phrase: String): List<Word> = word.findAll(phrase).map { Word(it.range.first, it.range.last + 1, it.value) }.toList()

  /** The word at [offset] of [phrase] (a touch on it), or null on a space or a sign. */
  fun at(phrase: String, offset: Int): Word? = words(phrase).firstOrNull { offset in it.start until it.end }

  /** [phrase] with [target] replaced by [replacement] (trimmed); the rest stays exactly as it was. */
  fun replace(phrase: String, target: Word, replacement: String): String {
    val clean = replacement.trim()
    if (clean.isEmpty() || target.end > phrase.length || phrase.substring(target.start, target.end) != target.text) return phrase
    return phrase.substring(0, target.start) + clean + phrase.substring(target.end)
  }
}
