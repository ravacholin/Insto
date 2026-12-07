package com.example.speech

import com.example.phone.PhoneCommandParser
import kotlin.math.ceil

/**
 * The `prompt` of the Groq Whisper request: a plain list of words and names, built on the phone without any model.
 * Whisper reads the prompt as text said just before the audio, so it holds no sentence, instruction or whole order
 * (an order in the prompt can come back as an invented transcription). Groq accepts at most [GROQ_PROMPT_TOKENS]
 * tokens; Whisper keeps the *last* tokens of a longer prompt, which would drop the most important terms, so the list
 * stops at the first whole term that would pass [MAX_TOKENS] by a conservative estimate ([estimateTokens]).
 *
 * Priority, highest first: the personal dictionary (the person's hard words, «Recordar cómo se escribe» included),
 * the fixed names, routines, saved places, the phone's apps and, only when allowed, the pinned contacts. The learned
 * phrases (intent shortcuts) are no longer sent: they are whole orders, they teach the router, not the ear.
 */
object VocabularyHints {
  /** Groq's documented limit for `prompt` (console.groq.com/docs/speech-to-text, checked 2026-12-07). */
  const val GROQ_PROMPT_TOKENS = 224
  /** Our budget, below Groq's limit because the token count is estimated, not computed with Whisper's tokenizer. */
  const val MAX_TOKENS = 200
  /**
   * Bytes of UTF-8 per token assumed by [estimateTokens]. Whisper's byte-level BPE averages more than that on
   * Spanish text; rare names split into more pieces, which is why the estimate stays pessimistic.
   */
  private const val BYTES_PER_TOKEN = 2.5
  private const val SEPARATOR = ", "
  private val fixed = listOf(
    "Instinct", "WhatsApp", "Spotify", "YouTube", "linterna", "cronómetro", "temporizador",
    "alarma", "No molestar",
  )
  private val unsafeWhitespace = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+")
  private val digits = Regex("\\p{Nd}")

  /** A pessimistic token count of [text] for Whisper's tokenizer; never 0 for a non-empty text. */
  fun estimateTokens(text: String): Int =
    if (text.isEmpty()) 0 else ceil(text.toByteArray(Charsets.UTF_8).size / BYTES_PER_TOKEN).toInt()

  fun build(
    routines: List<String> = emptyList(),
    places: List<String> = emptyList(),
    apps: List<String> = emptyList(),
    contacts: List<String> = emptyList(),
    includeContacts: Boolean = false,
    fixedTerms: List<String> = fixed,
    /** The personal dictionary's active terms, in its order: first, so they never fall off. */
    custom: List<String> = emptyList(),
    maxTokens: Int = MAX_TOKENS,
  ): String? {
    val terms = sequenceOf(custom, fixedTerms, routines, places, apps,
      if (includeContacts) contacts else emptyList()).flatten()
    val seen = mutableSetOf<String>()
    val prompt = StringBuilder()
    for (raw in terms) {
      val term = unsafeWhitespace.replace(raw, " ").trim()
      if (digits.findAll(term).take(5).count() == 5) continue
      val normalized = PhoneCommandParser.normalize(term)
      if (normalized.isBlank() || !seen.add(normalized)) continue
      val candidate = if (prompt.isEmpty()) term else "$prompt$SEPARATOR$term"
      if (estimateTokens(candidate) > maxTokens) break
      prompt.setLength(0)
      prompt.append(candidate)
    }
    return prompt.takeIf { it.isNotEmpty() }?.toString()
  }
}
