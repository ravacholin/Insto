package com.example.phone

import android.content.Context
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

/**
 * Reglas en prueba que la persona activó (1.40.0): a rule that met the criterion of docs/LOCAL-INTENTS.md (5 matches
 * on 3 different days and no difference at all, [AiResolved.RuleStats.ready]) shows «Activar» in the Centro de salud;
 * once activated it resolves on the phone ([LocalRules.State.ACTIVE]), persistently and in the backup. «Desactivar»
 * puts it back on trial. Nothing activates a rule by itself, and a rule with any difference is never offered.
 */
object ActivatedRules {
  const val RULES_FILE = "activated-rules.json"

  /** The ids activated on this phone, loaded at start ([load]) and kept in step by [Store.write]. */
  @Volatile var current: Set<String> = emptySet()
    internal set

  /** The registry with the activated rules ACTIVE. Ids that no longer exist are ignored. */
  fun effective(activated: Set<String> = current): List<LocalRules.Rule> =
    LocalRules.registry.map { if (it.id in activated && it.state == LocalRules.State.SHADOW) it.copy(state = LocalRules.State.ACTIVE) else it }

  /** Whether «Activar» is offered for a rule on trial with [stats]. */
  internal fun canActivate(rule: LocalRules.Rule, stats: AiResolved.RuleStats?, activated: Set<String> = current): Boolean =
    rule.state == LocalRules.State.SHADOW && rule.id !in activated && stats?.ready() == true

  fun encode(ids: Set<String>): String = JSONObject().put("v", 1).put("rules", JSONArray(ids.sorted())).toString()

  /** Unknown ids are dropped: a copy from a later version never activates something this one does not have. */
  fun decode(text: String): Set<String> {
    val array = JSONObject(text).optJSONArray("rules") ?: JSONArray()
    return (0 until array.length()).map { array.getString(it) }.filter { id -> LocalRules.byId(id) != null }.toSet()
  }

  class Store internal constructor(private val file: File) {
    fun read(): Set<String> = synchronized(DurableFiles.lockFor(file)) {
      DurableFiles.readOrSetAside(file, emptySet()) { decode(it) }
    }

    fun write(ids: Set<String>) = synchronized(DurableFiles.lockFor(file)) {
      DurableFiles.writeAtomically(file, encode(ids))
      current = ids
    }

    fun activate(id: String) { if (LocalRules.byId(id) != null) { write(forUpdate() + id); LocalCounters.add(LocalCounters.Key.RULE_ACTIVATED) } }
    fun deactivate(id: String) = write(forUpdate() - id)
    private fun forUpdate(): Set<String> = synchronized(DurableFiles.lockFor(file)) { DurableFiles.readForUpdate(file, emptySet()) { decode(it) } }
  }

  fun store(context: Context) = Store(File(context.applicationContext.noBackupFilesDir, RULES_FILE))

  /** Reads the activated rules into [current]; off the main thread, at start. */
  fun load(context: Context) { current = runCatching { store(context).read() }.getOrDefault(emptySet()) }
}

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
  fun ambiguous(command: PhoneCommand, others: List<PhoneCommand>): Boolean = others.any { !ShadowComparison.same(it, command) }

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
