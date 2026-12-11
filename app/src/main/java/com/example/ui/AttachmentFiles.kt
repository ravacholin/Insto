package com.example.ui

import android.content.Context
import android.net.Uri
import java.io.File
import java.util.UUID

/**
 * A file picked in the panel, copied to Insto's cache before it goes to the agent's outbox (1.67.0): a content URI can
 * stop being readable once the panel closes. Blocking: off the main thread. Never logs the name nor the bytes.
 */
internal object AttachmentFiles {
  /** Slack's own limit is far above this; a phone attachment past it is surely a mistake. */
  const val MAX_BYTES = 100L * 1024 * 1024

  fun copy(context: Context, uri: Uri, name: String): File {
    val dir = File(context.cacheDir, "agent-attachments").apply { mkdirs() }
    val extension = name.substringAfterLast('.', "").takeIf { it.length in 1..8 && it.all(Char::isLetterOrDigit) }
    val target = File(dir, UUID.randomUUID().toString() + (extension?.let { ".$it" } ?: ""))
    try {
      val input = if (uri.scheme == "file") uri.path?.let(::File)?.inputStream() else context.contentResolver.openInputStream(uri)
      checkNotNull(input) { "sin datos" }.use { source ->
        target.outputStream().use { out ->
          val buffer = ByteArray(64 * 1024)
          var total = 0L
          while (true) {
            val read = source.read(buffer)
            if (read < 0) break
            total += read
            check(total <= MAX_BYTES) { "demasiado grande" }
            out.write(buffer, 0, read)
          }
        }
      }
      return target
    } catch (error: Exception) {
      target.delete()
      throw error
    }
  }
}
