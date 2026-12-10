package com.example.ui.screens

/** Normalizes each local row at indexing time. Queries compare at most one edit per word. */
internal class InicioSearchIndex<T>(rows: List<Pair<String, T>>, normalize: (String) -> String) {
  private data class Entry<T>(val text: String, val phrase: String, val words: List<String>, val target: T)
  private val entries = rows.map { (text, target) ->
    val phrase = normalize(text)
    Entry(text, phrase, phrase.split(' ').distinct(), target)
  }

  /** [query] uses the same normalization as the indexed rows. */
  fun search(query: String, limit: Int): List<Pair<String, T>> {
    if (query.isBlank()) return emptyList()
    val words = query.split(' ').distinct().take(12)
    return entries.asSequence().mapNotNull { entry ->
      val score = when {
        entry.phrase == query -> 10_000
        entry.phrase.startsWith(query) -> 1_000
        else -> {
          var total = 0
          for (word in words) {
            val quality = entry.words.maxOfOrNull { match(it, word) } ?: 0
            if (quality == 0) return@mapNotNull null
            total += quality
          }
          total
        }
      }
      score to entry
    }.sortedByDescending { it.first }.take(limit).map { it.second.text to it.second.target }.toList()
  }

  private fun match(word: String, query: String): Int = when {
    word == query -> 8
    word.startsWith(query) -> 6
    word.contains(query) -> 4
    query.length >= 4 && oneEdit(word, query) -> 1
    else -> 0
  }

  private fun oneEdit(a: String, b: String): Boolean {
    if (kotlin.math.abs(a.length - b.length) > 1) return false
    val short = if (a.length <= b.length) a else b
    val long = if (a.length <= b.length) b else a
    var first = 0
    while (first < short.length && short[first] == long[first]) first++
    if (first == short.length) return true
    if (short.length != long.length) return short.regionMatches(first, long, first + 1, short.length - first)
    if (short.regionMatches(first + 1, long, first + 1, short.length - first - 1)) return true
    return first + 1 < short.length && short[first] == long[first + 1] && short[first + 1] == long[first] &&
      short.regionMatches(first + 2, long, first + 2, short.length - first - 2)
  }
}
