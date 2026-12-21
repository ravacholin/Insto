package com.example.lab

import com.example.ai.AiFunction
import com.example.ai.AiModelCatalog
import com.example.ai.AiModelCenter
import com.example.ai.AiModelPlanner
import com.example.ai.AiReasoning
import com.example.phone.DecisionException
import com.example.phone.GeminiFailureKind
import com.example.phone.InterpretationRequest
import com.example.phone.InterpretationResult
import com.example.phone.PhoneCommand
import java.util.Calendar
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** «Comparación de extracción»: Helium and 3.5 Flash-Lite on the same phrases and context, with scripted extractors. */
class ExtractionModelComparisonTest {
  @Before fun setUp() = AiModelCenter.resetForTest()
  @After fun tearDown() = AiModelCenter.resetForTest()

  private fun torch() = listOf<PhoneCommand>(PhoneCommand.Torch(true))

  @Test fun percentilesUseTheNearestRank() {
    assertNull(ExtractionModelComparison.percentile(emptyList(), 50))
    val values = (1L..20L).map { it * 10 }
    assertEquals(100L, ExtractionModelComparison.percentile(values, 50))
    assertEquals(190L, ExtractionModelComparison.percentile(values, 95))
    assertEquals(7L, ExtractionModelComparison.percentile(listOf(7L), 95))
  }

  @Test fun bothModelsGetTheSameRequestsAndTheSummaryCountsEachOutcome() = runBlocking {
    var time = 0L
    val seen = HashMap<String, MutableList<Pair<String, Long>>>()
    fun model(name: String, latency: Long, answer: (Int) -> InterpretationResult) = run {
      var i = 0
      ExtractionModelComparison.Model(name) { request: InterpretationRequest ->
        seen.getOrPut(name) { mutableListOf() } += request.text to request.now.timeInMillis
        time += latency
        answer(i++)
      }
    }
    val cases = listOf(
      ExtractionModelComparison.Case("prendé la linterna", torch()),
      ExtractionModelComparison.Case("necesito luz acá", torch()),
      ExtractionModelComparison.Case("otra luz", torch()),
    )
    val fast = model("A", 100) { InterpretationResult.Plan(torch()) }
    val mixed = model("B", 300) { i -> when (i) {
      0 -> InterpretationResult.Plan(torch())
      1 -> throw DecisionException("Respuesta inválida", GeminiFailureKind.INVALID_RESPONSE)
      else -> throw DecisionException("cuota", GeminiFailureKind.QUOTA)
    } }
    val slept = ArrayList<Long>()
    val summaries = ExtractionModelComparison(listOf(fast, mixed), clock = { time },
      sleep = { slept += it; time += it }, spacingMillis = 1_000).run(cases)
    // The same phrases, in the same order, with the same context for both models.
    assertEquals(seen.getValue("A"), seen.getValue("B"))
    assertEquals(ExtractionModelComparison.now().timeInMillis, seen.getValue("A").first().second)
    val (a, b) = summaries
    assertEquals(3, a.cases); assertEquals(3, a.correct); assertEquals(3, a.valid); assertEquals(0, a.errors)
    assertEquals(300L, a.totalMillis); assertEquals(100L, a.p50Millis); assertEquals(100L, a.p95Millis)
    assertEquals(1, b.correct); assertEquals(1, b.valid); assertEquals(1, b.invalid); assertEquals(1, b.errors)
    assertEquals(900L, b.totalMillis)
    // Requests are spaced: never two inside [spacingMillis].
    assertTrue(slept.isNotEmpty())
    val report = ExtractionModelComparison.report(summaries)
    assertTrue(report.contains("P50") && report.contains("P95") && report.contains("tokens"))
    assertFalse(report.contains("prendé"))
  }

  @Test fun theCorpusDecodesAndHasComplexRequests() {
    val corpus = ExtractionModelComparison.CORPUS
    assertEquals(24, corpus.size)
    assertTrue(corpus.all { it.expected.isNotEmpty() })
    assertEquals(2, corpus.count { it.expected.size > 1 })
    // Same commands, letter case aside: «Fideos» and «fideos» are the same label.
    assertTrue(ExtractionModelComparison.same(listOf(PhoneCommand.Timer(30, "fideos")), listOf(PhoneCommand.Timer(30, "Fideos"))))
    assertFalse(ExtractionModelComparison.same(listOf(PhoneCommand.Timer(30)), listOf(PhoneCommand.Timer(60))))
    assertEquals(Calendar.DECEMBER, ExtractionModelComparison.now().get(Calendar.MONTH))
  }

  @Test fun eachSideIsPinnedToOneModelWithoutFallback() {
    val helium = LabRealProviders.pinnedExtraction(AiModelCatalog.HELIUM, AiReasoning.HIGH)
    listOf(AiFunction.EXTRACTION, AiFunction.COMPLEX).forEach { function ->
      val plan = AiModelPlanner.plan(function, helium)
      assertEquals(listOf("gemini-helium"), plan.models())
      assertEquals(AiReasoning.HIGH, plan.steps.single().reasoning)
    }
    val lite = LabRealProviders.pinnedExtraction(AiModelCatalog.FLASH_LITE_35, AiReasoning.MINIMAL)
    assertEquals(listOf("gemini-3.5-flash-lite"), AiModelPlanner.plan(AiFunction.EXTRACTION, lite).models())
    assertEquals(listOf(AiModelCatalog.FLASH_LITE_35, AiModelCatalog.HELIUM), LabRealProviders.EXTRACTION_MODELS)
    assertTrue(LabRealProviders.extractionDisclosure(AiReasoning.MINIMAL).contains("48 pedidos"))
  }
}
