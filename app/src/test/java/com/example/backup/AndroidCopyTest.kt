package com.example.backup

import com.example.phone.ClockTime
import com.example.phone.DurableFiles
import com.example.phone.NotesBook
import com.example.phone.NotesStore
import com.example.phone.TimeReminder
import com.example.phone.TimeReminderBook
import java.io.File
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.concurrent.CountDownLatch
import kotlin.concurrent.thread
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** 1.98.0: the mirror of the notes and reminders that Android's backup carries, over real files. JVM only. */
class AndroidCopyTest {
  @get:Rule val folder = TemporaryFolder()
  private val zone = ZoneId.of("America/Argentina/Buenos_Aires")
  private var now = LocalDateTime.parse("2026-12-22T10:00").atZone(zone).toInstant().toEpochMilli()

  /** A phone: [files] travels in Android's backup, [own] does not. A new process is another [start]. */
  private inner class Phone(name: String) {
    val files: File = folder.newFolder("$name-files")
    val own: File = folder.newFolder("$name-own")
    var armed: Long? = null
    var rules: List<UserReminderBackup>? = null
    var unreadableRules = false
    val notesFile = File(own, NotesStore.NOTES_FILE)
    val timedFile = File(own, TimeReminderBook.FILE)
    val mirror = File(files, AndroidCopies.MIRROR_FILE)
    lateinit var copy: AndroidCopy
    lateinit var notes: NotesStore

    init { start() }

    fun book() = TimeReminderBook(timedFile, object : TimeReminderBook.Notices {
      override fun showing(reminder: TimeReminder, due: Long) = false
      override fun show(reminder: TimeReminder, due: Long) = true
    }, { armed = it }, { now }, { zone })

    fun known(file: File) = file.exists() || DurableFiles.previousOf(file).exists() || DurableFiles.copiesOf(file).isNotEmpty()

    fun start() {
      copy = AndroidCopy(mirror, File(files, AndroidCopies.OFF_FILE), File(own, AndroidCopies.MARKER_FILE),
        object : AndroidCopy.Original<NotesBook> {
          override fun known() = known(notesFile)
          override fun stored() = if (notesFile.exists()) NotesBook.decode(notesFile.readText()) else null
          override fun restore(value: NotesBook) = NotesStore(notesFile, { now }).replace(value)
        },
        object : AndroidCopy.Original<List<TimeReminder>> {
          override fun known() = known(timedFile)
          override fun stored() = book().stored()
          override fun restore(value: List<TimeReminder>) { book().put(value, replace = false, max = Int.MAX_VALUE) }
        },
        object : AndroidCopy.Original<List<UserReminderBackup>> {
          override fun known() = !rules.isNullOrEmpty()
          override fun stored() = if (unreadableRules) throw IOException("diario") else rules
          override fun restore(value: List<UserReminderBackup>) { rules = value }
        }, { now }, { zone })
      notes = NotesStore(notesFile, { now }, ready = copy::ready)
    }

    fun note(text: String) { notes.update { it.addNote(text, now).book to Unit } }
    fun texts() = notes.read().notes.map { it.text }
    /** Android's backup: only what is in [files]. */
    fun backedUpTo(name: String) = Phone(name).also { files.copyRecursively(it.files, overwrite = true) }
  }

  private val once = TimeReminder("1", "pagar", LocalDate.parse("2026-12-23"), ClockTime.Exact(9, 0))
  private val later = TimeReminder("2", "viajar", LocalDate.parse("2027-01-15"), ClockTime.Exact(10, 0))
  private val daily = TimeReminder("3", "tomar agua", LocalDate.parse("2026-12-23"), ClockTime.Exact(9, 0), (1..7).toSet())

  private fun full(name: String = "viejo") = Phone(name).apply {
    note("leche"); book().put(listOf(once, later, daily), replace = false)
    copy.sync()
  }

  @After fun tearDown() { DurableFiles.beforeCommit = null }

  @Test fun `a new phone gets the notes and the reminders still to come, once, with the alarm armed`() {
    val old = full()
    now += 5 * 86_400_000L
    val new = old.backedUpTo("nuevo")
    new.copy.sync()
    assertEquals(listOf("leche"), new.texts())
    assertEquals(listOf(later, daily.copy(date = LocalDate.parse("2026-12-28"))), new.book().all())
    assertEquals(LocalDateTime.parse("2026-12-28T09:00").atZone(zone).toInstant().toEpochMilli(), new.armed)
    // Whatever is deleted afterwards stays deleted, with the mirror still there.
    old.mirror.copyTo(new.mirror, overwrite = true)
    new.notes.replace(NotesBook()); new.book().put(emptyList(), replace = true)
    new.start(); new.copy.ready()
    assertEquals(emptyList<String>(), new.texts()); assertEquals(emptyList<TimeReminder>(), new.book().all())
    new.copy.sync()
    assertEquals("{}", new.mirror.readText().let { text -> JSONObject(text).apply { remove("reminders") }.toString() })
  }

  @Test fun `it holds what Insto's own backup writes and nothing else`() {
    val json = JSONObject(full().mirror.readText())
    assertEquals(setOf("notes", "reminders"), json.keys().asSequence().toSet())
    assertEquals("leche", NotesSection.decode(json.getJSONObject("notes")).notes.single().text)
    assertEquals(listOf(once, later, daily), UserRemindersSection.decodeTimed(json.getJSONObject("reminders")))
  }

  @Test fun `an update with data on the phone restores nothing and starts its mirror`() {
    val phone = Phone("a")
    NotesStore(phone.notesFile, { now }).replace(NotesBook().addNote("de antes", now).book)
    phone.copy.sync()
    assertEquals(listOf("de antes"), phone.texts())
    assertTrue("de antes" in phone.mirror.readText())
  }

  @Test fun `a damaged original is not a new installation, and the mirror keeps its last good copy`() {
    val phone = full()
    phone.notesFile.writeText("{roto"); DurableFiles.previousOf(phone.notesFile).delete()
    phone.unreadableRules = true
    phone.copy.sync()
    assertTrue("before it is set aside", "leche" in phone.mirror.readText())
    assertEquals(emptyList<String>(), phone.texts())
    phone.start(); phone.copy.sync()
    assertEquals("nothing is restored over it", emptyList<String>(), phone.texts())
    assertTrue("after it was set aside", "leche" in phone.mirror.readText())

    val other = full("otro").backedUpTo("con-dañado")
    File(other.own, NotesStore.NOTES_FILE + ".ilegible-5").writeText("{roto")
    other.copy.ready()
    assertEquals(emptyList<String>(), other.texts())
  }

  @Test fun `off erases the mirror, writes no more and travels to the next phone`() {
    val phone = full()
    phone.copy.enable(false)
    assertFalse(phone.mirror.exists())
    phone.note("pan"); phone.copy.sync()
    assertFalse(phone.mirror.exists())
    assertFalse(phone.backedUpTo("nuevo").copy.enabled)
    phone.copy.enable(true)
    assertTrue("pan" in phone.mirror.readText())
  }

  @Test fun `a damaged reminder does not take the others, and stays aside on the phone`() {
    val old = full()
    old.mirror.writeText(old.mirror.readText().replace("\"viajar\"", "\"\""))
    val new = old.backedUpTo("nuevo")
    new.copy.sync()
    assertEquals(listOf("pagar", "tomar agua"), new.book().all().map { it.text })
    assertEquals(listOf("leche"), new.texts())
    assertEquals(1, new.own.listFiles()!!.count { ".ilegible-" in it.name })
    assertEquals(0, new.files.listFiles()!!.count { ".ilegible-" in it.name })
  }

  @Test fun `a restoration cut at any write goes on at the next start and repeats nothing`() {
    val old = full()
    for (cut in listOf(NotesStore.NOTES_FILE, TimeReminderBook.FILE, AndroidCopies.MARKER_FILE)) {
      val new = old.backedUpTo("corte-$cut")
      DurableFiles.beforeCommit = { if (it.name == cut) throw IOException("cortado") }
      assertThrows(IOException::class.java) { new.copy.ready() }
      // What was not brought back yet cannot be written over, nor the mirror emptied.
      assertThrows(IOException::class.java) { new.note("nueva") }
      new.copy.sync()
      assertEquals(old.mirror.readText(), new.mirror.readText())
      DurableFiles.beforeCommit = null
      new.start(); new.copy.sync()
      assertEquals(cut, listOf("leche"), new.texts())
      assertEquals(cut, listOf(once, later, daily), new.book().all())
    }
  }

  @Test fun `a mirror that cannot be written leaves the original alone and the previous mirror whole`() {
    val phone = full()
    val before = phone.mirror.readText()
    phone.note("pan")
    DurableFiles.beforeCommit = { if (it == phone.mirror) throw IOException("lleno") }
    phone.copy.sync()
    assertEquals(before, phone.mirror.readText())
    assertEquals(listOf("pan", "leche"), phone.texts())
  }

  @Test fun `however they race, a first note and a first copy never empty what came from the backup`() {
    val old = full()
    repeat(40) { round ->
      val new = old.backedUpTo("carrera-$round")
      val go = CountDownLatch(1)
      val failures = java.util.Collections.synchronizedList(ArrayList<Throwable>())
      val work = listOf<() -> Unit>({ new.copy.sync() }, { new.note("nueva") }, { new.texts() }, { new.copy.sync() })
        .map { job -> thread { go.await(); runCatching(job).onFailure(failures::add) } }
      go.countDown(); work.forEach { it.join() }
      assertEquals(emptyList<Throwable>(), failures)
      new.copy.sync()
      assertEquals(setOf("nueva", "leche"), new.texts().toSet())
      assertEquals(setOf("nueva", "leche"),
        NotesSection.decode(JSONObject(new.mirror.readText()).getJSONObject("notes")).notes.map { it.text }.toSet())
      assertEquals(listOf(once, later, daily), new.book().all())
    }
  }

  @OptIn(ExperimentalCoroutinesApi::class)
  @Test fun `changes in a row are copied once, and one that arrives while copying is not lost`() = runTest {
    var copies = 0
    lateinit var soon: Grouped
    soon = Grouped(this, 2_000) { if (++copies == 1) soon.ask() }
    repeat(5) { soon.ask() }
    assertEquals(0, copies)
    advanceUntilIdle()
    assertEquals(2, copies)
  }

  @Test fun `the full copy is told with its date, and only a whole one with the secrets counts`() {
    val full = FullBackups(File(folder.root, FullBackups.LAST_FILE))
    assertNull(full.last())
    assertEquals("Todavía no hiciste una copia completa", FullBackups.line(null, zone))
    assertTrue(FullBackups.isDue(null, now))
    full.note(now)
    assertEquals("Última copia completa: 22/12/2026", FullBackups.line(full.last(), zone))
    assertFalse(FullBackups.isDue(now, now + 30 * 86_400_000L)); assertTrue(FullBackups.isDue(now, now + 31 * 86_400_000L))
    val present = setOf(BackupCategory.NOTES, BackupCategory.SCENES)
    assertTrue(FullBackups.isFull(present, present, secrets = true))
    assertFalse(FullBackups.isFull(present, present, secrets = false))
    assertFalse(FullBackups.isFull(setOf(BackupCategory.NOTES), present, secrets = true))
  }
}
