package com.example.phone

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HealthCatalogTest {
  @get:Rule val folder = TemporaryFolder()

  /** No capability Instinct can order is shown by its raw id («insto_timer», «dnd_on») in the Centro de salud. */
  @Test fun everyInstinctCapabilityHasASpanishLabelAndAnArea() {
    InstinctCapabilities.specs.keys.forEach { id ->
      val label = HealthCatalog.label(id)
      assertNotNull("Sin etiqueta: $id", label)
      assertNotEquals(id, label)
      assertNotEquals("Sin área: $id", HealthArea.OTHER, HealthCatalog.area(id))
    }
  }

  @Test fun areasGroupTheChecksByWhatThePersonRecognizes() {
    assertEquals(HealthArea.CLOCK, HealthCatalog.area("insto_timer"))
    assertEquals(HealthArea.CLOCK, HealthCatalog.area("clock.insto"))
    assertEquals(HealthArea.CLOCK, HealthCatalog.area("alarm.listening"))
    assertEquals(HealthArea.PHONE, HealthCatalog.area("dnd_on"))
    assertEquals(HealthArea.AI, HealthCatalog.area("ai.gemini"))
    assertEquals(HealthArea.ACTIVATION, HealthCatalog.area("system.dnd"))
    assertEquals(HealthArea.ACTIVATION, HealthCatalog.area("location"))
    assertEquals(HealthArea.VOICE, HealthCatalog.area("vosk.files"))
    assertEquals(HealthArea.DEVICES, HealthCatalog.area("omniremote_power"))
    assertEquals(HealthArea.APPS, HealthCatalog.area("routes.key"))
    assertEquals(HealthArea.CALENDAR, HealthCatalog.area("calendar_create"))
  }

  private fun row(id: String, code: HealthCode) = HealthDiagnostic(id, HealthObservation(code))

  /** A feature turned off by the person is shown apart and never counted as a notice (the badge of Inicio agrees). */
  @Test fun turnedOffIsNotANotice() {
    assertFalse(HealthState.OFF.isProblem)
    val overview = HealthOverview(listOf(row("alarm.listening", HealthCode.DISABLED), row("instinct.channel", HealthCode.DISABLED),
      row("microphone", HealthCode.PERMISSION)))
    assertEquals(listOf("microphone"), overview.issues.map { it.id })
    assertEquals(2, overview.off.size)
    assertEquals(0, overview.pendingOrLimited)
  }

  @Test fun theGroqRowsAreOneNoticeAndTheHiddenRowIsNeverCounted() {
    val overview = HealthOverview(HealthOverview.groqKeyIds.map { row(it, HealthCode.CREDENTIAL_MISSING) } +
      row("ai.groq", HealthCode.CREDENTIAL_MISSING))
    assertEquals(1, overview.issues.size)
    assertEquals("Clave de Groq", overview.issues.single().label)
    assertEquals(4, overview.issues.single().capabilities.size)
  }

  private fun record(id: String, code: HealthCode, at: Long) = JSONObject().put("id", id).put("code", code.name)
    .put("evidence", "PREFLIGHT").put("at", at).put("expires", at + 1).put("streak", 0).put("successes", 0)
    .put("failures", 0).put("timeouts", 0).put("samples", JSONArray()).put("attempts", 0).put("retry", 0).put("recoveries", 0)

  /** «vosk.installed» (until 1.52) counts as «vosk.files»; when both are stored, the current one wins. */
  @Test fun theRemovedVoskRowIsReadUnderItsNewId() {
    val file = File(folder.root, "health.json")
    file.writeText(JSONObject().put("records", JSONArray().put(record("vosk.installed", HealthCode.MODEL_FILES, 5)))
      .put("incidents", JSONArray()).toString())
    assertEquals(HealthCode.MODEL_FILES, HealthStore(file).load(setOf("vosk.files")).diagnostics.getValue("vosk.files").observation.code)

    file.writeText(JSONObject().put("records", JSONArray().put(record("vosk.files", HealthCode.PREFLIGHT, 9))
      .put(record("vosk.installed", HealthCode.MODEL_FILES, 5))).put("incidents", JSONArray()).toString())
    val loaded = HealthStore(file).load(setOf("vosk.files")).diagnostics
    assertEquals(1, loaded.size)
    assertEquals(HealthCode.PREFLIGHT, loaded.getValue("vosk.files").observation.code)
  }

  @Test fun theRepairSentenceSaysWhatIsLeftForThePerson() {
    assertTrue(CapabilityHealthRuntime.Repair(0, 0).sentence.startsWith("Todo en orden"))
    assertEquals("Reparé 2 cosas. Ya no quedan avisos.", CapabilityHealthRuntime.Repair(2, 0).sentence)
    assertEquals("Reparé 1 cosa. Quedan 3 cosas que necesitan tu intervención.", CapabilityHealthRuntime.Repair(1, 3).sentence)
    assertTrue(CapabilityHealthRuntime.Repair(0, 1).sentence.startsWith("No había nada que pudiera reparar solo"))
  }
}
