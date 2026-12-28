package com.example.lab

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

/**
 * The one evaluation of the corpus with real models (docs/LAB.md), owned by the process and not by the screen that
 * started it: it goes on when the screen is left and there are never two. Every finished phrase is appended to [file]
 * before the next one is asked, so one that Android cut short continues without repeating them, only with the same
 * Insto, the same corpus and the same models. As a [com.example.phone.Simulation]: it executes nothing.
 */
internal class LabCorpusEvaluation(
  private val scope: CoroutineScope,
  private val file: File,
  private val version: String,
  private val corpus: () -> String,
  /** Everything that decides which models answer ([LabRealProviders.configuration]). */
  private val models: () -> String,
  private val providers: (modelFirst: Boolean) -> LabSimulator.Providers,
  private val clock: () -> Long,
  private val wait: suspend (Long) -> Unit = { delay(it) },
) {
  /** [remaining]: the phrases a saved evaluation may still continue with, counting both paths; 0 when it may not. */
  data class State(val running: Boolean = false, val progress: String? = null, val reports: List<LabCorpus.Report> = emptyList(),
    val remaining: Int = 0, val notice: String? = null)

  /** What it would cost: how many phrases are left, and how many of them would ask a model by each path. */
  class Estimate(val resume: Boolean, val phrases: Int, val modelFirst: Int, val classic: Int)

  private data class Head(val version: String, val corpus: String, val models: String)
  private data class Done(val modelFirst: Boolean, val run: LabCorpus.Run)
  private class Saved(val head: Head, val done: List<Done>)

  private val lock = Any()
  private val current = MutableStateFlow(State())
  val state: StateFlow<State> = current.asStateFlow()
  private var job: Job? = null

  /** Reads what a previous process left, unless an evaluation is running. Call from a background thread. */
  fun load() = synchronized(lock) {
    if (current.value.running) return
    val text = corpus()
    val cases = LabCorpus.decode(text)
    val saved = read(cases)
    val now = head(text)
    if (saved == null) { current.value = State(notice = current.value.notice); return }
    val left = cases.size * PATHS.size - saved.done.size
    val same = saved.head == now
    current.value = State(reports = if (saved.head.corpus == now.corpus) reports(saved.done, cases.size) else emptyList(),
      remaining = if (same) left else 0,
      notice = current.value.notice ?: if (same) null else "La evaluación guardada se hizo con Insto ${saved.head.version}, otro corpus u otros modelos." +
        if (left > 0) " Quedó incompleta y no se puede continuar." else "")
  }

  /** Counts without calling anyone. */
  suspend fun estimate(resume: Boolean): Estimate {
    val cases = LabCorpus.decode(corpus())
    val done = if (resume) read(cases)?.done.orEmpty().map { it.modelFirst to it.run.case.id }.toSet() else emptySet()
    val left = PATHS.associateWith { path -> cases.filter { (path to it.id) !in done } }
    suspend fun asking(path: Boolean) = LabCorpus.needingModel(left.getValue(path)) { LabCorpus.probe(path, it) }
    return Estimate(resume, left.values.sumOf { it.size }, asking(true), asking(false))
  }

  /** False when one is already running. [resume]: only the phrases the saved one did not finish. */
  fun start(resume: Boolean): Boolean {
    val next = synchronized(lock) {
      if (current.value.running) return false
      current.update { State(running = true, progress = "Empezando…", reports = if (resume) it.reports else emptyList(), remaining = if (resume) it.remaining else 0) }
      scope.launch(start = CoroutineStart.LAZY) {
        // A full disk or an unreadable corpus ends the evaluation, never Insto.
        try { evaluate(resume) } catch (cancelled: CancellationException) { throw cancelled } catch (_: Exception) {
          current.update { it.copy(notice = "La evaluación no pudo terminar. Lo guardado se conserva.") }
        }
      }.also { job = it }
    }
    // Only once it wrote its last phrase, however it ended: until then nothing else may start.
    next.invokeOnCompletion { error ->
      synchronized(lock) {
        current.update { it.copy(running = false, progress = null, notice = if (error is CancellationException) "Evaluación cancelada." else it.notice) }
      }
    }
    next.start()
    return true
  }

  fun cancel() { synchronized(lock) { job }?.cancel() }

  /** Forgets the saved evaluation. Call from a background thread. */
  fun discard() = synchronized(lock) {
    if (current.value.running) return
    file.delete()
    current.value = State()
  }

  private suspend fun evaluate(resume: Boolean) {
    val text = corpus()
    val cases = LabCorpus.decode(text)
    val head = head(text)
    val saved = if (resume) read(cases) else null
    if (resume && saved?.head != head) { stop("$CHANGED No se puede continuar."); return }
    val done = ArrayList(saved?.done.orEmpty())
    // Whole again: a line cut in the middle by the previous process does not swallow the next one.
    file.parentFile?.mkdirs()
    file.writeText((listOf(encode(head)) + done.map(::encode)).joinToString("\n", postfix = "\n"))
    fun shown() = current.update { it.copy(reports = reports(done, cases.size), remaining = cases.size * PATHS.size - done.size) }
    shown()
    for (path in PATHS) {
      val asked = providers(path)
      val finished = done.filter { it.modelFirst == path }.map { it.run.case.id }.toSet()
      for ((index, case) in cases.withIndex()) {
        if (case.id in finished) continue
        currentCoroutineContext().ensureActive()
        val said = "${label(path)}: ${index + 1} de ${cases.size}"
        progress(said)
        // As a simulation: its failures and quotas are never the panel's.
        val run = com.example.phone.Simulation.run { LabCorpus.paced(case, asked, clock) { millis ->
          progress("$said · esperando el límite del proveedor")
          wait(millis)
          progress(said)
        } }
        // Read with other models than the rest: it is not part of this evaluation.
        if (models() != head.models) { stop("$CHANGED La evaluación se detuvo."); return }
        val entry = Done(path, run)
        FileOutputStream(file, true).use { it.write((encode(entry) + "\n").toByteArray(Charsets.UTF_8)) }
        done += entry
        shown()
        // After saving: a process killed in the pause does not lose the phrase.
        LabCorpus.pauseAfter(run)?.let { wait(it) }
      }
    }
  }

  private fun progress(text: String) = current.update { it.copy(progress = text) }
  private fun stop(notice: String) = current.update { it.copy(remaining = 0, notice = notice) }

  private fun head(corpus: String) = Head(version, MessageDigest.getInstance("SHA-256").digest(corpus.toByteArray(Charsets.UTF_8))
    .joinToString("") { "%02x".format(it) }, models())

  private fun reports(done: List<Done>, total: Int): List<LabCorpus.Report> = PATHS.mapNotNull { path ->
    done.filter { it.modelFirst == path }.map { it.run }.takeIf { it.isNotEmpty() }?.let { LabCorpus.Report(label(path), it, total) }
  }

  // ---- The file: a line for what it was made with and one per finished phrase. Only phrases of the corpus, never the person's. ----

  private fun encode(head: Head) = JSONObject().put("format", FORMAT).put("version", head.version).put("corpus", head.corpus)
    .put("models", head.models).toString()
  private fun encode(done: Done) = LabCorpusRuns.encode(done.run).put("modelFirst", done.modelFirst).toString()

  /** Null without a file, or with one this Insto cannot read. A damaged line is a phrase to ask again. */
  private fun read(cases: List<LabCorpus.Case>): Saved? {
    val lines = runCatching { file.readLines() }.getOrNull() ?: return null
    val head = runCatching { JSONObject(lines.first()).let { require(it.getInt("format") == FORMAT)
      Head(it.getString("version"), it.getString("corpus"), it.getString("models")) } }.getOrNull() ?: return null
    val byId = cases.associateBy { it.id }
    return Saved(head, lines.drop(1).mapNotNull { line -> runCatching { JSONObject(line).let { o ->
      Done(o.getBoolean("modelFirst"), LabCorpusRuns.decode(o, byId.getValue(o.getString("case")))) } }.getOrNull() }
      .distinctBy { it.modelFirst to it.run.case.id })
  }

  companion object {
    const val FILE_NAME = "lab-corpus-run.jsonl"
    private const val FORMAT = 1
    private const val CHANGED = "Cambiaron los modelos, el corpus o la versión de Insto."
    /** «IA primero», then «Clásica». */
    private val PATHS = listOf(true, false)
    private fun label(modelFirst: Boolean) = if (modelFirst) "IA primero" else "Clásica"

    @Volatile private var instance: LabCorpusEvaluation? = null

    fun of(context: Context): LabCorpusEvaluation = instance ?: synchronized(this) {
      instance ?: context.applicationContext.let { app ->
        LabCorpusEvaluation(CoroutineScope(com.example.BackgroundScope.scope.coroutineContext + Dispatchers.Default),
          File(app.noBackupFilesDir, FILE_NAME), "${LabStore.version()} (${com.example.BuildConfig.VERSION_CODE})",
          corpus = { app.assets.open(LabCorpus.ASSET).bufferedReader().use { it.readText() } },
          models = { LabRealProviders.configuration(app) }, providers = { LabRealProviders.build(app, it) },
          clock = android.os.SystemClock::elapsedRealtime)
      }.also { instance = it }
    }
  }
}

/** [LabCorpus.Run] as stored: its case by id, and every earlier attempt with it. */
internal object LabCorpusRuns {
  fun encode(run: LabCorpus.Run): JSONObject = JSONObject().put("case", run.case.id).put("right", run.right).put("technical", run.technical)
    .put("millis", run.millis).put("got", LabCodec.outcome(run.got)).put("asks", run.got.asks ?: JSONObject.NULL)
    .put("failures", JSONArray(run.failures)).put("message", run.message ?: JSONObject.NULL).put("unread", run.unread)
    .put("leftLocked", run.leftLocked).put("backup", run.backup).put("real", run.realMillis).put("quota", run.quotaMillis)
    .put("earlier", JSONArray(run.earlier.map(::encode)))

  fun decode(o: JSONObject, case: LabCorpus.Case): LabCorpus.Run = LabCorpus.Run(case, o.getBoolean("right"), o.getBoolean("technical"),
    o.getLong("millis"), LabCodec.outcome(o.getJSONObject("got")).copy(asks = if (o.isNull("asks")) null else o.getBoolean("asks")),
    o.getJSONArray("failures").let { a -> List(a.length(), a::getString) }, if (o.isNull("message")) null else o.getString("message"),
    o.getBoolean("unread"), o.getBoolean("leftLocked"), o.getBoolean("backup"),
    o.getJSONArray("earlier").let { a -> List(a.length()) { decode(a.getJSONObject(it), case) } }, o.getLong("real"), o.getLong("quota"))
}
