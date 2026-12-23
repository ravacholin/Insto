package com.example.backup

import android.content.Context
import com.example.BackgroundScope
import com.example.phone.AndroidUserReminderAccess
import com.example.phone.DurableFiles
import com.example.phone.InstinctCatalogPublisher
import com.example.phone.InstinctContextScheduler
import com.example.phone.InstinctExecutions
import com.example.phone.NotesBook
import com.example.phone.NotesStore
import com.example.phone.RuleOrigin
import com.example.phone.TimeReminder
import com.example.phone.TimeReminderBook
import com.example.phone.TimeReminders
import com.example.phone.UserReminders
import java.io.File
import kotlinx.coroutines.launch

/** [AndroidCopy] with the phone's stores (1.98.0): one per installation, shared by the process. Off the main thread. */
internal object AndroidCopies {
  const val MIRROR_FILE = "notes-reminders-copy.json"
  const val OFF_FILE = "notes-reminders-copy-off"
  const val MARKER_FILE = "notes-reminders-copy-ready"
  private const val GROUP_MILLIS = 2_000L

  private class Entry(val copy: AndroidCopy) {
    val soon = Grouped(BackgroundScope.scope, GROUP_MILLIS, copy::sync)
  }

  private val entries = HashMap<String, Entry>()

  private fun entry(app: Context): Entry = synchronized(entries) {
    entries.getOrPut(app.filesDir.path) {
      Entry(AndroidCopy(File(app.filesDir, MIRROR_FILE), File(app.filesDir, OFF_FILE), File(app.noBackupFilesDir, MARKER_FILE),
        Notes(app), Timed(app), Rules(app)))
    }
  }

  fun of(context: Context): AndroidCopy = entry(context.applicationContext).copy

  /** Before a store writes: what Android's backup kept is already back. Throws when it could not be written. */
  fun ready(context: Context) = of(context).ready()

  /** Something of the person's changed: the copy follows it in a moment. */
  fun changed(context: Context) = entry(context.applicationContext).soon.ask()

  /** With the process: restores first, then covers a change whose process died before copying it. */
  fun start(context: Context) = of(context).sync()

  /** Its file, its previous copy or one set aside: any of them says this is not a new installation. */
  private fun known(file: File): Boolean = file.exists() || DurableFiles.previousOf(file).exists() || DurableFiles.copiesOf(file).isNotEmpty()

  private class Notes(app: Context) : AndroidCopy.Original<NotesBook> {
    private val file = File(app.noBackupFilesDir, NotesStore.NOTES_FILE)
    override fun known() = known(file)
    override fun stored() = if (file.exists()) NotesBook.decode(file.readText()).prune(System.currentTimeMillis()) else null
    override fun restore(value: NotesBook) = NotesStore(file).replace(value)
  }

  private class Timed(private val app: Context) : AndroidCopy.Original<List<TimeReminder>> {
    override fun known() = known(File(app.noBackupFilesDir, TimeReminderBook.FILE))
    override fun stored() = TimeReminders.rawBook(app).stored()
    /** Saving them arms the alarm of the next one. «Recordarme en 10 min» may have left more than the limit. */
    override fun restore(value: List<TimeReminder>) {
      TimeReminders.rawBook(app).put(value, replace = false, max = Int.MAX_VALUE)
      later(app)
    }
  }

  private class Rules(private val app: Context) : AndroidCopy.Original<List<UserReminderBackup>> {
    private fun all() = InstinctExecutions.existingJournal(app)?.contextRules()?.filter { it.origin == RuleOrigin.USER }
    override fun known() = !all().isNullOrEmpty()
    override fun stored() = all()?.let(AndroidUserReminderAccess::live)
    override fun restore(value: List<UserReminderBackup>) {
      if (value.isEmpty()) return
      InstinctExecutions.journal(app).restoreUserRules(value.mapNotNull { UserReminders.restored(app, it) })
      UserReminders.noteActive(true)
      later(app)
    }
  }

  /** What a new reminder does besides being saved, out of the restoration's lock: its alarms and the agent's count. */
  private fun later(app: Context) {
    BackgroundScope.scope.launch {
      runCatching { InstinctCatalogPublisher.changed(app) }
      runCatching { InstinctContextScheduler.signal(app) }
    }
  }
}
