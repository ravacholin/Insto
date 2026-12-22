package com.example.phone

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * «¿La próxima vez lo hago sin IA?» (1.40.0), the pure part: which requests the model resolved may become a learned
 * phrase, and the chip's memory of being ignored. Never a message, a call, a file, an appointment, a deletion, a
 * routine, Instinct, a shared text, a chain or a correction; never a phrase that already means another action.
 */
internal object AiLearnPolicy {
  const val MAX_IGNORED = 2

  private val excluded = setOf(PlatformAction.ROUTINE_RUN, PlatformAction.ROUTINE_LIST, PlatformAction.ROUTINE_IMPORT,
    PlatformAction.DIALER_OPEN, PlatformAction.FILES_BROWSE, PlatformAction.NOTIFICATION_LIST, PlatformAction.CALENDAR_AGENDA,
    PlatformAction.CALENDAR_QUERY, PlatformAction.CAPABILITY_HEALTH)

  /** The command may be saved as a phrase the person taught (same rules as [com.example.data.LearnedPhraseStore.allowsManual]). */
  fun eligible(command: PhoneCommand, origin: MissedRequests.Origin, chain: Boolean, correction: Boolean): Boolean {
    if (chain || correction || origin.shared || origin.dictation) return false
    if (!AiResolved.keeps(command)) return false
    if (command is PhoneCommand.Platform && command.action in excluded) return false
    return com.example.data.LearnedPhraseStore.allowsManual(command)
  }

  /** Two different actions for the same words: what the phone already reads ([others]) disagrees with [command]. */
  fun ambiguous(command: PhoneCommand, others: List<PhoneCommand>): Boolean = others.any { !CommandEquality.same(it, command) }

  data class Declines(val ignored: Map<String, Int> = emptyMap(), val never: Set<String> = emptySet()) {
    fun offers(key: String): Boolean = key !in never && (ignored[key] ?: 0) < MAX_IGNORED
    fun ignore(key: String) = copy(ignored = (ignored + (key to (ignored[key] ?: 0) + 1)).entries.toList().takeLast(MAX_KEYS).associate { it.toPair() })
    fun neverAsk(key: String) = copy(never = (never + key).toList().takeLast(MAX_KEYS).toSet(), ignored = ignored - key)
    fun accepted(key: String) = copy(ignored = ignored - key)
  }

  private const val MAX_KEYS = 200

  fun encode(d: Declines): String = JSONObject().put("ignored", JSONObject(d.ignored)).put("never", JSONArray(d.never.toList())).toString()

  fun decode(text: String): Declines {
    val o = JSONObject(text)
    val ignored = o.optJSONObject("ignored") ?: JSONObject()
    val never = o.optJSONArray("never") ?: JSONArray()
    return Declines(ignored.keys().asSequence().associateWith { ignored.getInt(it) }, (0 until never.length()).map { never.getString(it) }.toSet())
  }

  class Store internal constructor(private val file: File) {
    fun read(): Declines = synchronized(DurableFiles.lockFor(file)) { DurableFiles.readOrSetAside(file, Declines()) { decode(it) } }
    fun update(change: (Declines) -> Declines) = synchronized(DurableFiles.lockFor(file)) {
      DurableFiles.writeAtomically(file, encode(change(DurableFiles.readForUpdate(file, Declines()) { decode(it) })))
    }
  }

  const val DECLINED_FILE = "ai-learn-declined.json"
  fun store(context: Context) = Store(File(context.applicationContext.noBackupFilesDir, DECLINED_FILE))
}
