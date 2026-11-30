package com.example.speech

/**
 * One instance of a heavy native model shared by everything that uses it (the alarm, the transcription fallback,
 * the Centro de salud), with a count of uses (leases). Pure, so it is tested without Android or Vosk.
 *
 * - The model is loaded only when someone needs it, once at a time, outside the lock (no caller waits on the lock
 *   while a load runs, only on the load itself).
 * - It is closed only when nobody holds a lease, a preload pin or a pending load: never under a recognizer.
 * - A lease may ask to keep it a short while after it ends ([Lease.close] with a linger); the delayed close is a
 *   single scheduled task in this process, cancelled by any new use. No service, no polling.
 * - [trim] (memory pressure, closing the assistant) closes it at once when it is idle.
 */
class SharedModel<M : Any>(
  private val closer: (M) -> Unit,
  private val clock: () -> Long,
  /** Runs [action] once after [delayMillis]. Production: a daemon scheduled executor. */
  private val schedule: (delayMillis: Long, action: () -> Unit) -> Unit,
) {
  private val lock = Object()
  private var model: M? = null
  private var loading = false
  private var waiting = 0
  private var leases = 0
  private var pinned = false
  /** Invalidates delayed closes scheduled before the latest use. */
  private var generation = 0L
  /** Duration of the last load, in milliseconds of [clock]. */
  @Volatile var lastLoadMillis: Long? = null
    private set

  inner class Lease internal constructor(val model: M, val loadMillis: Long?) {
    private var closed = false
    /** Ends this use. With [lingerMillis] > 0 the model stays loaded that long, for a use right after. */
    fun close(lingerMillis: Long = 0) {
      synchronized(lock) {
        if (closed) return
        closed = true
        leases--
        closeWhenIdle(lingerMillis)
      }
    }
  }

  val isLoaded: Boolean get() = synchronized(lock) { model != null }
  val activeLeases: Int get() = synchronized(lock) { leases }

  /**
   * Starts loading in the background with [run] and pins the model until [unpin]: the alarm detected a ringing
   * clock and will need it in a moment.
   */
  fun preload(load: () -> M?, run: (() -> Unit) -> Unit) {
    synchronized(lock) {
      pinned = true
      generation++
      if (model != null || loading) return
      loading = true
    }
    run { finishLoad(timedLoad(load)) }
  }

  /** The model for one use, loading it here if needed; null when it cannot be loaded. Blocking. */
  fun acquire(load: () -> M?): Lease? {
    synchronized(lock) {
      waiting++
      try {
        while (loading) lock.wait(200)
        model?.let { leases++; generation++; return Lease(it, null) }
        loading = true
      } finally { waiting-- }
    }
    val loaded = timedLoad(load)
    synchronized(lock) {
      loading = false
      lock.notifyAll()
      val current = model ?: loaded?.first
      if (current == null) return null
      if (model == null) model = current else loaded?.first?.takeIf { it !== current }?.let(::safeClose)
      leases++
      generation++
      return Lease(current, loaded?.second)
    }
  }

  /** The preload is no longer needed (the alarm ended). Closes the model if nobody else uses it. */
  fun unpin() = synchronized(lock) {
    pinned = false
    closeWhenIdle(0)
  }

  /** Memory pressure or the assistant closed: drops the pin and closes the model now if no lease is open. */
  fun trim() = synchronized(lock) {
    pinned = false
    closeWhenIdle(0)
  }

  private fun timedLoad(load: () -> M?): Pair<M, Long>? {
    val started = clock()
    val loaded = runCatching(load).getOrNull() ?: return null
    val millis = clock() - started
    lastLoadMillis = millis
    return loaded to millis
  }

  private fun finishLoad(loaded: Pair<M, Long>?) = synchronized(lock) {
    loading = false
    lock.notifyAll()
    if (loaded == null) return@synchronized
    if (model == null) model = loaded.first else safeClose(loaded.first)
    // An unpin that arrived during the load, with nobody waiting for the model, closes it right away.
    closeWhenIdle(0)
  }

  /** Under [lock]. */
  private fun closeWhenIdle(lingerMillis: Long) {
    if (leases > 0 || loading || waiting > 0 || pinned || model == null) return
    val token = ++generation
    if (lingerMillis <= 0) { closeNow(); return }
    schedule(lingerMillis) {
      synchronized(lock) {
        if (token == generation && leases == 0 && !loading && waiting == 0 && !pinned) closeNow()
      }
    }
  }

  private fun closeNow() {
    model?.let(::safeClose)
    model = null
  }

  private fun safeClose(value: M) { runCatching { closer(value) } }
}
