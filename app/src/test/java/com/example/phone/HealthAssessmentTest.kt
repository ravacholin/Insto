package com.example.phone

import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Centro de salud 1.103.0: conclusions from evidence, statistics by window and build, correlated incidents, report. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class HealthAssessmentTest {
  @get:Rule val folder = TemporaryFolder()
  private var now = 1_800_000_000_000L
  private val v1 = HealthRelease("1.102.0", 137, "aaa")
  private val v2 = HealthRelease("1.103.0", 138, "bbb")
  private val ids = listOf("media", "ai.gemini", "ai.groq_extraction", "ai.router", "instinct.poll", "instinct.channel", "spotify.catalog")
  private val file get() = File(folder.root, "health.json")

  private fun TestScope.engine(release: HealthRelease = v2, preflight: HealthCode = HealthCode.PREFLIGHT) =
    CapabilityHealthEngine(backgroundScope, HealthStore(file), ids.map { id -> HealthCheck(id) { HealthObservation(preflight) } },
      disk = StandardTestDispatcher(testScheduler), wallClock = { now }, release = release)

  private suspend fun CapabilityHealthEngine.use(id: String, code: HealthCode, ms: Long? = null, ref: String? = null) =
    record(id, HealthObservation(code, HealthEvidence.EXECUTION), ms, HealthStage.EXECUTION, ref)

  private fun CapabilityHealthEngine.verdict(id: String) = snapshots.value.diagnostics.getValue(id).assess(now)
  private fun CapabilityHealthEngine.overview() = snapshots.value.let { HealthOverview(it.diagnostics.values, now, it.episodes) }

  @Test fun aGoodConfigurationNeverHidesExecutionsThatKeepFailing() = runTest {
    val engine = engine()
    repeat(11) { engine.use("media", HealthCode.REJECTED); now += 60_000 }
    now += 60 * 60_000L // The evidence expired: before, this preflight said «disponible».
    engine.check("media", refresh = true)
    engine.invalidate(setOf("media"))
    engine.check("media", refresh = true)
    val seen = engine.verdict("media")
    assertEquals(HealthVerdict.FAILING, seen.verdict)
    assertEquals(HealthEvidence.EXECUTION, seen.evidence)
    assertTrue(seen.reason, "11 veces" in seen.reason)
    assertEquals(listOf("media"), engine.overview().issues.map(HealthIssue::id))
    assertEquals(HealthCode.PREFLIGHT, engine.snapshots.value.diagnostics.getValue("media").preflight)
  }

  @Test fun oneFailureIsNotANoticeAndARecoveryClosesTheIncident() = runTest {
    val engine = engine()
    engine.use("media", HealthCode.TIMEOUT)
    assertTrue(engine.overview().issues.isEmpty())
    assertEquals(listOf("media"), engine.overview().isolated.map(HealthDiagnostic::id))
    repeat(2) { now += 1_000; engine.use("media", HealthCode.TIMEOUT) }
    assertEquals(HealthVerdict.FAILING, engine.verdict("media").verdict)
    now += 5_000
    engine.use("media", HealthCode.VERIFIED, 80)
    assertEquals(HealthVerdict.VERIFIED, engine.verdict("media").verdict)
    assertEquals(listOf("media"), engine.overview().recovered.map(HealthDiagnostic::id))
    val episode = engine.snapshots.value.episodes.single()
    assertEquals(now, episode.resolvedAt)
    assertEquals(3L, episode.occurrences)
    assertEquals(1L, engine.snapshots.value.diagnostics.getValue("media").history.window(HealthHistory.HOUR, now).recoveries)
  }

  @Test fun evidenceExpiresIntoStaleAndNeverIntoUnverified() = runTest {
    val engine = engine()
    engine.use("media", HealthCode.VERIFIED)
    now += HealthHistory.DAY
    assertEquals(HealthVerdict.STALE, engine.verdict("media").verdict)
    assertEquals(HealthVerdict.UNKNOWN, HealthDiagnostic("ai.gemini").assess(now).verdict)
    repeat(3) { engine.use("media", HealthCode.TIMEOUT) }
    now += HealthAssessment.HOLD_MILLIS
    assertEquals(HealthVerdict.STALE, engine.verdict("media").verdict)
  }

  @Test fun refusalsCancellationsAndSkippedCallsAreNotFailures() = runTest {
    val engine = engine()
    engine.use("ai.gemini", HealthCode.VERIFIED, 700)
    listOf(HealthCode.SEMANTIC_REJECTION, HealthCode.CANCELLED, HealthCode.SUPERSEDED, HealthCode.CIRCUIT_OPEN,
      HealthCode.BUDGET_EXHAUSTED).forEach { engine.use("ai.gemini", it, 1) }
    val row = engine.snapshots.value.diagnostics.getValue("ai.gemini")
    assertEquals(0L, row.failures)
    assertEquals(0, row.consecutiveFailures)
    val stats = row.history.window(HealthHistory.HOUR, now)
    assertEquals(2L, stats.ran)
    assertEquals(4L, stats.notRun)
    assertEquals("Only answers have a latency", 2L, stats.latencySamples)
    assertEquals(HealthVerdict.VERIFIED, engine.verdict("ai.gemini").verdict)
    assertTrue(engine.snapshots.value.episodes.isEmpty())
    // For the whole request the same cause means that nobody resolved it.
    engine.use("ai.router", HealthCode.CIRCUIT_OPEN)
    assertEquals(1L, engine.snapshots.value.diagnostics.getValue("ai.router").technicalFailures)
  }

  @Test fun partialSyncsAreShownAsDegradedAndCountedApart() = runTest {
    val engine = engine()
    repeat(4) { engine.use("spotify.catalog", HealthCode.PARTIAL); now += 60_000 }
    val seen = engine.verdict("spotify.catalog")
    assertEquals(HealthVerdict.DEGRADED, seen.verdict)
    assertTrue(seen.issue)
    val row = engine.snapshots.value.diagnostics.getValue("spotify.catalog")
    assertEquals(0L, row.failures)
    assertEquals(0L, row.successes)
    assertEquals(4L, row.history.window(HealthHistory.DAY, now).count(HealthOutcome.PARTIAL))
  }

  @Test fun aHandoffDoesNotDisproveAMissingEffect() = runTest {
    val engine = engine()
    repeat(3) { engine.use("media", HealthCode.NO_RESULT) }
    engine.use("media", HealthCode.HANDOFF)
    assertEquals(HealthVerdict.FAILING, engine.verdict("media").verdict)
    repeat(3) { engine.use("ai.gemini", HealthCode.REJECTED) }
    engine.use("ai.gemini", HealthCode.HANDOFF)
    assertEquals(HealthVerdict.AVAILABLE, engine.verdict("ai.gemini").verdict)
  }

  @Test fun smallSamplesHaveNoRatesNorPercentiles() {
    var stats = HealthStats()
    repeat(4) { stats = stats.plus(HealthOutcome.VERIFIED, 1, listOf(100)) }
    assertNull(stats.technicalRate)
    assertNull(stats.percentile(50))
    stats = stats.plus(HealthOutcome.TIMEOUT, 1, listOf(8_000))
    assertEquals(.8, stats.technicalRate!!, .001)
    repeat(20) { stats = stats.plus(HealthOutcome.VERIFIED, 1, listOf(1_000)) }
    assertNull(stats.percentile(99))
    val p95 = stats.percentile(95)!!
    assertTrue("$p95", p95 in 1_000..1_200)
    assertEquals(stats, HealthStats.decode(stats.encode()))
    val json = HealthReport.stats(HealthStats().plus(HealthOutcome.VERIFIED, 1, listOf(5)))
    assertTrue(json.isNull("technical_success_rate"))
    assertFalse(json.getBoolean("sample_sufficient"))
  }

  @Test fun windowsStayBoundedAndAddUp() {
    var history = HealthHistory()
    var at = now
    repeat(12 * 24 * 4) { history = history.add(at, v2) { it.plus(HealthOutcome.VERIFIED, 1) }; at += HealthHistory.QUARTER }
    at -= HealthHistory.QUARTER
    assertTrue("${history.buckets.size}", history.buckets.size <= HealthHistory.MAX_BUCKETS)
    assertTrue(history.window(HealthHistory.HOUR, at).ran in 4L..5L)
    assertTrue("${history.window(HealthHistory.DAY, at).ran}", history.window(HealthHistory.DAY, at).ran in 96L..100L)
    assertTrue(history.window(HealthHistory.WEEK, at).ran in 672L..768L)
    assertEquals(1152L, history.version(v2)!!.stats.ran)
  }

  @Test fun eachBuildHasItsOwnMetricsAndARegressionNeedsEnoughCases() = runTest {
    val old = engine(v1)
    repeat(40) { old.use("ai.gemini", if (it % 20 == 0) HealthCode.TIMEOUT else HealthCode.VERIFIED, 500) }
    advanceTimeBy(60_000); runCurrent()
    val updated = engine(v2)
    updated.load()
    fun changes() = HealthReport.changes(updated.snapshots.value, v2, ids.toSet())
    repeat(6) { updated.use("ai.gemini", HealthCode.TIMEOUT) }
    assertTrue("Six cases prove nothing", changes().isEmpty())
    repeat(24) { updated.use("ai.gemini", if (it % 2 == 0) HealthCode.TIMEOUT else HealthCode.VERIFIED, 1_500) }
    val row = updated.snapshots.value.diagnostics.getValue("ai.gemini")
    assertEquals(40L, row.history.version(v1)!!.stats.ran)
    assertEquals(30L, row.history.version(v2)!!.stats.ran)
    assertEquals(20L, row.failures)
    val change = changes().single()
    assertEquals(HealthChange.Metric.FAILURE_RATE, change.metric)
    assertTrue(change.worse)
    assertEquals(v1, change.from)
  }

  @Test fun oneInterruptionSeenByManyComponentsIsOneIncident() = runTest {
    val engine = engine()
    val ref = "0123456789abcdef0123"
    engine.use("ai.gemini", HealthCode.PROVIDER_DOWN, ref = ref)
    engine.use("ai.groq_extraction", HealthCode.TIMEOUT, ref = ref)
    engine.use("ai.router", HealthCode.TIMEOUT, ref = ref)
    val request = engine.snapshots.value.episodes.single()
    assertEquals(1L, request.occurrences)
    assertEquals(3, request.components.size)
    now += 10 * 60_000
    engine.use("instinct.poll", HealthCode.DNS)
    engine.use("instinct.channel", HealthCode.DNS)
    val network = engine.snapshots.value.episodes.last()
    assertEquals(2, engine.snapshots.value.episodes.size)
    assertEquals(HealthOrigin.CONNECTIVITY, network.origin)
    assertEquals(1L, network.occurrences)
    engine.use("instinct.poll", HealthCode.VERIFIED)
    assertNull("The other component is still failing", engine.snapshots.value.episodes.last().resolvedAt)
    engine.use("instinct.channel", HealthCode.VERIFIED)
    assertNotNull(engine.snapshots.value.episodes.last().resolvedAt)
    assertEquals("A timeout blames nobody", HealthOrigin.UNDETERMINED, HealthCode.TIMEOUT.origin)
  }

  @Test fun aPreflightDoesNotCloseWhatAnExecutionOpened() = runTest {
    val engine = engine()
    engine.use("media", HealthCode.PROVIDER_DOWN)
    now += 60 * 60_000L
    engine.check("media", refresh = true)
    assertNull(engine.snapshots.value.episodes.single().resolvedAt)
  }

  @Test fun historyFromBefore1103KeepsItsCountersAndItsFailures() = runTest {
    file.writeText("""{"records":[{"id":"media","code":"PREFLIGHT","evidence":"PREFLIGHT","at":${now - 1000},
      "expires":${now + 900_000},"failure":${now - 5000},"streak":11,"timeouts":0,"samples":[],"attempts":0,"retry":0,"recoveries":0,"successes":3,"failures":14}],
      "incidents":[{"id":"media","code":"REJECTED","at":${now - 5000},"stage":"EXECUTION"}]}""")
    val engine = engine()
    engine.load()
    val row = engine.snapshots.value.diagnostics["media"] ?: fail("The old record was lost").let { return@runTest }
    assertEquals(14L, row.failures)
    assertEquals(3L, row.successes)
    // 1.103.1: nothing has run since, so the old streak is history and not a failure of today.
    val seen = row.assess(now)
    assertEquals(HealthVerdict.STALE, seen.verdict)
    assertEquals("Falló en una versión anterior; falta un uso nuevo.", seen.reason)
    assertEquals(HealthCode.REJECTED, seen.code)
    assertFalse(seen.issue)
    engine.use("ai.gemini", HealthCode.TIMEOUT)
    advanceTimeBy(60_000); runCurrent()
    val reopened = HealthStore(file).load(ids.toSet())
    assertEquals(engine.snapshots.value, reopened)
  }

  @Test fun anInheritedStreakAlreadyMigratedIsNotAFailureOfTodayAndTheNextOneStartsOver() = runTest {
    // Written by 1.103.0: schema 2, the old streak and no run by version.
    file.writeText("""{"schema":2,"records":[{"id":"media","code":"PREFLIGHT","evidence":"PREFLIGHT","at":${now - 1000},
      "expires":${now + 900_000},"failure":${now - 5000},"streak":0,"timeouts":0,"samples":[],"attempts":0,"retry":0,"recoveries":0,
      "successes":3,"failures":14,"op_streak":11,"op_at":${now - 5000},"op_code":"REJECTED","failure_code":"REJECTED","pre_code":"PREFLIGHT","history":{"windows":"","versions":[]}}],"incidents":[]}""")
    val engine = engine()
    engine.load()
    assertEquals(HealthVerdict.STALE, engine.verdict("media").verdict)
    assertTrue(engine.overview().issues.isEmpty())
    engine.use("media", HealthCode.TIMEOUT)
    val first = engine.snapshots.value.diagnostics.getValue("media")
    assertEquals(1, first.operationStreak)
    assertEquals("The historic counter stays", 15L, first.failures)
    assertFalse(engine.verdict("media").issue)
    repeat(2) { now += 60_000; engine.use("media", HealthCode.TIMEOUT) }
    val third = engine.verdict("media")
    assertEquals(HealthVerdict.FAILING, third.verdict)
    assertTrue(third.reason, "3 veces" in third.reason)
  }

  @Test fun failuresThat1103AddedToAnInheritedStreakCountAlone() = runTest {
    val before = engine()
    before.use("media", HealthCode.TIMEOUT)
    advanceTimeBy(60_000); runCurrent()
    val root = JSONObject(file.readText())
    val row = root.getJSONArray("records").let { rows -> (0 until rows.length()).map(rows::getJSONObject).single { it.getString("id") == "media" } }
    row.put("op_streak", 12).remove("op_since")
    file.writeText(root.toString())
    val engine = engine()
    engine.load()
    assertEquals(1, engine.snapshots.value.diagnostics.getValue("media").operationStreak)
    assertFalse(engine.verdict("media").issue)
  }

  @Test fun oldFailuresUnderAGoodConfigurationAreStaleAndPending() = runTest {
    val engine = engine()
    repeat(3) { engine.use("media", HealthCode.REJECTED) }
    now += HealthAssessment.HOLD_MILLIS
    engine.check("media", refresh = true)
    val row = engine.snapshots.value.diagnostics.getValue("media")
    val seen = row.assess(now)
    assertEquals(HealthVerdict.STALE, seen.verdict)
    assertEquals("Sus últimos usos fallaron hace más de una semana. Falta un uso reciente.", seen.reason)
    assertFalse(seen.issue)
    assertTrue(engine.overview().unverified.any { it.id == "media" })
    val safety = HealthSafety.reason("media")
    assertEquals(listOf(seen.reason, safety), HealthSafety.pending(row, seen))
    assertEquals("Said once", "${seen.reason} $safety", HealthSafety.explain(row, seen))
  }

  @Test fun onlyWhatWasNeverUsedSaysSo() = runTest {
    val engine = engine()
    val untried = "Todavía no se usó con un resultado observable."
    engine.check("ai.router", refresh = true)
    fun pending(id: String) = engine.snapshots.value.diagnostics.getValue(id).let { HealthSafety.pending(it, it.assess(now)).joinToString(" ") }
    assertEquals(untried, pending("ai.router"))
    engine.use("ai.router", HealthCode.VERIFIED)
    assertEquals("", pending("ai.router"))
    now += HealthHistory.DAY
    engine.check("ai.router", refresh = true)
    assertTrue(pending("ai.router"), pending("ai.router").startsWith("Ya se usó y funcionó"))
    val report = JSONObject(engine.snapshots.value.sanitizedReport(now, ids.toSet())).getJSONArray("capabilities")
    val router = (0 until report.length()).map(report::getJSONObject).single { it.getString("id") == "ai.router" }
    assertEquals(pending("ai.router"), router.getJSONObject("assessment").getString("not_verified_because"))
  }

  @Test fun aNewKeyForgetsTheRejectionOfTheOldOne() = runTest {
    val engine = engine()
    engine.use("ai.gemini", HealthCode.CREDENTIAL_REJECTED)
    assertTrue(engine.verdict("ai.gemini").issue)
    now += HealthHistory.DAY
    engine.check("ai.gemini", refresh = true)
    assertEquals("Changing networks is not changing the key", HealthVerdict.BLOCKED, engine.verdict("ai.gemini").verdict)
    engine.reconfigured(setOf("ai.gemini"))
    engine.check("ai.gemini", refresh = true)
    assertEquals(HealthVerdict.AVAILABLE, engine.verdict("ai.gemini").verdict)
  }

  @Test fun theReportTracesEveryStateAndCarriesNothingPrivate() = runTest {
    val engine = engine()
    repeat(3) { engine.use("ai.gemini", HealthCode.PROVIDER_DOWN, 40, "0123456789abcdef0123") }
    engine.recordCall(HealthCalls.key("extraction", "GEMINI", "gemini-3-flash"), HealthOutcome.VERIFIED, 820)
    engine.recordCall("extraction|gemini|mandale a Ana que llego tarde", HealthOutcome.VERIFIED, 820)
    val journeys = mapOf("0123456789abcdef0123" to listOf(HealthJourneys.Step(now, "ai.gemini", HealthCode.PROVIDER_DOWN, 40, HealthStage.INTERPRETATION),
      HealthJourneys.Step(now, "omniremote.device.0011223344556677", HealthCode.VERIFIED, 4, null)))
    val text = engine.snapshots.value.sanitizedReport(now, ids.toSet(), context = HealthReportContext(v2, journeys = journeys))
    val report = JSONObject(text)
    assertEquals(1, report.getInt("version"))
    assertEquals(2, report.getInt("schema_version"))
    assertEquals(138, report.getJSONObject("app").getInt("build"))
    val summary = report.getJSONObject("summary")
    assertEquals("FAILING", summary.getString("state"))
    val issue = summary.getJSONArray("issues").getJSONObject(0)
    assertEquals("ai.gemini", issue.getString("id"))
    assertEquals(report.getJSONArray("correlated_incidents").getJSONObject(0).getString("id"), issue.getString("incident_id"))
    assertTrue(summary.getJSONArray("recommendations").length() > 0)
    val row = report.getJSONArray("capabilities").getJSONObject(0)
    val assessment = row.getJSONObject("assessment")
    assertEquals("EXECUTION", assessment.getString("evidence"))
    assertEquals(now, assessment.getLong("evidence_at"))
    assertEquals("failing", assessment.getJSONObject("dimensions").getString("provider"))
    assertEquals(3, row.getJSONObject("metrics").getJSONObject("installed_version").getInt("executions"))
    val calls = report.getJSONObject("ai").getJSONArray("calls")
    assertEquals(1, calls.length())
    assertEquals("gemini-3-flash", calls.getJSONObject(0).getString("model"))
    listOf("Ana", "llego tarde", "0011223344556677").forEach { assertFalse(it, it in text) }
  }

  @Test fun aFullStoreFitsWhatItAcceptsToRead() {
    var history = HealthHistory()
    repeat(8 * 96) { i ->
      history = history.add(now + i * HealthHistory.QUARTER, v2) { stats ->
        HealthOutcome.entries.fold(stats) { all, outcome -> all.plus(outcome, 1, List(20) { (it + 1) * (i % 50 + 1) * 10L }) }
      }
    }
    val many = (1..170).map { "capability.$it" }
    val calls = (1..HealthCalls.MAX).associate { "extraction|gemini|model-$it" to history }
    HealthStore(file).save(HealthSnapshot(many.associateWith { HealthDiagnostic(it, history = history, failures = 7) }, calls = calls))
    assertTrue("${file.length()}", file.length() < 512_000)
    val read = HealthStore(file).load(many.toSet())
    assertEquals(170, read.diagnostics.size)
    assertEquals(7L, read.diagnostics.getValue("capability.1").failures)
  }

  @Test fun spotifyAttemptsSayWhatHappened() {
    fun attempt(operation: String, result: String, problem: SpotifyProblem? = null) = SpotifyAttempt(operation).also {
      it.result = result
      it.failure = problem?.let { cause -> SpotifyFailure(cause, SpotifyStage.PLAY) }
    }.let(SpotifyHealth::observation)
    assertEquals("spotify.playback" to HealthCode.VERIFIED, attempt("play", "confirmed"))
    assertEquals("spotify.playback" to HealthCode.HANDOFF, attempt("play", "accepted"))
    assertEquals("spotify.catalog" to HealthCode.PARTIAL, attempt("catalog_refresh", "partial"))
    assertEquals("spotify.catalog" to HealthCode.NETWORK, attempt("catalog_refresh", "failed", SpotifyProblem.NETWORK))
    assertEquals("spotify.playback" to HealthCode.CANCELLED, attempt("play", "failed", SpotifyProblem.UNCHOSEN))
    assertNull(attempt("connection_test", "checked"))
  }
}
