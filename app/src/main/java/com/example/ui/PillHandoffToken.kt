package com.example.ui

import java.util.UUID
import java.util.concurrent.atomic.AtomicReference

/**
 * Proves that Insto's own pill opened Inicio: [com.example.MainActivity] is the launcher's activity, so any app can
 * start it with any extra. One token at a time, only in this process's memory, valid once.
 */
object PillHandoffToken {
  private val pending = AtomicReference<String?>(null)

  fun issue(): String = UUID.randomUUID().toString().also(pending::set)

  fun consume(token: String?): Boolean {
    val expected = pending.get() ?: return false
    return token == expected && pending.compareAndSet(expected, null)
  }

  /** The handoff failed: nothing waits. */
  fun drop() = pending.set(null)
}
