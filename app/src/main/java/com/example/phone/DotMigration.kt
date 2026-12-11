package com.example.phone

import android.content.Context
import java.io.File
import org.json.JSONObject

/**
 * «Mudar Insto a <nombre>» (1.67.0): from Instinct on WhatsApp to the Dot on Slack. What Insto saved for the agent is
 * tied to the agent's fingerprint ([ProposalBook.fingerprint]): scheduled and recurring orders, active plans and
 * pending proposals. Changing the fingerprint without this would drop them all. The move signs each of them again,
 * from the old fingerprint to the new one, and leaves any other fingerprint (local context rules, decisions) alone.
 *
 * Order: a marker «en curso» first; then every store, each atomically; then «hecha» with its date; then the marker
 * goes. A failure undoes what was written (the same re-signing, new → old) and a process that died in between
 * finds the marker and undoes it at the next start ([recover]): everything stays as before and the move can be tried
 * again. Running it twice changes nothing. A restore never moves nor undoes it: these files are never in a copy.
 */
object DotMigration {
  private const val DONE = "dot-migration.json"
  private const val PROGRESS = "dot-migration-progress.json"
  const val PACKAGE = "slack"
  /** The log row of the move. */
  const val KIND = "mudanza"

  /** The re-signing itself, pure: items under [old] get [new], in place; everything else as it was. */
  fun <T> resign(items: List<T>, old: String, new: String, fingerprint: (T) -> String, with: (T, String) -> T): List<T> =
    if (old == new || old.isEmpty()) items else items.map { if (fingerprint(it) == old) with(it, new) else it }

  /** The agent's fingerprint on Slack: the name it had when Insto moved, and its workspace and user. */
  fun slackFingerprint(name: String, config: DotSlackConfig): String = ProposalBook.fingerprint(name, config.address, PACKAGE)

  data class Done(val at: Long, val name: String, val address: String, val fingerprint: String)

  fun state(context: Context): Done? = DurableFiles.readSetting<Done?>(file(context, DONE), null) { text ->
    val o = JSONObject(text)
    Done(o.getLong("at"), o.getString("name"), o.getString("address"), o.getString("fingerprint"))
  }

  fun done(context: Context): Boolean = state(context) != null

  /** The fingerprint after the move: null while Slack is not configured or the agent changed workspace or user. */
  fun fingerprint(context: Context): String? {
    val done = state(context) ?: return null
    val config = DotSlackSettings(context).config() ?: return null
    return slackFingerprint(done.name, config)
  }

  sealed interface Outcome {
    data class Moved(val scheduled: Int, val plans: Int, val proposals: Int) : Outcome
    data object Already : Outcome
    data class Failed(val why: String) : Outcome
  }

  /** Seams for tests: the stores that hold fingerprints. */
  internal var scheduled: (Context) -> FingerprintStore = { ScheduleFingerprints(it) }
  internal var plans: (Context) -> FingerprintStore = { PlanFingerprints(it) }

  interface FingerprintStore { fun resign(old: String, new: String): Int }

  private class ScheduleFingerprints(private val context: Context) : FingerprintStore {
    override fun resign(old: String, new: String) = InstinctScheduler.store(context).resign(old, new)
  }

  private class PlanFingerprints(private val context: Context) : FingerprintStore {
    override fun resign(old: String, new: String) = InstinctExecutions.journal(context).resignPlans(old, new)
  }

  /**
   * The move. Blocking (files and the journal): off the main thread. [legacy] is the fingerprint as Insto computes it
   * before the move (null when there is no Instinct contact: then nothing old exists to sign again).
   */
  @Synchronized fun run(context: Context, legacy: String?, now: Long = System.currentTimeMillis()): Outcome {
    val app = context.applicationContext
    val config = DotSlackSettings(app).config() ?: return Outcome.Failed("Probá la conexión con Slack antes de mudar.")
    state(app)?.let { done -> if (done.address == config.address) return Outcome.Already }
    recover(app)
    val new = slackFingerprint(config.dotName, config)
    val old = legacy.orEmpty()
    val progress = file(app, PROGRESS)
    try {
      DurableFiles.writeSetting(progress, JSONObject().put("old", old).put("new", new).put("at", now).toString())
    } catch (error: Exception) {
      return Outcome.Failed("No se pudo empezar la mudanza; no cambió nada.")
    }
    var moved = Outcome.Moved(0, 0, 0)
    try {
      if (old.isNotEmpty()) {
        moved = Outcome.Moved(scheduled(app).resign(old, new), plans(app).resign(old, new), 0)
      }
      DurableFiles.writeSetting(file(app, DONE), JSONObject().put("at", now).put("name", config.dotName)
        .put("address", config.address).put("fingerprint", new).toString())
    } catch (error: Exception) {
      SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, error)
      undo(app, old, new)
      return Outcome.Failed("No se pudo terminar la mudanza; quedó todo como estaba. Probá de nuevo.")
    }
    DurableFiles.delete(progress)
    // In memory only, after the move is recorded: a pending proposal keeps its chance to be confirmed.
    if (old.isNotEmpty()) moved = moved.copy(proposals = InstinctProposalCenter.book.resign(old, new))
    AgentIdentity.refresh(app)
    // The new catalog says Slack; the log keeps a line of the move (counts only, never a name or an address).
    runCatching { InstinctCatalogPublisher.changed(app) }
    if (InstinctLogSettings(app).configured()) runCatching {
      InstinctLog.enqueueEvents(app, listOf(InstinctLogEvent(java.util.UUID.randomUUID().toString(), InstinctLogEvents.iso(now),
        KIND, "", "Insto pasó a Slack: ${moved.scheduled} programadas, ${moved.plans} planes y ${moved.proposals} propuestas firmadas de nuevo.",
        "", InstinctProtocolCatalog.TITLE)))
    }
    return moved
  }

  /** A move that a process death cut: undone, so the old fingerprint and its orders stay valid. */
  fun recover(context: Context) {
    val app = context.applicationContext
    val progress = file(app, PROGRESS)
    if (!progress.exists()) return
    val o = runCatching { JSONObject(progress.readText()) }.getOrNull()
    if (o != null && !done(app)) undo(app, o.optString("old"), o.optString("new"))
    DurableFiles.delete(progress)
  }

  private fun undo(app: Context, old: String, new: String) {
    if (old.isEmpty() || new.isEmpty()) return
    runCatching { scheduled(app).resign(new, old) }
    runCatching { plans(app).resign(new, old) }
  }

  private fun file(context: Context, name: String) = File(context.applicationContext.noBackupFilesDir, name)
}
