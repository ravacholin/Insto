package com.example.phone

import android.content.Context
import android.util.AtomicFile
import com.example.audio.VoiceLatencyDays
import java.io.File
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** How a request of the panel, the pill or Inicio ended (docs/INTERPRETACION-HIBRIDA.md, «Medición»). */
enum class RequestOutcome(val key: String, val label: String) {
  FIRST_TRY("first", "bien al primer intento"),
  /** Insto asked for something the person had already said, or which destination it was. */
  CLARIFIED("clarified", "necesitó una aclaración"),
  REJECTED("rejected", "rechazado"),
  /** Prepared and never confirmed, whether it was cancelled, replaced or left there. */
  DISCARDED("discarded", "propuesta descartada"),
  CORRECTED("corrected", "corregido o deshecho"),
  REPHRASED("rephrased", "repetido con otras palabras"),
  /** Network, permission, provider or the phone itself: not an interpretation. Out of the percentage. */
  TECHNICAL("technical", "falla técnica"),
  /** A fair question about something the person did not say. Out of the percentage. */
  MISSING_DATA("missing", "faltaba un dato");

  /** Whether it counts in «Bien al primer intento». */
  val counts: Boolean get() = this != TECHNICAL && this != MISSING_DATA

  companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } }
}

/** Who resolved the request. */
enum class RequestSolver(val key: String, val label: String) {
  PHONE("phone", "Teléfono"), MODEL("model", "Modelo"), TAUGHT("taught", "Enseñado"), EXTERNAL("external", "Destino externo");

  companion object { fun of(key: String?) = entries.firstOrNull { it.key == key } }
}

/** One measured request: numbers and categories only, never its text, its data nor a contact. */
data class RequestSample(val id: String, val at: Long, val outcome: RequestOutcome, val solver: RequestSolver, val millis: Long)

/** The kept samples and their summary. Pure. */
object RequestOutcomes {
  const val DAYS = 7
  const val MAX_SAMPLES = 2_000
  const val MIN_FOR_PERCENT = 20
  private const val WINDOW = DAYS * 24 * 60 * 60_000L

  /** [sample] added, or in place of the one with its id: a request ends once, and its ending may be amended. */
  fun put(samples: List<RequestSample>, sample: RequestSample, now: Long): List<RequestSample> =
    recent(samples.filterNot { it.id == sample.id } + sample, now).takeLast(MAX_SAMPLES)

  fun recent(samples: List<RequestSample>, now: Long): List<RequestSample> =
    samples.filter { now - it.at < WINDOW && it.at <= now + 60_000 }

  data class Summary(val total: Int, val first: Int, val p50: Long?, val p95: Long?) {
    /** Null below [MIN_FOR_PERCENT]: a percentage of a few requests says nothing. */
    val percent: Int? get() = if (total < MIN_FOR_PERCENT) null else Math.round(first * 100f / total)
  }

  fun summary(samples: List<RequestSample>, solver: RequestSolver? = null): Summary {
    val counted = samples.filter { it.outcome.counts && (solver == null || it.solver == solver) }
    val times = counted.map { it.millis }
    return Summary(counted.size, counted.count { it.outcome == RequestOutcome.FIRST_TRY },
      times.takeIf { it.isNotEmpty() }?.let { VoiceLatencyDays.percentile(it, .5) },
      times.takeIf { it.size >= MIN_FOR_PERCENT }?.let { VoiceLatencyDays.percentile(it, .95) })
  }

  /** «Bien al primer intento: 87 % (120 pedidos, 7 días)», then one line per solver and what is counted apart. */
  fun lines(samples: List<RequestSample>): List<String> {
    if (samples.isEmpty()) return listOf("Bien al primer intento: todavía no hay pedidos medidos.")
    val all = summary(samples)
    return buildList {
      add("Bien al primer intento: " + (all.percent?.let { "$it % (${requests(all.total)}, $DAYS días)" }
        ?: "${all.first} de ${requests(all.total)} ($DAYS días)"))
      RequestSolver.entries.forEach { solver ->
        val part = summary(samples, solver)
        if (part.total == 0) return@forEach
        add("${solver.label}: " + (part.percent?.let { "$it % (${part.total})" } ?: "${part.first} de ${part.total}") +
          listOfNotNull(part.p50?.let { "p50 ${seconds(it)}" }, part.p95?.let { "p95 ${seconds(it)}" }).joinToString("") { " · $it" })
      }
      val counts = samples.groupingBy { it.outcome }.eachCount()
      val failed = RequestOutcome.entries.filter { it.counts && it != RequestOutcome.FIRST_TRY }
      describe(counts, failed)?.let { add("El resto: $it") }
      describe(counts, RequestOutcome.entries.filterNot { it.counts })?.let { add("Aparte: $it") }
    }
  }

  private fun describe(counts: Map<RequestOutcome, Int>, among: List<RequestOutcome>): String? =
    among.mapNotNull { o -> counts[o]?.let { "${o.label} $it" } }.takeIf { it.isNotEmpty() }?.joinToString(" · ")

  private fun requests(n: Int) = if (n == 1) "1 pedido" else "$n pedidos"
  internal fun seconds(millis: Long) = "%.1f s".format(java.util.Locale("es", "AR"), millis / 1000.0)

  fun encode(samples: List<RequestSample>): String = JSONArray(samples.map {
    JSONObject().put("id", it.id).put("at", it.at).put("o", it.outcome.key).put("s", it.solver.key).put("ms", it.millis)
  }).toString()

  /** A row this version cannot read is skipped, never the others. */
  fun decode(text: String): List<RequestSample> {
    val array = JSONArray(text)
    return (0 until array.length()).mapNotNull { i ->
      val o = array.optJSONObject(i) ?: return@mapNotNull null
      RequestSample(o.optString("id").ifEmpty { return@mapNotNull null }, o.optLong("at"),
        RequestOutcome.of(o.optString("o")) ?: return@mapNotNull null,
        RequestSolver.of(o.optString("s")) ?: return@mapNotNull null, o.optLong("ms").coerceAtLeast(0))
    }
  }
}

/**
 * The life of one request until its ending is known, and for two minutes more (a correction, a «deshacer» or the same
 * request said again change it). The words stay here, in memory, only to recognise the same request said otherwise
 * and to offer it to «Aprendizaje» through [failed]; [keep] never gets them. Confined to the main thread.
 */
internal class RequestOutcomeTracker(
  private val clock: () -> Long,
  private val keep: (RequestSample) -> Unit,
  private val failed: (text: String, ending: MissedRequests.Ending) -> Unit = { _, _ -> },
  private val newId: () -> String = { "req-" + java.util.UUID.randomUUID() },
) {
  /** What the panel shows once it stops working on the request. */
  enum class Stage { DONE, CONFIRM, CHOICE, QUESTION, REJECTED, TECHNICAL }

  private class Request(val id: String, val text: String, val began: Long, val at: Long) {
    var solver = RequestSolver.PHONE
    var missingData = false
    /** The first answer the person saw (a result, a question, a confirmation): later ones wait for them. */
    var millis: Long? = null
    /** An earlier question of this request, which its final ending keeps. */
    var asked: RequestOutcome? = null
    var accepted = true
    var outcome: RequestOutcome? = null
    var waiting = true
    var finished = 0L
  }

  private var current: Request? = null
  /** The one before [current], which the new turn may turn out to correct. */
  private var previous: Request? = null
  /** A request still waits for its result, an answer or a confirmation. */
  val waiting: Boolean get() = current?.waiting == true

  /** A new request, whose words ended [elapsed] milliseconds ago. */
  fun begin(text: String, wall: Long, elapsed: Long = 0) {
    val now = clock()
    previous = current?.takeIf { it.outcome != null }
    previous?.takeIf { amendable(it) && rephrases(it.text, text) }?.let { amend(it, RequestOutcome.REPHRASED) }
    current = Request(newId(), text, now - elapsed.coerceAtLeast(0), wall)
  }

  fun solvedBy(solver: RequestSolver) { current?.takeIf { it.waiting }?.solver = solver }

  /** The question about to be shown is about something the person did not say. */
  fun asksMissingData() { current?.takeIf { it.waiting }?.missingData = true }

  /** The person confirmed ([yes]) or turned down what was prepared. */
  fun answered(yes: Boolean) { current?.takeIf { it.waiting }?.accepted = yes }

  fun settle(stage: Stage) {
    val request = current?.takeIf { it.waiting } ?: return
    if (request.millis == null) request.millis = clock() - request.began
    when (stage) {
      Stage.DONE -> finish(request, if (!request.accepted) RequestOutcome.DISCARDED else request.asked ?: RequestOutcome.FIRST_TRY)
      Stage.REJECTED -> finish(request, RequestOutcome.REJECTED)
      Stage.TECHNICAL -> finish(request, RequestOutcome.TECHNICAL)
      // Kept already: a confirmation nobody answers is a discarded proposal, without waiting for a goodbye.
      Stage.CONFIRM -> { request.accepted = false; write(request, RequestOutcome.DISCARDED) }
      Stage.CHOICE, Stage.QUESTION -> {
        val asked = if (stage == Stage.CHOICE || request.missingData) RequestOutcome.MISSING_DATA else RequestOutcome.CLARIFIED
        request.asked = if (request.asked == RequestOutcome.CLARIFIED) RequestOutcome.CLARIFIED else asked
        request.missingData = false
        write(request, request.asked!!)
      }
    }
  }

  /** The person stopped the request before its result: nothing to count. */
  fun cancelled() { if (current?.outcome == null) current = null }

  /**
   * «No, a las 9», «eso era para ChatGPT», «Deshacer»: the last finished request was not what the person wanted. Said
   * in a turn of its own, that turn is the correction and is not counted.
   */
  fun corrected() {
    val turn = current?.takeIf { it.outcome == null }
    val request = (if (turn != null) previous else current)?.takeIf(::amendable)
    if (turn != null) current = request
    request?.let { amend(it, RequestOutcome.CORRECTED) }
  }

  private fun amendable(request: Request) = !request.waiting && clock() - request.finished <= AMEND_MILLIS &&
    request.outcome in setOf(RequestOutcome.FIRST_TRY, RequestOutcome.CLARIFIED, RequestOutcome.MISSING_DATA)

  private fun finish(request: Request, outcome: RequestOutcome) {
    request.waiting = false
    request.finished = clock()
    write(request, outcome)
  }

  private fun amend(request: Request, outcome: RequestOutcome) {
    write(request, outcome)
    if (request.solver != RequestSolver.EXTERNAL) failed(request.text, MissedRequests.Ending.WRONG_ACTION)
  }

  private fun write(request: Request, outcome: RequestOutcome) {
    request.outcome = outcome
    keep(RequestSample(request.id, request.at, outcome, request.solver, request.millis ?: 0))
  }

  companion object {
    const val AMEND_MILLIS = 2 * 60_000L

    /**
     * Whether [next] asks for the same as [previous] in other words: one's words are all in the other. «Agregá leche a
     * la lista» after «agregá pan a la lista» is another request, and the same words again are a repetition.
     */
    internal fun rephrases(previous: String, next: String): Boolean {
      val a = words(previous)
      val b = words(next)
      return a != b && minOf(a.size, b.size) >= 2 && (a.containsAll(b) || b.containsAll(a))
    }

    private fun words(text: String): Set<String> = PhoneCommandParser.normalize(text).split(' ')
      .filter { (it.length >= 3 || it.any(Char::isDigit)) && it !in linking }.toSet()

    private val linking = setOf("las", "los", "una", "uno", "que", "por", "con", "del", "para")
  }
}

/** [RequestOutcomes] in private storage excluded from backups, with atomic writes on one background thread. */
class RequestOutcomeStore(context: Context) {
  private val file = AtomicFile(File(context.applicationContext.noBackupFilesDir, FILE_NAME))

  fun read(now: Long = System.currentTimeMillis()): List<RequestSample> = synchronized(lock) { RequestOutcomes.recent(stored(), now) }

  private fun stored() = runCatching { RequestOutcomes.decode(file.readFully().toString(Charsets.UTF_8)) }.getOrDefault(emptyList())

  fun keep(sample: RequestSample, now: Long = System.currentTimeMillis()) {
    writer.execute {
      runCatching {
        synchronized(lock) {
          val updated = RequestOutcomes.encode(RequestOutcomes.put(stored(), sample, now)).toByteArray(Charsets.UTF_8)
          val stream = file.startWrite()
          try {
            stream.write(updated)
            file.finishWrite(stream)
          } catch (error: Exception) {
            file.failWrite(stream)
            throw error
          }
        }
      }.onFailure { SwallowedFailures.note(SwallowedFailures.Area.GUARDADO, it) }
    }
  }

  companion object {
    const val FILE_NAME = "request-outcomes.json"
    private val lock = Any()
    private val writer = Executors.newSingleThreadExecutor { Thread(it, "insto-request-outcomes").apply { isDaemon = true } }
  }
}
