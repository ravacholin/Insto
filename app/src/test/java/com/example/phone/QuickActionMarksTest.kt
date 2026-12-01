package com.example.phone

import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Quick actions are marked routines: unpinning never deletes a routine it did not create; the migration keeps all. */
class QuickActionMarksTest {
  private val dir: File = Files.createTempDirectory("insto-quick").toFile()
  private val store = ConfiguredRoutineStore(File(dir, "configured-routines.json"))
  private val marks = QuickActionMarks(File(dir, QuickActionMarks.FILE_NAME))
  private val torch = PhoneCommand.Torch(true)
  private val study = ConfiguredRoutine("Estudio", listOf(PhoneCommand.Platform(PlatformAction.DND_ON), PhoneCommand.Volume(VolumeOp.SET, 20)))

  @After fun clean() { dir.deleteRecursively() }

  @Test fun `unpinning a quick action never deletes an existing routine`() {
    val oneStep = ConfiguredRoutine("Linterna", listOf(torch))
    store.save(listOf(study, oneStep))
    // A routine that already is that one step is marked, not duplicated.
    assertEquals(PanelHistory.Pin.Pinned("Linterna"), PanelHistory.pin(store, marks, torch))
    assertEquals(listOf(oneStep), PanelHistory.quickActions(store, marks))
    assertTrue(PanelHistory.unpin(store, marks, oneStep.id))
    assertEquals("the routine stays", listOf(study, oneStep), store.read())
    assertTrue(PanelHistory.quickActions(store, marks).isEmpty())
    assertFalse("a plain routine is not a quick action, so it cannot be unpinned", PanelHistory.unpin(store, marks, study.id))
    assertEquals(listOf(study, oneStep), store.read())
  }

  @Test fun `a routine the pin created goes with it`() {
    store.save(listOf(study))
    val pinned = PanelHistory.pin(store, marks, torch) as PanelHistory.Pin.Pinned
    assertEquals("Encender linterna", pinned.name)
    assertTrue(PanelHistory.pin(store, marks, torch) is PanelHistory.Pin.Refused)
    assertEquals(listOf(listOf(torch)), PanelHistory.quickActions(store, marks).map { it.commands })
    assertTrue(PanelHistory.unpin(store, marks, PanelHistory.quickActions(store, marks).single().id))
    assertEquals(listOf(study), store.read())
  }

  @Test fun `a pinned routine changed to several steps is kept on unpin`() {
    val pinned = PanelHistory.pin(store, marks, torch) as PanelHistory.Pin.Pinned
    val routine = store.read().single()
    assertEquals(pinned.name, routine.name)
    store.save(listOf(routine.copy(commands = listOf(torch, PhoneCommand.Volume(VolumeOp.SET, 10)))))
    assertTrue(PanelHistory.unpin(store, marks, routine.id))
    assertEquals(1, store.read().size)
  }

  @Test fun `unpin after replacing a routine with another one-step routine keeps the replacement`() {
    val pinned = PanelHistory.pin(store, marks, torch) as PanelHistory.Pin.Pinned
    val oldId = store.read().single().id
    val replacement = ConfiguredRoutine(pinned.name, listOf(PhoneCommand.Torch(false)))
    store.save(listOf(replacement))
    assertFalse(PanelHistory.unpin(store, marks, oldId))
    assertEquals(listOf(replacement), store.read())
    assertTrue(PanelHistory.quickActions(store, marks).isEmpty())
  }

  @Test fun `legacy ownership claims never authorize deleting a routine`() {
    val routine = ConfiguredRoutine("Encender linterna", listOf(torch))
    store.save(listOf(routine))
    File(dir, QuickActionMarks.FILE_NAME).writeText("""{"version":1,"items":[{"name":"Encender linterna","created":true}]}""")
    assertTrue(PanelHistory.unpin(store, marks, routine.id))
    assertEquals(listOf(routine), store.read())
  }

  @Test fun `the migration marks only routines that look exactly like a pin and deletes nothing`() {
    val pinnedBefore = ConfiguredRoutine("Encender linterna", listOf(torch))
    val second = ConfiguredRoutine("Encender linterna (2)", listOf(torch))
    val named = ConfiguredRoutine("Mi linterna", listOf(torch))
    store.save(listOf(study, pinnedBefore, second, named))
    assertEquals(listOf(pinnedBefore, second), PanelHistory.quickActions(store, marks))
    assertEquals(listOf(QuickActionMarks.mark(pinnedBefore, false), QuickActionMarks.mark(second, false)), marks.read())
    // Migrated marks are of unknown origin: unpinning keeps the routine.
    assertTrue(PanelHistory.unpin(store, marks, pinnedBefore.id))
    assertEquals(4, store.read().size)
  }

  @Test fun `a damaged marks file loses only the marks`() {
    store.save(listOf(study))
    File(dir, QuickActionMarks.FILE_NAME).writeText("{no")
    assertTrue(PanelHistory.quickActions(store, marks).isEmpty())
    assertEquals(listOf(study), store.read())
  }
}
