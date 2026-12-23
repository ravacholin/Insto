package com.example.backup

import com.example.phone.DurableFiles
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * When the last full copy was exported (1.98.0). Only a file that was written whole counts, with the secrets and with
 * every category that has something: it is the only one that brings everything back.
 */
internal class FullBackups(private val file: File) {
  fun last(): Long? = synchronized(DurableFiles.lockFor(file)) { runCatching { file.readText().trim().toLong() }.getOrNull() }

  fun note(at: Long) = synchronized(DurableFiles.lockFor(file)) { DurableFiles.commit(file, at.toString().toByteArray()) }

  companion object {
    const val LAST_FILE = "last-full-backup"
    const val NUDGE = "Conviene hacer una: es la única que lleva claves, escenas y frases aprendidas."
    private const val DAYS_30 = 30 * 24 * 60 * 60_000L

    fun of(context: android.content.Context) = FullBackups(File(context.applicationContext.filesDir, LAST_FILE))

    /** [present]: the categories with something to save. */
    fun isFull(selection: Set<BackupCategory>, present: Set<BackupCategory>, secrets: Boolean): Boolean =
      secrets && selection.containsAll(present.ifEmpty { BackupCategory.entries.toSet() })

    /** «Última copia completa: 22/12/2026». */
    fun line(last: Long?, zone: ZoneId = ZoneId.systemDefault()): String =
      if (last == null) "Todavía no hiciste una copia completa"
      else "Última copia completa: " + DateTimeFormatter.ofPattern("dd/MM/yyyy").format(Instant.ofEpochMilli(last).atZone(zone))

    /** Never, or more than 30 days ago. */
    fun isDue(last: Long?, now: Long): Boolean = last == null || now - last > DAYS_30
  }
}
