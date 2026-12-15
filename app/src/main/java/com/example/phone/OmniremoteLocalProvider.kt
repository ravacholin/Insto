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

  fun knownNames() = catalog.knownNames()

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

    val dispatch = exclusive(deviceId, ::rejected) {
      perform(context, deviceId, setting, control, executionId, command, arguments, allowMuteKey, canDispatch)
    }
    if (dispatch.result.outcome == PhoneActionOutcome.UNCERTAIN && !setting.matches(dispatch.observed)) uncertainOrders.incrementAndGet()
    return dispatch
  }

  /**
   * One order per device at a time, and at most four at once: the same gates for settings, queries, actions and
   * media keys, held through verification. [busy] builds the answer when a gate is not free (nothing was sent).
   */
  private inline fun <T> exclusive(deviceId: Long, busy: (String, HealthCode?) -> T, block: () -> T): T {
    val gate = operations[deviceId.hashCode() and (operations.size - 1)]
    val acquired = try {
      gate.tryLock(2, TimeUnit.SECONDS)
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      return busy("Se canceló el pedido.", null)
    }
    if (!acquired) return busy(BUSY, HealthCode.RATE_LIMIT)
    try {
      if (!orderGate.tryAcquire()) return busy(BUSY, HealthCode.RATE_LIMIT)
      try {
        orders.incrementAndGet()
        return block()
      } finally {
        orderGate.release()
      }
    } finally {
      gate.unlock()
    }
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

  // ---- Queries, one-off actions and directed media keys (docs/OMNIREMOTE-MAC.md) ----------------------------------

  /**
   * Runs a [Control] that is not an absolute setting. The same device gates, connection, catalogue and receipts as
   * [set]. A query sends only reads under fresh IDs. An action is sent once under the ID derived from [executionId]:
   * Omniremote deduplicates an identical repeat, and when Insto computes the arguments (a media source, a volume step
   * by points) it first asks for that ID's receipt so a repeat never sends a second, different order.
   */
  override fun operate(context: Context, id: String, control: Control, params: JSONObject, executionId: String,
    canDispatch: () -> Boolean): PhoneActionResult {
    try {
      OmniremoteBinding.requireWorkerThread()
    } catch (error: Unavailable) {
      return rejected(error.reason, error.health).result
    }
    val deviceId = deviceId(id) ?: return rejected(UNKNOWN_DEVICE).result
    val result = exclusive(deviceId, { message, health -> rejected(message, health).result }) {
      operation(context, deviceId, control, params, executionId, canDispatch)
    }
    if (result.outcome == PhoneActionOutcome.UNCERTAIN) uncertainOrders.incrementAndGet()
    return result
  }

  private fun operation(context: Context, deviceId: Long, control: Control, params: JSONObject, executionId: String,
    canDispatch: () -> Boolean): PhoneActionResult {
    val session = binding.open(context)
    val sent = Sent()
    return try {
      session.use {
        val device = session.metadata(context, deviceId, deadline(CATALOG_TIMEOUT)) { it != null && control in it.controls }
          ?: return rejected(UNKNOWN_DEVICE).result
        if (control !in device.controls) return rejected(UNSUPPORTED_CONTROL, HealthCode.UNSUPPORTED).result
        val name = device.name.ifBlank { device.label }
        when (control) {
          Control.STATE -> session.state(context, deviceId, device, name, params.getString("field"))
          Control.MEDIA_QUERY -> session.mediaQuery(context, deviceId, name, OmniremoteMac.Player.of(params.optString("player")))
          Control.VOLUME_STEP -> session.volumeStep(context, deviceId, device, name, params, executionId, sent, canDispatch)
          Control.OPEN_LINK -> {
            val url = params.getString("url")
            if (!OmniremoteMac.validLink(url)) return rejected("El enlace no es una dirección web válida.").result
            if (!canDispatch()) return rejected("Se canceló el pedido.").result
            session.action(context, deviceId, remoteExecutionId(executionId), "MAC_OPEN_LINK",
              JSONObject().put("url", url).toString(), sent).let { reply ->
              answer(reply, verified = "Omniremote confirmó la apertura del enlace en $name.",
                sentMessage = "Abrí el enlace en $name. Eso no confirma que se esté reproduciendo.")
            }
          }
          Control.DISPLAY_SLEEP -> {
            if (!canDispatch()) return rejected("Se canceló el pedido.").result
            session.action(context, deviceId, remoteExecutionId(executionId), "POWER_OFF", "{}", sent).let { reply ->
              answer(reply, verified = "Omniremote confirmó que la pantalla de $name se durmió.",
                sentMessage = "Pedí dormir la pantalla de $name. La computadora sigue encendida.")
            }
          }
          Control.MEDIA -> session.media(context, deviceId, device, name, params, executionId, sent, canDispatch)
          else -> rejected(UNSUPPORTED_CONTROL, HealthCode.UNSUPPORTED).result
        }
      }
    } catch (_: InterruptedException) {
      Thread.currentThread().interrupt()
      if (sent.mayHaveRun) uncertain(health = HealthCode.NO_RESULT).result else rejected("Se canceló el pedido.").result
    } catch (_: SecurityException) {
      observed(context, session.observation, HealthCode.PROVIDER_UNTRUSTED)
      if (sent.mayHaveRun) uncertain(CALLER_DENIED, HealthCode.PROVIDER_UNTRUSTED).result
      else rejected(CALLER_DENIED, HealthCode.PROVIDER_UNTRUSTED).result
    } catch (error: Unavailable) {
      observed(context, session.observation, error.health)
      if (sent.mayHaveRun) uncertain(error.reason, error.health).result else rejected(error.reason, error.health).result
    } catch (_: JSONException) {
      observed(context, session.observation, HealthCode.RESPONSE)
      if (sent.mayHaveRun) uncertain(INVALID_REPLY, HealthCode.RESPONSE).result else rejected(INVALID_REPLY, HealthCode.RESPONSE).result
    } finally {
      orderConnections.addAndGet(session.connections)
      orderTransactions.addAndGet(session.transactions)
    }
  }

  /** Whether an order may have reached Omniremote: past that point a failure is «incierto», never «rechazado». */
  private class Sent { var mayHaveRun = false }

  private fun Session.action(context: Context, deviceId: Long, id: String, command: String, arguments: String,
    sent: Sent): Reply? {
    sent.mayHaveRun = true
    var finished: Long? = null
    val reply = send(deviceId, id, command, arguments) {
      dispatchTimes.add(it)
      finished = SystemClock.elapsedRealtime()
    }
    finished?.let { verificationTimes.add(SystemClock.elapsedRealtime() - it) }
    reply?.let { noteReply(context, deviceId, it) }
    return reply
  }

  /** A read under a fresh ID: never an order, so a lost reply is only «no informó». */
  private fun Session.query(context: Context, deviceId: Long, command: String, arguments: String = "{}",
    timeout: Long = STATE_TIMEOUT): Reply? =
    send(deviceId, newStateId(), command, arguments, timeout = timeout)?.also { noteReply(context, deviceId, it) }

  /** The receipt already recorded for [id], or null when Omniremote has none (it was never admitted). */
  private fun Session.prior(id: String): Reply? {
    val reply = call(deadline(STATE_TIMEOUT), receipt = true) { parseReply(it.getExecution(API_VERSION, id), id) }
    if (reply.code == "UNKNOWN_EXECUTION") return null
    if (reply.status != "PENDING") return reply
    return result(id, deadline(EXECUTION_TIMEOUT)) ?: Reply("UNCERTAIN", "NO_RESULT", null)
  }

  /** The common outcome of an action: VERIFIED proves it, SENT is a delivery, the rest is neither. */
  private fun answer(reply: Reply?, verified: String, sentMessage: String): PhoneActionResult = when {
    reply == null -> uncertain(health = HealthCode.NO_RESULT).result
    reply.status == "VERIFIED" -> PhoneActionResult(verified, verifiedLocally = true)
    reply.status == "SENT" -> PhoneActionResult(sentMessage, outcome = PhoneActionOutcome.HANDOFF)
    reply.status == "REJECTED" || reply.status == "UNSUPPORTED" -> rejected(reply.message(), reply.healthCode()).result
    else -> uncertain(reply.message() + " Revisá el dispositivo antes de repetirlo.", reply.healthCode()).result
  }

  private fun Session.state(context: Context, deviceId: Long, device: Device, name: String, field: String): PhoneActionResult {
    if (field != "reachable" && field !in device.stateFields)
      return rejected("$name no informa ${if (field == "muted") "el silencio" else "el volumen"} a Omniremote.",
        HealthCode.UNSUPPORTED).result
    val reply = query(context, deviceId, "GET_STATE")
      ?: return uncertain("Omniremote no respondió a tiempo sobre $name.", HealthCode.NO_RESULT).result
    val data = reply.data
    val volume = data?.opt("volume")?.integer()?.takeIf { it in 0L..100L }
    val muted = data?.opt("muted") as? Boolean
    // A VERIFIED GET_STATE means the transport opened a session (Omniremote answers UNCERTAIN otherwise).
    val reachable = data?.optBoolean("controlReachable") == true || reply.status == "VERIFIED"
    fun unknown(what: String) = PhoneActionResult(when (reply.code) {
      "DEVICE_UNREACHABLE" -> "No pude conectar con $name, así que no sé $what. Que no responda no confirma un apagado."
      "DEVICE_AUTHORIZATION_REQUIRED" -> "Autorizá $name en Omniremote para consultar $what."
      else -> "$name no informó $what."
    }, outcome = PhoneActionOutcome.UNCERTAIN, healthCode = reply.healthCode().name)
    return when (field) {
      "volume" -> if (volume == null) unknown("su volumen") else
        PhoneActionResult("$name está al $volume %" + (if (muted == true) ", con el silencio activado." else "."), verifiedLocally = true)
      "muted" -> when (muted) {
        null -> unknown("si tiene el silencio activado")
        true -> PhoneActionResult("Sí, $name tiene el silencio activado.", verifiedLocally = true)
        false -> PhoneActionResult("No, $name tiene el sonido activo" + (volume?.let { " (volumen $it %)." } ?: "."), verifiedLocally = true)
      }
      else -> when {
        reachable -> PhoneActionResult("Sí, $name responde a Omniremote.", verifiedLocally = true)
        reply.code == "DEVICE_AUTHORIZATION_REQUIRED" ->
          PhoneActionResult("$name responde, pero falta autorizar el control en Omniremote.", outcome = PhoneActionOutcome.COMPLETED)
        reply.code == "DEVICE_UNREACHABLE" -> PhoneActionResult(
          "$name no responde ahora. Puede estar en reposo o fuera de la red; eso no confirma un apagado.",
          outcome = PhoneActionOutcome.COMPLETED)
        else -> unknown("si responde")
      }
    }
  }

  private fun Session.listing(context: Context, deviceId: Long): OmniremoteMac.Listing? {
    val reply = query(context, deviceId, "MAC_MEDIA_LIST", timeout = EXECUTION_TIMEOUT) ?: return null
    if (reply.status != "VERIFIED") throw Unavailable(reply.message(), reply.healthCode())
    return OmniremoteMac.parse(reply.data ?: throw JSONException("Missing media list"))
  }

  private fun Session.mediaQuery(context: Context, deviceId: Long, name: String, player: OmniremoteMac.Player?): PhoneActionResult {
    val listing = listing(context, deviceId)
      ?: return uncertain("Omniremote no informó qué reproductores hay en $name.", HealthCode.NO_RESULT).result
    if (player == null) return PhoneActionResult(OmniremoteMac.inventory(listing, name), verifiedLocally = true)
    val candidates = listing.sources.filter { it.service in player.services }
    if (candidates.isEmpty()) return PhoneActionResult("No, ${player.label} no está abierto en $name.", verifiedLocally = true)
    val playing = candidates.filter { it.playback == OmniremoteMac.Playback.PLAYING }
    if (playing.isNotEmpty()) return PhoneActionResult(
      "Sí, ${playing.map { it.service.label }.distinct().joinToString(" y ")} está reproduciendo en $name.", verifiedLocally = true)
    // A single source whose playback the list did not report: ask for that source alone.
    val single = candidates.singleOrNull()?.takeIf { it.playback == null }
      ?.let { query(context, deviceId, "MAC_MEDIA_STATE", JSONObject().put("sourceId", it.id).toString(), EXECUTION_TIMEOUT) }
      ?.takeIf { it.status == "VERIFIED" }?.let { OmniremoteMac.source(it.data) }
    val known = if (single != null) listOf(single) else candidates
    return when {
      known.any { it.playback == OmniremoteMac.Playback.PLAYING } ->
        PhoneActionResult("Sí, ${player.label} está reproduciendo en $name.", verifiedLocally = true)
      known.all { it.playback == OmniremoteMac.Playback.PAUSED } ->
        PhoneActionResult("No, ${player.label} está en pausa en $name.", verifiedLocally = true)
      else -> PhoneActionResult("${player.label} está abierto en $name, pero no informó si está reproduciendo.",
        outcome = PhoneActionOutcome.UNCERTAIN)
    }
  }

  private fun Session.volumeStep(context: Context, deviceId: Long, device: Device, name: String, params: JSONObject,
    executionId: String, sent: Sent, canDispatch: () -> Boolean): PhoneActionResult {
    val up = params.getString("direction") == "up"
    val points = if (params.has("points")) params.getInt("points") else null
    val remoteId = remoteExecutionId(executionId)
    val verb = if (up) "Subí" else "Bajé"
    if (points == null) {
      if ("KEY" !in device.commands || (if (up) "VOL_UP" else "VOL_DOWN") !in device.keys)
        return rejected("$name no admite subir o bajar el volumen por pasos.", HealthCode.UNSUPPORTED).result
      if (!canDispatch()) return rejected("Se canceló el pedido.").result
      val reply = action(context, deviceId, remoteId, "KEY", JSONObject().put("key", if (up) "VOL_UP" else "VOL_DOWN").toString(), sent)
      val level = reply?.takeIf { it.status == "VERIFIED" }?.data?.opt("volume")?.integer()
      return if (level != null) PhoneActionResult("$verb el volumen de $name: ahora está al $level %.", verifiedLocally = true)
      else answer(reply, verified = "Omniremote confirmó el cambio de volumen de $name.",
        sentMessage = "Envié «${if (up) "subir" else "bajar"} volumen» a $name. No informa el nivel.")
    }
    if (Control.VOLUME !in device.controls || "volume" !in device.stateFields)
      return rejected("$name no informa su volumen: pedí «${if (up) "subí" else "bajá"} el volumen» sin cantidad.",
        HealthCode.UNSUPPORTED).result
    // The target is computed from a read: a repeat of this execution answers with its receipt, never a new target.
    prior(remoteId)?.let { receipt ->
      sent.mayHaveRun = true
      val level = receipt.observed(Control.VOLUME)
      return if (receipt.status == "VERIFIED" && level != null)
        PhoneActionResult("$name ya quedó al ${(level as Setting.Volume).percent} %.", verifiedLocally = true)
      else answer(receipt, verified = "Omniremote confirmó el cambio de volumen de $name.",
        sentMessage = "El cambio de volumen de $name ya se había enviado.")
    }
    val current = (freshState(context, deviceId, Control.VOLUME) as? Setting.Volume)?.percent
    val target = OmniremoteMac.stepTarget(current, up, points)
      ?: return rejected("No pude leer el volumen actual de $name, así que no lo cambié.", HealthCode.NO_RESULT).result
    if (target == current) return PhoneActionResult("$name ya está al $current %.", verifiedLocally = true)
    if (!canDispatch()) return rejected("Se canceló el pedido.").result
    sent.mayHaveRun = true
    val dispatch = perform(context, deviceId, Setting.Volume(target), Control.VOLUME, executionId, "SET_VOLUME",
      JSONObject().put("level", target), allowMuteKey = false, canDispatch = { true })
    return if (Setting.Volume(target).matches(dispatch.observed))
      PhoneActionResult("$verb $points puntos el volumen de $name: ahora está al $target %.", verifiedLocally = true)
    else dispatch.result
  }

  private fun Session.media(context: Context, deviceId: Long, device: Device, name: String, params: JSONObject,
    executionId: String, sent: Sent, canDispatch: () -> Boolean): PhoneActionResult {
    val operation = OmniremoteMac.Operation.of(params.getString("operation"))
      ?: return rejected(UNSUPPORTED_CONTROL, HealthCode.UNSUPPORTED).result
    val player = OmniremoteMac.Player.of(params.optString("player"))
    if (operation == OmniremoteMac.Operation.REVEAL && "MAC_MEDIA_REVEAL" !in device.commands)
      return rejected("$name no permite traer reproductores al frente en esta versión de Omniremote.", HealthCode.UNSUPPORTED).result
    val ids = listOf(remoteExecutionId(executionId), remoteExecutionId("$executionId:retry"))
    // The source is chosen from a fresh list: a repeat of this execution answers with its own receipt instead.
    // A receipt rejected before acting proves nothing ran under that ID: the attempt goes on (to the retry ID).
    ids.firstNotNullOfOrNull { id -> prior(id)?.takeUnless { it.status == "REJECTED" || it.status == "UNSUPPORTED" } }?.let { receipt ->
      sent.mayHaveRun = true
      return mediaAnswer(receipt, operation, OmniremoteMac.source(receipt.data)?.service?.label ?: player?.label ?: "El reproductor", name)
    }
    for ((attempt, id) in ids.withIndex()) {
      val listing = listing(context, deviceId)
        ?: return uncertain("Omniremote no informó qué reproductores hay en $name.", HealthCode.NO_RESULT).result
      val source = when (val choice = OmniremoteMac.choose(listing, player, operation, name)) {
        is OmniremoteMac.Choice.One -> choice.source
        is OmniremoteMac.Choice.Missing -> return rejected(choice.message).result
        is OmniremoteMac.Choice.Unsupported -> return rejected(choice.message, HealthCode.UNSUPPORTED).result
        is OmniremoteMac.Choice.Ambiguous -> return PhoneActionResult(choice.message, outcome = PhoneActionOutcome.NEEDS_INPUT)
      }
      if (!canDispatch()) return rejected("Se canceló el pedido.").result
      val arguments = JSONObject().put("sourceId", source.id)
      operation.key?.let { arguments.put("key", it) }
      val reply = action(context, deviceId, id, if (operation.key == null) "MAC_MEDIA_REVEAL" else "MAC_MEDIA_KEY",
        arguments.toString(), sent)
      // A source that closed or restarted between the list and the key was rejected before acting: list once more.
      if (attempt == 0 && reply?.status == "REJECTED" && reply.code in setOf("SOURCE_CHANGED", "UNKNOWN_SOURCE")) continue
      return mediaAnswer(reply, operation, source.service.label, name)
    }
    return rejected("El reproductor cambió dos veces mientras lo buscaba. Volvé a pedirlo.").result
  }

  private fun mediaAnswer(reply: Reply?, operation: OmniremoteMac.Operation, label: String, name: String): PhoneActionResult {
    val done = when (operation) {
      OmniremoteMac.Operation.PLAY -> "$label está reproduciendo en $name."
      OmniremoteMac.Operation.PAUSE -> "Pausé $label en $name."
      OmniremoteMac.Operation.PLAY_PAUSE -> "Alterné la reproducción de $label en $name."
      OmniremoteMac.Operation.NEXT -> "Pasé a la pista siguiente en $label ($name)."
      OmniremoteMac.Operation.PREVIOUS -> "Volví a la pista anterior en $label ($name)."
      OmniremoteMac.Operation.REVEAL -> "Traje $label al frente en $name."
    }
    val delivered = when (operation) {
      OmniremoteMac.Operation.PLAY, OmniremoteMac.Operation.PAUSE ->
        "Envié «${operation.verb}» a $label en $name, pero no confirmó el estado. Revisalo antes de repetir."
      OmniremoteMac.Operation.REVEAL -> "Pedí traer $label al frente en $name."
      else -> "Envié «${operation.verb}» a $label en $name."
    }
    if (reply?.status == "VERIFIED" && operation == OmniremoteMac.Operation.PLAY_PAUSE) {
      val state = OmniremoteMac.source(reply.data)?.playback
      if (state != null) return PhoneActionResult(
        if (state == OmniremoteMac.Playback.PLAYING) "$label está reproduciendo en $name." else "$label quedó en pausa en $name.",
        verifiedLocally = true)
    }
    // A play or pause that reached the source but did not report the expected state stays uncertain.
    if (reply?.status == "SENT" && operation in setOf(OmniremoteMac.Operation.PLAY, OmniremoteMac.Operation.PAUSE))
      return PhoneActionResult(delivered, outcome = PhoneActionOutcome.UNCERTAIN, healthCode = HealthCode.NO_RESULT.name)
    return answer(reply, verified = done, sentMessage = delivered)
  }

  /** Recovery after a lost reply: only a VERIFIED receipt of this very execution proves the action. */
  override fun recoverOperation(context: Context, id: String, control: Control, executionId: String): PhoneActionResult? {
    if (control.kind == OmniremoteAdapter.Kind.QUERY) return null
    deviceId(id) ?: return null
    OmniremoteBinding.requireWorkerThread()
    val ids = listOf(remoteExecutionId(executionId)) +
      if (control == Control.MEDIA) listOf(remoteExecutionId("$executionId:retry")) else emptyList()
    return binding.open(context).use { session ->
      ids.firstNotNullOfOrNull { session.result(it, deadline(STATE_TIMEOUT))?.takeIf { reply -> reply.status == "VERIFIED" } }
        ?.let { PhoneActionResult("Omniremote confirmó la acción.", verifiedLocally = true) }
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
    // Older installations may omit `keys` and `type`: then only what `commands` itself proves is offered.
    val keys = data.optJSONArray("keys")?.strings().orEmpty()
    val type = data.optString("type", "").trim()
    val fields = if ("GET_STATE" in commands) data.getJSONArray("stateFields").strings() else emptySet()
    val controls = controls(type, commands, keys, fields)
    return Device("$ID_PREFIX$deviceId", controls, data.optString("name", "").trim(), data.optString("room", "").trim(), fields,
      type, commands, keys)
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
        else -> null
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
      "INVALID_URL" -> "Omniremote rechazó la dirección del enlace."
      "NO_MEDIA" -> "No hay un reproductor compatible abierto."
      "UNKNOWN_SOURCE", "SOURCE_CHANGED" -> "El reproductor cambió o se cerró. Volvé a pedirlo."
      "MEDIA_DISCOVERY_FAILED" -> "Omniremote no pudo ver los reproductores de la Mac."
      "MEDIA_NOT_OBSERVED", "MEDIA_NOT_CONFIRMED", "MAC_COMMAND_NOT_CONFIRMED", "TRANSMISSION_NOT_CONFIRMED" ->
        "Omniremote no pudo confirmar el resultado."
      "EXECUTION_ID_CONFLICT" -> "Ese pedido ya se había enviado con otros datos. Revisá el dispositivo antes de repetirlo."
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
    private const val BUSY = "Omniremote está ocupado con otro control."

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
        else -> ""
      }

    /** The controls Insto offers for what `getDevice` announced. Mac-only operations also require the Mac type. */
    internal fun controls(type: String, commands: Set<String>, keys: Set<String>, fields: Set<String>): Set<Control> = buildSet {
      val mac = type == "MACOS"
      if ("POWER_ON" in commands && "POWER_OFF" in commands) add(Control.POWER)
      if ("SET_VOLUME" in commands) add(Control.VOLUME)
      if ("SET_MUTE" in commands) add(Control.MUTE)
      if ("KEY" in commands && "VOL_UP" in keys && "VOL_DOWN" in keys ||
        "SET_VOLUME" in commands && "volume" in fields) add(Control.VOLUME_STEP)
      if ("GET_STATE" in commands) add(Control.STATE)
      if (mac && "MAC_MEDIA_LIST" in commands && "MAC_MEDIA_KEY" in commands) add(Control.MEDIA)
      if (mac && "MAC_MEDIA_LIST" in commands) add(Control.MEDIA_QUERY)
      if ("MAC_OPEN_LINK" in commands) add(Control.OPEN_LINK)
      if (mac && "POWER_OFF" in commands) add(Control.DISPLAY_SLEEP)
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
