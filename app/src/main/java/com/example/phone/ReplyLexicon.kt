package com.example.phone

/**
 * The one reading of a short «sí» or «no» to something the panel asked (a confirmation, a reminder, a query, a plan).
 * Pure: it gets the text already normalized ([PhoneCommandParser.normalize]: no accents, no punctuation, lower case).
 *
 * «Sí, dale», «dale sí», «sí, mandalo», «de una», «joya», «sí por favor» are a yes; «no», «no, dejalo», «mejor no», «no
 * gracias» are a no. A phrase that mixes both, or that brings anything else («sí, pero a las 9», «no, a las 9»), is
 * neither: null, so it goes on as a correction or a new request.
 */
object ReplyLexicon {
  enum class Reply { YES, NO }

  /** Words that say yes on their own. «De una» and «por favor» are read as one word each. */
  val YES_WORDS = setOf("si", "dale", "ok", "okey", "confirmo", "confirmar", "acepto", "de una", "joya", "va", "listo",
    "perfecto", "mandalo", "mandala", "hacelo", "obvio", "claro", "por favor")

  /** What may go with a yes without adding anything: «sí, dale», «bueno, sí», «che, dale». */
  private val YES_FILLER = setOf("si", "dale", "bueno", "por favor", "che")

  /** Words that say no on their own. «Mejor no» and «no gracias» are read as one word each. */
  val NO_WORDS = setOf("no", "cancelar", "cancela", "dejalo", "olvidalo", "nada", "mejor no", "no gracias")

  /** What may follow a no without adding anything: «no, che», «no, gracias», «no, por favor». */
  private val NO_FILLER = setOf("bueno", "por favor", "che", "gracias")

  private val joined = listOf("de una", "por favor", "mejor no", "no gracias")

  /** The longest phrase read as a reply, in words. */
  private const val MAX_WORDS = 4

  /**
   * [extraYes]: words that also say yes in this context («guardalo» for a reminder, «ejecutar» for a plan).
   * [excludeYes]: words that mean something else in this context («listo» continues a confirmed plan).
   */
  fun classify(normalized: String, extraYes: Set<String> = emptySet(), excludeYes: Set<String> = emptySet()): Reply? {
    val words = normalized.trim().split(' ').filter { it.isNotEmpty() }
    if (words.isEmpty() || words.size > MAX_WORDS) return null
    val tokens = tokens(words)
    val yesWords = YES_WORDS - excludeYes + extraYes
    val saysYes = tokens.any { it in yesWords }
    val saysNo = tokens.any { it in NO_WORDS }
    if (saysYes == saysNo) {
      // «No, por favor»: «por favor» is a filler after a no, not a yes.
      if (saysNo && tokens.all { it in NO_WORDS || it in NO_FILLER }) return Reply.NO
      return null
    }
    if (saysYes) {
      if (tokens.size == 1) return Reply.YES
      return if (tokens.all { it in yesWords || it in YES_FILLER }) Reply.YES else null
    }
    return if (tokens.all { it in NO_WORDS || it in NO_FILLER }) Reply.NO else null
  }

  /** True for a yes ([Reply.YES]), false for a no, null for anything else. */
  fun accepts(normalized: String, extraYes: Set<String> = emptySet(), excludeYes: Set<String> = emptySet()): Boolean? =
    when (classify(normalized, extraYes, excludeYes)) {
      Reply.YES -> true
      Reply.NO -> false
      null -> null
    }

  private fun tokens(words: List<String>): List<String> {
    val tokens = ArrayList<String>(words.size)
    var i = 0
    while (i < words.size) {
      val pair = if (i + 1 < words.size) "${words[i]} ${words[i + 1]}" else null
      if (pair != null && pair in joined) { tokens += pair; i += 2 } else { tokens += words[i]; i++ }
    }
    return tokens
  }
}
