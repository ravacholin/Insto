package com.example.phone

import java.util.TimeZone
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** «Guardá eso como…» (1.48.0): what «eso» is, which names are refused, and the routine's codec with its origin. */
class RoutineDemonstrationTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private val now = 1_765_000_000_000L
  private var ids = 0

  private fun entry(command: PhoneCommand, minutesAgo: Double, verdict: OutcomeVerdict = OutcomeVerdict.VERIFIED) =
    PanelHistory.Entry("e${ids++}", command, "x", now - (minutesAgo * 60_000).toLong(), verdict)

  @Test fun `eso is what finished in the last ten minutes, in order`() {
    val torch = PhoneCommand.Torch(true)
    val volume = PhoneCommand.Volume(VolumeOp.SET, 30)
    val pause = PhoneCommand.Media(MediaOp.PAUSE)
    val steps = RoutineDemonstration.select(listOf(
      entry(pause, 2.0), entry(torch, 9.0), entry(volume, 5.0),
      entry(PhoneCommand.Timer(300), 11.0), // outside the window
      entry(PhoneCommand.Torch(false), 1.0, OutcomeVerdict.NOT_ACHIEVED), // failed
      entry(PhoneCommand.Dial("+5411"), 3.0), // the history never keeps it, but even so
    ), now, zone)
    assertEquals(listOf(torch, volume, pause), steps.map { it.command })
    assertTrue(steps.all { it.included })
  }

  @Test fun `repeats in a row count once and only the last eight stay`() {
    val entries = (1..10).map { entry(PhoneCommand.Volume(VolumeOp.SET, it * 5), 9.5 - it * 0.5) } +
      listOf(entry(PhoneCommand.Torch(true), 0.4), entry(PhoneCommand.Torch(true), 0.3), entry(PhoneCommand.Torch(true), 0.2))
    val steps = RoutineDemonstration.select(entries, now, zone)
    assertEquals(RoutineDemonstration.MAX_STEPS, steps.size)
    assertEquals(PhoneCommand.Torch(true), steps.last().command)
    assertEquals(1, steps.count { it.command == PhoneCommand.Torch(true) })
    assertEquals(PhoneCommand.Volume(VolumeOp.SET, 20), steps.first().command)
  }

  @Test fun `a fixed time or a stale step is shown crossed out with why`() {
    val alarm = PhoneCommand.Alarm(7, 0)
    val dated = PhoneCommand.Alarm(7, 0, date = "2020-01-01")
    val fixedEnd = PhoneCommand.TemporaryMode(ModeKind.DND, 3600, deadlineMillis = now + 3_600_000)
    val steps = RoutineDemonstration.select(listOf(entry(alarm, 4.0), entry(dated, 3.0), entry(fixedEnd, 2.0),
      entry(PhoneCommand.Torch(true), 1.0)), now, zone)
    assertEquals("es una alarma: podría duplicarse", steps[0].excluded)
    assertEquals("ya pasó", steps[1].excluded)
    assertEquals("tiene hora fija", steps[2].excluded)
    assertNull(steps[3].excluded)
  }

  @Test fun `nothing done gives nothing to save`() {
    assertTrue(RoutineDemonstration.select(listOf(entry(PhoneCommand.Torch(true), 30.0)), now, zone).isEmpty())
  }

  @Test fun `a name that already means another action, a scene or a phrase is refused`() {
    val parser = PhoneCommandParser()
    val none: (String) -> Boolean = { false }
    assertNotNull(RoutineDemonstration.nameProblem("prendé la linterna", emptySet(), parser::parse, none))
    assertNotNull(RoutineDemonstration.nameProblem("Modo clase", setOf("clase"), parser::parse, none))
    assertNotNull(RoutineDemonstration.nameProblem("buenas noches", emptySet(), parser::parse, { true }))
    assertNotNull(RoutineDemonstration.nameProblem("  ", emptySet(), parser::parse, none))
    assertNotNull(RoutineDemonstration.nameProblem("cancelar", emptySet(), parser::parse, none))
    assertNull(RoutineDemonstration.nameProblem("modo cine", emptySet(), parser::parse, none))
    assertNull(RoutineDemonstration.nameProblem("llegué", emptySet(), parser::parse, none))
  }

  @Test fun `an existing routine's own name is only free when it is the one replaced`() {
    val names = mapOf(RoutineDemonstration.key("modo cine") to "modo cine")
    val meaning: (String) -> PhoneRoute = { RoutineVoice.parse(RoutineDemonstration.key(it), names) ?: PhoneRoute.Instinct }
    assertNull(RoutineDemonstration.nameProblem("Modo cine", emptySet(), meaning, { false }, replacing = RoutineDemonstration.key("modo cine")))
    assertNotNull(RoutineDemonstration.nameProblem("modo cine", emptySet(), meaning, { false }, replacing = RoutineDemonstration.key("modo lectura")))
  }

  @Test fun `the voice reads save, delete and the name, nothing else`() {
    assertEquals(RoutineVoiceRequest.Save("modo cine"), RoutineVoice.request("Guardá eso como modo cine"))
    assertEquals(RoutineVoiceRequest.Save("llegué"), RoutineVoice.request("guardá lo que hice como llegué"))
    assertEquals(RoutineVoiceRequest.Save("modo lectura"), RoutineVoice.request("Acordate de esto como modo lectura."))
    assertEquals(RoutineVoiceRequest.Delete("modo cine"), RoutineVoice.request("borrá la rutina modo cine"))
    assertNull(RoutineVoice.request("guardá a Juan como el contador"))
    val names = mapOf(RoutineDemonstration.key("modo cine") to "Modo cine")
    val run = PhoneRoute.Local(PhoneCommand.Platform(PlatformAction.ROUTINE_RUN, "Modo cine"))
    assertEquals(run, RoutineVoice.parse("modo cine", names))
    assertEquals(run, RoutineVoice.parse("activa modo cine", names))
    assertNull(RoutineVoice.parse("modo cinema", names))
    assertNull(RoutineVoice.parse("modo cine", emptyMap()))
  }

  @Test fun `the origin is stored and a file without it reads as before`() {
    val demonstrated = ConfiguredRoutine("Modo cine", listOf(PhoneCommand.Torch(false)), origin = RoutineOrigin.USER_DEMONSTRATED)
    val imported = ConfiguredRoutine("Estudio", listOf(PhoneCommand.Timer(1500)))
    val text = ConfiguredRoutineStore.encode(listOf(demonstrated, imported))
    assertEquals(listOf(demonstrated, imported), ConfiguredRoutineStore.decode(text))
    // Before 1.48.0 there was no «origin»: an imported routine still writes none.
    assertFalse(JSONArray(text).getJSONObject(1).has("origin"))
    val old = """[{"name":"Estudio","commands":[{"type":"timer","seconds":1500,"label":""}]}]"""
    assertEquals(RoutineOrigin.IMPORTED, ConfiguredRoutineStore.decode(old).single().origin)
    // A backup for older versions carries the origin apart.
    assertFalse(ConfiguredRoutineStore.encode(listOf(demonstrated), includeOrigin = false).contains("origin"))
  }

  @Test fun `a routine never keeps a mode that ends on a condition`() {
    val until = PhoneCommand.TemporaryMode(ModeKind.DND, UntilRules.CAP_SECONDS, until = UntilCondition(UntilKind.HEADPHONES_OFF))
    val text = """[{"name":"X","commands":[${PhoneCommandCodec.encode(until)}]}]"""
    assertTrue(runCatching { ConfiguredRoutineStore.decode(text) }.isFailure)
    assertEquals("termina cuando pasa algo", RoutineDemonstration.step(until, now, zone).excluded)
  }
}
