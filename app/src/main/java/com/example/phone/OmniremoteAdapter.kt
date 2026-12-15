package com.example.phone

import android.content.Context
import org.json.JSONObject

/** Control of registered Omniremote devices through an authorized provider. */
internal class OmniremoteAdapter(private val providers: List<Provider> = emptyList()) : InstinctCapabilityAdapter {
  enum class Transport { LOCAL_API, APP_FUNCTION, ANDROID_INTENT }
  /**
   * What an operation is (docs/OMNIREMOTE-MAC.md): an absolute [SETTING] Insto can read back, a read-only [QUERY], a
   * one-off [ACTION] with no state to compare, or a [MEDIA] key directed at one source on a Mac.
   */
  enum class Kind { SETTING, QUERY, ACTION, MEDIA }

  enum class Control(val capability: String, val label: String, val kind: Kind = Kind.SETTING) {
    POWER("omniremote_power", "Encendido y apagado"),
    VOLUME("omniremote_volume", "Volumen"),
    MUTE("omniremote_mute", "Silencio"),
    VOLUME_STEP("omniremote_volume_step", "Subir y bajar el volumen", Kind.ACTION),
    STATE("omniremote_state", "Consultar volumen, silencio y conexión", Kind.QUERY),
    MEDIA("omniremote_media", "Spotify y YouTube: reproducir, pausar, pistas y mostrar", Kind.MEDIA),
    MEDIA_QUERY("omniremote_media_query", "Consultar reproductores abiertos", Kind.QUERY),
    OPEN_LINK("omniremote_open_link", "Abrir enlaces", Kind.ACTION),
    DISPLAY_SLEEP("omniremote_display_sleep", "Dormir la pantalla", Kind.ACTION),
  }

  sealed interface Setting {
    data class Power(val on: Boolean) : Setting
    data class Volume(val percent: Int, val scale: VolumeScale? = null) : Setting
    data class Mute(val muted: Boolean) : Setting

    fun matches(observed: Setting?): Boolean {
      if (this is Volume && observed is Volume) {
        val scale = observed.scale ?: return observed.percent == percent
        // Android TV rounds percentages to the nearest physical step.
        return scale.level.toLong() == (percent.toLong() * scale.max + 50) / 100
      }
      return observed == this
    }
  }

  data class VolumeScale(val level: Int, val max: Int)
  data class Dispatch(val result: PhoneActionResult, val observed: Setting? = null)

  data class Device(
    val id: String,
    val controls: Set<Control>,
    val name: String = "",
    val room: String = "",
    val stateFields: Set<String> = emptySet(),
    /** Omniremote's device type (`ANDROID_TV`, `SAMSUNG_TIZEN`, `MACOS`); empty when not reported. */
    val type: String = "",
    /** The commands and keys `getDevice` announced: what Insto may send, nothing assumed. */
    val commands: Set<String> = emptySet(),
    val keys: Set<String> = emptySet(),
  ) {
    val label: String get() = listOf(name, room).filter(String::isNotBlank).distinct().joinToString(" · ").ifEmpty { id }
    val isMac: Boolean get() = type == "MACOS"
  }

  interface Provider {
    val transport: Transport
    /** Discover registered devices. The device's own control channel may require pairing. */
    fun devices(context: Context, id: String? = null): List<Device>
    /** A headless absolute operation with no activity or permission prompt. */
    fun set(context: Context, id: String, setting: Setting, executionId: String): Dispatch
    /** Compare the current state through the same authorized provider. Null means it could not be observed. */
    fun read(context: Context, id: String, control: Control): Setting?
    fun recover(context: Context, id: String, control: Control, executionId: String): Setting? = read(context, id, control)
    /** A query, action or media key ([Kind] other than [Kind.SETTING]). Never retried by the adapter. */
    fun operate(context: Context, id: String, control: Control, params: JSONObject, executionId: String,
      canDispatch: () -> Boolean): PhoneActionResult =
      PhoneActionResult("El dispositivo no admite este control en Omniremote.", outcome = PhoneActionOutcome.REJECTED,
        healthCode = HealthCode.UNSUPPORTED.name)
    /** The receipt of an action already sent under [executionId], when it proves the result; null otherwise. */
    fun recoverOperation(context: Context, id: String, control: Control, executionId: String): PhoneActionResult? = null
  }

  class DiscoveryFailure(message: String, val health: HealthCode = HealthCode.PROVIDER_DOWN) : Exception(message)

  private class Candidates(
    val entries: List<Pair<Provider, Device>>,
    val reason: String,
    val health: HealthCode,
  )

  private fun candidates(context: Context, control: Control, id: String? = null): Candidates {
    var failure: DiscoveryFailure? = null
    val entries = providers.sortedBy { it.transport }.flatMap { provider ->
      try {
        provider.devices(context, id)
          .filter { device -> control in device.controls && DEVICE_ID.matches(device.id) &&
            (id == null || id == device.id) }
          .map { provider to it }
      } catch (error: DiscoveryFailure) {
        if (failure == null) failure = error
        emptyList()
      }
    }
    return Candidates(entries, failure?.message ?: "No hay un dispositivo disponible para este control en Omniremote.",
      failure?.health ?: HealthCode.DEVICE_MISSING)
  }

  override fun discover(context: Context, spec: InstinctCapabilities.Spec): InstinctDeviceCapabilities.Discovery {
    val found = candidates(context, control(spec.id))
    val targets = found.entries.map { it.second.id }.distinct().sorted()
    return InstinctDeviceCapabilities.Discovery(
      found.blockerIfEmpty(),
      targets,
    )
  }

  override fun targets(context: Context, spec: InstinctCapabilities.Spec): List<String> = discover(context, spec).targets

  override fun blocker(context: Context, spec: InstinctCapabilities.Spec, params: JSONObject?): InstinctDeviceCapabilities.Block? =
    candidates(context, control(spec.id), params?.getString("device")).blockerIfEmpty()

  private fun Candidates.blockerIfEmpty(): InstinctDeviceCapabilities.Block? =
    InstinctDeviceCapabilities.Block(reason, pending = false).takeIf { entries.isEmpty() }

  fun discoverLocal(context: Context, specs: Collection<InstinctCapabilities.Spec>): Map<String, InstinctDeviceCapabilities.Discovery> {
    val provider = providers.single() as OmniremoteLocalProvider
    val devices = try {
      provider.devices(context)
    } catch (failure: DiscoveryFailure) {
      return specs.associate { it.id to InstinctDeviceCapabilities.Discovery(
        InstinctDeviceCapabilities.Block(failure.message.orEmpty(), pending = false)) }
    }
    return specs.associate { spec ->
      val ids = devices.filter { control(spec.id) in it.controls }.map { it.id }.distinct().sorted()
      spec.id to InstinctDeviceCapabilities.Discovery(
        InstinctDeviceCapabilities.Block("No hay un dispositivo disponible para este control en Omniremote.", pending = false)
          .takeIf { ids.isEmpty() }, ids)
    }
  }

  override fun execute(context: Context, spec: InstinctCapabilities.Spec, params: JSONObject, executionId: String): PhoneActionResult =
    executeAuthorized(context, spec, params, executionId) { true }

  fun executeAuthorized(context: Context, spec: InstinctCapabilities.Spec, params: JSONObject, executionId: String,
    allowMuteKey: Boolean = false, canDispatch: () -> Boolean): PhoneActionResult {
    val control = control(spec.id)
    val id = params.getString("device")
    if (control.kind != Kind.SETTING) {
      val provider = providers.singleOrNull() as? OmniremoteLocalProvider ?: candidates(context, control, id).let { found ->
        found.entries.firstOrNull()?.first
          ?: return PhoneActionResult(found.reason, outcome = PhoneActionOutcome.REJECTED, healthCode = found.health.name)
      }
      return provider.operate(context, id, control, params, executionId, canDispatch)
    }
    val setting = setting(control, params)
    val local = providers.singleOrNull() as? OmniremoteLocalProvider
    if (local != null) {
      val dispatch = local.set(context, id, setting, executionId, allowMuteKey, canDispatch)
      return if (setting.matches(dispatch.observed)) verified() else dispatch.result.copy(verifiedLocally = false)
    }
    val found = candidates(context, control, id)
    val provider = found.entries.firstOrNull()?.first
      ?: return PhoneActionResult(found.reason, outcome = PhoneActionOutcome.REJECTED, healthCode = found.health.name)
    val dispatch = runCatching { provider.set(context, id, setting, executionId) }.getOrNull()
    val result = dispatch?.result
    if (result?.outcome == PhoneActionOutcome.REJECTED || result?.outcome == PhoneActionOutcome.NEEDS_INPUT)
      return result.copy(verifiedLocally = false)
    return if (setting.matches(dispatch?.observed) ||
      setting.matches(runCatching { provider.read(context, id, control) }.getOrNull())) verified() else
      PhoneActionResult(result?.takeIf { it.outcome == PhoneActionOutcome.UNCERTAIN }?.message
        ?: "No pude comprobar el estado del dispositivo en Omniremote.", outcome = PhoneActionOutcome.UNCERTAIN, healthCode = result?.healthCode)
  }

  override fun observe(context: Context, spec: InstinctCapabilities.Spec, params: JSONObject, executionId: String): PhoneActionResult? {
    val control = control(spec.id)
    val id = params.getString("device")
    val provider = providers.singleOrNull() as? OmniremoteLocalProvider
      ?: candidates(context, control, id).entries.firstOrNull()?.first ?: return null
    // A query has nothing to recover; an action is proven only by the receipt of its own execution ID.
    if (control.kind == Kind.QUERY) return null
    if (control.kind != Kind.SETTING) return runCatching { provider.recoverOperation(context, id, control, executionId) }.getOrNull()
    return verified().takeIf {
      setting(control, params).matches(runCatching { provider.recover(context, id, control, executionId) }.getOrNull())
    }
  }

  private fun control(id: String) = Control.entries.first { it.capability == id }

  private fun setting(control: Control, params: JSONObject): Setting = when (control) {
    Control.POWER -> Setting.Power(params.getBoolean("on"))
    Control.VOLUME -> Setting.Volume(params.getInt("percent"))
    Control.MUTE -> Setting.Mute(params.getBoolean("muted"))
    else -> throw IllegalArgumentException("${control.name} no es un ajuste")
  }

  private fun verified() = PhoneActionResult("Omniremote confirmó el cambio.", verifiedLocally = true)

  companion object { private val DEVICE_ID = Regex("[A-Za-z0-9][A-Za-z0-9_.:-]{0,119}") }
}
