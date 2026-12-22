package com.example.phone

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Test

class InterpretationLeftoversTest {
  @Test fun borraSoloLosArchivosRetiradosYSusCopiasYNoFallaSiNoEstan() {
    val directory = Files.createTempDirectory("insto-leftovers").toFile()
    try {
      val kept = listOf("lab-cases.json", "missed-requests.json", "ai-learn-declined.json", "shadow.json", "x-shadow-day.json")
      val retired = InterpretationLeftovers.FILES + "shadow-records.json${DurableFiles.PREVIOUS_SUFFIX}"
      for (name in kept + retired) File(directory, name).writeText("{}")
      repeat(2) {
        InterpretationLeftovers.clean(directory)
        assertEquals(kept.toSet(), directory.list()!!.toSet())
      }
      InterpretationLeftovers.clean(File(directory, "no-existe"))
    } finally { directory.deleteRecursively() }
  }
}
