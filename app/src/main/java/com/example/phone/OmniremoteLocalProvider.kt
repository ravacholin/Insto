package com.example.phone

import android.content.Context
import android.os.SystemClock
import com.example.phone.OmniremoteAdapter.Control
import com.example.phone.OmniremoteAdapter.Device
import com.example.phone.OmniremoteAdapter.Dispatch
import com.example.phone.OmniremoteAdapter.Setting
import com.example.phone.OmniremoteAdapter.VolumeScale
import com.example.phone.OmniremoteBinding.Companion.API_VERSION
import com.example.phone.OmniremoteBinding.Session
import com.example.phone.OmniremoteBinding.Unavailable
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

internal class OmniremoteLocalProvider(
  private val binding: OmniremoteBinding = OmniremoteBinding(),
) : OmniremoteAdapter.Provider {
  override val transport = OmniremoteAdapter.Transport.LOCAL_API
  private val catalog = OmniremoteCatalog(binding.generation::get)
  // Independent devices can progress concurrently. A stripe is held through verification.
  private val operations = Array(32) { ReentrantLock(true) }
  private val orderGate = java.util.concurrent.Semaphore(4, true)
  private val orders = AtomicLong()
  private val uncertainOrders = AtomicLong()
  private val orderConnections = AtomicLong()
  private val orderTransactions = AtomicLong()
  private val dispatchTimes = RecentTimings()
  private val verificationTimes = RecentTimings()

  init {
    binding.onLost = { context, stamp -> observed(context, stamp, HealthCode.PROVIDER_DOWN) }
  }

  fun invalidate() {
    binding.invalidate()
    catalog.invalidate()
  }

  fun evidence(context: Context) = catalog.recent(context)

  fun recentDevices(context: Context) = catalog.recentDevices(context)

  private fun observed(context: Context, stamp: OmniremoteBinding.Observation?, code: HealthCode, version: Int? = null) {
    if (stamp == null) return
    catalog.observed(context, stamp, code, version) { previous ->
      CapabilityHealthRuntime.current()?.omniremoteEvidence(code, previous)
    }
  }

  override fun devices(context: Context, id: String?): List<Device> = discover(context, id)

  fun discover(context: Context, id: String? = null, refresh: Boolean = false): List<Device> {
    val session = binding.open(context)
    return try {
      OmniremoteBinding.requireWorkerThread()
      session.use {
        val deadline = deadline(CATALOG_TIMEOUT)
        var authorizedVersion: Int? = null
        val found = if (id == null) catalog.all(context, deadline, refresh, authorize = {
          authorizedVersion = session.authorize(context, deadline)
        }, onTargetsChanged = { ids, loss ->
          CapabilityHealthRuntime.current()?.omniremoteTargetsChanged(ids, loss)
        }) {
          session.listDeviceIds(deadline).distinct().mapNotNull { target ->
            session.metadata(context, target, deadline) { !refresh }
          }
        } else {
          val target = deviceId(id) ?: return emptyList()
          val device = session.metadata(context, target, deadline) { !refresh }
          authorizedVersion = session.authorize(context, deadline)
          listOfNotNull(device)
        }
        observed(context, session.observation, HealthCode.VERIFIED, authorizedVersion ?: session.contractVersion())
        found
      }
    } catch (error: SecurityException) {
      observed(context, session.observation, HealthCode.PROVIDER_UNTRUSTED)
      throw OmniremoteAdapter.DiscoveryFailure(CALLER_DENIED, HealthCode.PROVIDER_UNTRUSTED)
    } catch (error: Unavailable) {
      observed(context, session.observation, error.health)
      throw OmniremoteAdapter.DiscoveryFailure(error.reason, error.health)
    } catch (error: JSONException) {
      observed(context, session.observation, HealthCode.RESPONSE)
      throw OmniremoteAdapter.DiscoveryFailure(INVALID_REPLY, HealthCode.RESPONSE)
    }
  }

  private fun Session.authorize(context: Context, deadline: Long): Int {
    val version = call(deadline) { it.apiVersion }
    if (version < API_VERSION) throw OmniremoteBinding.versionMismatch()
    observed(context, observation, HealthCode.VERIFIED, version)
    return version
  }

  private fun Session.metadata(context: Context, id: Long, deadline: Long, acceptsCached: (Device?) -> Boolean = { true }) =
    catalog.device(context, id, deadline, acceptsCached) { device(id, deadline) }

  fun metrics(): Map<String, Any> = mapOf(
    "orders" to orders.get(), "uncertain" to uncertainOrders.get(),
    "connections" to binding.metrics.connections.get(), "reuses" to binding.metrics.reused.get(),
    "order_connections" to orderConnections.get(), "order_transactions" to orderTransactions.get(),
    "reuse_percent" to reusePercent(),
    "transactions" to binding.metrics.transactions.get(), "timeouts" to binding.metrics.timeouts.get(),
    "worker_rejections" to binding.metrics.rejected.get(), "reconnects" to binding.metrics.reconnects.get(),
    "cache_hits" to catalog.hits.get(), "cache_misses" to catalog.misses.get(), "shared_reads" to catalog.shared.get(),
    "dispatch" to dispatchTimes.percentiles(), "verification" to verificationTimes.percentiles(),
  )

  private fun reusePercent(): Double {
    val reused = binding.metrics.reused.get()
    val total = binding.metrics.connections.get() + reused
    return if (total == 0L) 0.0 else 100.0 * reused / total
  }

  private class RecentTimings {
    private val samples = ArrayDeque<Long>()
    @Synchronized fun add(millis: Long) {
      if (samples.size == 128) samples.removeFirst()
      samples.addLast(millis)
    }

    @Synchronized fun percentiles(): Map<String, Long> {
      val sorted = samples.sorted()
      return if (sorted.isEmpty()) emptyMap() else mapOf(
        "p50_ms" to sorted[(sorted.size * 50 + 99) / 100 - 1],
        "p95_ms" to sorted[(sorted.size * 95 + 99) / 100 - 1],
      )
    }
  }

  override fun set(context: Context, id: String, setting: Setting, executionId: String): Dispatch =
    set(context, id, setting, executionId) { true }

  fun set(context: Context, id: String, setting: Setting, executionId: String, allowMuteKey: Boolean = false,
    canDispatch: () -> Boolean): Dispatch {
    try {
      OmniremoteBinding.requireWorkerThread()
    } catch (error: Unavailable) {
      return rejected(error.reason, error.health)
    }
    val deviceId = deviceId(id) ?: return rejected(UNKNOWN_DEVICE)
    val control: Control
    val command: String
    val arguments = JSONObject()
    when (setting) {
      is Setting.Power -> {
        control = Control.POWER
        command = if (setting.on) "POWER_ON" else "POWER_OFF"
      }
      is Setting.Volume -> {
        if (setting.percent !in 0..100) return rejected("El volumen debe estar entre 0 y 100.")
        control = Control.VOLUME
        command = "SET_VOLUME"
        arguments.put("level", setting.percent)
      }
      is Setting.Mute -> {
        control = Control.MUTE
        command = "SET_MUTE"
        arguments.put("muted", setting.muted)
      }
    }

    val gate = operations[deviceId.hashCode() and (operations.size - 1)]
    val acquired = try {
      gate.tryLock(2, TimeUnit.SECONDS)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      return rejected("Se canceló el pedido.")
    }
    if (!acquired) return rejected("Omniremote está ocupado con otro control.", HealthCode.RATE_LIMIT)
    val dispatch = try {
      if (!orderGate.tryAcquire()) return rejected("Omniremote está ocupado con otro control.", HealthCode.RATE_LIMIT)
      try {
        orders.incrementAndGet()
        perform(context, deviceId, setting, control, executionId, command, arguments, allowMuteKey, canDispatch)
      } finally {
        orderGate.release()
      }
    } finally {
      gate.unlock()
    }
    if (dispatch.result.outcome == PhoneActionOutcome.UNCERTAIN && !setting.matches(dispatch.observed)) uncertainOrders.incrementAndGet()
    return dispatch
  }

  private fun perform(context: Context, deviceId: Long, setting: Setting, control: Control, executionId: String,
    command: String, arguments: JSONObject, allowMuteKey: Boolean, canDispatch: () -> Boolean): Dispatch {
    val session = binding.open(context)
    var dispatchFinished: Long? = null
    var mayHaveRun = false
    return try {
      session.use {
        val canPressMute = allowMuteKey && setting == Setting.Mute(true)
        val device = session.metadata(context, deviceId, deadline(CATALOG_TIMEOUT)) {
          it != null && (control in it.controls || canPressMute)
        } ?: return rejected(UNKNOWN_DEVICE)
        val pressMute = control !in device.controls && canPressMute
        if (control !in device.controls && !pressMute) return rejected(UNSUPPORTED_CONTROL)
        if (!canDispatch()) return rejected("Se canceló el pedido.")
        // POWER_ON uses Wake-on-LAN. A sleeping device need not answer on its control channel.
        mayHaveRun = true
        val reply = session.send(deviceId, remoteExecutionId(executionId), if (pressMute) "KEY" else command,
          if (pressMute) """{"key":"MUTE"}""" else arguments.toString()) {
          dispatchTimes.add(it)
          dispatchFinished = SystemClock.elapsedRealtime()
        }
        reply?.let { session.noteReply(context, deviceId, it) }
        val dispatch = when {
          reply == null -> uncertain(health = HealthCode.NO_RESULT)
          reply.status == "REJECTED" || reply.status == "UNSUPPORTED" -> return rejected(reply.message(), reply.healthCode())
          pressMute && reply.status == "SENT" -> uncertain("Omniremote envió la tecla Mute a ${device.label}. El televisor no informa su estado de silencio.")
          reply.status == "SENT" -> uncertain("Orden enviada a ${device.label}. Omniremote todavía no confirmó el cambio.")
          reply.status == "VERIFIED" -> uncertain("Omniremote respondió sin confirmar el estado solicitado.")
            .copy(observed = reply.observed(control))
          else -> uncertain(reply.message(), reply.healthCode())
        }
        if (pressMute || setting.matches(dispatch.observed) || dispatch.result.healthCode == HealthCode.PROVIDER_UNTRUSTED.name ||
          control.field !in device.stateFields) return dispatch

        val checked = try {
          session.freshState(context, deviceId, control)
        } catch (_: SecurityException) {
          observed(context, session.observation, HealthCode.PROVIDER_UNTRUSTED)
          return uncertain(CALLER_DENIED, HealthCode.PROVIDER_UNTRUSTED)
        } catch (error: Unavailable) {
          observed(context, session.observation, error.health)
          null
        } catch (_: JSONException) {
          observed(context, session.observation, HealthCode.RESPONSE)
          null
        }
        dispatch.copy(observed = checked)
      }
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      if (mayHaveRun) uncertain(health = HealthCode.NO_RESULT) else rejected("Se canceló el pedido.")
    } catch (_: SecurityException) {
      observed(context, session.observation, HealthCode.PROVIDER_UNTRUSTED)
      rejected(CALLER_DENIED, HealthCode.PROVIDER_UNTRUSTED)
    } catch (error: Unavailable) {
      observed(context, session.observation, error.health)
      rejected(error.reason, error.health)
    } catch (_: JSONException) {
      observed(context, session.observation, HealthCode.RESPONSE)
      if (mayHaveRun) uncertain(INVALID_REPLY, HealthCode.RESPONSE) else rejected(INVALID_REPLY, HealthCode.RESPONSE)
    } finally {
      orderConnections.addAndGet(session.connections)
      orderTransactions.addAndGet(session.transactions)
      dispatchFinished?.let { verificationTimes.add(SystemClock.elapsedRealtime() - it) }
    }
  }

  override fun read(context: Context, id: String, control: Control): Setting? = readState(context, id, control, null)

  override fun recover(context: Context, id: String, control: Control, executionId: String): Setting? =
    readState(context, id, control, remoteExecutionId(executionId))

  private fun readState(context: Context, id: String, control: Control, recoveryId: String?): Setting? {
    val deviceId = deviceId(id) ?: return null
    OmniremoteBinding.requireWorkerThread()
    val session = binding.open(context)
    try {
      return session.use {
        val receipt = recoveryId?.let { session.result(it, deadline(EXECUTION_TIMEOUT)) ?: return null }
        receipt?.let {
          session.noteReply(context, deviceId, it)
          if (it.status !in setOf("VERIFIED", "SENT", "UNCERTAIN") ||
            it.code in setOf("STORAGE_UNAVAILABLE", "CALLER_NO_LONGER_AUTHORIZED")) return null
        }
        // Confirmed power-off is usable even when fresh verification is no longer possible.
        val confirmedPowerOff = receipt?.observed(control).takeIf { it == Setting.Power(false) }
        val device = session.metadata(context, deviceId, deadline(CATALOG_TIMEOUT)) ?: return null
        if (control !in device.controls) return null
        if (control.field !in device.stateFields) return confirmedPowerOff
        try {
          session.freshState(context, deviceId, control) ?: confirmedPowerOff
        } catch (error: Unavailable) {
          if (confirmedPowerOff == null) throw error
          confirmedPowerOff
        }
      }
    } catch (error: SecurityException) {
      observed(context, session.observation, HealthCode.PROVIDER_UNTRUSTED)
      throw error
    } catch (error: Unavailable) {
      observed(context, session.observation, error.health)
      throw error
    }
  }

  private fun Session.freshState(context: Context, id: Long, control: Control): Setting? =
    send(id, newStateId(), "GET_STATE", "{}", timeout = STATE_TIMEOUT)?.let {
      noteReply(context, id, it)
      it.observed(control)
    }

  private fun Session.noteReply(context: Context, id: Long, reply: Reply) {
    when (val health = reply.healthCode()) {
      HealthCode.PROVIDER_UNTRUSTED, HealthCode.VERSION -> observed(context, observation, health)
      HealthCode.DEVICE_MISSING, HealthCode.UNSUPPORTED -> {
        catalog.invalidate(context, id)
        observed(context, observation, HealthCode.VERIFIED)
      }
      else -> observed(context, observation, HealthCode.VERIFIED)
    }
  }

  private fun Session.listDeviceIds(deadline: Long): List<Long> {
    val ids = mutableListOf<Long>()
    var afterId = 0L
    while (true) {
      val reply = call(deadline) { parseReply(it.listDevices(API_VERSION, afterId)) }
      val data = reply.catalogData()
      val rows = data.getJSONArray("devices")
      for (index in 0 until rows.length()) {
        ids += rows.getJSONObject(index).get("deviceId").integer()?.takeIf { it > afterId }
          ?: throw JSONException("Invalid device ID")
      }
      val next = data.get("nextAfterId")
      if (next == JSONObject.NULL) return ids
      afterId = next.integer()?.takeIf { it > afterId } ?: throw JSONException("Invalid device cursor")
    }
  }

  private fun Session.device(deviceId: Long, deadline: Long): Device? {
    val reply = call(deadline) { parseReply(it.getDevice(API_VERSION, deviceId)) }
    if (reply.code == "UNKNOWN_DEVICE") return null
    val data = reply.catalogData()
    if (data.get("deviceId").integer() != deviceId) throw JSONException("Mismatched device ID")
    val commands = data.getJSONArray("commands").strings()
    val controls = buildSet {
      if ("POWER_ON" in commands && "POWER_OFF" in commands) add(Control.POWER)
      if ("SET_VOLUME" in commands) add(Control.VOLUME)
      if ("SET_MUTE" in commands) add(Control.MUTE)
    }
    val fields = if ("GET_STATE" in commands) data.getJSONArray("stateFields").strings() else emptySet()
    return Device("$ID_PREFIX$deviceId", controls, data.optString("name", "").trim(), data.optString("room", "").trim(), fields)
  }

  private fun Session.send(deviceId: Long, id: String, command: String, arguments: String,
    timeout: Long = EXECUTION_TIMEOUT, onDispatch: (Long) -> Unit = {}): Reply? {
    val started = SystemClock.elapsedRealtime()
    val deadline = deadline(timeout)
    val initial = try {
      call(deadline) { parseReply(it.execute(API_VERSION, id, deviceId, command, arguments), id) }
    } catch (error: Unavailable) {
      if (!error.mayHaveRun) throw error
      null
    } catch (_: JSONException) {
      null
    } finally {
      onDispatch(SystemClock.elapsedRealtime() - started)
    }
    if (initial != null && initial.status != "PENDING") return initial
    // Only query the ledger after an ambiguous send. Even UNKNOWN_EXECUTION can race acceptance.
    return try {
      result(id, deadline, waitForAdmission = initial == null)?.takeUnless { it.code == "UNKNOWN_EXECUTION" }
    } catch (_: SecurityException) {
      // The original call may have been admitted before permission to read its receipt was lost.
      Reply("UNCERTAIN", "CALLER_NO_LONGER_AUTHORIZED", null)
    }
  }

  private fun Session.result(id: String, deadline: Long, waitForAdmission: Boolean = false): Reply? {
    var interval = 100L
    while (SystemClock.elapsedRealtime() < deadline) {
      val reply = try {
        call(deadline, receipt = true) { parseReply(it.getExecution(API_VERSION, id), id) }
      } catch (_: Unavailable) {
        null
      } catch (_: JSONException) {
        null
      }
      if (reply != null && reply.status != "PENDING" && (!waitForAdmission || reply.code != "UNKNOWN_EXECUTION"))
        return reply
      val remaining = deadline - SystemClock.elapsedRealtime()
      if (remaining > 0) Thread.sleep(minOf(remaining, interval))
      interval = minOf(interval * 2, 800L)
    }
    return null
  }

  private data class Reply(val status: String, val code: String, val data: JSONObject?) {
    fun catalogData(): JSONObject = if (status == "VERIFIED") {
      data ?: throw JSONException("Missing catalog data")
    } else throw Unavailable(message(), healthCode())

    fun observed(control: Control): Setting? {
      if (status != "VERIFIED" || data == null) return null
      val value = data.opt(control.field)
      return when (control) {
        Control.POWER -> (value as? Boolean)?.let { Setting.Power(it) }
        Control.VOLUME -> value.integer()?.takeIf { it in 0L..100L }?.let { percent ->
          val max = data.opt("volumeMax").integer()
          val level = data.opt("volumeLevel").integer()
          val scale = if (max != null && max in 1L..Int.MAX_VALUE.toLong() && level != null && level in 0L..max) {
            VolumeScale(level.toInt(), max.toInt())
          } else null
          Setting.Volume(percent.toInt(), scale)
        }
        Control.MUTE -> (value as? Boolean)?.let { Setting.Mute(it) }
      }
    }

    fun healthCode() = when (code) {
      "CALLER_NO_LONGER_AUTHORIZED", "CALLER_NOT_AUTHORIZED" -> HealthCode.PROVIDER_UNTRUSTED
      "UNSUPPORTED_VERSION" -> HealthCode.VERSION
      "DEVICE_AUTHORIZATION_REQUIRED" -> HealthCode.CONSENT
      "DEVICE_UNREACHABLE" -> HealthCode.DEVICE_UNREACHABLE
      "UNKNOWN_DEVICE", "TARGET_CHANGED", "TARGET_IDENTITY_CHANGED" -> HealthCode.DEVICE_MISSING
      "NOT_SUPPORTED", "UNKNOWN_COMMAND" -> HealthCode.UNSUPPORTED
      "DEVICE_BUSY", "SERVICE_BUSY" -> HealthCode.RATE_LIMIT
      else -> HealthCode.NO_RESULT
    }

    fun message(): String = when (code) {
      "DEVICE_AUTHORIZATION_REQUIRED" -> "Autorizá el dispositivo en Omniremote."
      "DEVICE_UNREACHABLE" -> "El dispositivo está temporalmente inaccesible en Omniremote."
      "UNKNOWN_DEVICE", "TARGET_CHANGED", "TARGET_IDENTITY_CHANGED" -> UNKNOWN_DEVICE
      "NOT_SUPPORTED", "UNKNOWN_COMMAND" -> UNSUPPORTED_CONTROL
      "CALLER_NO_LONGER_AUTHORIZED" -> CALLER_DENIED
      "DEVICE_BUSY", "SERVICE_BUSY" -> "Omniremote está ocupado con otro control."
      "MAC_ADDRESS_REQUIRED" -> "Guardá la dirección MAC del dispositivo en Omniremote para poder encenderlo."
      "WAKE_NOT_CONFIRMED" -> "Omniremote no pudo confirmar el envío del encendido."
      "POWER_OFF_NOT_CONFIRMED" -> "Omniremote no pudo confirmar el apagado."
      "VOLUME_NOT_OBSERVED", "STATE_MISMATCH" -> "Omniremote no pudo confirmar el ajuste de audio solicitado."
      else -> "Omniremote no pudo completar la operación."
    }
  }

  companion object {
    private const val ID_PREFIX = "omniremote:"
    private const val CATALOG_TIMEOUT = 15_000L
    // The service allows 35 seconds for admitted work. Leave time for the Binder call and polling.
    private const val EXECUTION_TIMEOUT = 42_000L
    // Reading the state back is only a check: past this the order stays «sin confirmar» instead of holding the panel.
    private const val STATE_TIMEOUT = 10_000L
    private const val CALLER_DENIED = "Omniremote no autoriza a Insto en este perfil."
    private const val UNKNOWN_DEVICE = "El dispositivo ya no está disponible en Omniremote."
    private const val UNSUPPORTED_CONTROL = "El dispositivo no admite este control en Omniremote."
    private const val INVALID_REPLY = "Omniremote devolvió una respuesta incompatible."

    private fun deadline(timeout: Long) = SystemClock.elapsedRealtime() + timeout
    private fun deviceId(id: String) = id.removePrefix(ID_PREFIX).toLongOrNull()
      ?.takeIf { it > 0 && id == "$ID_PREFIX$it" }
    private fun remoteExecutionId(id: String) = sha256("insto-omniremote\u0000$id")
    private fun newStateId() = UUID.randomUUID().toString()

    private val Control.field: String
      get() = when (this) {
        Control.POWER -> "power"
        Control.VOLUME -> "volume"
        Control.MUTE -> "muted"
      }

    private fun Any?.integer(): Long? = when (this) {
      is Int -> toLong()
      is Long -> this
      else -> null
    }

    private fun JSONArray.strings(): Set<String> = (0 until length()).map { getString(it) }.toSet()

    private fun parseReply(json: String, id: String? = null): Reply {
      val value = JSONObject(json)
      if (value.getInt("apiVersion") != API_VERSION ||
        id != null && value.has("executionId") && value.getString("executionId") != id) {
        throw JSONException("Incompatible reply")
      }
      return Reply(value.getString("status"), value.getString("code"), value.optJSONObject("data"))
    }

    private fun rejected(message: String, health: HealthCode? = null) =
      Dispatch(PhoneActionResult(message, outcome = PhoneActionOutcome.REJECTED, healthCode = health?.name))
    private fun uncertain(message: String = "No pude recuperar el resultado de Omniremote.", health: HealthCode? = null) =
      Dispatch(PhoneActionResult(message, outcome = PhoneActionOutcome.UNCERTAIN, healthCode = health?.name))
  }
}
