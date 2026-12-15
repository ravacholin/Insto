package com.example.phone

import android.content.Context
import android.os.SystemClock
import com.example.phone.OmniremoteAdapter.Device
import com.example.phone.OmniremoteBinding.Unavailable
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/** Metadata is reusable. Transport evidence and live authorization have independent lifetimes. */
internal class OmniremoteCatalog(private val generation: () -> Long) {
  data class Evidence(val code: HealthCode, val at: Long, val version: Int? = null)
  private data class Entry(val device: Device?, val at: Long)
  private enum class Source { CACHE, SHARED, FETCH }
  private val lock = Any()
  private var owner: Context? = null
  private var transportGeneration = -1L
  private var revision = 0L
  private var rows: List<Device>? = null
  private var loadedAt = 0L
  private var evidence: Evidence? = null
  private var evidenceSequence = 0L
  private var reportedAt = 0L
  private var discovery: CompletableFuture<List<Device>>? = null
  private val devices = LinkedHashMap<Long, Entry>()
  private val reads = mutableMapOf<Long, CompletableFuture<Device?>>()

  /**
   * Names and rooms of the last catalogue read in this process, whatever its age. Only a hint for whether a spoken
   * name may be a device worth asking Omniremote about: never used to authorize or address an order.
   */
  @Volatile private var names: Set<String>? = null

  fun knownNames(): Set<String>? = names

  val hits = AtomicLong()
  val misses = AtomicLong()
  val shared = AtomicLong()

  fun recent(context: Context): Evidence? = synchronized(lock) {
    prepare(context)
    evidence?.takeIf { now() - it.at < EVIDENCE_MILLIS }
  }

  fun recentDevices(context: Context): List<Device>? = synchronized(lock) {
    prepare(context)
    rows?.takeIf { now() - loadedAt < METADATA_MILLIS &&
      evidence?.let { it.code == HealthCode.VERIFIED && now() - it.at < EVIDENCE_MILLIS } == true }
  }

  fun observed(context: Context, stamp: OmniremoteBinding.Observation, code: HealthCode, version: Int?,
    onChange: (HealthCode?) -> Unit) = synchronized(lock) {
    prepare(context)
    if (stamp.generation != transportGeneration || stamp.sequence < evidenceSequence) return
    evidenceSequence = stamp.sequence
    val old = evidence
    if (code == HealthCode.PROVIDER_UNTRUSTED ||
      code == HealthCode.VERSION || version != null && old?.version?.let { it != version } == true) {
      clear()
    }
    val at = now()
    evidence = Evidence(code, at, version ?: old?.version)
    if (old?.code != code || code == HealthCode.VERIFIED && at - reportedAt >= 60_000L) {
      reportedAt = at
      onChange(old?.code)
    }
  }

  fun invalidate(context: Context? = null, id: Long? = null) = synchronized(lock) {
    if (context != null) prepare(context)
    if (id == null) clear()
    else {
      revision++
      rows = null
      discovery = null
      devices.remove(id)
      reads.remove(id)
    }
  }

  fun all(context: Context, deadline: Long, refresh: Boolean, authorize: () -> Unit,
    onTargetsChanged: (Set<String>, Boolean) -> Unit, fetch: () -> List<Device>): List<Device> {
    val (epoch, flight, source) = synchronized(lock) {
      prepare(context)
      val recent = rows
      if (!refresh && recent != null && now() - loadedAt < METADATA_MILLIS) {
        hits.incrementAndGet()
        // The IPC must run outside the repository lock.
        Triple(revision, CompletableFuture.completedFuture(recent), Source.CACHE)
      } else discovery?.let {
        shared.incrementAndGet()
        Triple(revision, it, Source.SHARED)
      } ?: run {
        misses.incrementAndGet()
        val created = CompletableFuture<List<Device>>().also { discovery = it }
        Triple(revision, created, Source.FETCH)
      }
    }
    if (source != Source.FETCH) {
      val known = await(flight, deadline)
      if (source == Source.CACHE) authorize()
      synchronized(lock) { if (revision != epoch) throw Unavailable() }
      return known
    }
    try {
      val result = fetch()
      val previous = synchronized(lock) {
        prepare(context)
        if (epoch != revision) throw Unavailable()
        val previous = rows
        if (result.size <= MAX_ENTRIES) {
          rows = result
          loadedAt = now()
          names = result.flatMapTo(hashSetOf()) { listOf(it.name, it.room) }
          val present = result.mapTo(hashSetOf(), Device::id)
          devices.keys.removeAll { "omniremote:$it" !in present }
        }
        previous
      }
      flight.complete(result)
      if (previous != null) {
        val old = previous.associateBy(Device::id)
        val latest = result.associateBy(Device::id)
        val changed = (old.keys + latest.keys).filterTo(mutableSetOf()) { id ->
          val before = old[id]
          val after = latest[id]
          before?.controls != after?.controls || before?.stateFields != after?.stateFields
        }
        if (changed.isNotEmpty()) onTargetsChanged(changed, changed.any { id ->
          val before = old[id]?.controls.orEmpty()
          !latest[id]?.controls.orEmpty().containsAll(before)
        })
      }
      return result
    } catch (error: Exception) {
      flight.completeExceptionally(error)
      throw error
    } finally {
      synchronized(lock) { if (discovery === flight) discovery = null }
    }
  }

  fun device(context: Context, id: Long, deadline: Long, acceptsCached: (Device?) -> Boolean,
    fetch: () -> Device?): Device? {
    val (epoch, flight, ownsFlight) = synchronized(lock) {
      prepare(context)
      devices[id]?.takeIf { now() - it.at < METADATA_MILLIS && acceptsCached(it.device) }?.let {
        hits.incrementAndGet()
        return it.device
      }
      reads[id]?.let {
        shared.incrementAndGet()
        return@synchronized Triple(revision, it, false)
      }
      if (reads.size == MAX_ENTRIES) throw Unavailable(health = HealthCode.RATE_LIMIT)
      misses.incrementAndGet()
      val created = CompletableFuture<Device?>().also { reads[id] = it }
      Triple(revision, created, true)
    }
    if (!ownsFlight) {
      val known = await(flight, deadline)
      synchronized(lock) {
        prepare(context)
        if (revision != epoch) throw Unavailable()
      }
      return known
    }
    try {
      val result = fetch()
      synchronized(lock) {
        prepare(context)
        if (epoch != revision) throw Unavailable()
        devices.remove(id)
        if (devices.size == MAX_ENTRIES) devices.remove(devices.keys.first())
        devices[id] = Entry(result, now())
      }
      flight.complete(result)
      return result
    } catch (error: Exception) {
      flight.completeExceptionally(error)
      throw error
    } finally {
      synchronized(lock) { if (reads[id] === flight) reads.remove(id) }
    }
  }

  private fun prepare(context: Context) {
    val app = context.applicationContext
    val generationNow = generation()
    if (owner !== app || transportGeneration != generationNow) {
      clear()
      owner = app
      transportGeneration = generationNow
      evidenceSequence = 0
    }
  }

  private fun clear() {
    revision++
    devices.clear()
    rows = null
    discovery = null
    reads.clear()
    evidence = null
    names = null
  }

  private fun <T> await(flight: CompletableFuture<T>, deadline: Long): T = try {
    flight.get((deadline - now()).coerceAtLeast(0), TimeUnit.MILLISECONDS)
  } catch (_: TimeoutException) {
    throw Unavailable(health = HealthCode.TIMEOUT)
  } catch (error: ExecutionException) {
    throw error.cause ?: Unavailable()
  }

  private companion object {
    const val METADATA_MILLIS = 30_000L
    const val EVIDENCE_MILLIS = 5_000L
    const val MAX_ENTRIES = 256
    fun now() = SystemClock.elapsedRealtime()
  }
}
