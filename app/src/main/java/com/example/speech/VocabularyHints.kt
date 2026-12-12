package com.example.speech

import com.example.phone.PhoneCommandParser

object VocabularyHints {
  /** Groq's documented limit for `prompt` (Whisper keeps at most 224 tokens of it). */
  const val GROQ_PROMPT_TOKENS = 224

  /** Whisper's pre-tokenization: a word, a number or a run of punctuation, each with its leading space. */
  private val chunks = Regex(" ?\\p{L}+| ?\\p{N}+| ?[^\\s\\p{L}\\p{N}]+|\\s+")

  /**
   * An estimate of Whisper's tokens without its tokenizer: each chunk counts one token per 4,5 UTF-8 bytes, at least
   * one. Checked against the real multilingual tokenizer on Spanish prompts of names and apps (scripts/voice/
   * README.md): within about −7 % / +8 %. It is a guard against prompts far over the limit (non-Latin scripts, many
   * accents), never a reason to shorten the usual 600-character prompt of 1.46.0 (≈170–215 real tokens).
   */
  fun estimateTokens(text: String): Int = chunks.findAll(text).sumOf { chunk ->
    maxOf(1, (chunk.value.toByteArray(Charsets.UTF_8).size * 2 + 8) / 9)
  }

  private const val MAX_LENGTH = 600
  const val MUSIC_TERMS = 12
  /** 1.57.0: lo más que ocupan los nombres musicales en el prompt general, para que nunca desplacen mucho lo demás. */
  const val MUSIC_CHARS = 180

  /**
   * 1.57.0: los nombres musicales del prompt general: primero los canónicos confirmados por la persona, después los
   * artistas más escuchados; sin repetidos, a lo sumo [MUSIC_TERMS] y [MUSIC_CHARS] caracteres en total.
   */
  fun musicTerms(confirmed: List<String>, top: List<String>): List<String> {
    val out = mutableListOf<String>()
    val seen = mutableSetOf<String>()
    var chars = 0
    for (raw in confirmed + top) {
      val term = unsafeWhitespace.replace(raw, " ").trim()
      if (term.isEmpty() || !seen.add(PhoneCommandParser.normalize(term))) continue
      if (chars + term.length + 2 > MUSIC_CHARS) continue
      out += term
      chars += term.length + 2
      if (out.size == MUSIC_TERMS) break
    }
    return out
  }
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
    /**
     * 1.54.0: los artistas de más peso del catálogo musical personal (a lo sumo [MUSIC_TERMS]), después de los términos
     * propios y antes de las apps: si no entran, se caen primero las apps.
     */
    music: List<String> = emptyList(),
  ): String? {
    val terms = sequenceOf(fixedTerms, custom, music.take(MUSIC_TERMS), routines, places, learnedPhrases, apps,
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
      // Only an unusual prompt reaches this: what Whisper would drop anyway is not sent.
      if (estimateTokens(prompt.toString() + separator + term) > GROQ_PROMPT_TOKENS) break
      prompt.append(separator).append(term)
    }
    return prompt.takeIf { it.length > INTRO.length }?.toString()
  }

  /** Gemini Transcribe 1's documented limit for `custom_vocabulary`. */
  const val GEMINI_MAX_TERMS = 1_000
  /** Music names in Gemini's vocabulary: far more than Whisper's 12, never more than a fifth of the list. */
  const val GEMINI_MUSIC_TERMS = 200
  /** Longer than this is a sentence, not a term: cut out (Whisper's prompt never had such entries either). */
  const val GEMINI_TERM_CHARS = 80

  /**
   * The `custom_vocabulary` of Gemini Transcribe 1: the same sources as [build] (fixed words, the personal dictionary,
   * music, routines, places, learned phrases, apps and, when allowed, contacts), in the same order of priority, as a
   * list of terms instead of a 600-character Whisper prompt. Without the prompt's limits: up to [GEMINI_MAX_TERMS]
   * terms and [GEMINI_MUSIC_TERMS] music names. The same cleaning: no control characters, no repeats, no term with
   * five or more digits (phone numbers never leave the phone).
   */
  fun geminiVocabulary(
    routines: List<String> = emptyList(),
    places: List<String> = emptyList(),
    learnedPhrases: List<String> = emptyList(),
    apps: List<String> = emptyList(),
    contacts: List<String> = emptyList(),
    includeContacts: Boolean = false,
    fixedTerms: List<String> = fixed,
    custom: List<String> = emptyList(),
    music: List<String> = emptyList(),
  ): List<String> {
    return terms(sequenceOf(fixedTerms, custom, music.take(GEMINI_MUSIC_TERMS), routines, places, learnedPhrases, apps,
      if (includeContacts) contacts else emptyList()).flatten(), GEMINI_MAX_TERMS)
  }

  /** Gemini Transcribe Live 1's list (1.72.0): at most this many terms, sent in the setup before any audio. */
  const val LIVE_MAX_TERMS = 500

  /**
   * The `customVocabulary` of Gemini Transcribe Live 1 (1.72.0): the same sources and cleaning as [geminiVocabulary],
   * reordered for spoken orders: the person's own names first (fixed words, their dictionary, the allowed contacts,
   * routines, places and learned phrases, which no model knows), then the music names, then the apps (mostly brands
   * the model already writes well), up to [LIVE_MAX_TERMS]. The setup that carries it goes before the first audio
   * chunk, so a shorter list is fewer bytes on the way to `setupComplete`; what is cut first is the apps' tail.
   */
  fun liveVocabulary(
    routines: List<String> = emptyList(),
    places: List<String> = emptyList(),
    learnedPhrases: List<String> = emptyList(),
    apps: List<String> = emptyList(),
    contacts: List<String> = emptyList(),
    includeContacts: Boolean = false,
    fixedTerms: List<String> = fixed,
    custom: List<String> = emptyList(),
    music: List<String> = emptyList(),
  ): List<String> = terms(sequenceOf(fixedTerms, custom, if (includeContacts) contacts else emptyList(), routines, places,
    learnedPhrases, music.take(GEMINI_MUSIC_TERMS), apps).flatten(), LIVE_MAX_TERMS)

  /** The cleaning shared by both Gemini lists: no control characters, no repeats, no long or number-like terms. */
  private fun terms(source: Sequence<String>, max: Int): List<String> {
    val seen = mutableSetOf<String>()
    val out = mutableListOf<String>()
    for (raw in source) {
      val term = unsafeWhitespace.replace(raw, " ").trim()
      if (term.length > GEMINI_TERM_CHARS || digits.findAll(term).take(5).count() == 5) continue
      val normalized = PhoneCommandParser.normalize(term)
      if (normalized.isBlank() || !seen.add(normalized)) continue
      out += term
      if (out.size == max) break
    }
    return out
  }

  /**
   * The music names of Gemini's vocabulary: the confirmed canonical names first, then the most listened artists,
   * without repeats; up to [GEMINI_MUSIC_TERMS] (no character budget: each one is a term of its own).
   */
  fun geminiMusicTerms(confirmed: List<String>, top: List<String>): List<String> {
    val seen = mutableSetOf<String>()
    return (confirmed + top).map { unsafeWhitespace.replace(it, " ").trim() }
      .filter { it.isNotEmpty() && it.length <= GEMINI_TERM_CHARS && seen.add(PhoneCommandParser.normalize(it)) }
      .take(GEMINI_MUSIC_TERMS)
  }
}
