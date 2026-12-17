package com.example.lab

import com.example.lab.DecisionsModelComparison.Classified
import com.example.lab.DecisionsModelComparison.Group
import com.example.lab.DecisionsModelComparison.Model
import com.example.lab.DecisionsModelComparison.Route
import com.example.phone.CapabilityCatalog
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

  // --- Calibración

  @Test fun calibrationNeedsEnoughSamplesAndOnlyRecommends() {
    val key = ThresholdCalibration.Key(ThresholdCalibration.Source.LAB, "m", "md-1",
      ThresholdCalibration.Evaluation.CATEGORY, Route.INSTO, ThresholdCalibration.Risk.LOW)
    val few = List(10) { ThresholdCalibration.Sample(key, .99, true) }
    assertNull(ThresholdCalibration.recommend(few).single().recommended)
    // Right from .90 up, wrong below: the lowest threshold with precision ≥ .97 is .90.
    val samples = (0 until 60).map { i ->
      val score = .80 + (i % 20) / 100.0
      ThresholdCalibration.Sample(key, score, score >= .90)
    }
    val r = ThresholdCalibration.recommend(samples).single()
    assertEquals(.90, r.recommended!!, 1e-9)
    assertEquals(.92, r.current, 1e-9)
    // Real and Lab samples are never mixed.
    val real = samples.map { it.copy(key = it.key.copy(source = ThresholdCalibration.Source.SHADOW)) }
    assertEquals(2, ThresholdCalibration.recommend(samples + real).size)
    assertEquals(.95, ThresholdCalibration.current(key.copy(risk = ThresholdCalibration.Risk.HIGH)), 1e-9)
    assertEquals(ThresholdCalibration.Risk.HIGH, ThresholdCalibration.risk("message_send"))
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
