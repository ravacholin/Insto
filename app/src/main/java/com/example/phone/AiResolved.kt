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
 * «Lo que resolvió la IA» (Frases aprendidas, off by default). It lives
 * in the same file, retention and canonical deduplication as «Lo que no entendí» ([MissedRequests]): 7 days, 100
 * entries, `noBackupFilesDir`, never the network, the log or Android's backup. Pure, so it is tested without Android.
 */
internal object AiResolved {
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
    is PhoneCommand.Dial, is PhoneCommand.SavePlace, is PhoneCommand.CalendarEvent, is PhoneCommand.Notes, is PhoneCommand.Reminder -> false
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

  /** Turning the option off deletes every kept text. */
  fun enable(state: MissedRequests.State, value: Boolean): MissedRequests.State =
    if (value) state.copy(aiEnabled = true)
    else state.copy(aiEnabled = false, aiEntries = emptyList())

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
}
