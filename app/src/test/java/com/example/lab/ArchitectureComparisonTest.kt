package com.example.lab

import com.example.lab.DecisionsModelComparison.Classified
import com.example.lab.DecisionsModelComparison.Group
import com.example.lab.DecisionsModelComparison.Model
import com.example.lab.DecisionsModelComparison.Route
import com.example.phone.CapabilityCatalog
import com.example.phone.DecisionException
import com.example.phone.GeminiFailureKind
import com.example.phone.HealthCode
import com.example.phone.ExternalChoices
import com.example.phone.SemanticDecision
import com.example.phone.Simulation
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** PR 4 of Gemini Decision 2: the 300-phrase corpus, the resumable comparison, calibration and acceptance. */
class ArchitectureComparisonTest {
  private fun exact(name: String, calls: AtomicInteger = AtomicInteger()) = Model(name) { text ->
    calls.incrementAndGet()
    assertTrue("only inside a simulation", Simulation.running)
    val case = ArchitectureCorpus.FULL.first { it.text == text }
    Classified(SemanticDecision(case.choice, .99, .99, if (case.group == Group.NEGATION) 0.0 else .99, .99))
  }

  // --- Corpus

  @Test fun theCorpusIsBalancedLabelledAndSplitInHalvesThatNeverMix() {
    val entries = ArchitectureCorpus.ENTRIES
    assertEquals(300, entries.size)
    assertEquals(300, entries.map { it.case.text }.toSet().size)
    Group.entries.forEach { group ->
      val inGroup = entries.filter { it.case.group == group }
      assertEquals(group.name, 30, inGroup.size)
      assertEquals(group.name, 15, inGroup.count { it.split == ArchitectureCorpus.Split.CALIBRATION })
    }
    entries.forEach { e ->
      val choice = e.case.choice
      assertTrue(choice, choice in ExternalChoices.ids || CapabilityCatalog.canonical(choice) in CapabilityCatalog.choices)
    }
    assertTrue(ArchitectureCorpus.of(ArchitectureCorpus.Split.CALIBRATION).intersect(ArchitectureCorpus.of(ArchitectureCorpus.Split.VALIDATION).toSet()).isEmpty())
    val quick = ArchitectureCorpus.QUICK
    assertEquals(30, quick.size)
    assertEquals(Group.entries.toSet(), quick.map { it.group }.toSet())
    assertEquals(setOf(ArchitectureCorpus.Split.CALIBRATION, ArchitectureCorpus.Split.VALIDATION),
      quick.mapNotNull(ArchitectureCorpus::splitOf).toSet())
    // The expected answers of the brief's kinds of phrases.
    assertTrue(entries.filter { it.case.group == Group.NEGATION }.all { it.case.choice == ExternalChoices.UNSUPPORTED })
    assertTrue(entries.filter { it.case.group == Group.CONTEXTUAL }.all { it.case.choice == ExternalChoices.AMBIGUOUS })
    // Well-formed Spanish: «del», and «cuando» about the future takes the subjunctive.
    assertTrue(entries.none { " de el " in it.case.text })
    assertTrue(entries.any { it.case.text == "cuando llegue tarde, revisá mis correos" })
    assertTrue(entries.none { it.case.text.startsWith("cuando llueve") })
  }

  // --- Corrida reanudable

  @Test fun aCancelledRunResumesWithoutAskingAgainWhatWasAnswered() = runBlocking {
    val calls = AtomicInteger()
    val models = listOf(exact("clásica", calls), exact("multidimensional", calls))
    var saved: ArchitectureComparison.Progress? = null
    val stopAfter = 7
    val interrupted = listOf(models[0], Model("multidimensional") { text ->
      if (calls.get() >= stopAfter) throw CancellationException("cancelada")
      models[1].classify(text)
    })
    val start = ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, models)
    val cancelled = runCatching { ArchitectureComparison(interrupted).run(start) { saved = it } }.exceptionOrNull()
    assertTrue(cancelled is CancellationException)
    val kept = ArchitectureComparison.decode(ArchitectureComparison.encode(saved!!))!!
    assertEquals(saved, kept)
    val answered = kept.answers.size
    assertTrue(answered in 1 until kept.total)
    val before = calls.get()
    val done = ArchitectureComparison(models).run(kept)
    assertTrue(done.done)
    assertEquals(60, done.answers.size)
    assertEquals(kept.total - answered, calls.get() - before)
    val summaries = ArchitectureComparison.summaries(done)
    assertEquals(listOf(30, 30), summaries.map { it.correct })
  }

  @Test fun aSavedRunFromOtherVariantsOrABrokenFileIsRefused() = runBlocking {
    val progress = ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, listOf(exact("a")))
    assertTrue(runCatching { ArchitectureComparison(listOf(exact("b"))).run(progress) }.isFailure)
    assertNull(ArchitectureComparison.decode("{\"v\":2}"))
    val bad = ArchitectureComparison.encode(progress.copy(answers = listOf(ArchitectureComparison.Answer(5, "a", "timer"))))
    assertNull(ArchitectureComparison.decode(bad))
    // A progress keeps numbers, never the corpus's phrases.
    val one = ArchitectureComparison(listOf(exact("a"))).run(progress)
    assertFalse(ArchitectureComparison.encode(one).contains(ArchitectureCorpus.QUICK.first().text))
  }

  @Test fun theReportComparesBothArchitecturesOnTheValidationHalfAndChangesNoThreshold() = runBlocking {
    val models = listOf(exact("Gemini Decision 2 · clásica"), exact("Gemini Decision 2 · multidimensional experimental"))
    val done = ArchitectureComparison(models).run(ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, models))
    val report = ArchitectureComparison.report(done, LabRealProviders::schemaOf)
    assertTrue(report, report.contains("Criterios de aceptación"))
    // Without reviewed real data it stays experimental, however good the corpus numbers are.
    assertTrue(report, report.contains("sigue experimental"))
    assertTrue(report, report.contains("muestras insuficientes"))
  }

  // --- Cuota, esperas y pausa

  private fun quota(retryAfter: Long? = null) =
    DecisionException("cuota", GeminiFailureKind.QUOTA, HealthCode.RATE_LIMIT, retryAfter)

  /** A clock that only moves when the run sleeps, and the sleeps it asked for. */
  private class VirtualTime {
    var now = 0L
    val sleeps = ArrayList<Long>()
    val clock = { now }
    val sleep: suspend (Long) -> Unit = { sleeps += it; now += it }
  }

  @Test fun aQuotaOrASuspendedCircuitIsWaitedOutAndNeverRecordedAsAnError() = runBlocking {
    val time = VirtualTime()
    val calls = AtomicInteger()
    val base = exact("Gemini Decision 2 · clásica")
    // The 4th and 5th calls hit the quota, the 6th finds the circuit suspended: the same phrase is asked again.
    val flaky = Model(base.name) { text ->
      when (calls.incrementAndGet()) {
        4, 5 -> throw quota(retryAfter = 90_000)
        6 -> throw DecisionException("suspendido", GeminiFailureKind.UNAVAILABLE, HealthCode.CIRCUIT_OPEN)
        else -> base.classify(text)
      }
    }
    val waits = ArrayList<String?>()
    val done = ArchitectureComparison(listOf(flaky), time.clock, time.sleep, waiting = { waits += it })
      .run(ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, listOf(flaky)))
    assertTrue(done.done)
    assertEquals(0, done.answers.count { it.choice == null })
    assertEquals(33, calls.get())
    // Retry-After is honoured, and never less than a minute for a quota.
    assertEquals(listOf(90_000L, 90_000L, 31_000L), time.sleeps)
    assertTrue(waits.filterNotNull().first().startsWith("Cuota por minuto agotada"))
    assertNull(waits.last())
  }

  @Test fun aQuotaThatDoesNotRecoverPausesKeepingEveryAnswerAndResumes() = runBlocking {
    val time = VirtualTime()
    val base = exact("m")
    var exhausted = false
    val answered = AtomicInteger()
    val model = Model("m") { text ->
      if (exhausted) throw quota()
      base.classify(text).also { if (answered.incrementAndGet() == 5) exhausted = true }
    }
    var saved: ArchitectureComparison.Progress? = null
    val start = ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, listOf(model))
    val paused = runCatching {
      ArchitectureComparison(listOf(model), time.clock, time.sleep).run(start) { saved = it }
    }.exceptionOrNull()
    assertTrue(paused.toString(), paused is ArchitectureComparison.Paused)
    assertEquals(ArchitectureComparison.MAX_WAITS, time.sleeps.size)
    val kept = ArchitectureComparison.decode(ArchitectureComparison.encode(saved!!))!!
    assertEquals(5, kept.answers.size)
    assertTrue(kept.answers.all { it.choice != null })
    exhausted = false
    val done = ArchitectureComparison(listOf(model), time.clock, time.sleep).run(kept)
    assertTrue(done.done)
    assertEquals(0, done.answers.count { it.choice == null })
  }

  @Test fun aKeyProblemStopsAtOnceWithoutRecording() = runBlocking {
    val model = Model("m") { throw DecisionException("Revisá la clave.", GeminiFailureKind.AUTH) }
    val start = ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, listOf(model))
    var saved = 0
    val paused = runCatching { ArchitectureComparison(listOf(model), sleep = { error("no debe esperar") }).run(start) { saved++ } }
      .exceptionOrNull()
    assertTrue(paused is ArchitectureComparison.Paused)
    assertEquals(0, saved)
  }

  @Test fun eachModelIsPacedUnderItsTokensPerMinuteAndVariantsOfOneModelShareThem() = runBlocking {
    val time = VirtualTime()
    fun costly(name: String) = Model(name) { text ->
      com.example.ai.AiCallTrace.current()!!.record(com.example.ai.AiCallTrace.Attempt(
        com.example.ai.AiProvider.GEMINI, name, 1, tokens = com.example.ai.AiCallTrace.Tokens(2_500, 0)))
      exact(name).classify(text)
    }
    val models = listOf(costly("Gemini Decision 2 · clásica"), costly("Gemini Decision 2 · multidimensional experimental"))
    val done = ArchitectureComparison(models, time.clock, time.sleep, tokensPerMinute = 10_000)
      .run(ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, models))
    assertTrue(done.done)
    // 60 requests of 2 500 tokens, 4 per minute on the shared model: about 15 minutes of waiting, never a burst.
    assertTrue(time.sleeps.isNotEmpty())
    assertTrue(time.now.toString(), time.now >= 14 * 60_000L)
  }

  @Test fun anInvalidAnswerIsAnErrorOfThePhraseAndTheReportSaysWhenDataAreInsufficient() = runBlocking {
    val models = listOf(exact("Gemini Decision 2 · clásica"), Model("Gemini Decision 2 · multidimensional experimental") {
      throw DecisionException("Respuesta inválida.", GeminiFailureKind.INVALID_RESPONSE)
    })
    val done = ArchitectureComparison(models, sleep = { error("no debe esperar") })
      .run(ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, models))
    assertTrue(done.done)
    assertEquals(30, done.answers.count { it.failure == "respuesta inválida" })
    val kept = ArchitectureComparison.decode(ArchitectureComparison.encode(done))!!
    assertEquals(done, kept)
    val report = ArchitectureComparison.report(kept, LabRealProviders::schemaOf)
    assertTrue(report, report.contains("errores por causa: respuesta inválida 30"))
    assertTrue(report, report.contains("datos insuficientes"))
    assertTrue(report, report.contains("Sin evaluar"))
    assertFalse(report, report.contains("✓"))
  }

  @Test fun aRunSavedBeforeThisVersionIsKeptOnlyWithoutErrors() {
    val clean = """{"v":1,"kind":"quick","models":["a"],"answers":[{"case":0,"model":"a","choice":"timer","p":1,"c":1,"u":1,"s":1,"r":0,"ms":1,"req":1,"http":1,"tok":1,"notes":0}]}"""
    assertNotNull(ArchitectureComparison.decode(clean))
    assertNull(ArchitectureComparison.decode(clean.replace("\"timer\"", "null")))
  }

  // --- Calibración

  @Test fun calibrationNeedsEnoughSamplesAndOnlyRecommends() {
    val key = ThresholdCalibration.Key(ThresholdCalibration.Source.LAB, "m", "md-1",
      ThresholdCalibration.Evaluation.CATEGORY, Route.INSTO, ThresholdCalibration.Risk.LOW)
    val few = List(10) { ThresholdCalibration.Sample(key, .99, true) }
    assertTrue(ThresholdCalibration.recommend(few).all { it.recommended == null })
    // Right from .90 up, wrong below: the lowest threshold with precision ≥ .97 is .90.
    val samples = (0 until 60).map { i ->
      val score = .80 + (i % 20) / 100.0
      ThresholdCalibration.Sample(key, score, score >= .90)
    }
    val r = ThresholdCalibration.recommend(samples).single { it.key.destination == null }
    assertEquals(.90, r.recommended!!, 1e-9)
    assertEquals(.92, r.current, 1e-9)
    // Real and Lab samples are never mixed.
    val real = samples.map { it.copy(key = it.key.copy(source = ThresholdCalibration.Source.SHADOW)) }
    assertEquals(2, ThresholdCalibration.recommend(samples + real).count { it.key.destination == null })
    assertEquals(.95, ThresholdCalibration.current(key.copy(risk = ThresholdCalibration.Risk.HIGH)), 1e-9)
    assertEquals(ThresholdCalibration.Risk.HIGH, ThresholdCalibration.risk("message_send"))
  }

  @Test fun destinationsWithFewSamplesAreDecidedTogetherSinceThePolicyHasNoThresholdPerDestination() {
    fun key(route: Route) = ThresholdCalibration.Key(ThresholdCalibration.Source.LAB, "m", "clásico",
      ThresholdCalibration.Evaluation.CATEGORY, route, ThresholdCalibration.Risk.LOW)
    // 20 per destination: none reaches 40 alone; together (80) they do.
    val samples = listOf(Route.INSTO, Route.CHATGPT, Route.DOT, Route.NONE).flatMap { route ->
      (0 until 20).map { i -> val score = .80 + i / 100.0; ThresholdCalibration.Sample(key(route), score, score >= .88) }
    }
    val recommendations = ThresholdCalibration.recommend(samples)
    assertTrue(recommendations.filter { it.key.destination != null }.all { it.recommended == null })
    val pooled = recommendations.single { it.key.destination == null }
    assertEquals(80, pooled.samples)
    assertEquals(.88, pooled.recommended!!, 1e-9)
    val text = ThresholdCalibration.text(recommendations)
    assertTrue(text, text.contains("todos los destinos · riesgo bajo: 80 muestras"))
    assertTrue(text, text.contains("4 grupos por destino con menos de 40 muestras"))
    assertFalse(text, text.contains("· chatgpt ·"))
  }

  @Test fun theReportListsEachFailedPhraseWithTheRulesAndDimensionsThatDecidedIt() = runBlocking {
    val cases = ArchitectureComparison.Kind.QUICK.cases
    val target = cases.first { it.group == Group.DELEGATED }
    val dims = com.example.phone.DecisionDimensions(mapOf("doto" to .4, "telefono" to .6), mapOf("otro" to .9),
      request = .9, prohibition = .01, condition = .7, compound = .02, needsContext = .03)
    val multi = Model("Gemini Decision 2 · multidimensional experimental") { text ->
      if (text == target.text) Classified(SemanticDecision(ExternalChoices.UNSUPPORTED, .7, .7, .3, .7, dimensions = dims),
        notes = listOf("condición pendiente"))
      else exact("x").classify(text)
    }
    val models = listOf(exact("Gemini Decision 2 · clásica"), multi)
    val done = ArchitectureComparison(models).run(ArchitectureComparison.start(ArchitectureComparison.Kind.QUICK, models))
    val kept = ArchitectureComparison.decode(ArchitectureComparison.encode(done))!!
    assertEquals(done, kept)
    val report = ArchitectureComparison.report(kept, LabRealProviders::schemaOf)
    assertTrue(report, report.contains("multidimensional experimental · reglas de la política: condición pendiente 1 (1 incorrectas)"))
    assertTrue(report, report.contains("multidimensional experimental · frases falladas (1):"))
    assertTrue(report, report.contains("«${target.text}» (${Group.DELEGATED.label}) · esperada ${target.choice} · obtuvo ${ExternalChoices.UNSUPPORTED}"))
    assertTrue(report, report.contains("regla: condición pendiente · destino doto .40 · acción otro .90 · pedido .90 · prohibición .01 · condición .70"))
    assertFalse(report, report.contains("clásica · frases falladas"))
  }

  @Test fun acceptanceNeedsRealReviewedDataAndNoWorseSafety() {
    val classic = DecisionsModelComparison.summary("c", emptyList())
    val multi = classic.copy(model = "m")
    assertFalse(AcceptanceCriteria.evaluate(classic, multi, reviewed = 20, classicRight = 5, multiRight = 15).recommend)
    assertTrue(AcceptanceCriteria.evaluate(classic, multi, reviewed = 120, classicRight = 50, multiRight = 70).recommend)
    val unsafe = multi.copy(negationFalsePositives = 1)
    val verdict = AcceptanceCriteria.evaluate(classic, unsafe, reviewed = 120, classicRight = 50, multiRight = 70)
    assertFalse(verdict.recommend)
    assertNotNull(verdict.checks.firstOrNull { !it.passed && it.name.startsWith("Negaciones") })
  }

  @Test fun theDisclosureSaysWhatIsSentBeforeAnything() {
    val text = LabRealProviders.architectureDisclosure(ArchitectureComparison.Kind.FULL, includeDecision1 = false)
    assertTrue(text, text.contains("${300 * 2} pedidos"))
    assertTrue(LabRealProviders.architectureDisclosure(ArchitectureComparison.Kind.QUICK, true).contains("${30 * 3} pedidos"))
  }
}
