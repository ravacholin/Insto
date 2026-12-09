package com.example.lab

import com.example.phone.DecisionClassifier
import com.example.phone.MissedRequests
import com.example.phone.PhoneCommand
import com.example.phone.PlatformAction
import com.example.phone.RejectionReason
import com.example.phone.StructuredCommandExtractor
import com.example.phone.VolumeOp
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Insto Lab (1.59.0): capture, replay without effects, comparison, export and import. */
class LabTest {
  private val clock = LabSimulator.fixedClock(null)
  private fun simulate(text: String, providers: LabSimulator.Providers = LabSimulator.Providers.OFFLINE) =
    runBlocking { LabSimulator(providers, clock).simulate(text) }

  /** Providers that count every call: the replay must not reach a model unless it was given one. */
  private class Counting {
    val calls = AtomicInteger()
    val providers = LabSimulator.Providers("contador", true,
      DecisionClassifier { calls.incrementAndGet(); throw LabSimulator.NoProvider() },
      StructuredCommandExtractor { calls.incrementAndGet(); throw LabSimulator.NoProvider() })
  }

  private fun case(text: String, expected: LabOutcome?, kind: LabKind = LabKind.WRONG_INTENT) =
    LabCase("c1", 1L, "1.59.0", kind, LabOrigin.VOICE, text, expected = expected, simulatedNow = LabSimulator.DEFAULT_NOW)

  @Test fun `a local phrase is interpreted without any provider`() {
    val result = simulate("prendé la linterna")
    assertEquals(LabOutcome(LabDecision.LOCAL, listOf(PhoneCommand.Torch(true))), result.outcome)
    assertEquals(1, result.policies.size)
    assertNull(result.error)
  }

  @Test fun `sensitive orders are only interpreted, with their confirmation and no retry`() {
    val call = simulate("llamá a Ana")
    assertEquals(listOf(PhoneCommand.Dial("Ana")), call.outcome.commands)
    assertTrue(call.policies.all { it.retry == com.example.phone.OutcomeSettling.Retry.NEVER })
    val alarm = simulate("alarma a las siete de la mañana")
    assertEquals("an hour already past asks first", LabDecision.CONFIRMATION, alarm.outcome.decision)
    assertEquals(LabDecision.CONFIRMATION,
      LabSimulator.decisionOf(listOf(PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola")), clock()))
    assertEquals(LabDecision.CONFIRMATION, LabSimulator.decisionOf(listOf(PhoneCommand.CalendarEvent("Dentista", 1L, 2L)), clock()))
  }

  @Test fun `no model is used without authorization`() {
    val counting = Counting()
    simulate("prendé la linterna", counting.providers)
    simulate("poné el volumen al veinte por ciento", counting.providers)
    assertEquals("local phrases never reach a model", 0, counting.calls.get())
    // Offline, a phrase the phone does not know goes where it goes without AI (Instinct), never to a model.
    val unknown = simulate("necesito luz acá", counting.providers.let {
      LabSimulator.Providers("sin red", false, it.classifier, it.extractor) })
    assertNotEquals(LabDecision.LOCAL, unknown.outcome.decision)
    assertEquals(0, counting.calls.get())
  }

  @Test fun `the replay reads nothing the person taught`() {
    // Built without learned phrases: a phrase only a learned entry knows is not understood.
    val result = simulate("modo cine de la abuela")
    assertNotEquals(LabDecision.LOCAL, result.outcome.decision)
  }

  @Test fun `comparison is by meaning and a case is fixed only after two matching runs`() {
    val expected = LabOutcome(LabDecision.LOCAL, listOf(PhoneCommand.Volume(VolumeOp.SET, 20)))
    var c = case("poné el volumen al veinte por ciento", expected)
    val wrong = LabRun(1, "1.58.0", LabOutcome(LabDecision.INSTINCT), false, "determinista")
    c = LabComparison.record(c, wrong)
    assertEquals(LabStatus.REPRODUCED, c.status)
    c = runBlocking { LabReplay.replay(c, null, "1.59.0", 2) }
    assertEquals("once is not enough", LabStatus.NOT_REPRODUCED, c.status)
    c = runBlocking { LabReplay.replay(c, null, "1.59.0", 3) }
    assertEquals(LabStatus.FIXED, c.status)
    c = LabComparison.record(c, wrong.copy(at = 4))
    assertEquals(LabStatus.REGRESSION, c.status)
    assertTrue(LabComparison.differences(expected, wrong.outcome).first().startsWith("Decisión"))
  }

  @Test fun `a semantic regression is detected`() {
    val protect = case("prendé la linterna", LabOutcome(LabDecision.LOCAL, listOf(PhoneCommand.Torch(true))), LabKind.PROTECT)
    val ok = runBlocking { LabReplay.replay(protect, null, "1.59.0", 1) }
    assertEquals(LabStatus.NOT_REPRODUCED, ok.status)
    val broken = LabComparison.record(ok, LabRun(2, "1.60.0", LabOutcome(LabDecision.LOCAL, listOf(PhoneCommand.Torch(false))), false, "determinista"))
    assertEquals(LabStatus.REGRESSION, broken.status)
  }

  @Test fun `without an expectation the status says so`() {
    val c = runBlocking { LabReplay.replay(case("prendé la linterna", null), null, "1.59.0", 1) }
    assertEquals(LabStatus.NO_EXPECTATION, c.status)
  }

  @Test fun `capturing a missed request and a manual correction`() {
    val entry = MissedRequests.Entry("poné algo tranqui", MissedRequests.canonical("poné algo tranqui"), 5L,
      MissedRequests.Ending.REJECTED, RejectionReason.NOT_UNDERSTOOD)
    val captured = LabCapture.fromMissed(entry, "1.59.0", 6L, "m1")
    assertEquals(LabKind.NOT_UNDERSTOOD, captured.kind)
    assertEquals(LabDecision.REJECTED, captured.observed!!.decision)
    assertNull("the person fills in the expectation", captured.expected)
    // A transcription fix changes the text replayed, never the intent.
    val fixed = captured.copy(correctedText = "poné música tranquila", kind = LabKind.WRONG_TRANSCRIPTION)
    assertEquals("poné música tranquila", fixed.replayText)
    assertEquals(LabKind.Stage.TRANSCRIPTION, fixed.kind.stage)
    assertEquals(LabKind.Stage.EXECUTION, LabKind.UNCERTAIN.stage)
  }

  @Test fun `export is the corpus format and imports back`() {
    val c = case("prendé la linterna", LabOutcome(LabDecision.LOCAL, listOf(PhoneCommand.Torch(true))), LabKind.PROTECT)
    val text = LabExport.export(listOf(c, c.copy(id = "c2", text = "contame una historia", expected = LabOutcome(LabDecision.INSTINCT))), false)
    val array = JSONArray(text)
    val first = array.getJSONObject(0)
    assertEquals("local", first.getString("group"))
    assertEquals("torch", first.getJSONArray("expected").getJSONObject(0).getString("type"))
    assertEquals(LabExport.VERSION, first.getJSONObject("lab").getInt("version"))
    assertEquals("query", array.getJSONObject(1).getString("group"))
    val back = LabExport.import(text, "x", 9L) { "nuevo" }.filterIsInstance<LabExport.Imported.Case>().map { it.case }
    assertEquals(listOf("c1", "c2"), back.map { it.id })
    assertEquals(c.expected, back.first().expected)
    assertEquals(LabDecision.INSTINCT, back[1].expected!!.decision)
  }

  @Test fun `a plain corpus line imports as a case`() {
    val corpus = """[{"group":"local","text":"apagá la linterna","expected":[{"type":"torch","enabled":false}]},
      {"group":"negative","text":"no prendas la linterna"}]"""
    val cases = LabExport.import(corpus, "1.59.0", 1L) { "id" }.filterIsInstance<LabExport.Imported.Case>().map { it.case }
    assertEquals(LabDecision.LOCAL, cases[0].expected!!.decision)
    assertEquals(LabDecision.REJECTED, cases[1].expected!!.decision)
  }

  @Test fun `damaged or newer entries are skipped alone`() {
    val text = """[{"group":"local","text":"x","expected":[{"type":"nada"}]},
      {"group":"local","text":"y","lab":{"version":99}},
      {"group":"local","text":"prendé la linterna","expected":[{"type":"torch","enabled":true}]}]"""
    val imported = LabExport.import(text, "1.59.0", 1L) { "id" }
    assertEquals(2, imported.count { it is LabExport.Imported.Skipped })
    assertEquals(1, imported.count { it is LabExport.Imported.Case })
    assertTrue(LabExport.import("no es json", "1", 1L) { "i" }.single() is LabExport.Imported.Skipped)
  }

  @Test fun `anonymization replaces contacts, numbers and places consistently`() {
    val message = PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana Pérez", content = "llego en 10")
    val c = LabCase("a1", 1L, "1.59.0", LabKind.WRONG_INTENT, LabOrigin.VOICE, "mandale a Ana Pérez al 11 4567 8901 que llego en 10",
      expected = LabOutcome(LabDecision.CONFIRMATION, listOf(message)), observed = LabOutcome(LabDecision.INSTINCT))
    val entry = LabExport.entry(c, anonymize = true)!!
    val text = entry.getString("text")
    assertFalse(text, "Ana" in text)
    assertFalse(text, "4567" in text)
    assertTrue(text, "Contacto 1" in text)
    assertTrue("short numbers and minutes stay", "en 10" in text)
    assertEquals("Contacto 1", entry.getJSONArray("expected").getJSONObject(0).getString("argument"))
    // Not anonymized: exactly what was kept.
    assertTrue("Ana Pérez" in LabExport.entry(c, anonymize = false)!!.getString("text"))
    // A date is no phone number.
    assertEquals("el 2026-11-18", Anonymizer.text("el 2026-11-18", Anonymizer.Names()))
  }

  @Test fun `stored state survives damaged cases and refuses a newer format`() {
    val good = LabCodec.case(case("prendé la linterna", null))
    val state = JSONObject().put("format", 1).put("cases", JSONArray().put(good).put(JSONObject().put("id", "roto")))
    assertEquals(1, LabCodec.decode(state.toString()).cases.size)
    assertTrue(runCatching { LabCodec.decode(JSONObject().put("format", 99).toString()) }.isFailure)
    val round = LabCodec.decode(LabCodec.encode(LabState(listOf(case("a", null)), retentionDays = 30, keepText = false)))
    assertEquals(30, round.retentionDays)
    assertFalse(round.keepText)
    assertFalse("automatic capture is off by default", LabState().autoCapture)
  }

  @Test fun `retention and the maximum are applied`() {
    val now = 400L * 86_400_000L
    val old = case("viejo", null).copy(id = "old", createdAt = now - 91L * 86_400_000L)
    val fresh = case("nuevo", null).copy(id = "new", createdAt = now)
    assertEquals(listOf("new"), LabCodec.prune(LabState(listOf(old, fresh)), now).cases.map { it.id })
    val many = (0 until LabCodec.MAX_CASES + 5).map { case("x", null).copy(id = "$it", createdAt = now - it) }
    assertEquals(LabCodec.MAX_CASES, LabCodec.prune(LabState(many), now).cases.size)
  }
}
