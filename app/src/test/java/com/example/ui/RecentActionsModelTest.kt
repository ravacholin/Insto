package com.example.ui

import com.example.phone.ConfiguredRoutine
import com.example.phone.OutcomeVerdict
import com.example.phone.PanelHistory
import com.example.phone.PhoneCommand
import com.example.phone.VolumeOp
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Grouping by the command's structure, days, the main button and the suggestions: local and deterministic. */
class RecentActionsModelTest {
  private val zone = TimeZone.getTimeZone("America/Argentina/Buenos_Aires")
  private val now = 1_800_000_000_000L // 2027-01-15 05:00 in Buenos Aires
  private val hour = 3_600_000L
  private fun entry(id: String, command: PhoneCommand, ago: Long, verdict: OutcomeVerdict = OutcomeVerdict.VERIFIED, summary: String = command.toString()) =
    PanelHistory.Entry(id, command, summary, now - ago, verdict)

  @Test fun `identical commands are one group, the runs stay listed`() {
    val torch = PhoneCommand.Torch(true)
    val built = RecentActionsModel.build(listOf(
      entry("a", torch, hour), entry("b", PhoneCommand.Volume(VolumeOp.SET, 40), 2 * hour),
      entry("c", torch, 3 * hour, OutcomeVerdict.NOT_ACHIEVED, summary = "texto distinto")), emptyList(), now, zone)
    val groups = built.days.flatMap { it.groups }
    assertEquals(2, groups.size)
    val torchGroup = groups.first()
    assertEquals("a", torchGroup.id)
    assertEquals(listOf("a", "c"), torchGroup.ids)
    assertEquals(RecentActions.Status.DONE, torchGroup.status)
    assertEquals(RecentActions.Primary.REPEAT, torchGroup.primary)
    assertEquals(listOf("Hoy"), built.days.map { it.label })
  }

  @Test fun `the canonical form compares structure and values, not wording`() {
    assertEquals(RecentActionsModel.canonical(PhoneCommand.Volume(VolumeOp.SET, 40)), RecentActionsModel.canonical(PhoneCommand.Volume(VolumeOp.SET, 40)))
    assertNotEquals(RecentActionsModel.canonical(PhoneCommand.Volume(VolumeOp.SET, 40)), RecentActionsModel.canonical(PhoneCommand.Volume(VolumeOp.SET, 41)))
    // Embedded parameters in another key order are the same command.
    val a = PhoneCommand.Platform(com.example.phone.PlatformAction.INSTINCT_CAPABILITY, "omniremote_volume", content = """{"device":"tv","percent":20}""")
    val b = a.copy(content = """{"percent":20,"device":"tv"}""")
    assertEquals(RecentActionsModel.canonical(a), RecentActionsModel.canonical(b))
  }

  @Test fun `retry, check and edit are told apart`() {
    fun primary(verdict: OutcomeVerdict, command: PhoneCommand = PhoneCommand.Torch(true)) =
      RecentActionsModel.build(listOf(entry("x", command, hour, verdict)), emptyList(), now, zone).days.single().groups.single().primary
    assertEquals(RecentActions.Primary.RETRY, primary(OutcomeVerdict.NOT_ACHIEVED))
    assertEquals(RecentActions.Primary.CHECK, primary(OutcomeVerdict.INDETERMINATE))
    assertEquals(RecentActions.Primary.REPEAT, primary(OutcomeVerdict.NOT_OBSERVABLE))
    assertEquals("a past date is edited, never repeated", RecentActions.Primary.EDIT,
      primary(OutcomeVerdict.VERIFIED, PhoneCommand.Alarm(4, 0, date = "2027-01-15")))
  }

  @Test fun `a run still under way is neither done, failed nor unconfirmed, and is never repeated from its row`() {
    val running = PanelHistory.Entry("r", PhoneCommand.Timer(600), "Temporizador", now - 1_000, OutcomeVerdict.INDETERMINATE, running = true)
    val group = RecentActionsModel.build(listOf(running, entry("old", PhoneCommand.Timer(600), hour)), emptyList(), now, zone)
      .days.single().groups.single()
    assertEquals(RecentActions.Status.RUNNING, group.status)
    assertEquals(RecentActions.Primary.CHECK, group.primary)
    assertEquals(listOf(RecentActions.Status.RUNNING, RecentActions.Status.DONE), group.runs.map { it.status })
    assertEquals("En curso", RecentActions.Status.RUNNING.label)
  }

  @Test fun `days are labelled in the device's zone`() {
    val built = RecentActionsModel.build(listOf(entry("a", PhoneCommand.Torch(true), hour), entry("b", PhoneCommand.Torch(false), 26 * hour),
      entry("c", PhoneCommand.Timer(60), 80 * hour)), emptyList(), now, zone)
    assertEquals("Hoy", built.days[0].label)
    assertEquals("Ayer", built.days[1].label)
    assertTrue(built.days[2].label, built.days[2].label.endsWith("/01"))
  }

  @Test fun `frequent actions are suggested, never pinned ones, and pinned ones know their quick action`() {
    val timer = PhoneCommand.Timer(720)
    val runs = (1..4).map { entry("t$it", timer, it * hour) } + (1..2).map { entry("v$it", PhoneCommand.Volume(VolumeOp.SET, 40), it * hour) }
    val built = RecentActionsModel.build(runs, emptyList(), now, zone)
    assertEquals(listOf("t1"), built.suggestions.map { it.id })
    val routine = ConfiguredRoutine("Temporizador 12", listOf(timer))
    val pinned = RecentActionsModel.build(runs, listOf(routine), now, zone)
    assertTrue(pinned.suggestions.isEmpty())
    val group = pinned.days.flatMap { it.groups }.first { it.id == "t1" }
    assertEquals(routine.id, group.pinnedRoutineId)
    assertEquals(false, group.canPin)
    assertNull(pinned.days.flatMap { it.groups }.first { it.id == "v1" }.pinnedRoutineId)
  }

  @Test fun `old runs weigh less than recent ones`() {
    val old = (1..3).map { entry("o$it", PhoneCommand.Timer(300), 6 * 24 * hour + it * hour) }
    val recent = (1..3).map { entry("r$it", PhoneCommand.Timer(600), it * hour) }
    assertEquals(listOf("r1", "o1"), RecentActionsModel.suggestions(old + recent, emptySet(), now).map { it.id })
  }
}
