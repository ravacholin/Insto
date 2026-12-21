package com.example.lab

import com.example.phone.DecisionException
import com.example.phone.GeminiFailureKind
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.PhoneCommand
import com.example.phone.PhoneCommandCodec
import com.example.phone.Simulation
import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import org.json.JSONArray

/**
 * «Comparación de extracción» (docs/MODELOS-IA.md, «Comparar Helium y 3.5 Flash-Lite»): the extraction models of the
 * center asked the same labelled phrases with the same context ([NOW]), one after the other. Read-only and explicit:
 * it only extracts. Nothing is executed, delivered, learned or saved. Real providers only when the person authorized
 * them ([LabRealProviders.extractionModels]); the tests pass scripted extractors.
 *
 * Per model: total latency, P50 and P95, semantic accuracy (the expected commands, compared through
 * [PhoneCommandCodec]), valid structured answers, errors and the tokens the provider reported.
 */
class ExtractionModelComparison(
  private val models: List<Model>,
  private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
  private val sleep: suspend (Long) -> Unit = { delay(it) },
  /** The least time between two requests, so a run stays under the free tier's requests per minute. */
  private val spacingMillis: Long = SPACING_MILLIS,
) {
  /** One extractor under test: the production client with its models pinned. */
  class Model(val name: String, val interpret: suspend (InterpretationRequest) -> InterpretationResult)

  /** A labelled phrase: what the extraction should propose. Several steps make it a «pedido complejo». */
  data class Case(val text: String, val expected: List<PhoneCommand>)

  /** One answer. [valid]: a structured answer that passed the parser; [failure]: what went wrong, if anything. */
  data class Observed(
    val case: Case, val commands: List<PhoneCommand>?, val valid: Boolean, val failure: String?, val millis: Long,
    val http: Int = 0, val tokens: Int = 0,
  )

  data class Summary(
    val model: String,
    val cases: Int,
    val totalMillis: Long,
    val p50Millis: Long?,
    val p95Millis: Long?,
    /** Answers whose commands are exactly the expected ones. */
    val correct: Int,
    /** Structured answers that passed the parser (right or wrong). */
    val valid: Int,
    /** Answers that arrived but were not valid structured output (format, an interrupted generation). */
    val invalid: Int,
    /** Requests without a usable answer for another reason: key, quota, network, time, service. */
    val errors: Int,
    val httpCalls: Int,
    val tokens: Int,
  ) {
    val accuracyPercent: Int get() = if (cases == 0) 0 else correct * 100 / cases
    val validPercent: Int get() = if (cases == 0) 0 else valid * 100 / cases
  }

  /**
   * Each phrase is asked of every model before the next phrase, so both meet the same moment of the service. Inside
   * [Simulation.run]: the panel's counters, health observations and circuits learn nothing from a comparison.
   */
  suspend fun run(cases: List<Case> = CORPUS, progress: (Int, Int) -> Unit = { _, _ -> }): List<Summary> =
    Simulation.run {
      val observed = models.associate { it.name to ArrayList<Observed>() }
      var last: Long? = null
      var done = 0
      for (case in cases) for (model in models) {
        last?.let { val wait = it + spacingMillis - clock(); if (wait > 0) sleep(wait) }
        while (!com.example.ai.InteractivePriority.awaitIdle()) Unit
        last = clock()
        observed.getValue(model.name) += observe(model, case)
        progress(++done, cases.size * models.size)
      }
      models.map { summary(it.name, observed.getValue(it.name)) }
    }

  private suspend fun observe(model: Model, case: Case): Observed {
    while (true) {
      val began = clock()
      val (result, trace) = com.example.ai.AiCallTrace.traced {
        com.example.ai.InteractivePriority.background { model.interpret(InterpretationRequest(case.text, now = now())) }
      }
      val error = result.exceptionOrNull()
      // Not sent: an interactive request began right before. The same phrase is asked again.
      if (error is com.example.ai.InteractivePriority.Busy) continue
      if (error is CancellationException) throw error
      val millis = clock() - began
      val answer = result.getOrNull()
      return when {
        answer != null -> Observed(case, (answer as? InterpretationResult.Plan)?.commands, true,
          if (answer is InterpretationResult.Plan) null else "sin plan", millis, trace.httpCalls, trace.tokens)
        else -> Observed(case, null, false, failure(error), millis, trace.httpCalls, trace.tokens)
      }
    }
  }

  companion object {
    /** 15 requests per minute: the lowest free-tier limit Google publishes for a Gemini text model. */
    const val SPACING_MILLIS = 4_000L

    /** The same moment for every phrase and model: Saturday 19/12/2026, 10:00 in Buenos Aires. */
    fun now(): Calendar = Calendar.getInstance(TimeZone.getTimeZone("America/Argentina/Buenos_Aires")).apply {
      clear(); set(2026, Calendar.DECEMBER, 19, 10, 0, 0)
    }

    /** Whether a failure is about the answer's structure (it arrived, but not as the schema says). */
    internal fun structural(error: Throwable?): Boolean = error is DecisionException &&
      error.kind == GeminiFailureKind.INVALID_RESPONSE

    private fun failure(error: Throwable?): String = when {
      structural(error) -> INVALID
      error is DecisionException -> error.kind.name.lowercase()
      else -> error?.let { it::class.simpleName } ?: "error"
    }

    private const val INVALID = "respuesta inválida"

    /** The commands as the codec writes them, case aside: the same comparison as the Lab's replays. */
    fun same(expected: List<PhoneCommand>, actual: List<PhoneCommand>?): Boolean = actual != null &&
      expected.map { PhoneCommandCodec.encode(it).toString().lowercase() } ==
      actual.map { PhoneCommandCodec.encode(it).toString().lowercase() }

    /** The [p]th percentile (nearest rank) of [values]; null when there are none. */
    fun percentile(values: List<Long>, p: Int): Long? {
      if (values.isEmpty()) return null
      val sorted = values.sorted()
      val rank = Math.ceil(p / 100.0 * sorted.size).toInt().coerceIn(1, sorted.size)
      return sorted[rank - 1]
    }

    /** The summary of [observed]: pure, so a test or a recorded run is summarized the same way. */
    fun summary(name: String, observed: List<Observed>): Summary {
      val latencies = observed.map { it.millis }
      return Summary(
        model = name,
        cases = observed.size,
        totalMillis = latencies.sum(),
        p50Millis = percentile(latencies, 50),
        p95Millis = percentile(latencies, 95),
        correct = observed.count { same(it.case.expected, it.commands) },
        valid = observed.count { it.valid },
        invalid = observed.count { !it.valid && it.failure == INVALID },
        errors = observed.count { !it.valid && it.failure != INVALID },
        httpCalls = observed.sumOf { it.http },
        tokens = observed.sumOf { it.tokens },
      )
    }

    /** The text the screen shows and shares: numbers only, no phrase of the person's. */
    fun report(summaries: List<Summary>): String = buildString {
      appendLine("Comparación de extracción — Insto")
      appendLine("Mismas ${summaries.firstOrNull()?.cases ?: 0} frases de prueba y mismo contexto para cada modelo.")
      summaries.forEach { s ->
        appendLine()
        appendLine(s.model)
        appendLine("  Precisión semántica: ${s.correct}/${s.cases} (${s.accuracyPercent} %)")
        appendLine("  Respuestas estructuradas válidas: ${s.valid}/${s.cases} (${s.validPercent} %)")
        appendLine("  Inválidas: ${s.invalid} · errores: ${s.errors}")
        appendLine("  Latencia total: ${s.totalMillis} ms · P50: ${s.p50Millis ?: "—"} ms · P95: ${s.p95Millis ?: "—"} ms")
        appendLine("  Pedidos HTTP: ${s.httpCalls} · tokens: ${s.tokens}")
      }
    }.trimEnd()

    private fun case(text: String, expected: String) = Case(text, JSONArray(expected).let { a ->
      (0 until a.length()).map { PhoneCommandCodec.decode(a.getJSONObject(it)) }
    })

    /**
     * 24 rioplatense phrases with fixed expectations (the same as the Gemini corpus of the tests): direct orders,
     * paraphrases and two «pedidos complejos» of two steps.
     */
    val CORPUS: List<Case> by lazy {
      listOf(
        case("prendé la linterna", """[{"type":"torch","enabled":true}]"""),
        case("bajá el volumen", """[{"type":"volume","operation":"DOWN"}]"""),
        case("poné el volumen al veinte por ciento", """[{"type":"volume","operation":"SET","percent":20}]"""),
        case("pausá el cronómetro", """[{"type":"stopwatch","operation":"PAUSE"}]"""),
        case("mostrá las alarmas", """[{"type":"clock_list","alarms":true}]"""),
        case("temporizador de diez minutos", """[{"type":"timer","seconds":600}]"""),
        case("temporizador de treinta segundos para Fideos", """[{"type":"timer","seconds":30,"label":"fideos"}]"""),
        case("alarma a las 19:30", """[{"type":"alarm","hour":19,"minute":30}]"""),
        case("alarma a las 08:00 todos los días", """[{"type":"alarm","hour":8,"minute":0,"days":[1,2,3,4,5,6,7]}]"""),
        case("llevame a pie a Plaza de Mayo", """[{"type":"navigate","destination":"Plaza de Mayo","mode":"WALKING"}]"""),
        case("buscá en Maps farmacias", """[{"type":"maps","query":"farmacias"}]"""),
        case("llamá a Ana", """[{"type":"dial","target":"Ana"}]"""),
        case("abrí la cámara de video", """[{"type":"camera","video":true}]"""),
        case("buscá jazz en YouTube", """[{"type":"youtube","query":"jazz"}]"""),
        case("pasá al siguiente tema", """[{"type":"media","operation":"NEXT"}]"""),
        case("silenciá el teléfono durante una hora", """[{"type":"temporary_mode","kind":"SILENT","seconds":3600}]"""),
        case("abrí ajustes de wifi", """[{"type":"settings","kind":"wifi"}]"""),
        case("necesito luz acá", """[{"type":"torch","enabled":true}]"""),
        case("un poquito menos de sonido", """[{"type":"volume","operation":"DOWN"}]"""),
        case("avisame en diez minutos", """[{"type":"timer","seconds":600}]"""),
        case("despertador para las siete de la mañana", """[{"type":"alarm","hour":7,"minute":0}]"""),
        case("decime qué canción está puesta", """[{"type":"media","operation":"STATUS"}]"""),
        case("prendé la linterna y poné un temporizador de diez minutos",
          """[{"type":"torch","enabled":true},{"type":"timer","seconds":600}]"""),
        case("pausá la música y bajá el volumen",
          """[{"type":"media","operation":"PAUSE"},{"type":"volume","operation":"DOWN"}]"""),
      )
    }
  }
}
