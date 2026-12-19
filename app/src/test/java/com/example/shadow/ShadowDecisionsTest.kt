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
import kotlinx.coroutines.launch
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
    @Volatile var gen = 0L
    override fun clear() { synchronized(this) { gen++; records.clear(); today = ShadowDay(today.day) } }
    override fun generation() = gen
    override fun settle(generation: Long, day: String, reserved: Int, tokens: Int, record: ShadowRecord?) = synchronized(this) {
      if (generation != gen) return@synchronized false
      if (today.day == day) today = today.copy(tokens = maxOf(0, today.tokens - reserved + tokens))
      record?.let { records += it }
      true
    }
  }

  private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
  private val now = 1_800_000_000_000L
  private val on = ShadowSettings().started(now)

  @Before fun setUp() { AiModelCenter.resetForTest(); ShadowDecisions.runner = null }
  @After fun tearDown() { ShadowDecisions.runner = null; AiModelCenter.resetForTest(); scope.cancel() }

  private fun answer(choice: String, notes: List<String> = emptyList()) = DecisionsAnswer(
    SemanticDecision(choice, .97, .97, .96, .96), "gemini-decision-2", fallback = null, requests = 1, millis = 5,
    notes = notes)

  private fun runner(ledger: ShadowLedger, roll: Int = 0, online: Boolean = true, maxConcurrent: Int = 1,
    day: () -> String = { "2026-12-17" }, yieldToInteractive: suspend () -> Boolean = { true },
    classify: suspend (String) -> DecisionsAnswer) =
    ShadowRunner(ledger, scope, { online }, classify, clock = { now }, roll = { roll }, today = { day() },
      maxConcurrent = maxConcurrent, yieldToInteractive = yieldToInteractive)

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

  @Test fun theModeEndsByItselfWhenItsDurationIsOver() = runBlocking {
    val ledger = MemoryLedger(on)
    ShadowRunner(ledger, scope, { true }, { answer("torch_on") }, clock = { now + 3 * ShadowSettings.DAY_MILLIS },
      roll = { 0 }, today = { "2026-12-20" })
      .offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    // Decided off the caller's thread: it may read and write the settings.
    withTimeout(5_000) { while (ledger.settings.enabled) yield() }
    assertFalse(ledger.settings.enabled)
    assertTrue(ledger.records.isEmpty())
  }

  @Test fun theDailyLimitHoldsUnderConcurrentOffers() = runBlocking {
    val ledger = MemoryLedger(on.copy(dailyMax = 10, dailyTokens = 50_000))
    val shadow = runner(ledger, maxConcurrent = 40) { answer("torch_on") }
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

  // --- Límites, borrado, medianoche y apagado (consolidación de Decisions 2)

  /** Concurrent comparisons reserve their tokens before the call: together they can never pass the daily budget. */
  @Test fun concurrentComparisonsCannotPassTheTokenBudget() = runBlocking {
    val ledger = MemoryLedger(on.copy(dailyMax = 100, dailyTokens = 5_000))
    val release = CompletableDeferred<Unit>()
    val asked = AtomicInteger()
    val shadow = runner(ledger, maxConcurrent = 40) { asked.incrementAndGet(); release.await(); answer("torch_on") }
    (1..40).map { Thread { shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null) } }
      .onEach(Thread::start).forEach(Thread::join)
    Thread.sleep(100)
    // 5 000 tokens hold three reservations of 1 500: the fourth would not fit.
    assertEquals(5_000 / ShadowRunner.DEFAULT_RESERVE, asked.get())
    assertTrue(ledger.today.tokens <= 5_000)
    release.complete(Unit)
    settle(ledger, asked.get())
  }

  /** At most one comparison at a time by default: another offer is skipped, never queued. */
  @Test fun onlyOneComparisonRunsAtATime() = runBlocking {
    val ledger = MemoryLedger(on)
    val release = CompletableDeferred<Unit>()
    val asked = AtomicInteger()
    val shadow = runner(ledger) { asked.incrementAndGet(); release.await(); answer("torch_on") }
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { while (asked.get() == 0) yield() }
    shadow.offer(InterpretationRequest("apagá la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { while (shadow.skipped[ShadowSkip.BUSY] == null) yield() }
    release.complete(Unit)
    settle(ledger, 1)
    assertEquals(1, asked.get())
    assertEquals(1, ledger.today.runs)
  }

  /** A comparison that answers after the records were deleted never brings its result back. */
  @Test fun aLateResultNeverReappearsAfterClearing() = runBlocking {
    val ledger = MemoryLedger(on)
    val release = CompletableDeferred<Unit>()
    val asked = AtomicInteger()
    val shadow = runner(ledger) { asked.incrementAndGet(); release.await(); answer("torch_off") }
    ShadowDecisions.runner = null // the store is cleared directly, as if the runner had not cancelled it in time
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { while (asked.get() == 0) yield() }
    ledger.clear()
    release.complete(Unit)
    Thread.sleep(100)
    assertTrue(ledger.records.isEmpty())
    assertEquals(0, ledger.today.tokens)
  }

  /** Clearing through the shadow entry point also cancels what is in flight. */
  @Test fun clearingCancelsTheComparisonInFlight() = runBlocking {
    val ledger = MemoryLedger(on)
    val started = CompletableDeferred<Unit>()
    val finished = AtomicInteger()
    val shadow = runner(ledger) { started.complete(Unit); kotlinx.coroutines.delay(10_000); finished.incrementAndGet(); answer("x") }
    ShadowDecisions.runner = shadow
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { started.await() }
    ShadowDecisions.clear(ledger)
    Thread.sleep(100)
    assertEquals(0, finished.get())
    assertTrue(ledger.records.isEmpty())
  }

  /** Turning the mode off stops the comparisons in flight; nothing is recorded afterwards. */
  @Test fun turningItOffStopsWhatIsInFlight() = runBlocking {
    val ledger = MemoryLedger(on)
    val started = CompletableDeferred<Unit>()
    val finished = AtomicInteger()
    val shadow = runner(ledger) { started.complete(Unit); kotlinx.coroutines.delay(10_000); finished.incrementAndGet(); answer("x") }
    ShadowDecisions.runner = shadow
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { started.await() }
    ShadowDecisions.save(ledger, ledger.settings.copy(enabled = false))
    Thread.sleep(100)
    assertEquals(0, finished.get())
    assertTrue(ledger.records.isEmpty())
    // Waiting for an interactive request when it was turned off: nothing is sent, and the reservation goes back.
    val gate = CompletableDeferred<Unit>()
    val asked = AtomicInteger()
    ledger.settings = on
    val waiting = runner(ledger, yieldToInteractive = { gate.await(); true }) { asked.incrementAndGet(); answer("x") }
    val before = ledger.today.tokens
    waiting.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { while (ledger.today.tokens == before) yield() }
    ledger.settings = ledger.settings.copy(enabled = false)
    gate.complete(Unit)
    withTimeout(5_000) { while (ledger.today.tokens != before) yield() }
    assertEquals(0, asked.get())
  }

  /** A comparison begun before midnight settles nothing on the next day's budget. */
  @Test fun aComparisonAcrossMidnightNeverTouchesTheNextDay() = runBlocking {
    val ledger = MemoryLedger(on)
    var day = "2026-12-17"
    val release = CompletableDeferred<Unit>()
    val asked = AtomicInteger()
    val shadow = runner(ledger, day = { day }) { asked.incrementAndGet(); release.await(); answer("torch_on") }
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { while (asked.get() == 0) yield() }
    // Midnight: the new day starts empty.
    day = "2026-12-18"
    ledger.today = ShadowDay(day)
    release.complete(Unit)
    settle(ledger, 1)
    assertEquals(ShadowDay("2026-12-18"), ledger.today)
  }

  /** Each side keeps the model and the architecture that answered it; a different model is said, never hidden. */
  @Test fun eachSideKeepsItsModelAndArchitecture() = runBlocking {
    val ledger = MemoryLedger(on)
    val decision1 = SemanticDecision("torch_on", .99, .99, .99, .99, model = "gemini-decision-1")
    runner(ledger) { answer("torch_on").copy(architecture = DecisionsArchitecture.MULTIDIMENSIONAL) }
      .offer(InterpretationRequest("prendé la linterna"), decision1, AiModelConfig(), null)
    settle(ledger, 1)
    val record = ledger.records.single()
    assertEquals("gemini-decision-1", record.classic.model)
    assertEquals("CLASSIC", record.classic.architecture)
    assertEquals("gemini-decision-2", record.multi!!.model)
    assertEquals("MULTIDIMENSIONAL", record.multi!!.architecture)
    assertEquals(false, record.sameModel)
    val report = ShadowReport.text(ledger.records, on)
    assertTrue(report, report.contains("modelos distintos 1 (cambian modelo y arquitectura a la vez)"))
    assertEquals(ledger.records, ShadowRecords.decode(ShadowRecords.encode(ledger.records)))
    // A record written before the models were kept says nothing: unknown, never assumed equal.
    val old = record.copy(classic = record.classic.copy(model = null, architecture = null))
    assertNull(old.sameModel)
  }

  /** The shadow's own request waits while an interactive request asks a provider. */
  @Test fun anInteractiveRequestGoesFirst() = runBlocking {
    val ledger = MemoryLedger(on)
    val asked = AtomicInteger()
    val interactive = CompletableDeferred<Unit>()
    val running = CompletableDeferred<Unit>()
    val main = scope.launch { com.example.ai.InteractivePriority.interactive { running.complete(Unit); interactive.await() } }
    running.await()
    ShadowRunner(ledger, scope, { true }, { asked.incrementAndGet(); answer("torch_on") }, clock = { now },
      roll = { 0 }, today = { "2026-12-17" }).offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    Thread.sleep(100)
    assertEquals(0, asked.get())
    interactive.complete(Unit)
    main.join()
    settle(ledger, 1)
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

  /** An interactive request still in progress when the wait runs out: the comparison is skipped and costs nothing. */
  @Test fun aWaitThatRunsOutWithAnInteractiveRequestSkipsTheComparison() = runBlocking {
    val ledger = MemoryLedger(on)
    val asked = AtomicInteger()
    val before = ledger.today.tokens
    val shadow = runner(ledger, yieldToInteractive = { false }) { asked.incrementAndGet(); answer("x") }
    shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
    withTimeout(5_000) { while (shadow.skipped[ShadowSkip.INTERACTIVE] == null) yield() }
    withTimeout(5_000) { while (ledger.today.tokens != before) yield() }
    assertEquals(0, asked.get())
    assertTrue(ledger.records.isEmpty())
  }

  /** An interactive request that began after the wait: the transport refuses the shadow's call before it leaves. */
  @Test fun aCallRefusedForAnInteractiveRequestRecordsNothing() = runBlocking {
    val ledger = MemoryLedger(on)
    val before = ledger.today.tokens
    val shadow = runner(ledger) { com.example.ai.InteractivePriority.admitBackground(0); answer("x") }
    val gate = CompletableDeferred<Unit>()
    val interactive = scope.launch { com.example.ai.InteractivePriority.interactive { gate.await() } }
    withTimeout(5_000) { while (com.example.ai.InteractivePriority.inFlight == 0) yield() }
    try {
      shadow.offer(InterpretationRequest("prendé la linterna"), classic, AiModelConfig(), null)
      withTimeout(5_000) { while (shadow.skipped[ShadowSkip.INTERACTIVE] == null) yield() }
      withTimeout(5_000) { while (ledger.today.tokens != before) yield() }
      assertTrue(ledger.records.isEmpty())
    } finally {
      gate.complete(Unit)
      interactive.join()
    }
  }
}
