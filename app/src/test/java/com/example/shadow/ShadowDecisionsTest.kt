package com.example.shadow

import com.example.ai.AiModelCenter
import com.example.ai.AiModelConfig
import com.example.ai.AiProfile
import com.example.ai.DecisionsArchitecture
import com.example.phone.DecisionsAnswer
import com.example.phone.DecisionClassifier
import com.example.phone.GeminiCoordinator
import com.example.phone.HybridPhoneRouter
import com.example.phone.InterpretationRequest
import com.example.phone.PhoneRoute
import com.example.phone.SemanticDecision
import com.example.phone.Simulation
import com.example.phone.StructuredCommandExtractor
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** PR 4 of Gemini Decision 2: the shadow mode is off by default, isolated, bounded and never on the main path. */
class ShadowDecisionsTest {
  private class MemoryLedger(var settings: ShadowSettings = ShadowSettings()) : ShadowLedger {
    var today = ShadowDay("2026-12-17")
    val records = CopyOnWriteArrayList<ShadowRecord>()
    override fun settings() = settings
    override fun saveSettings(settings: ShadowSettings) { this.settings = settings }
    override fun day(day: String) = if (today.day == day) today else ShadowDay(day)
    override fun saveDay(day: ShadowDay) { today = day }
    override fun records() = records.toList()
    override fun add(record: ShadowRecord) { records += record }
    override fun review(id: String, verdict: ShadowVerdict?) {
      records.replaceAll { if (it.id == id) it.copy(verdict = verdict) else it }
    }
    override fun clear() { records.clear(); today = ShadowDay(today.day) }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val now = 1_800_000_000_000L
  private val on = ShadowSettings().started(now)

  @Before fun setUp() { AiModelCenter.resetForTest(); ShadowDecisions.runner = null }
  @After fun tearDown() { ShadowDecisions.runner = null; AiModelCenter.resetForTest(); scope.cancel() }

  private fun answer(choice: String, notes: List<String> = emptyList()) = DecisionsAnswer(
    SemanticDecision(choice, .97, .97, .96, .96), "gemini-decision-2", fallback = null, requests = 1, millis = 5,
    notes = notes)

  private fun runner(ledger: ShadowLedger, roll: Int = 0, online: Boolean = true,
    classify: suspend (String) -> DecisionsAnswer) =
    ShadowRunner(ledger, scope, { online }, classify, clock = { now }, roll = { roll }, today = { "2026-12-17" })

  private val classic = SemanticDecision("torch_on", .99, .99, .99, .99)

  private suspend fun settle(ledger: MemoryLedger, count: Int) =
    withTimeout(5_000) { while (ledger.records.size < count) yield() }

  // --- Ajustes

  @Test fun offByDefaultWithTheBriefsDefaultsAndAnEnd() {
    val s = ShadowSettings()
    assertFalse(s.enabled)
    assertEquals(listOf(25, 30, 3), listOf(s.ratePercent, s.dailyMax, s.days))
    assertEquals(listOf(10, 25, 50, 100), ShadowSettings.RATES)
    assertEquals(listOf(1, 3, 7), ShadowSettings.DAYS)
    assertFalse(on.expired(now + 3 * ShadowSettings.DAY_MILLIS - 1))
    assertTrue(on.expired(now + 3 * ShadowSettings.DAY_MILLIS))
    assertEquals(on, ShadowSettings.decode(ShadowSettings.encode(on)))
    assertEquals(ShadowSettings(), ShadowSettings.decode("{roto"))
    assertEquals(ShadowSettings(), ShadowSettings.decode(null))
  }

  // --- Compuerta

  @Test fun everySkipReasonIsChecked() {
    val request = ShadowRequest("prendé la linterna", localOnly = false, multidimensional = false, cancelled = false,
      online = true, simulation = false, hasSourceContext = false)
    val day = ShadowDay("d")
    fun skip(s: ShadowSettings = on, d: ShadowDay = day, r: ShadowRequest = request, roll: Int = 0, at: Long = now) =
      ShadowGate.skip(s, d, r, at, roll)
    assertNull(skip())
    assertEquals(ShadowSkip.OFF, skip(ShadowSettings()))
    assertEquals(ShadowSkip.EXPIRED, skip(at = now + 7 * ShadowSettings.DAY_MILLIS))
    assertEquals(ShadowSkip.SIMULATION, skip(r = request.copy(simulation = true)))
    assertEquals(ShadowSkip.LOCAL_ONLY, skip(r = request.copy(localOnly = true)))
    assertEquals(ShadowSkip.MULTIDIMENSIONAL, skip(r = request.copy(multidimensional = true)))
    assertEquals(ShadowSkip.CANCELLED, skip(r = request.copy(cancelled = true)))
    assertEquals(ShadowSkip.OFFLINE, skip(r = request.copy(online = false)))
    assertEquals(ShadowSkip.DAILY_LIMIT, skip(d = day.copy(runs = 30)))
    assertEquals(ShadowSkip.TOKEN_LIMIT, skip(d = day.copy(tokens = 20_000)))
    assertEquals(ShadowSkip.SENSITIVE, skip(r = request.copy(hasSourceContext = true)))
    assertEquals(ShadowSkip.SENSITIVE, skip(r = request.copy(text = "mi clave es 1234")))
    assertEquals(ShadowSkip.SAMPLED_OUT, skip(roll = 25))
    assertNull(skip(roll = 24))
  }

  @Test fun sensitiveRequestsAreNeverSent() {
    listOf("mandale un mensaje a Juan", "mi DNI es 30.123.456", "escribile a ana@example.com",
      "transferí 5000 a mi CBU", "¿qué me dio el análisis de sangre?", """{"turn":"y eso?"}""")
      .forEach { assertTrue(it, ShadowSensitivity.isSensitive(it)) }
    listOf("prendé la linterna", "explicame la fotosíntesis", "poné un temporizador de diez minutos")
      .forEach { assertFalse(it, ShadowSensitivity.isSensitive(it)) }
  }

  // --- Ejecución

  @Test fun aComparisonRunsAfterTheStageIsolatedAndRecordsNoTextByDefault() = runBlocking {
    val ledger = MemoryLedger(on)
    val inSimulation = CompletableDeferred<Boolean>()
    val stage = Job()
    val shadow = runner(ledger) { inSimulation.complete(Simulation.running); answer("torch_off") }
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), stage)
    yield()
    assertTrue("nothing before the main stage ends", ledger.records.isEmpty() && ledger.today.runs == 0)
    stage.complete()
    settle(ledger, 1)
    assertTrue(inSimulation.await())
    val record = ledger.records.single()
    assertTrue(record.discrepancy)
    assertNull(record.text)
    assertEquals(1, ledger.today.runs)
  }

  @Test fun theTextOfADiscrepancyIsKeptOnlyWithConsent() = runBlocking {
    val ledger = MemoryLedger(on.copy(keepText = true))
    runner(ledger) { answer("torch_off") }.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    runner(ledger) { answer("torch_on") }.offer(InterpretationRequest("prendé la linterna ya"), classic, AiModelConfig(), null)
    settle(ledger, 2)
    assertEquals("prendé la linterna", ledger.records.single { it.discrepancy }.text)
    assertNull(ledger.records.single { it.agrees }.text)
  }

  @Test fun aCancelledRequestLocalOnlyOrAnOffTimeIsNeverCompared() = runBlocking {
    val calls = AtomicInteger()
    val ledger = MemoryLedger(on)
    val shadow = runner(ledger) { calls.incrementAndGet(); answer("torch_on") }
    val cancelled = Job().apply { cancel() }
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), cancelled)
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(AiProfile.LOCAL_ONLY, explicit = true), null)
    shadow.offer(InterpretationRequest("prendé la linterna"), classic,
      AiModelConfig().withArchitecture(DecisionsArchitecture.MULTIDIMENSIONAL), null)
    runner(ledger, online = false) { calls.incrementAndGet(); answer("x") }
      .offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    Thread.sleep(50)
    assertEquals(0, calls.get())
    assertEquals(3, shadow.skipped.values.sum())
  }

  @Test fun theModeEndsByItselfWhenItsDurationIsOver() {
    val ledger = MemoryLedger(on)
    ShadowRunner(ledger, scope, { true }, { answer("torch_on") }, clock = { now + 3 * ShadowSettings.DAY_MILLIS },
      roll = { 0 }, today = { "2026-12-20" })
      .offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    assertFalse(ledger.settings.enabled)
    assertTrue(ledger.records.isEmpty())
  }

  @Test fun theDailyLimitHoldsUnderConcurrentOffers() = runBlocking {
    val ledger = MemoryLedger(on.copy(dailyMax = 10))
    val shadow = runner(ledger) { answer("torch_on") }
    (1..40).map { Thread { shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null) } }
      .onEach(Thread::start).forEach(Thread::join)
    settle(ledger, 10)
    Thread.sleep(50)
    assertEquals(10, ledger.records.size)
    assertEquals(10, ledger.today.runs)
  }

  @Test fun theMainPathNeverWaitsForTheShadowAndTheLabNeverOffers() = runBlocking {
    val ledger = MemoryLedger(on)
    val release = CompletableDeferred<Unit>()
    val asked = AtomicInteger()
    ShadowDecisions.runner = runner(ledger) { asked.incrementAndGet(); release.await(); answer("torch_off") }
    val router = HybridPhoneRouter({ true }, DecisionClassifier { SemanticDecision("torch_on", .99, .99, .99, .99) })
    val coordinator = GeminiCoordinator(router, StructuredCommandExtractor { error("No extraction") })
    // The main result arrives while the shadow comparison is still blocked.
    val result = withTimeout(5_000) { coordinator.interpret(InterpretationRequest("necesito luz acá"), PhoneRoute.Instinct) }
    assertTrue(result.toString(), result is com.example.phone.InterpretationResult.Direct ||
      result is com.example.phone.InterpretationResult.Plan)
    withTimeout(5_000) { while (asked.get() == 0) yield() }
    release.complete(Unit)
    settle(ledger, 1)
    // Inside a simulation (the Lab) nothing is offered.
    Simulation.run { coordinator.interpret(InterpretationRequest("necesito luz acá"), PhoneRoute.Instinct) }
    Thread.sleep(50)
    assertEquals(1, asked.get())
  }

  // --- Informe

  @Test fun theReportIsRealDataWithoutPhrasesUnlessAskedAndSafeAsCsv() {
    val side = { c: String -> ShadowSide(c, .9, .9, .9) }
    val records = listOf(
      ShadowRecord("a", now, "m", side("torch_on"), side("torch_on"), 100, 50),
      ShadowRecord("b", now, "m", side("torch_on"), side("unsupported"), 200, 60, text = "=HYPERLINK(\"x\")",
        verdict = ShadowVerdict.MULTI),
      ShadowRecord("c", now, "m", side("timer"), null, 10, 0, error = "TIMEOUT"),
    )
    val s = ShadowReport.summary(records)
    assertEquals(listOf(3, 1, 1, 1), listOf(s.comparisons, s.errors, s.agreements, s.discrepancies))
    assertEquals(1, s.multiRight)
    assertFalse(ShadowReport.text(records, on).contains("HYPERLINK"))
    assertTrue(ShadowReport.text(records, on, includeText = true).contains("HYPERLINK"))
    assertFalse(ShadowReport.json(records).contains("HYPERLINK"))
    assertTrue(ShadowReport.json(records).contains("\"real\": true"))
    val csv = ShadowReport.csv(records, includeText = true)
    assertTrue(csv, csv.contains("\"'=HYPERLINK"))
    assertEquals(records, ShadowRecords.decode(ShadowRecords.encode(records)))
  }

  @Test fun recordsAreBoundedAndExpire() {
    val side = ShadowSide("torch_on", 1.0, 1.0, 1.0)
    val many = (0 until 600).map { ShadowRecord("$it", now + it, "m", side, side, 1, 1) }
    assertEquals(ShadowRecords.MAX, ShadowRecords.retain(many, now + 600).size)
    assertTrue(ShadowRecords.retain(many, now + ShadowRecords.RETENTION_MILLIS + 1_000).isEmpty())
  }
}
