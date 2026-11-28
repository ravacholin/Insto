package com.example.phone

import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.withTimeoutOrNull

/** A fixed window gives continuous traffic a delivery deadline. Loss of availability can end the window early. */
internal class HealthCatalogUpdates(private val intervalMillis: Long = 5_000) {
  private var advertised = emptyMap<String, HealthDiagnostic>()
  private val changes = Channel<Unit>(Channel.CONFLATED)
  private val losses = Channel<Unit>(Channel.CONFLATED)

  /** Called by the single snapshot collector. Fresh evidence can extend an advertised validity window. */
  fun observe(diagnostics: Map<String, HealthDiagnostic>, now: Long) {
    val latest = diagnostics.filterValues { now in it.checkedAt until it.expiresAt }
    val loss = advertised.any { (id, row) ->
      val next = latest[id]
      (row.observation.authorized == true && next?.observation?.authorized != true) ||
        (row.state.available == true && next?.state?.available != true)
    } || latest.any { (id, row) ->
      row.state.isProblem && row.advertisedStatus != advertised[id]?.advertisedStatus
    }
    val changed = loss || advertised.keys != latest.keys || latest.any { (id, row) ->
      val previous = advertised[id]
      previous == null || row.publicationKey() != previous.publicationKey() ||
        (row.expiresAt > previous.expiresAt &&
          now >= previous.expiresAt - (previous.expiresAt - previous.checkedAt) / 3)
    }
    if (changed) {
      advertised = latest
      request(loss)
    }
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
