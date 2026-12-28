package com.example.lab

import com.example.ai.AiProvider
import com.example.phone.DecisionClassifier
import com.example.phone.DecisionException
import com.example.phone.GeminiFailureKind
import com.example.phone.HealthCode
import com.example.phone.InterpretationRequest
import com.example.phone.ReadAttempt
import com.example.phone.RequestContract
import com.example.phone.RequestReader
import com.example.phone.Simulation
import com.example.phone.StructuredCommandExtractor
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** The evaluation's own life: one at a time, saved phrase by phrase, continued only where it is the same evaluation. No model is asked. */
@OptIn(ExperimentalCoroutinesApi::class)
class LabCorpusEvaluationTest {
  @get:Rule val folder = TemporaryFolder()

  /** Three phrases the phone does not read whole, each right as a light. */
  private val corpus = JSONObject("""{"version":1,"cases":[${listOf("a", "b", "c").joinToString(",") { id ->
    """{"id":"$id","text":"necesito luz acá $id","now":1794916800000,"zone":"UTC","expect":[{"result":"act","commands":[{"type":"torch","enabled":true}]}]}""" }}]}""").toString()
  private var models = "m1"
  private var version = "1"
  private val asked = ArrayList<String>()
  private var simulated = true
  private var answer: suspend (String, AiProvider) -> Unit = { _, _ -> }
  private val file get() = File(folder.root, LabCorpusEvaluation.FILE_NAME)

  private fun reader(provider: AiProvider) = object : RequestReader {
    override fun ready() = true
    override suspend fun attempts(request: InterpretationRequest) = listOf(ReadAttempt(provider, "simulado") { input ->
      asked += input.request.text.takeLast(1)
      simulated = simulated && Simulation.running
      answer(input.request.text.takeLast(1), provider)
      RequestContract.parse(JSONObject("""{"kind":"plan","unrepresented":[],"steps":[{"id":"s1","command":{"type":"torch","enabled":true}}]}"""))
    })
  }
  private val providers = LabSimulator.Providers("simulado", online = true, DecisionClassifier { error("no") }, StructuredCommandExtractor { error("no") },
    readers = listOf(reader(AiProvider.GEMINI), reader(AiProvider.GROQ)))

  /** A process: what is in memory is new, the file stays. */
  private fun TestScope.process(life: CoroutineScope = backgroundScope) = LabCorpusEvaluation(life, file, version, { corpus }, { models }, { providers }, { testScheduler.currentTime })

  /** Runs until nothing else happens at this instant and kills it, as Android would. */
  private fun TestScope.killedProcess() {
    val life = CoroutineScope(backgroundScope.coroutineContext + Job())
    process(life).start(resume = false)
    testScheduler.runCurrent()
    life.cancel()
    testScheduler.runCurrent()
  }

  @Test fun itGoesOnByItselfAndNeverTwice() = runTest {
    val gate = CompletableDeferred<Unit>()
    answer = { _, _ -> gate.await() }
    val evaluation = process()
    assertTrue(evaluation.start(resume = false))
    testScheduler.runCurrent()
    assertFalse(evaluation.start(resume = false))
    assertTrue(evaluation.state.value.running && evaluation.state.value.progress!!.startsWith("IA primero: 1 de 3"))
    evaluation.load()
    assertTrue("looking again does not touch it", evaluation.state.value.running)
    gate.complete(Unit)
    testScheduler.advanceTimeBy(60_000)
    val state = evaluation.state.value
    assertFalse(state.running)
    assertNull(state.notice)
    assertEquals(0, state.remaining)
    assertEquals(listOf("IA primero" to 3, "Clásica" to 3), state.reports.map { it.label to it.right })
    assertEquals(listOf("a", "b", "c", "a", "b", "c"), asked)
    assertTrue("isolated as a simulation", simulated)
  }

  @Test fun aKilledProcessContinuesWithoutRepeatingWhatItFinished() = runTest {
    answer = { id, _ -> if (id == "c") awaitCancellation() }
    killedProcess()
    // Killed in the middle of the third phrase, and of a write.
    file.appendText("""{"case":"c","ri""")
    assertEquals(listOf("a", "b"), asked.take(2))
    asked.clear()
    answer = { _, _ -> }
    val next = process()
    next.load()
    assertEquals(4, next.state.value.remaining)
    assertEquals(listOf(2), next.state.value.reports.map { it.runs.size })
    assertTrue(next.state.value.reports.single().summary(), "parcial, faltan 1" in next.state.value.reports.single().summary())
    val estimate = next.estimate(resume = true)
    assertEquals(listOf(4, 1, 3), listOf(estimate.phrases, estimate.modelFirst, estimate.classic))
    assertTrue(asked.isEmpty())
    assertTrue(next.start(resume = true))
    testScheduler.advanceTimeBy(60_000)
    assertEquals(listOf("c", "a", "b", "c"), asked)
    // Finished and still there for the next process.
    val last = process().apply { load() }.state.value
    assertEquals(listOf(3, 3), last.reports.map { it.right })
    assertEquals(0, last.remaining)
    assertEquals(next.state.value.reports, last.reports)
  }

  @Test fun anotherVersionOrOtherModelsDoNotContinue() = runTest {
    answer = { id, _ -> if (id == "b") awaitCancellation() }
    killedProcess()
    for (change in listOf({ models = "m2" }, { models = "m1"; version = "2" })) {
      change()
      asked.clear()
      val other = process().apply { load() }
      assertEquals(0, other.state.value.remaining)
      assertTrue(other.state.value.notice!!, "no se puede continuar" in other.state.value.notice!!)
      other.start(resume = true)
      testScheduler.advanceTimeBy(60_000)
      assertEquals(emptyList<String>(), asked)
      assertFalse(other.state.value.running)
    }
    version = "1"
    assertEquals(5, process().apply { load() }.state.value.remaining)
  }

  @Test fun changingTheModelsHalfwayStopsItAndLeavesThatPhraseOut() = runTest {
    answer = { id, _ -> if (id == "b") models = "m2" }
    val evaluation = process().apply { start(resume = false) }
    testScheduler.advanceTimeBy(60_000)
    assertEquals(listOf("a", "b"), asked)
    assertEquals(1, evaluation.state.value.reports.single().runs.size)
    assertTrue(evaluation.state.value.notice!!, "se detuvo" in evaluation.state.value.notice!!)
  }

  @Test fun cancellingKeepsWhatWasDoneAndLetsAnotherStart() = runTest {
    answer = { id, _ -> if (id == "b") awaitCancellation() }
    val evaluation = process().apply { start(resume = false) }
    testScheduler.runCurrent()
    evaluation.cancel()
    testScheduler.runCurrent()
    val state = evaluation.state.value
    assertEquals(listOf(false, 1, 5, "Evaluación cancelada."), listOf(state.running, state.reports.single().runs.size, state.remaining, state.notice))
    evaluation.discard()
    assertFalse(file.exists())
    assertTrue(evaluation.start(resume = false))
  }

  @Test fun aFileThatCannotBeWrittenEndsItWithoutBreakingAnything() = runTest {
    file.mkdirs()
    val evaluation = process().apply { start(resume = false) }
    testScheduler.runCurrent()
    assertFalse(evaluation.state.value.running)
    assertTrue(evaluation.state.value.notice!!, "no pudo terminar" in evaluation.state.value.notice!!)
    assertTrue(asked.isEmpty())
  }

  @Test fun eachStepIsReportedApartWithTheRealTimeAndTheWaits() = runTest {
    var limited = 1
    // a: read at once. b: the backup reads it. c: both are over their limit once, and it is asked again.
    answer = { id, provider ->
      kotlinx.coroutines.delay(1_000)
      if (id == "b" && provider == AiProvider.GEMINI) throw DecisionException("x", GeminiFailureKind.SERVER)
      if (id == "c" && limited > 0) {
        if (provider == AiProvider.GROQ) limited--
        throw DecisionException("x", GeminiFailureKind.QUOTA, HealthCode.RATE_LIMIT)
      }
    }
    val cases = LabCorpus.decode(corpus)
    val runs = cases.map { case -> LabCorpus.paced(case, providers, { testScheduler.currentTime }) { kotlinx.coroutines.delay(it) } }
    val report = LabCorpus.Report("x", runs)
    assertEquals(listOf("Primer intento: 1 bien · 0 mal · 2 sin resolver", "Tras el respaldo (lo consultaron 2): 2 bien · 0 mal · 1 con falla técnica",
      "Tras los reintentos del Laboratorio (repitió 1): 3 bien · 0 mal · 0 con falla técnica"), report.steps())
    assertEquals(listOf(1_000L, 2_000L, 33_000L), runs.map { it.realMillis })
    assertEquals(listOf(0L, 0L, 30_000L), runs.map { it.quotaMillis })
    assertEquals("Tiempo real: 36 s, sin las pausas entre frases · de eso, esperando la cuota: 30 s", report.times())
    assertEquals("Gemini: ${DecisionException("x", GeminiFailureKind.SERVER).operationalCode} ×1",
      LabCorpus.Report("x", listOf(runs[1])).failures())
    assertEquals("the failures of the attempt that was repeated count too", 2, runs[2].earlier.single().failures.size)
    for ((case, run) in cases.zip(runs)) assertEquals(run, LabCorpusRuns.decode(JSONObject(LabCorpusRuns.encode(run).toString()), case))
  }

  @Test fun aPhraseIsSavedBeforeThePauseThatFollowsIt() = runBlocking {
    val case = LabCorpus.decode(corpus).first()
    val waits = ArrayList<Long>()
    val run = LabCorpus.paced(case, providers) { waits += it }
    assertEquals(emptyList<Long>(), waits)
    assertEquals(4_000L, LabCorpus.pauseAfter(run.copy(millis = 200)))
    assertNull(LabCorpus.pauseAfter(run.copy(millis = 100)))
  }
}
