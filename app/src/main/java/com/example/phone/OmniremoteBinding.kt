package com.example.phone

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.IBinder
import android.os.Looper
import android.os.RemoteException
import android.os.SystemClock
import com.example.external.IRemoteCommandService
import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Future
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicLong

/** A single connection and handshake are shared by concurrent callers in the application process. */
internal class OmniremoteBinding(
  private val callTimeoutMillis: Long = 4_000,
  private val idleMillis: Long = 8_000,
  /**
   * Binding and the version handshake, on their own budget (2026-12 audit). Before, a cold connection shared the
   * call's [callTimeoutMillis] with the operation: when Android had to start Omniremote's process, the first order of
   * a while had little or no time left and failed («inaccesible»), and the second, on the warm connection, worked.
   */
  private val connectTimeoutMillis: Long = 2 * callTimeoutMillis,
) {
  class Unavailable(val reason: String = "Omniremote está temporalmente inaccesible.",
    val health: HealthCode = HealthCode.PROVIDER_DOWN, val mayHaveRun: Boolean = false) : Exception(reason)

  class Metrics {
    val connections = AtomicLong()
    val reused = AtomicLong()
    val transactions = AtomicLong()
    val timeouts = AtomicLong()
    val rejected = AtomicLong()
    val reconnects = AtomicLong()
  }

  val metrics = Metrics()
  val generation = AtomicLong()
  data class Observation(val generation: Long, val sequence: Long)
  private val observationSequence = AtomicLong()
  @Volatile var onLost: (Context, Observation) -> Unit = { _, _ -> }
  private val lock = Any()
  private var current: Connection? = null
  private var failedUntil = 0L
  private var failure: Unavailable? = null
  private var reconnectPending = false

  fun open(context: Context) = Session(context.applicationContext)

  fun invalidate() {
    val old = synchronized(lock) {
      generation.incrementAndGet()
      failedUntil = 0
      failure = null
      current.also { current = null }
    }
    old?.disconnect()
  }

  inner class Session internal constructor(private val context: Context) : Closeable {
    private var lease: Connection? = null
    var observation: Observation? = null
      private set
    var connections = 0L
      private set
    var transactions = 0L
      private set

    /** Handshakes and receipts have dedicated capacity while normal Binder workers are occupied. */
    fun <T> call(deadline: Long, receipt: Boolean = false, operation: (IRemoteCommandService) -> T): T {
      requireWorkerThread()
      observation = Observation(generation.get(), observationSequence.incrementAndGet())
      val connectDeadline = minOf(deadline, SystemClock.elapsedRealtime() + connectTimeoutMillis)
      var active = lease
      if (active == null || active.closed) {
        close()
        active = try {
          acquire(context, connectDeadline, { connections++ }, { transactions++ })
        } catch (error: Unavailable) {
          throw Unavailable(error.reason, error.health)
        }
        lease = active
      }
      try {
        await(active.ready, connectDeadline)
      } catch (error: Unavailable) {
        throw Unavailable(error.reason, error.health)
      }
      observation = Observation(active.epoch, observationSequence.incrementAndGet())
      // The operation's own budget starts once the connection is ready, always within the caller's [deadline].
      val callDeadline = minOf(deadline, SystemClock.elapsedRealtime() + callTimeoutMillis)
      return active.call(callDeadline, receipt, { transactions++ }, operation)
    }

    fun contractVersion(): Int? = lease?.ready?.getNow(null)

    override fun close() {
      val active = lease ?: return
      lease = null
      synchronized(lock) {
        if (--active.users == 0 && current === active) {
          val idleGeneration = ++active.idleGeneration
          active.idle = scheduler.schedule({
            val idleConnection = synchronized(lock) {
              if (current === active && active.users == 0 && active.idleGeneration == idleGeneration) {
                current = null
                active
              } else null
            }
            idleConnection?.disconnect()
          }, idleMillis, TimeUnit.MILLISECONDS)
        }
      }
    }
  }

  private fun acquire(context: Context, deadline: Long, newConnection: () -> Unit,
    transaction: () -> Unit): Connection {
    val (active, previous) = synchronized(lock) {
      if (SystemClock.elapsedRealtime() >= deadline) throw Unavailable(health = HealthCode.TIMEOUT)
      val saved = current
      if (saved != null && saved.context === context && !saved.closed) {
        saved.idle?.cancel(false)
        saved.users++
        metrics.reused.incrementAndGet()
        return saved
      }
      if (SystemClock.elapsedRealtime() < failedUntil) throw failure ?: Unavailable()
      val next = Connection(context, generation.get()).also { it.users = 1 }
      current = next
      if (reconnectPending) {
        reconnectPending = false
        metrics.reconnects.incrementAndGet()
      }
      next to saved
    }
    previous?.disconnect()
    try {
      newConnection()
      active.bind()
      val version = active.call(deadline, receipt = true, transaction = transaction) { it.apiVersion }
      if (version < API_VERSION) throw versionMismatch()
      active.ready.complete(version)
    } catch (error: Exception) {
      active.ready.completeExceptionally(error)
      synchronized(lock) {
        if (current === active && error is Unavailable) {
          failure = error
          failedUntil = SystemClock.elapsedRealtime() + FAILURE_COOLDOWN
        }
      }
      active.disconnect()
      throw error
    }
    return active
  }

  private inner class Connection(val context: Context, val epoch: Long) : ServiceConnection, IBinder.DeathRecipient {
    val ready = CompletableFuture<Int>()
    private val connected = CompletableFuture<IRemoteCommandService>()
    private val lifecycle = Any()
    private val inFlight = mutableSetOf<FutureTask<*>>()
    private var attempted = false
    private var binder: IBinder? = null
    var users = 0
    var idle: ScheduledFuture<*>? = null
    var idleGeneration = 0L
    @Volatile var closed = false
      private set

    fun bind() = synchronized(lifecycle) {
      if (closed) throw Unavailable()
      attempted = true
      metrics.connections.incrementAndGet()
      if (!context.bindService(Intent(ACTION).setComponent(COMPONENT), this, Context.BIND_AUTO_CREATE)) {
        throw Unavailable("Falta un servicio local compatible de Omniremote.", HealthCode.UNSUPPORTED)
      }
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
      synchronized(this) {
        if (closed) return
        try {
          service.linkToDeath(this, 0)
          binder = service
          connected.complete(IRemoteCommandService.Stub.asInterface(service))
        } catch (_: RemoteException) {
          connected.completeExceptionally(Unavailable())
        }
      }
    }

    override fun binderDied() = disconnect(lost = true)
    override fun onServiceDisconnected(name: ComponentName) = disconnect(lost = true)
    override fun onBindingDied(name: ComponentName) = disconnect(lost = true)
    override fun onNullBinding(name: ComponentName) = disconnect(
      Unavailable("Falta un servicio local compatible de Omniremote.", HealthCode.UNSUPPORTED))

    fun disconnect(error: Unavailable = Unavailable(), lost: Boolean = false) {
      synchronized(this) {
        if (closed) return
        closed = true
        connected.completeExceptionally(error)
        ready.completeExceptionally(error)
        inFlight.forEach { it.cancel(false) }
        binder?.let { runCatching { it.unlinkToDeath(this, 0) } }
        binder = null
      }
      val loss = synchronized(lock) {
        if (current === this) {
          current = null
          reconnectPending = lost
          if (lost) Observation(generation.incrementAndGet(), observationSequence.incrementAndGet()) else null
        } else null
      }
      idle?.cancel(false)
      synchronized(lifecycle) {
        if (attempted) {
          attempted = false
          try {
            context.unbindService(this)
          } catch (_: IllegalArgumentException) {
            // A failed bind may leave no registered connection to release.
          }
        }
      }
      loss?.let { onLost(context, it) }
    }

    fun <T> call(deadline: Long, receipt: Boolean, transaction: () -> Unit, operation: (IRemoteCommandService) -> T): T {
      val api = await(connected, deadline)
      val task = FutureTask {
        if (SystemClock.elapsedRealtime() >= deadline) throw Unavailable(health = HealthCode.TIMEOUT)
        metrics.transactions.incrementAndGet()
        operation(api)
      }
      var submitted = false
      try {
        synchronized(this) {
          if (closed) throw Unavailable()
          inFlight.add(task)
          (if (receipt) receiptWorkers else workers).execute(task)
          submitted = true
        }
        transaction()
        return await(task, deadline)
      } catch (_: RejectedExecutionException) {
        metrics.rejected.incrementAndGet()
        throw Unavailable(health = HealthCode.RATE_LIMIT)
      } catch (_: RemoteException) {
        disconnect(lost = true)
        throw Unavailable(mayHaveRun = submitted)
      } catch (error: Unavailable) {
        throw Unavailable(error.reason, error.health, mayHaveRun = submitted)
      } finally {
        synchronized(this) { inFlight.remove(task) }
        // Stops waiting locally. A synchronous transaction can already have been admitted by the provider.
        task.cancel(false)
      }
    }
  }

  private fun <T> await(future: Future<T>, deadline: Long): T {
    val remaining = deadline - SystemClock.elapsedRealtime()
    try {
      if (remaining <= 0) throw TimeoutException()
      return future.get(remaining, TimeUnit.MILLISECONDS)
    } catch (_: TimeoutException) {
      metrics.timeouts.incrementAndGet()
      throw Unavailable(health = HealthCode.TIMEOUT)
    } catch (_: CancellationException) {
      throw Unavailable()
    } catch (error: ExecutionException) {
      throw error.cause ?: Unavailable()
    }
  }

  companion object {
    const val API_VERSION = 1
    const val PACKAGE = "com.aistudio.omnitvremote.qvrtm"
    private const val ACTION = "$PACKAGE.BIND_EXTERNAL_CONTROL"
    private const val FAILURE_COOLDOWN = 1_000L
    private val COMPONENT = ComponentName(PACKAGE, "com.example.external.RemoteCommandService")

    fun requireWorkerThread() {
      // ServiceConnection callbacks are delivered on Android's main thread.
      if (Looper.myLooper() == Looper.getMainLooper()) throw Unavailable()
    }

    fun versionMismatch() = Unavailable("La versión de la API local de Omniremote no es compatible.", HealthCode.VERSION)

    private fun pool(size: Int, name: String) =
      ThreadPoolExecutor(0, size, 15, TimeUnit.SECONDS, SynchronousQueue()) { task ->
        Thread(task, name).apply { isDaemon = true }
      }

    private val workers = pool(6, "insto-omniremote-binder")
    private val receiptWorkers = pool(2, "insto-omniremote-receipt")
    private val scheduler = ScheduledThreadPoolExecutor(1) { task ->
      Thread(task, "insto-omniremote-idle").apply { isDaemon = true }
    }.apply {
      removeOnCancelPolicy = true
      setKeepAliveTime(15, TimeUnit.SECONDS)
      allowCoreThreadTimeOut(true)
    }
  }
}
