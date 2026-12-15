package com.example.benchmark

import androidx.benchmark.macro.junit4.BaselineProfileRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.benchmark.InstoJourneys.TARGET
import com.example.benchmark.InstoJourneys.openMain
import com.example.benchmark.InstoJourneys.openPill
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Generates the Baseline Profile of the frequent journeys (docs/RENDIMIENTO.md) on a connected phone or emulator
 * (Android 13 or later). Its output replaces app/src/main/baseline-prof.txt only after [StartupBenchmarks] shows the
 * benefit on the same phone; the handwritten profile stays until then.
 */
@RunWith(AndroidJUnit4::class)
class BaselineProfileGenerator {
  @get:Rule val rule = BaselineProfileRule()

  @Test fun generate() = rule.collect(packageName = TARGET, includeInStartupProfile = true) {
    openMain()
    openPill()
  }
}
