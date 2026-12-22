package com.example.phone

import java.io.File

/**
 * 1.91.0: the files of what the interpretation layer no longer has (the comparison of architectures, the shadow mode,
 * the adaptive speculation and the rules on trial). They go at the start, off the main thread and silently, with the
 * copies [DurableFiles] kept of them. Nothing to do when none is there; no other file is touched.
 */
object InterpretationLeftovers {
  internal val FILES = listOf("architecture-run.json", "shadow-settings.json", "shadow-day.json", "shadow-records.json",
    "speculation-policy.json", "activated-rules.json")

  /** [directory] is `noBackupFilesDir`, where all of them lived. */
  fun clean(directory: File) {
    val names = runCatching { directory.list() }.getOrNull() ?: return
    for (name in names) if (FILES.any { name == it || name.startsWith("$it.") }) runCatching { File(directory, name).delete() }
  }
}
