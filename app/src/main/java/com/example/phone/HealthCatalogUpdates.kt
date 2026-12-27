package com.example.phone

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** A fixed window gives continuous traffic a delivery deadline. Loss of availability can end the window early. */
internal class HealthCatalogUpdates(private val intervalMillis: Long = 5_000) {
  private var advertised = emptyMap<String, String>()
  private val changes = Channel<Unit>(Channel.CONFLATED)
  private val losses = Channel<Unit>(Channel.CONFLATED)

  /** Called by the single snapshot collector. Only what the catalog's hash reads counts ([publicationKey]). */
  fun observe(diagnostics: Map<String, HealthDiagnostic>) {
    val latest = diagnostics.mapNotNull { (id, row) -> row.publicationKey()?.let { id to it } }.toMap()
    if (latest == advertised) return
    val loss = latest.any { (id, key) -> advertised[id] != key }
    advertised = latest
    request(loss)
  }

  fun request(loss: Boolean) {
    if (loss) losses.trySend(Unit) else changes.trySend(Unit)
  }

  suspend fun publish(send: () -> Unit) {
    while (true) {
      val urgent = select {
        losses.onReceive { true }
        changes.onReceive { false }
      }
      if (!urgent) withTimeoutOrNull(intervalMillis) { losses.receive() }
      changes.tryReceive()
      send()
    }
  }
}
