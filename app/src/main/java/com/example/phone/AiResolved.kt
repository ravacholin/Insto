package com.example.phone

import org.json.JSONArray
import org.json.JSONObject

/** Which remote stage resolved a request: the last one that ran. */
enum class AiStage(val label: String) {
  DECISIONS("Decisions"), EXTRACTION("extracción"), GROQ("Groq");

  companion object {
    /** From the stages an interpretation entered; null when none of them is remote. */
    fun of(stages: Set<InterpretationStage>): AiStage? = when {
      InterpretationStage.FALLBACK in stages -> GROQ
      InterpretationStage.EXTRACTION in stages -> EXTRACTION
      InterpretationStage.DECISIONS in stages -> DECISIONS
      else -> null
    }
  }
}

/**
 * «Lo que resolvió la IA» (Frases aprendidas, off by default) and the counts of the rules on trial ([LocalRules]). Both
 * live in the same file, retention and canonical deduplication as «Lo que no entendí» ([MissedRequests]): 7 days, 100
 * entries, `noBackupFilesDir`, never the network, the log or Android's backup. Pure, so it is tested without Android.
 */
internal object AiResolved {
  /** A rule on trial: its comparisons with the model, and the texts of its last differences while the option is on. */
  data class RuleStats(
    val matches: Int = 0,
    val differences: Int = 0,
    val noVerdict: Int = 0,
    /** Local days (epoch days) with at least one match, the newest [MAX_MATCH_DAYS]. */
    val matchDays: List<Long> = emptyList(),
    /** The last [MAX_DIFFERENCES] texts that differed; only kept while «Guardar lo que resolvió la IA» is on. */
    val recentDifferences: List<String> = emptyList(),
  ) {
    /** The criterion to propose SHADOW → ACTIVE (docs/LOCAL-INTENTS.md): 5 matches, 3 days, no difference at all. */
    fun ready(): Boolean = matches >= READY_MATCHES && matchDays.distinct().size >= READY_DAYS && differences == 0
  }

  data class Entry(
    val text: String,
    val canonical: String,
    /** The executed command, as [PhoneCommandCodec.encode] writes it. */
    val command: String,
    val stage: AiStage,
    /** Time spent interpreting, end to end, in milliseconds. */
    val latencyMillis: Long,
    val at: Long,
    val count: Int = 1,
  )

  const val READY_MATCHES = 5
  const val READY_DAYS = 3
  const val MAX_DIFFERENCES = 5
  const val MAX_MATCH_DAYS = 10

  /** The success criterion of learned structures: delivered to the app, applied (`COMPLETED`), nothing pending. */
  fun succeeded(command: PhoneCommand, result: PhoneActionResult): Boolean {
    val done = result.outcome == PhoneActionOutcome.COMPLETED ||
      result.outcome == PhoneActionOutcome.HANDOFF && command !is PhoneCommand.Volume
    return done && !result.retainRequest && result.confirmation == null && result.appOptions.isEmpty()
  }

  private val neverKept = setOf(
    PlatformAction.CALL_DIRECT, PlatformAction.MESSAGE_SEND, PlatformAction.MESSAGE_REPLY, PlatformAction.TEXT_SHARE,
    PlatformAction.FILE_OPEN, PlatformAction.FILE_SEARCH, PlatformAction.FILE_SHARE, PlatformAction.FILE_RENAME,
    PlatformAction.FILE_COPY, PlatformAction.FILE_MOVE, PlatformAction.FILE_DELETE, PlatformAction.FILES_BROWSE,
    PlatformAction.CONTACT_SEARCH, PlatformAction.CONTACT_PHONES, PlatformAction.DIALER_OPEN,
    PlatformAction.CALENDAR_UPDATE, PlatformAction.CALENDAR_DELETE, PlatformAction.NOTIFICATION_OPEN,
    PlatformAction.NOTIFICATION_DISMISS, PlatformAction.NOTIFICATION_LIST, PlatformAction.INSTINCT_CAPABILITY,
    PlatformAction.ROUTINE_IMPORT, PlatformAction.CAPTURE_AUDIO,
  )

  /** Calls, messages, files, contacts, saved places and calendar changes are never kept, whatever the text says. */
  fun keeps(command: PhoneCommand): Boolean = when (command) {
    is PhoneCommand.Dial, is PhoneCommand.SavePlace, is PhoneCommand.CalendarEvent -> false
    is PhoneCommand.Platform -> command.action !in neverKept && command.content == null
    else -> true
  }

  /** [state] with [text] kept as resolved by [stage], unless the option is off or the request may not be kept. */
  fun record(
    state: MissedRequests.State,
    text: String,
    command: PhoneCommand,
    stage: AiStage,
    latencyMillis: Long,
    now: Long,
    origin: MissedRequests.Origin = MissedRequests.Origin(),
  ): MissedRequests.State {
    if (!state.aiEnabled || !keeps(command) || !MissedRequests.admits(text, null, origin)) return state
    val canonical = MissedRequests.canonical(text)
    if (canonical.isBlank()) return state
    val previous = state.aiEntries.firstOrNull { it.canonical == canonical }
    val entry = Entry(text.trim(), canonical, PhoneCommandCodec.encode(command).toString(), stage,
      latencyMillis.coerceAtLeast(0), now, (previous?.count ?: 0) + 1)
    return MissedRequests.prune(state.copy(aiEntries = listOf(entry) + state.aiEntries.filterNot { it.canonical == canonical }), now)
  }

  /** One comparison of [ruleId] with the model. The text of a difference is kept only while the option is on. */
  fun shadow(
    state: MissedRequests.State,
    ruleId: String,
    verdict: ShadowComparison.Verdict,
    text: String,
    now: Long,
    zoneOffsetMillis: Long = java.util.TimeZone.getDefault().getOffset(now).toLong(),
    origin: MissedRequests.Origin = MissedRequests.Origin(),
  ): MissedRequests.State {
    val stats = state.shadow[ruleId] ?: RuleStats()
    val day = Math.floorDiv(now + zoneOffsetMillis, 86_400_000L)
    val updated = when (verdict) {
      ShadowComparison.Verdict.MATCH -> stats.copy(matches = stats.matches + 1,
        matchDays = (stats.matchDays.filterNot { it == day } + day).takeLast(MAX_MATCH_DAYS))
      ShadowComparison.Verdict.DIFFER -> stats.copy(differences = stats.differences + 1,
        recentDifferences = if (state.aiEnabled && MissedRequests.admits(text, null, origin))
          (listOf(text.trim().take(MissedRequests.MAX_TEXT)) + stats.recentDifferences).take(MAX_DIFFERENCES)
        else stats.recentDifferences)
      ShadowComparison.Verdict.NO_VERDICT -> stats.copy(noVerdict = stats.noVerdict + 1)
    }
    return state.copy(shadow = state.shadow + (ruleId to updated))
  }

  /** Turning the option off deletes every kept text: the entries and the rules' differences. The counts stay. */
  fun enable(state: MissedRequests.State, value: Boolean): MissedRequests.State =
    if (value) state.copy(aiEnabled = true)
    else state.copy(aiEnabled = false, aiEntries = emptyList(),
      shadow = state.shadow.mapValues { it.value.copy(recentDifferences = emptyList()) })

  fun remove(state: MissedRequests.State, canonical: String): MissedRequests.State =
    state.copy(aiEntries = state.aiEntries.filterNot { it.canonical == canonical })

  /**
   * «Exportar»: the shape of `gemini-es-corpus.json` (`{"group":"field","text":…,"expected":[…]}`), to paste as corpus
   * cases. Shared only where the person chooses.
   */
  fun export(state: MissedRequests.State): String = JSONArray(state.aiEntries.mapNotNull { entry ->
    val command = runCatching { JSONObject(entry.command) }.getOrNull() ?: return@mapNotNull null
    JSONObject().put("group", "field").put("text", entry.text).put("expected", JSONArray().put(command))
  }).toString(2)

  /** Requests of the last 7 days that needed the model, and all the requests interpreted: numbers only. */
  fun weekly(days: List<LocalCounterDays.Day>): Pair<Long, Long> =
    days.sumOf { it.counts[LocalCounters.Key.REQUESTS_NEEDED_AI] ?: 0L } to
      days.sumOf { it.counts[LocalCounters.Key.REQUESTS_INTERPRETED] ?: 0L }

  internal fun encodeEntry(entry: Entry): JSONObject = JSONObject().put("text", entry.text).put("canonical", entry.canonical)
    .put("command", entry.command).put("stage", entry.stage.name).put("latency", entry.latencyMillis)
    .put("at", entry.at).put("count", entry.count)

  internal fun decodeEntry(o: JSONObject): Entry? {
    val stage = AiStage.entries.firstOrNull { it.name == o.optString("stage") } ?: return null
    val command = o.optString("command").takeIf { it.isNotEmpty() } ?: return null
    // A command the codec no longer reads is dropped instead of exported broken.
    if (runCatching { PhoneCommandCodec.decode(JSONObject(command)) }.isFailure) return null
    return Entry(o.getString("text"), o.getString("canonical"), command, stage, o.optLong("latency", 0),
      o.getLong("at"), o.optInt("count", 1).coerceAtLeast(1))
  }

  internal fun encodeStats(stats: Map<String, RuleStats>): JSONObject = JSONObject().apply {
    stats.forEach { (id, s) ->
      put(id, JSONObject().put("matches", s.matches).put("differences", s.differences).put("noVerdict", s.noVerdict)
        .put("matchDays", JSONArray(s.matchDays)).put("recent", JSONArray(s.recentDifferences)))
    }
  }

  internal fun decodeStats(o: JSONObject?): Map<String, RuleStats> {
    if (o == null) return emptyMap()
    return o.keys().asSequence().mapNotNull { id ->
      val s = o.optJSONObject(id) ?: return@mapNotNull null
      val days = s.optJSONArray("matchDays") ?: JSONArray()
      val recent = s.optJSONArray("recent") ?: JSONArray()
      id to RuleStats(s.optInt("matches"), s.optInt("differences"), s.optInt("noVerdict"),
        (0 until days.length()).map(days::getLong).takeLast(MAX_MATCH_DAYS),
        (0 until recent.length()).map(recent::getString).take(MAX_DIFFERENCES))
    }.toMap()
  }
}
