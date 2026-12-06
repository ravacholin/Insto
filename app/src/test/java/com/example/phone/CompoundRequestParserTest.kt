package com.example.phone

import java.util.Calendar
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Chained requests (1.39.0): splitting, admission, one confirmation, the card line and «otra vez». JVM only. */
class CompoundRequestParserTest {
  private fun now(hour: Int = 12) = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
    clear()
    set(2026, Calendar.DECEMBER, 6, hour, 0)
  }

  private val parser = PhoneCommandParser({ now() })
  private fun parse(text: String, learned: Map<String, PhoneCommand> = emptyMap()) = runBlocking {
    CompoundRequestParser.parse(text, now()) { part ->
      learned[part]?.let { PhoneRoute.Local(it) to true } ?: (parser.parse(part) to false)
    }
  }

  @Test fun `splits on every connector, with or without a comma`() {
    listOf(" y", " y después", " y también", " y además", " después", " luego", ", y", ", después", ", luego,").forEach { joint ->
      val text = "Prendé la linterna$joint poné un timer de diez minutos"
      assertEquals(text, listOf(PhoneCommand.Torch(true), PhoneCommand.Timer(600)), parse(text)?.commands)
    }
  }

  @Test fun `three parts at most`() {
    assertEquals(listOf(PhoneCommand.Torch(true), PhoneCommand.Timer(600), PhoneCommand.Volume(VolumeOp.UP)),
      parse("Prendé la linterna y poné un timer de diez minutos y después subí el volumen")?.commands)
    assertNull(parse("Prendé la linterna y poné un timer de diez minutos y subí el volumen y pasá a la siguiente canción"))
  }

  @Test fun `an and inside a number, a time, a duration, days or a name never splits`() {
    assertNull(CompoundRequestParser.split("Despertame a las ocho y media"))
    assertNull(CompoundRequestParser.split("Temporizador de una hora y cuarto"))
    assertNull(CompoundRequestParser.split("Poné un timer de cuarenta y cinco minutos"))
    assertNull(CompoundRequestParser.split("Alarma los lunes y miércoles a las siete"))
    assertNull(CompoundRequestParser.split("Poné música de Simon y Garfunkel"))
    assertNull(CompoundRequestParser.split("Buscá «pan y queso» en YouTube"))
    assertEquals(listOf("Alarma a las 8 y media", "prendé la linterna"),
      CompoundRequestParser.split("Alarma a las 8 y media y prendé la linterna"))
  }

  @Test fun `negations, conditions, hypotheses and questions are never split`() {
    assertNull(parse("No prendas la linterna y poné un timer de diez minutos"))
    assertNull(parse("Prendé la linterna y no pongas un timer de diez minutos"))
    assertNull(parse("Si llueve prendé la linterna y poné un timer de diez minutos"))
    assertNull(parse("Si fuera de noche prendería la linterna y pondría un timer"))
    assertNull(parse("¿Prendo la linterna y pongo un timer de diez minutos?"))
  }

  @Test fun `a part that is not local leaves the whole request on today's path`() {
    assertNull(parse("Prendé la linterna y explicame la Revolución francesa"))
    assertNull(parse("Prendé la linterna y poné una alarma"))
    assertNull(parse("Prendé la linterna y prendé la linterna"))
  }

  @Test fun `forbidden steps are never chained`() {
    assertNull(parse("Llamá a Ana y prendé la linterna"))
    assertFalse(CompoundChainPolicy.allowed(PhoneCommand.Dial("Ana")))
    listOf(PlatformAction.MESSAGE_SEND, PlatformAction.FILE_DELETE, PlatformAction.CALENDAR_DELETE, PlatformAction.ROUTINE_RUN,
      PlatformAction.ROUTINE_IMPORT, PlatformAction.INSTINCT_CAPABILITY, PlatformAction.CALL_DIRECT, PlatformAction.FILE_OPEN)
      .forEach { assertFalse(it.name, CompoundChainPolicy.allowed(PhoneCommand.Platform(it))) }
    assertTrue(CompoundChainPolicy.allowed(PhoneCommand.Alarm(7, 0)))
    assertTrue(CompoundChainPolicy.allowed(PhoneCommand.Platform(PlatformAction.DND_ON)))
  }

  @Test fun `voice repeats and corrections are not chain parts`() {
    assertNull(parse("Prendé la linterna y otra vez"))
    assertNull(parse("Prendé la linterna y no, mejor a las 7:30"))
  }

  @Test fun `a learned phrase may be a part`() {
    val learned = mapOf("poné modo cine" to PhoneCommand.TemporaryMode(ModeKind.SILENT, 7200))
    assertEquals(listOf(PhoneCommand.Torch(true), PhoneCommand.TemporaryMode(ModeKind.SILENT, 7200)),
      parse("Prendé la linterna y poné modo cine", learned)?.commands)
  }

  @Test fun `one confirmation when a step would ask on its own`() {
    val noon = now(12)
    assertTrue(CompoundChainPolicy.needsConfirmation(PhoneCommand.TemporaryMode(ModeKind.DND, 3600), noon))
    assertTrue(CompoundChainPolicy.needsConfirmation(PhoneCommand.Alarm(7, 0), noon))
    assertFalse(CompoundChainPolicy.needsConfirmation(PhoneCommand.Alarm(19, 0), noon))
    assertFalse(CompoundChainPolicy.needsConfirmation(PhoneCommand.Torch(true), noon))
    assertFalse(CompoundChainPolicy.needsConfirmation(PhoneCommand.Timer(600), noon))
  }

  @Test fun `the card line names each step and its mark`() {
    assertEquals("Alarma 7:00 ✓ · No molestar 1 h ✓", CompoundChainPolicy.line(listOf(
      PhoneCommand.Alarm(7, 0) to CompoundChainPolicy.Mark.DONE,
      PhoneCommand.TemporaryMode(ModeKind.DND, 3600) to CompoundChainPolicy.Mark.DONE)))
    assertEquals("Linterna ✗ · Temporizador 10 min –", CompoundChainPolicy.line(listOf(
      PhoneCommand.Torch(true) to CompoundChainPolicy.Mark.FAILED, PhoneCommand.Timer(600) to CompoundChainPolicy.Mark.SKIPPED)))
    assertEquals("Temporizador 1 h 30 min · Volumen 30 %",
      CompoundChainPolicy.preview(listOf(PhoneCommand.Timer(5400), PhoneCommand.Volume(VolumeOp.SET, 30))))
  }

  @Test fun `otra vez repeats a whole chain only when every step is there and repeatable`() {
    val zone = TimeZone.getTimeZone("UTC")
    val at = Calendar.getInstance(zone).apply { clear(); set(2026, Calendar.DECEMBER, 6, 11, 0) }.timeInMillis
    fun step(i: Int, command: PhoneCommand, verdict: OutcomeVerdict = OutcomeVerdict.VERIFIED) =
      PanelHistory.Entry("s$i", command, PanelHistoryPolicy.name(command), at + i, verdict, PanelHistory.ChainStep("c1", i, 2))
    val torch = step(0, PhoneCommand.Torch(true))
    val timer = step(1, PhoneCommand.Timer(600))
    val selected = ActionRepeatPolicy.select(RepeatRequest.Last, listOf(timer, torch), at + 60_000, zone, null)
    assertEquals(ActionRepeatPolicy.Selection.Chain(listOf(torch, timer)), selected)
    // A step missing (pruned or deleted) or one that failed: the chain is not repeated.
    assertEquals(ActionRepeatPolicy.Selection.Refused, ActionRepeatPolicy.select(RepeatRequest.Last, listOf(timer), at + 60_000, zone, null))
    val failed = step(1, PhoneCommand.Timer(600), OutcomeVerdict.NOT_ACHIEVED)
    assertEquals(ActionRepeatPolicy.Selection.Refused, ActionRepeatPolicy.select(RepeatRequest.Last, listOf(failed, torch), at + 60_000, zone, null))
  }

  @Test fun `chain steps keep their place in the journal's message id`() {
    val ticket = PanelHistory.chainTicket(PhoneCommand.Timer(600), "abc123", 1, 3, parent = "first", at = 0)!!
    assertEquals(PanelHistory.ChainStep("abc123", 1, 3), PanelHistory.chainOf(ticket.messageId))
    assertEquals("first", ticket.parent)
    assertNull(PanelHistory.chainOf("panel-1234"))
  }
}
