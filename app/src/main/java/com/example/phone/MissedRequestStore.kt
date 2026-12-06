package com.example.phone

import android.content.Context
import android.util.AtomicFile
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * «Lo que no entendí» on the phone: one JSON file in the app's private storage, replaced atomically. Never sent over
 * the network, never added to Instinct's log, never in the backup. Call from a background thread.
 */
internal class MissedRequestStore private constructor(private val path: File) {
  private val file = AtomicFile(path)
  private val lock = DurableFiles.lockFor(path)
  private val state = MutableStateFlow<MissedRequests.State?>(null)

  /** The latest state, after the first [read]; null before. */
  val updates: StateFlow<MissedRequests.State?> = state.asStateFlow()

  fun read(now: Long = System.currentTimeMillis()): MissedRequests.State = synchronized(lock) {
    val stored = state.value ?: DurableFiles.readOrSetAside(path, MissedRequests.State()) {
      MissedRequests.decode(file.readFully().toString(Charsets.UTF_8))
    }
    MissedRequests.prune(stored, now).also { state.value = it }
  }

  fun update(now: Long = System.currentTimeMillis(), change: (MissedRequests.State) -> MissedRequests.State): MissedRequests.State =
    synchronized(lock) {
      val before = read(now)
      val after = change(before)
      if (after != before) runCatching { write(after) }
      state.value = after
      after
    }

  private fun write(value: MissedRequests.State) {
    if (value == MissedRequests.State()) {
      file.delete()
      return
    }
    val stream = file.startWrite()
    try {
      stream.write(MissedRequests.encode(value).toByteArray(Charsets.UTF_8))
      file.finishWrite(stream)
    } catch (error: Exception) {
      file.failWrite(stream)
      throw error
    }
  }

  companion object {
    const val FILE_NAME = "missed-requests.json"
    @Volatile private var instance: MissedRequestStore? = null

    fun of(context: Context): MissedRequestStore = instance ?: synchronized(this) {
      instance ?: MissedRequestStore(File(context.applicationContext.noBackupFilesDir, FILE_NAME)).also { instance = it }
    }
  }
}
