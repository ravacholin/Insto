package com.example.benchmark

import androidx.benchmark.macro.BaselineProfileMode
import androidx.benchmark.macro.CompilationMode
import androidx.benchmark.macro.StartupMode
import androidx.benchmark.macro.StartupTimingMetric
import androidx.benchmark.macro.junit4.MacrobenchmarkRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.benchmark.InstoJourneys.TARGET
import com.example.benchmark.InstoJourneys.openMain
import com.example.benchmark.InstoJourneys.openPill
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Opening the pill and Main, cold and warm (docs/RENDIMIENTO.md): time to initial and to full display, with p50 to
 * p99 over [ITERATIONS] runs. Each cold case runs without the Baseline Profile ([CompilationMode.None]) and with it
 * ([BaselineProfileMode.Require]): the comparison is the profile's measured benefit on that phone. Real device only;
 * nothing here runs in the JVM suites or in CI.
 */
@RunWith(AndroidJUnit4::class)
class StartupBenchmarks {
  @get:Rule val rule = MacrobenchmarkRule()

  @Test fun mainColdWithoutProfile() = measure(StartupMode.COLD, CompilationMode.None()) { openMain() }
  @Test fun mainColdWithProfile() = measure(StartupMode.COLD, CompilationMode.Partial(BaselineProfileMode.Require)) { openMain() }
  @Test fun mainWarm() = measure(StartupMode.WARM, CompilationMode.Partial(BaselineProfileMode.Require)) { openMain() }

  @Test fun pillColdWithoutProfile() = measure(StartupMode.COLD, CompilationMode.None()) { openPill() }
  @Test fun pillColdWithProfile() = measure(StartupMode.COLD, CompilationMode.Partial(BaselineProfileMode.Require)) { openPill() }
  @Test fun pillWarm() = measure(StartupMode.WARM, CompilationMode.Partial(BaselineProfileMode.Require)) { openPill() }

  private fun measure(mode: StartupMode, compilation: CompilationMode,
    open: androidx.benchmark.macro.MacrobenchmarkScope.() -> Unit) =
    rule.measureRepeated(packageName = TARGET, metrics = listOf(StartupTimingMetric()), compilationMode = compilation,
      iterations = ITERATIONS, startupMode = mode, setupBlock = { pressHome() }) { open() }

  private companion object { const val ITERATIONS = 15 }
}
