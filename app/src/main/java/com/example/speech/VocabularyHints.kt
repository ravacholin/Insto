package com.example.speech

import com.example.phone.PhoneCommandParser

object VocabularyHints {
  /** Groq's documented limit for `prompt`; only shown in «Calidad y latencia», it does not cut the prompt. */
  const val GROQ_PROMPT_TOKENS = 224

  /** A pessimistic token estimate (2,5 UTF-8 bytes per token), for the diagnostics only. */
  fun estimateTokens(text: String): Int =
    if (text.isEmpty()) 0 else kotlin.math.ceil(text.toByteArray(Charsets.UTF_8).size / 2.5).toInt()

  private const val MAX_LENGTH = 600
  private const val INTRO = "Podés escuchar pedidos con estas palabras y nombres. "
  private val fixed = listOf(
    "Instinct", "WhatsApp", "Spotify", "YouTube", "linterna", "cronómetro", "temporizador",
    "alarma", "No molestar",
  )
  private val unsafeWhitespace = Regex("[\\p{Cc}\\p{Cf}\\p{Zl}\\p{Zp}\\s]+")
  private val digits = Regex("\\p{Nd}")

  fun build(
    routines: List<String> = emptyList(),
    places: List<String> = emptyList(),
    learnedPhrases: List<String> = emptyList(),
    apps: List<String> = emptyList(),
    contacts: List<String> = emptyList(),
    includeContacts: Boolean = false,
    fixedTerms: List<String> = fixed,
    /** «Recordar cómo se escribe» (1.44.0): the person's own words, before the apps, so they never fall off. */
    custom: List<String> = emptyList(),
  ): String? {
    val terms = sequenceOf(fixedTerms, custom, routines, places, learnedPhrases, apps,
      if (includeContacts) contacts else emptyList()).flatten()
    val seen = mutableSetOf<String>()
    val prompt = StringBuilder(INTRO)
    for (raw in terms) {
      val term = unsafeWhitespace.replace(raw, " ").trim()
      if (digits.findAll(term).take(5).count() == 5) continue
      val normalized = PhoneCommandParser.normalize(term)
      if (normalized.isBlank() || !seen.add(normalized)) continue
      val separator = if (prompt.length == INTRO.length) "" else ", "
      if (term.length > MAX_LENGTH - prompt.length - separator.length) break
      prompt.append(separator).append(term)
    }
    return prompt.takeIf { it.length > INTRO.length }?.toString()
  }
}
