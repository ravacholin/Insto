package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/**
 * «Lo que no entendí» (1.38.0): the requests the panel could not resolve, kept on the phone so the person can teach
 * them as phrases. Off by default. Only the text the person said and why it ended; never a shared text, a message
 * being dictated, a quote, a condition, a hypothesis, a cancellation or a prohibition, and never anything sent to
 * Instinct. At most
 * [MAX_ENTRIES] entries and [RETENTION_DAYS] days. The pure part: what is kept, for how long, and in which form.
 */
internal object MissedRequests {
  const val MAX_ENTRIES = 100
  const val RETENTION_DAYS = 7
  const val RETENTION_MILLIS = RETENTION_DAYS * 86_400_000L
  /** «Ignorar» remembers this many canonical forms, the oldest forgotten first. */
  const val MAX_BLOCKED = 200
  /** The home indicator appears from this many new entries. */
  const val NOTICE_FROM = 3
  const val MAX_TEXT = 300

  /**
   * How a request ended unresolved: rejected by the interpretation, not supported by the local grammar, a
   * clarification the person cancelled, or a proposal of the model they cancelled instead of confirming.
   *
   * 1.85.0 («Aprendizaje», docs/APRENDIZAJE.md): [MISROUTED] the person said it belonged to another destination (the
   * destination card or «eso era para…»), [WRONG_ACTION] they opened «Corregir interpretación» on a phone action and
   * left it for later. Both are semantic errors; a request that was understood and could not run (no network, no
   * permission, the destination missing) is never one.
   */
  enum class Ending { REJECTED, UNSUPPORTED, CLARIFICATION_CANCELLED, PROPOSAL_DISCARDED, MISROUTED, WRONG_ACTION }

  data class Entry(
    val text: String,
    val canonical: String,
    val at: Long,
    val ending: Ending,
    val reason: RejectionReason?,
    /** What the model proposed and the person discarded, in words ([PhoneCommandCodec.summary]); null when none. */
    val proposal: String? = null,
    /** Times the same canonical form came back within the retention. */
    val count: Int = 1,
    /** 1.85.0: what Insto did with it, in words («Consulta para ChatGPT», «Temporizador: cuánto falta»); null when none. */
    val interpretation: String? = null,
    /** 1.85.0: where it went (Insto, ChatGPT or the agent); null when it went nowhere. */
    val target: LearningTarget? = null,
  ) {
    /** A semantic error to teach, not something unavailable on this phone. */
    val semantic: Boolean get() = reason != RejectionReason.UNAVAILABLE
  }

  data class State(
    val enabled: Boolean = false,
    val entries: List<Entry> = emptyList(),
    val blocked: List<String> = emptyList(),
    /** The latest entry the person already saw on the screen; newer ones count for the home indicator. */
    val seenAt: Long = 0,
    /** «Guardar lo que resolvió la IA» ([AiResolved]), off by default, with its own entries. */
    val aiEnabled: Boolean = false,
    val aiEntries: List<AiResolved.Entry> = emptyList(),
    /** The rules on trial ([LocalRules]) by id: counts always, texts only while [aiEnabled]. */
    val shadow: Map<String, AiResolved.RuleStats> = emptyMap(),
  ) {
    fun fresh(): Int = entries.count { it.at > seenAt }
  }

  /** Where the request came from and what it carried, for [admits]. */
  data class Origin(
    /** Text shared from another app or read from the screen. */
    val shared: Boolean = false,
    /** A message, an email or a note being dictated: its content is never kept. */
    val dictation: Boolean = false,
  )

  private val messageWords = Regex(
    "\\b(?:mensaje|mensajito|whatsapp|wasap|wsp|telegram|sms|mail|email|correo|nota|anota|anotame|escribile|escribi|" +
      "mandale|manda|enviale|envia|decile|deci|contestale|responde|respondele|avisale|dictado)\\b")
  private val quoted = Regex("[\"“”«»]")
  private val conditionOrHypothesis = Regex(
    "\\b(?:si|cuando|salvo|excepto|mientras|siempre que|en caso de|suponete|supongamos|imaginate|" +
      "suponiendo|hipoteticamente)\\b")

  /** The canonical form two requests share when they mean the same words: the one learned phrases use. */
  fun canonical(text: String): String = PhraseCanonicalizer.canonical(PhoneCommandParser.normalize(text))

  /**
   * Whether [text], ended with [reason], may be kept. Final refusals (a condition, a hypothesis, a prohibition), a
   * shared text, a dictation and anything quoted never are; nor a blank or very long text.
   */
  fun admits(text: String, reason: RejectionReason?, origin: Origin = Origin()): Boolean {
    if (origin.shared || origin.dictation) return false
    if (reason in RejectionReason.FINAL) return false
    val trimmed = text.trim()
    if (trimmed.isEmpty() || trimmed.length > MAX_TEXT || '\n' in trimmed) return false
    if (quoted.containsMatchIn(trimmed)) return false
    val normalized = PhoneCommandParser.normalize(trimmed)
    if (normalized.isBlank()) return false
    // «Otra vez», «lo de ayer»: always answered on the phone ([ActionRepeatParser]), never a request it failed.
    if (ActionRepeatParser.parse(trimmed) != null) return false
    // «Anotá leche en la lista» (1.40.0) is a note for Insto, not a dictated message: the message words do not apply.
    val note = runCatching { NotesCommandParser.parse(trimmed) != null }.getOrDefault(false)
    if (conditionOrHypothesis.containsMatchIn(normalized) || !note && messageWords.containsMatchIn(normalized)) return false
    val refusal = RequestSafetyPolicy.refusal(trimmed)
    if (refusal != null && refusal.reason != RejectionReason.UNAVAILABLE) return false
    return true
  }

  /** [state] with [text] kept: deduplicated by canonical form, pruned, unless off, blocked or not admitted. */
  fun record(
    state: State,
    text: String,
    ending: Ending,
    reason: RejectionReason?,
    now: Long,
    proposal: String? = null,
    origin: Origin = Origin(),
    interpretation: String? = null,
    target: LearningTarget? = null,
  ): State {
    if (!state.enabled || !admits(text, reason, origin)) return state
    val canonical = canonical(text)
    if (canonical.isBlank() || canonical in state.blocked) return state
    val previous = state.entries.firstOrNull { it.canonical == canonical }
    val entry = Entry(text.trim(), canonical, now, ending, reason, proposal?.take(MAX_TEXT) ?: previous?.proposal,
      (previous?.count ?: 0) + 1, interpretation?.take(MAX_TEXT) ?: previous?.interpretation.takeIf { target == null },
      target ?: previous?.target.takeIf { interpretation == null })
    return prune(state.copy(entries = listOf(entry) + state.entries.filterNot { it.canonical == canonical }), now)
  }

  /** Drops what is older than the retention and keeps the newest [MAX_ENTRIES], in both lists. */
  fun prune(state: State, now: Long): State = state.copy(
    entries = state.entries
      .filter { now - it.at < RETENTION_MILLIS && it.at <= now + 60_000 }
      .sortedByDescending { it.at }
      .take(MAX_ENTRIES),
    aiEntries = state.aiEntries
      .filter { now - it.at < RETENTION_MILLIS && it.at <= now + 60_000 }
      .sortedByDescending { it.at }
      .take(MAX_ENTRIES),
  )

  /** «Ignorar»: the entry goes and its canonical form is never kept again. */
  fun ignore(state: State, canonical: String): State = state.copy(
    entries = state.entries.filterNot { it.canonical == canonical },
    blocked = (listOf(canonical) + state.blocked.filterNot { it == canonical }).take(MAX_BLOCKED))

  /**
   * The request was sent to ChatGPT or the agent: an unresolved entry for it goes, since Insto did not fail it. A
   * correction ([Ending.MISROUTED], [Ending.WRONG_ACTION]) stays to be taught: sending is not learning.
   */
  fun sent(state: State, canonical: String): State = state.copy(entries = state.entries.filterNot {
    it.canonical == canonical && it.ending != Ending.MISROUTED && it.ending != Ending.WRONG_ACTION
  })

  /** The entry was taught as a phrase, or sent elsewhere: it goes, and may come back if it fails again. */
  fun remove(state: State, canonical: String): State = state.copy(entries = state.entries.filterNot { it.canonical == canonical })

  /**
   * Turning the option off deletes everything it kept, «Ignorar» included. «Lo que resolvió la IA» and the counts of
   * the rules on trial are another option and stay.
   */
  fun enable(state: State, value: Boolean): State = if (value) state.copy(enabled = true)
    else State(aiEnabled = state.aiEnabled, aiEntries = state.aiEntries, shadow = state.shadow)

  /** Totals of the last 7 days by why they ended, for the health center: numbers only, never the texts. */
  fun weekly(state: State, now: Long): Map<String, Int> = state.entries
    .filter { now - it.at < RETENTION_MILLIS }
    .groupBy { label(it) }
    .mapValues { (_, list) -> list.sumOf { it.count } }

  fun label(entry: Entry): String = when (entry.ending) {
    Ending.CLARIFICATION_CANCELLED -> "aclaración cancelada"
    Ending.PROPOSAL_DISCARDED -> "propuesta descartada"
    Ending.MISROUTED -> "destino equivocado"
    Ending.WRONG_ACTION -> "acción equivocada"
    Ending.UNSUPPORTED, Ending.REJECTED -> when (entry.reason) {
      RejectionReason.UNAVAILABLE -> "no disponible"
      RejectionReason.OUT_OF_SCOPE -> "fuera de alcance"
      else -> "no entendido"
    }
  }

  fun encode(state: State): String = JSONObject()
    .put("v", 1)
    .put("enabled", state.enabled)
    .put("seenAt", state.seenAt)
    .put("blocked", JSONArray(state.blocked))
    .put("entries", JSONArray(state.entries.map { entry ->
      JSONObject().put("text", entry.text).put("canonical", entry.canonical).put("at", entry.at)
        .put("ending", entry.ending.name).put("reason", entry.reason?.name ?: JSONObject.NULL)
        .put("proposal", entry.proposal ?: JSONObject.NULL).put("count", entry.count)
        .apply {
          entry.interpretation?.let { put("interpretation", it) }
          entry.target?.let { put("target", it.name) }
        }
    }))
    .put("aiEnabled", state.aiEnabled)
    .put("aiEntries", JSONArray(state.aiEntries.map(AiResolved::encodeEntry)))
    .put("shadow", AiResolved.encodeStats(state.shadow))
    .toString()

  fun decode(text: String): State {
    val json = JSONObject(text)
    val entries = json.optJSONArray("entries") ?: JSONArray()
    val blocked = json.optJSONArray("blocked") ?: JSONArray()
    val aiEntries = json.optJSONArray("aiEntries") ?: JSONArray()
    return State(
      aiEnabled = json.optBoolean("aiEnabled", false),
      aiEntries = (0 until aiEntries.length()).mapNotNull { runCatching { AiResolved.decodeEntry(aiEntries.getJSONObject(it)) }.getOrNull() },
      shadow = AiResolved.decodeStats(json.optJSONObject("shadow")),
      enabled = json.optBoolean("enabled", false),
      seenAt = json.optLong("seenAt", 0),
      blocked = (0 until blocked.length()).map(blocked::getString),
      entries = (0 until entries.length()).mapNotNull { i ->
        val o = entries.getJSONObject(i)
        val ending = Ending.entries.firstOrNull { it.name == o.optString("ending") } ?: return@mapNotNull null
        Entry(
          text = o.getString("text"),
          canonical = o.getString("canonical"),
          at = o.getLong("at"),
          ending = ending,
          reason = RejectionReason.entries.firstOrNull { !o.isNull("reason") && it.name == o.optString("reason") },
          proposal = if (o.isNull("proposal")) null else o.optString("proposal").ifEmpty { null },
          count = o.optInt("count", 1).coerceAtLeast(1),
          interpretation = o.optString("interpretation").ifEmpty { null },
          target = LearningTarget.parse(o.optString("target").ifEmpty { null }),
        )
      },
    )
  }

  /**
   * «Exportar»: the texts in the shape of the intent coverage corpus (`group`, `text`), with why they ended. Shared
   * only when the person chooses where.
   */
  fun export(state: State): String = JSONArray(state.entries.map { entry ->
    JSONObject().put("group", "unresolved").put("text", entry.text).put("ending", entry.ending.name)
      .put("reason", entry.reason?.name ?: JSONObject.NULL).put("count", entry.count)
      .also { o -> entry.proposal?.let { o.put("proposal", it) } }
  }).toString(2)
}
