package com.example.lab

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Insto Lab's regression cases (docs/LAB.md): every entry of `lab-cases.json` is replayed through the real
 * interpretation without effects and compared by meaning. Adding a case is adding an entry: no new test to write.
 * Deterministic: scripted provider answers or none, a fixed clock, no network.
 */
class LabCasesTest {
  private fun cases(): List<LabCase> {
    val text = requireNotNull(javaClass.getResourceAsStream("/lab-cases.json")).bufferedReader().use { it.readText() }
    val imported = LabExport.import(text, "test", 0L) { error("every case in the file has an id") }
    val skipped = imported.filterIsInstance<LabExport.Imported.Skipped>()
    assertEquals("Entradas ilegibles en lab-cases.json: $skipped", emptyList<LabExport.Imported.Skipped>(), skipped)
    return imported.filterIsInstance<LabExport.Imported.Case>().map { it.case }
  }

  @Test fun everyLabCaseStillHoldsItsExpectedMeaning() = runBlocking {
    val all = cases()
    assertTrue("lab-cases.json has cases", all.isNotEmpty())
    assertEquals("ids are unique", all.size, all.map { it.id }.toSet().size)
    val failures = all.mapNotNull { case ->
      val replayed = LabReplay.replay(case, providers = null, version = "test", now = 1L)
      val run = replayed.runs.last()
      if (run.matched == true) null
      else "${case.id} «${case.replayText}»: " + LabComparison.differences(case.expected!!, run.outcome).joinToString("; ") +
        (run.error?.let { " ($it)" } ?: "")
    }
    assertEquals("Casos del Laboratorio que ya no se cumplen:\n" + failures.joinToString("\n"), emptyList<String>(), failures)
  }
}
