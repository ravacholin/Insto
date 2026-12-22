package com.example.phone

import com.example.phone.MissedRequests.Origin
import com.example.phone.MissedRequests.State
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Lo que resolvió la IA»: what is kept, for how long, and how it is judged. */
class AiResolvedTest {
  private val day = 86_400_000L
  private val on = State(aiEnabled = true)
  private val ok = PhoneActionResult("ok", outcome = PhoneActionOutcome.COMPLETED)

  private fun State.add(text: String, command: PhoneCommand = PhoneCommand.Media(MediaOp.PAUSE), at: Long = 1_000,
    stage: AiStage = AiStage.EXTRACTION, origin: Origin = Origin()) =
    AiResolved.record(this, text, command, stage, 1_200, at, origin)

  @Test fun `off by default, nothing is kept`() {
    assertTrue(State().add("pará lo que estoy escuchando").aiEntries.isEmpty())
  }

  @Test fun `a request the model resolved is kept with its command, stage and latency`() {
    val entry = on.add("pará lo que estoy escuchando").aiEntries.single()
    assertEquals(AiStage.EXTRACTION, entry.stage)
    assertEquals(1_200, entry.latencyMillis)
    assertEquals(PhoneCommand.Media(MediaOp.PAUSE), PhoneCommandCodec.decode(org.json.JSONObject(entry.command)))
  }

  @Test fun `two forms of the same request are one entry with its count`() {
    val state = on.add("Pará lo que estoy escuchando", at = 1_000).add("che, pará lo que estoy escuchando porfa", at = 2_000)
    assertEquals(2, state.aiEntries.single().count)
  }

  @Test fun `calls, messages, files, quotes, shared texts and dictations are never kept`() {
    assertTrue(on.add("llamá a Ana", PhoneCommand.Dial("Ana")).aiEntries.isEmpty())
    assertTrue(on.add("mandale hola a Ana", PhoneCommand.Platform(PlatformAction.MESSAGE_SEND, "Ana", content = "hola")).aiEntries.isEmpty())
    assertTrue(on.add("abrí el informe", PhoneCommand.Platform(PlatformAction.FILE_OPEN, "informe")).aiEntries.isEmpty())
    assertTrue(on.add("guardá casa como Corrientes 100", PhoneCommand.SavePlace("casa", "Corrientes 100")).aiEntries.isEmpty())
    assertTrue(on.add("poné «hola» en pausa").aiEntries.isEmpty())
    assertTrue(on.add("pará lo que estoy escuchando", origin = Origin(shared = true)).aiEntries.isEmpty())
    assertTrue(on.add("pará lo que estoy escuchando", origin = Origin(dictation = true)).aiEntries.isEmpty())
    assertTrue(on.add("no pares lo que estoy escuchando").aiEntries.isEmpty())
  }

  @Test fun `same retention as what was not understood`() {
    val old = on.add("pará lo que estoy escuchando", at = 0)
    assertTrue(MissedRequests.prune(old, 7 * day).aiEntries.isEmpty())
    var many = on
    repeat(MissedRequests.MAX_ENTRIES + 5) { many = many.add("pedido número $it", at = 1_000L + it) }
    assertEquals(MissedRequests.MAX_ENTRIES, many.aiEntries.size)
  }

  @Test fun `export is shaped like the corpus`() {
    val exported = JSONArray(AiResolved.export(on.add("pará lo que estoy escuchando")))
    val item = exported.getJSONObject(0)
    assertEquals("field", item.getString("group"))
    assertEquals("pará lo que estoy escuchando", item.getString("text"))
    assertEquals(PhoneCommand.Media(MediaOp.PAUSE), PhoneCommandCodec.decode(item.getJSONArray("expected").getJSONObject(0)))
  }

  @Test fun `turning it off deletes the texts`() {
    val off = AiResolved.enable(on.add("pará lo que estoy escuchando"), false)
    assertTrue(off.aiEntries.isEmpty())
    assertEquals(off, MissedRequests.decode(MissedRequests.encode(off)))
  }

  @Test fun `the week counts only numbers`() {
    val days = listOf(LocalCounterDays.Day("2026-12-05", mapOf(LocalCounters.Key.REQUESTS_INTERPRETED to 10L,
      LocalCounters.Key.REQUESTS_NEEDED_AI to 3L)), LocalCounterDays.Day("2026-12-06",
      mapOf(LocalCounters.Key.REQUESTS_INTERPRETED to 10L, LocalCounters.Key.REQUESTS_NEEDED_AI to 1L)))
    assertEquals(4L to 20L, AiResolved.weekly(days))
  }

  @Test fun `the stage is the last remote one that ran`() {
    assertNull(AiStage.of(setOf(InterpretationStage.LOCAL)))
    assertEquals(AiStage.DECISIONS, AiStage.of(setOf(InterpretationStage.LOCAL, InterpretationStage.DECISIONS)))
    assertEquals(AiStage.EXTRACTION, AiStage.of(setOf(InterpretationStage.DECISIONS, InterpretationStage.EXTRACTION)))
    assertEquals(AiStage.GROQ, AiStage.of(setOf(InterpretationStage.DECISIONS, InterpretationStage.FALLBACK)))
  }

  @Test fun `succeeded follows the criterion of learned structures`() {
    val pause = PhoneCommand.Media(MediaOp.PAUSE)
    assertTrue(AiResolved.succeeded(pause, ok))
    assertTrue(AiResolved.succeeded(PhoneCommand.Timer(60), PhoneActionResult("ok", outcome = PhoneActionOutcome.HANDOFF)))
    assertFalse(AiResolved.succeeded(PhoneCommand.Volume(VolumeOp.UP), PhoneActionResult("ok", outcome = PhoneActionOutcome.HANDOFF)))
    assertFalse(AiResolved.succeeded(pause, PhoneActionResult("no", outcome = PhoneActionOutcome.REJECTED)))
    assertFalse(AiResolved.succeeded(pause, PhoneActionResult("¿seguro?", outcome = PhoneActionOutcome.COMPLETED, confirmation = pause)))
  }
}
