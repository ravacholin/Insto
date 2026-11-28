package com.example.phone

import java.io.File
import kotlinx.coroutines.async
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class CapabilityHealthEngineTest {
  @get:Rule val folder = TemporaryFolder()
  private val id = "microphone"
  private fun file() = File(folder.root, "health.json")

  @Test fun measuresFileWritesOverOneVirtualMinute() = runTest {
    val store = HealthStore(file())
    val engine = CapabilityHealthEngine(backgroundScope, store, listOf(HealthCheck(id) {
      HealthObservation(HealthCode.PREFLIGHT)
    }), wallClock = { 1_000L + testScheduler.currentTime }, disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    val watcher = java.nio.file.FileSystems.getDefault().newWatchService()
    watcher.use {
      folder.root.toPath().register(watcher, java.nio.file.StandardWatchEventKinds.ENTRY_CREATE)
      repeat(60) {
        engine.record(id, HealthObservation(HealthCode.VERIFIED, HealthEvidence.EXECUTION), duration = 2)
        advanceTimeBy(1_000)
      }
      runCurrent()
      assertEquals(60L, store.load(setOf(id)).diagnostics.getValue(id).successes)
      val writes = generateSequence(watcher::poll)
        .sumOf { key -> key.pollEvents().count { it.context().toString().startsWith("insto-health-") }.also { key.reset() } }
      println("HEALTH_PERF elapsed_virtual_ms=60000 observations=60 writes=$writes")
    }
  }

  @Test fun ordinaryWritesBatchAtFixedDeadlineAndCriticalIncidentsSurviveRestart() = runTest {
    val store = HealthStore(file())
    val engine = CapabilityHealthEngine(backgroundScope, store, listOf(HealthCheck(id) {
      HealthObservation(HealthCode.PREFLIGHT)
    }), wallClock = { 1_000L + testScheduler.currentTime }, disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler),
      persistenceIntervalMillis = 100)
    repeat(20) {
      engine.record(id, HealthObservation(HealthCode.VERIFIED, HealthEvidence.EXECUTION), duration = 2)
      advanceTimeBy(5)
    }
    assertEquals(0L, engine.metrics.writes.get())
    runCurrent()
    assertEquals(1L, engine.metrics.writes.get())
    assertEquals(20L, store.load(setOf(id)).diagnostics.getValue(id).successes)

    engine.record(id, HealthObservation(HealthCode.NO_RESULT, HealthEvidence.EXECUTION), stage = HealthStage.VERIFICATION)
    assertEquals(2L, engine.metrics.writes.get())
    val recovered = store.load(setOf(id))
    assertEquals(HealthCode.NO_RESULT, recovered.incidents.single().code)
    assertEquals(20L, recovered.diagnostics.getValue(id).successes)
  }

  @Test fun interruptedWriteLeavesThePreviousSnapshotReadable() {
    val store = HealthStore(file())
    val previous = HealthSnapshot(mapOf(id to HealthDiagnostic(id, successes = 1)))
    store.save(previous)
    val replacement = HealthStore(file()) { throw java.io.IOException("Interrumpido antes de reemplazar el archivo") }
    val failed = runCatching { replacement.save(HealthSnapshot(mapOf(id to HealthDiagnostic(id, successes = 2)))) }
    assertTrue(failed.isFailure)
    assertEquals(previous, store.load(setOf(id)))
  }

  @Test fun diskIOBetweenRevisionsDoesNotHoldTheStateLockOrRollBack() = runTest {
    val started = kotlinx.coroutines.CompletableDeferred<Unit>()
    val release = java.util.concurrent.CountDownLatch(1)
    val dispatcher = java.util.concurrent.Executors.newSingleThreadExecutor().asCoroutineDispatcher()
    try {
      var writes = 0
      val store = HealthStore(file()) {
        if (++writes == 1) {
          started.complete(Unit)
          check(release.await(5, java.util.concurrent.TimeUnit.SECONDS))
        }
      }
      val engine = CapabilityHealthEngine(backgroundScope, store, listOf(HealthCheck(id) {
        HealthObservation(HealthCode.PREFLIGHT)
      }), disk = dispatcher)
      val failure = async { engine.record(id, HealthObservation(HealthCode.TIMEOUT), stage = HealthStage.EXECUTION) }
      started.await()
      val success = async { engine.record(id, HealthObservation(HealthCode.VERIFIED), duration = 2) }
      runCurrent()
      assertEquals(HealthCode.VERIFIED, engine.result(id).observation.code)
      assertFalse(failure.isCompleted)
      release.countDown()
      failure.await()
      success.await()
      val restored = store.load(setOf(id))
      assertEquals(HealthCode.VERIFIED, restored.diagnostics.getValue(id).observation.code)
      assertEquals(HealthCode.TIMEOUT, restored.incidents.single().code)
    } finally {
      release.countDown()
      dispatcher.close()
    }
  }

  @Test fun permissionIsNotVerificationAndSuccessExpires() = runTest {
    var time = 10_000L
    var code = HealthCode.PREFLIGHT
    val engine = CapabilityHealthEngine(backgroundScope, HealthStore(file()),
      listOf(HealthCheck(id, ttlMillis = 100) { HealthObservation(code) }), wallClock = { time }, disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    assertEquals(HealthState.UNKNOWN, engine.result(id).state)
    assertEquals(HealthState.AVAILABLE, engine.check(id).state)
    engine.record(id, HealthObservation(HealthCode.VERIFIED, HealthEvidence.EXECUTION))
    assertEquals(HealthState.VERIFIED, engine.check(id, refresh = true).state)
    engine.invalidate(setOf(id))
    code = HealthCode.PERMISSION
    assertEquals(HealthState.PERMISSION_MISSING, engine.check(id).state)
    assertEquals(10_000L, engine.result(id).lastSuccess)
    time += 101
    assertEquals(HealthState.UNKNOWN, engine.result(id).state)
  }

  @Test fun coalescesAndCancelsWhenLastCallerLeaves() = runTest {
    var calls = 0
    var stopped = false
    val engine = CapabilityHealthEngine(backgroundScope, HealthStore(file()), listOf(HealthCheck(id) {
      calls++
      try { awaitCancellation() } finally { stopped = true }
    }), disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    val one = async { engine.check(id) }
    val two = async { engine.check(id) }
    runCurrent()
    assertEquals(1, calls)
    one.cancel()
    runCurrent()
    assertFalse(stopped)
    two.cancel()
    runCurrent()
    assertTrue(stopped)
  }

  @Test fun recoveryBudgetSurvivesProcessDeathAndUnsafeProbesNeverRunAutomatically() = runTest {
    var calls = 0
    var time = 100_000L
    val check = HealthCheck(id, recovery = { calls++ }) { HealthObservation(HealthCode.PROVIDER_DOWN) }
    val unsafe = HealthCheck("external", effect = HealthEffect.EXTERNAL) {
      error("No se autorizó ningún efecto externo")
    }
    fun engine() = CapabilityHealthEngine(backgroundScope, HealthStore(file()), listOf(check, unsafe), wallClock = { time }, disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    val first = engine()
    assertFalse("external" in first.checkAll())
    assertEquals(HealthCode.CONSENT, first.check("external").observation.code)
    assertEquals(false, first.recover(id))
    assertNull(engine().recover(id))
    time += 60_000
    assertEquals(false, engine().recover(id))
    time += 120_000
    assertNull(engine().recover(id))
    assertEquals(2, calls)
  }

  @Test fun declaredAndConfiguredRemainSeparateFromFunctionalFailure() = runTest {
    val engine = CapabilityHealthEngine(backgroundScope, HealthStore(file()), listOf(HealthCheck(id) {
      HealthObservation(HealthCode.PREFLIGHT, configured = true, authorized = true)
    }), disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    engine.check(id)
    repeat(2) { engine.record(id, HealthObservation(HealthCode.MICROPHONE, HealthEvidence.EXECUTION), duration = 8) }
    val result = engine.check(id, refresh = true)
    assertEquals(HealthState.DEGRADED, result.state)
    assertEquals(true, result.observation.authorized)
    assertEquals(2, result.consecutiveFailures)
    assertEquals(2L, result.failures)
    assertEquals(8L, result.percentile(95))
  }

  @Test fun unsupportedAndMissingPermissionChecksDoNotCreateIncidents() = runTest {
    val engine = CapabilityHealthEngine(backgroundScope, HealthStore(file()), listOf(
      HealthCheck("wifi_on") { HealthObservation(HealthCode.UNSUPPORTED) },
      HealthCheck(id) { HealthObservation(HealthCode.PERMISSION) },
    ), disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    val limit = engine.check("wifi_on")
    assertEquals(HealthState.UNSUPPORTED, limit.state)
    assertNull(limit.lastFailure)
    assertEquals(0, limit.consecutiveFailures)
    assertEquals(HealthState.PERMISSION_MISSING, engine.check(id).state)
    assertTrue(engine.snapshots.value.incidents.isEmpty())

    engine.record(id, HealthObservation(HealthCode.PERMISSION, HealthEvidence.EXECUTION), stage = HealthStage.PERMISSION)
    assertEquals(HealthStage.PERMISSION, engine.snapshots.value.incidents.single().stage)
  }

  @Test fun explicitlyGrantedPermissionClearsTheWarningOnRefresh() = runTest {
    var permitted = false
    val engine = CapabilityHealthEngine(backgroundScope, HealthStore(file()), listOf(HealthCheck(id) {
      HealthObservation(if (permitted) HealthCode.PREFLIGHT else HealthCode.PERMISSION, authorized = permitted)
    }), disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    assertEquals(HealthState.PERMISSION_MISSING, engine.check(id).state)

    permitted = true
    val refreshed = engine.check(id, refresh = true)
    assertEquals(HealthState.AVAILABLE, refreshed.state)
    assertEquals(true, refreshed.observation.authorized)
  }

  @Test fun deadlineAndSuccessAfterRecoveryAreDistinct() = runTest {
    var ready = false
    val engine = CapabilityHealthEngine(backgroundScope, HealthStore(file()), listOf(
      HealthCheck(id, timeoutMillis = 30, recovery = { ready = true }) {
        if (!ready) delay(10_000)
        HealthObservation(HealthCode.VERIFIED)
      }),
      disk = kotlinx.coroutines.test.StandardTestDispatcher(testScheduler))
    assertEquals(HealthCode.TIMEOUT, engine.check(id).observation.code)
    assertEquals(true, engine.recover(id))
    assertEquals(1L, engine.result(id).recoveries)
    assertEquals(0, engine.result(id).consecutiveFailures)
    assertEquals(true, engine.snapshots.value.incidents.last().recovery)
  }
}
