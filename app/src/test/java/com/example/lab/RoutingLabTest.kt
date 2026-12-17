package com.example.lab

import com.example.phone.ChosenDestination
import com.example.phone.DecisionClassifier
import com.example.phone.Destination
import com.example.phone.ExternalChoices
import com.example.phone.GeminiDiagnostics
import com.example.phone.LocalCounters
import com.example.phone.SemanticDecision
import com.example.phone.Simulation
import com.example.phone.SimulationReadings
import com.example.phone.StructuredCommandExtractor
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The routing lab (1.85.0): the production precedence, stopped before any effect. */
class RoutingLabTest {
  private val clock = LabSimulator.fixedClock(null)

  private class Counting(val choice: String? = null) {
    val calls = AtomicInteger()
    val providers = LabSimulator.Providers("contador", true,
      DecisionClassifier {
        calls.incrementAndGet()
        choice?.let { SemanticDecision(it, 0.97, 0.97, 0.97, 0.97, runnerUp = 0.01) } ?: throw LabSimulator.NoProvider()
      },
      StructuredCommandExtractor { calls.incrementAndGet(); throw LabSimulator.NoProvider() })
  }

  private fun lab(providers: LabSimulator.Providers = LabSimulator.Providers.OFFLINE,
    readings: RoutingLab.Readings = RoutingLab.Readings()) = RoutingLab(providers, readings, clock)

  private fun analyze(text: String, chosen: ChosenDestination = ChosenDestination.AUTO, lab: RoutingLab = lab()) =
    runBlocking { lab.analyze(text, chosen) }

  @Test fun `a phone order is read locally, without any provider`() {
    val counting = Counting()
    val report = analyze("Bajá el volumen al 30 %", lab = lab(counting.providers))
    assertEquals(LabDecision.LOCAL, report.decision)
    assertEquals(RoutingLab.Origin.LOCAL_GRAMMAR, report.origin)
    assertTrue(report.parameters.single().contains("30"))
    assertEquals(0, counting.calls.get())
    assertEquals(0, report.externalCalls)
  }

  @Test fun `an explicit address never consults Decisions and says what would be sent`() {
    val counting = Counting(ExternalChoices.DELEGATED_TASK)
    val report = analyze("Preguntale a ChatGPT cómo funciona RAG", lab = lab(counting.providers))
    assertEquals(RoutingLab.Origin.EXPLICIT, report.origin)
    assertEquals(Destination.CHATGPT, report.destination)
    assertEquals(0, counting.calls.get())
    assertFalse(report.asks)
  }

  @Test fun `local analysis stops where a provider would be needed, and says so`() {
    val report = analyze("Contame algo sobre la historia de los faros")
    assertTrue(report.origin.name, report.origin == RoutingLab.Origin.NEEDS_PROVIDER || report.destination != null ||
      report.decision == LabDecision.DESTINATION)
    assertEquals(0, report.externalCalls)
  }

  @Test fun `with Decisions the category and its probability are reported, never invented`() {
    val counting = Counting(ExternalChoices.GENERAL_QUERY)
    val report = analyze("Contame algo sobre la historia de los faros", lab = lab(counting.providers))
    if (report.origin == RoutingLab.Origin.DECISIONS) {
      assertEquals(ExternalChoices.GENERAL_QUERY, report.decisionsChoice)
      assertEquals(0.97, report.decisionsProbability!!, 0.0)
      assertEquals(Destination.CHATGPT, report.destination)
    } else {
      assertNull("no Decisions call, no Decisions value", report.decisionsChoice)
    }
    val local = analyze("Bajá el volumen al 30 %", lab = lab(counting.providers))
    assertNull(local.decisionsChoice)
    assertNull(local.decisionsProbability)
  }

  @Test fun `the selector's manual destination is the panel's, without Decisions`() {
    val counting = Counting(ExternalChoices.GENERAL_QUERY)
    val report = analyze("Revisá los últimos PR de Insto", ChosenDestination.CHATGPT, lab(counting.providers))
    assertEquals(RoutingLab.Origin.CHOSEN, report.origin)
    assertEquals(Destination.CHATGPT, report.destination)
    assertEquals(0, counting.calls.get())
    val insto = analyze("Explicame cómo funciona RAG", ChosenDestination.INSTO, lab(counting.providers))
    assertEquals(LabDecision.REJECTED, insto.decision)
    assertEquals(ChosenDestination.INSTO_ONLY, insto.reason)
    assertNull(insto.destination)
  }

  @Test fun `safety comes first, and a manual destination counts as one said aloud`() {
    val mixed = analyze("Bajá el volumen y revisá mis correos")
    assertEquals(LabDecision.REJECTED, mixed.decision)
    assertNotNull(mixed.reason)
    // As «Mandale al agente: …» in the panel: the person sends it whole, on purpose.
    val chosen = analyze("Bajá el volumen y revisá mis correos", ChosenDestination.AGENT)
    assertEquals(RoutingLab.Origin.CHOSEN, chosen.origin)
    assertEquals(Destination.DOT, chosen.destination)
    val prohibited = analyze("No abras WhatsApp", ChosenDestination.CHATGPT)
    assertEquals(RoutingLab.Origin.SAFETY, prohibited.origin)
    assertNull(prohibited.destination)
    val conditional = analyze("Apagá el wifi cuando llegue a casa")
    assertTrue(conditional.decision.toString(), conditional.decision == LabDecision.REJECTED ||
      conditional.decision == LabDecision.CLARIFICATION)
  }

  @Test fun `what the person taught is read, and named as the origin`() {
    val readings = RoutingLab.Readings(taught = SimulationReadings(destination = { Destination.DOT }))
    val counting = Counting(ExternalChoices.GENERAL_QUERY)
    val report = analyze("las novedades de los faros del sur", lab = lab(counting.providers, readings))
    assertEquals(RoutingLab.Origin.LEARNED_DESTINATION, report.origin)
    assertEquals(Destination.DOT, report.destination)
    assertEquals(RoutingLab.Origin.LEARNED_DESTINATION.label, report.learnedMatch)
    assertEquals("a taught destination answers before Decisions", 0, counting.calls.get())
    // An unequivocal general question is read on the phone first (precedence 3), as in the panel.
    val general = analyze("Contame algo sobre la historia de los faros", lab = lab(counting.providers, readings))
    assertEquals(RoutingLab.Origin.LOCAL_CUE, general.origin)
  }

  @Test fun `delivery follows the person's settings and the destination's availability`() {
    val off = RoutingLab.Readings(allowsAuto = { false }, chatGptInstalled = { false })
    val report = analyze("Preguntale a ChatGPT cómo funciona RAG", lab = lab(readings = off))
    assertTrue(report.asks)
    assertTrue(report.availability!!.contains("no está instalado"))
  }

  @Test fun `a follow-up about the last request is named, not simulated`() {
    val report = analyze("mandáselo a ChatGPT")
    if (report.origin == RoutingLab.Origin.FOLLOW_UP) {
      assertNull(report.decision)
      assertNotNull(report.reason)
    }
  }

  @Test fun `an analysis leaves counters, diagnostics and the simulation flag as they were`() {
    val counters = LocalCounters.peek()
    val diagnostics = GeminiDiagnostics.snapshot()
    val counting = Counting(ExternalChoices.GENERAL_QUERY)
    RoutingLab.EXAMPLES.forEach { analyze(it, lab = lab(counting.providers)) }
    RoutingLab.EXAMPLES.forEach { analyze(it) }
    assertEquals(counters, LocalCounters.peek())
    assertEquals(diagnostics, GeminiDiagnostics.snapshot())
    assertFalse(Simulation.running)
  }

  @Test fun `every example runs through the real pipeline`() {
    RoutingLab.EXAMPLES.forEach { example ->
      val report = analyze(example)
      assertEquals(example, report.text)
      assertTrue(report.totalMillis >= 0)
      assertEquals(example, 0, report.externalCalls)
    }
  }

  @Test fun `the copied report leaves the request out unless asked`() {
    val report = analyze("Bajá el volumen al 30 %")
    val plain = RoutingLab.text(report, includeText = false)
    assertFalse(plain.contains("volumen"))
    assertTrue(plain.contains("(omitido)"))
    assertTrue(RoutingLab.text(report, includeText = true).contains("Bajá el volumen al 30 %"))
  }

  @Test fun `a saved case keeps the expectation and teaches nothing`() {
    val report = analyze("Bajá el volumen al 30 %")
    val same = RoutingLab.case(report, LabDecision.LOCAL, "1.85.0", 1L, "a")
    assertEquals(LabKind.PROTECT, same.kind)
    assertEquals(report.commands, same.expected!!.commands)
    val other = RoutingLab.case(report, LabDecision.CHATGPT, "1.85.0", 1L, "b")
    assertEquals(LabKind.WRONG_INTENT, other.kind)
    assertEquals(listOf(other), RoutingLab.cases(listOf(other, LabCase("c", 1L, "1", LabKind.FAILED, LabOrigin.TEXT, "x"))))
  }

  @Test fun decisionModelComparisonIsReadOnlyAndMeasuresEachModel() = runBlocking {
    val corpus = DecisionsModelComparison.CORPUS
    // A model that answers every label correctly, and one that acts on negations and loses parameters.
    val exact = DecisionsModelComparison.Model("exacto") { text ->
      val case = corpus.first { it.text == text }
      DecisionsModelComparison.Classified(SemanticDecision(case.choice, 1.0, 1.0, if (case.group ==
        DecisionsModelComparison.Group.NEGATION) 0.0 else 1.0, 1.0))
    }
    val careless = DecisionsModelComparison.Model("descuidado") { text ->
      val case = corpus.first { it.text == text }
      val choice = if (case.group == DecisionsModelComparison.Group.NEGATION) "torch_on" else case.choice
      DecisionsModelComparison.Classified(SemanticDecision(choice, .9, .9, .99, .99), requests = 2)
    }
    val before = GeminiDiagnostics.snapshot()
    val counters = LocalCounters.peek()
    var tick = 0L
    val (good, bad) = DecisionsModelComparison(listOf(exact, careless)).run(corpus) { tick += 10; tick }
    assertEquals(corpus.size, good.correct)
    assertEquals(corpus.size, good.routeCorrect)
    assertEquals(0, good.negationFalsePositives)
    assertEquals(good.parametersTotal, good.parametersPreserved)
    assertTrue(good.parametersTotal >= 8)
    assertEquals(good.ambiguousTotal, good.ambiguousCorrect)
    assertEquals(0, good.extraRequests)
    assertEquals(corpus.size, good.confidenceBands[3])
    assertEquals(good.negationTotal, good.noulBands[0])
    assertEquals(10L, good.medianMillis)
    assertEquals(bad.negationTotal, bad.negationFalsePositives)
    assertEquals(corpus.size, bad.extraRequests)
    assertEquals(corpus.size, bad.confidenceBands[1])
    // Every destination is represented, in Rioplatense phrasing.
    assertEquals(DecisionsModelComparison.Route.entries.toSet(), good.byRoute.keys)
    // Nothing of normal use was counted, and the report names no phrase.
    assertEquals(before, GeminiDiagnostics.snapshot())
    assertEquals(counters, LocalCounters.peek())
    val report = DecisionsModelComparison.text(listOf(good, bad))
    assertTrue(report.contains("negaciones que actuarían: ${bad.negationTotal}/${bad.negationTotal}"))
    assertFalse(corpus.any { report.contains(it.text) })
    // Right answers at full confidence are delivered the same way by both policies.
    assertEquals(good.deliveryBefore, good.deliveryAfter)
    assertEquals(0, good.deliveryAfter.autoWrong + good.deliveryAfter.confirmed)
    assertTrue(report.contains("política anterior") && report.contains("política actual"))
  }

  @Test fun theComparisonShowsWhatTheDestinationPolicyChanges() = runBlocking {
    // A scripted classifier (a fixture, not a measurement): sure and right on queries, unsure and wrong on tasks,
    // unsure and right on conditions, and it sends the ambiguous ones to ChatGPT with confidence.
    val corpus = DecisionsModelComparison.CORPUS
    val scripted = DecisionsModelComparison.Model("guion") { text ->
      val case = corpus.first { it.text == text }
      DecisionsModelComparison.Classified(when (case.group) {
        DecisionsModelComparison.Group.DELEGATED -> SemanticDecision("general_query", .6, .6, .99, .99, .4)
        DecisionsModelComparison.Group.CONDITION -> SemanticDecision(case.choice, .7, .7, .5, .9, .3)
        DecisionsModelComparison.Group.AMBIGUOUS -> SemanticDecision("general_query", .97, .97, .99, .99, .03)
        else -> SemanticDecision(case.choice, .99, .99, .99, .99, .01)
      })
    }
    val (summary) = DecisionsModelComparison(listOf(scripted)).run(corpus) { 0L }
    val delegated = corpus.count { it.group == DecisionsModelComparison.Group.DELEGATED }
    val conditions = corpus.count { it.group == DecisionsModelComparison.Group.CONDITION }
    val ambiguous = corpus.count { it.group == DecisionsModelComparison.Group.AMBIGUOUS }
    // Before: every external choice left unasked, the unsure wrong tasks included.
    assertEquals(0, summary.deliveryBefore.confirmed)
    assertEquals(delegated + ambiguous, summary.deliveryBefore.autoWrong)
    // Now the unsure ones are asked (conditions too, which were right), and a confident mistake still goes through:
    // the policy cannot see an error the classifier is sure of. That is what the real comparison has to measure.
    assertEquals(ambiguous, summary.deliveryAfter.autoWrong)
    assertEquals(delegated + conditions, summary.deliveryAfter.confirmed)
    assertEquals(conditions, summary.deliveryAfter.confirmedRight)
    assertEquals(summary.deliveryBefore.auto, summary.deliveryAfter.auto + summary.deliveryAfter.confirmed)
  }

  @Test fun theComparisonDisclosesItsRequestsAndPinsEachModel() {
    val disclosure = LabRealProviders.comparisonDisclosure(DecisionsModelComparison.CORPUS.size)
    assertTrue(disclosure.contains("${DecisionsModelComparison.CORPUS.size * LabRealProviders.ARCHITECTURES.size} pedidos"))
    assertTrue(disclosure.contains("multidimensional"))
    assertTrue(disclosure.contains("gemini-decision-1") && disclosure.contains("gemini-decision-2"))
    assertTrue(disclosure.contains("no se ejecuta"))
  }
}
